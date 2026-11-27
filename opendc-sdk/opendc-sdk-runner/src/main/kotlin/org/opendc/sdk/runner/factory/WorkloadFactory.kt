/*
 * Copyright (c) 2025 AtLarge Research
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.opendc.sdk.runner.factory

import org.opendc.common.units.TimeDelta
import org.opendc.common.units.Timestamp
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.resource.ResourceReference
import org.opendc.sdk.model.workload.EfficientTraceWorkloadSpec
import org.opendc.sdk.model.workload.InlineWorkloadSpec
import org.opendc.sdk.model.workload.NO_DEADLINE
import org.opendc.sdk.model.workload.ScalingPolicySpec
import org.opendc.sdk.model.workload.TaskSpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec
import org.opendc.sdk.model.workload.WorkloadSpec
import org.opendc.sdk.model.workload.loader.ComputeWorkloadLoader
import org.opendc.sdk.model.workload.loader.EfficientWorkloadLoader
import org.opendc.simulator.compute.task.SimTask
import org.opendc.simulator.compute.workload.trace.scaling.NoDelayScaling
import org.opendc.simulator.compute.workload.trace.scaling.PerfectScaling
import org.opendc.simulator.core.ResourceType
import java.nio.file.Path
import java.util.ArrayDeque
import java.util.Queue
import org.opendc.simulator.compute.workload.trace.TraceWorkload as EngineTraceWorkload
import org.opendc.simulator.compute.workload.trace.scaling.ScalingPolicy as EngineScalingPolicy

/**
 * Materializes an SDK [WorkloadSpec] into a submission-order queue of [SimTask]s. Trace workloads
 * are loaded from the resource resolved by [resolve]; inline workloads are built in memory. Tasks are
 * meant to be [Queue.poll]ed off as they are submitted, so the replayer never holds onto tasks it has
 * already handed off.
 */
public fun WorkloadSpec.toSimTasks(
    checkpoint: CheckpointModelSpec?,
    resolve: (ResourceReference) -> Path,
): Queue<SimTask> =
    when (this) {
        is TraceWorkloadSpec -> loadTrace(resolve(source), checkpoint)
        is EfficientTraceWorkloadSpec -> loadTrace(resolve(source), checkpoint)
        is InlineWorkloadSpec ->
            ArrayDeque(
                tasks
                    .sortedBy { it.submissionTime.toMsLong() }
                    .map { it.toSimTask(scalingPolicy.toEngine(), checkpoint) },
            )
    }

public fun TraceWorkloadSpec.loadTrace(
    path: Path,
    checkpoint: CheckpointModelSpec?,
): Queue<SimTask> =
    ArrayDeque(
        ComputeWorkloadLoader(
            path.toFile(),
            submissionTime,
            checkpoint.interval(),
            checkpoint.duration(),
            checkpoint.scaling(),
            scalingPolicy.toEngine(),
            deferAll,
        ).sampleByLoad(sampleFraction),
    )

public fun EfficientTraceWorkloadSpec.loadTrace(
    path: Path,
    checkpoint: CheckpointModelSpec?,
): Queue<SimTask> =
    ArrayDeque(
        EfficientWorkloadLoader(
            path.toFile(),
            submissionTime,
            checkpoint.interval(),
            checkpoint.duration(),
            checkpoint.scaling(),
            scalingPolicy.toEngine(),
            deferAll,
        ).sampleByLoad(sampleFraction),
    )

public fun TaskSpec.toSimTask(
    scaling: EngineScalingPolicy,
    checkpoint: CheckpointModelSpec?,
): SimTask {
    val durationsArray = LongArray(fragments.size)
    // The demands of each node, indexed [node][fragment]
    val cpuUsagesArray = Array(nodeCount) { DoubleArray(fragments.size) }
    val gpuUsagesArray = Array(nodeCount) { DoubleArray(fragments.size) }
    val gpuMemoryUsagesArray = IntArray(fragments.size)

    val maxCpuUsage = DoubleArray(nodeCount)
    val maxGpuUsage = DoubleArray(nodeCount)

    val usedResources = BooleanArray(ResourceType.values().size)
    usedResources[ResourceType.CPU.ordinal] = true

    for ((i, fragment) in fragments.withIndex()) {
        durationsArray[i] = fragment.duration.toMsLong()
        gpuMemoryUsagesArray[i] = fragment.gpuMemory.toMiB().toInt()

        for (node in 0 until nodeCount) {
            val cpuUsage = fragment.cpuUsageOf(node).toMHz()
            val gpuUsage = fragment.gpuUsageOf(node).toMHz()
            cpuUsagesArray[node][i] = cpuUsage
            gpuUsagesArray[node][i] = gpuUsage

            if (cpuUsage > maxCpuUsage[node]) {
                maxCpuUsage[node] = cpuUsage
            }
            if (gpuUsage > maxGpuUsage[node]) {
                usedResources[ResourceType.GPU.ordinal] = true
                maxGpuUsage[node] = gpuUsage
            }
        }
    }

    val workload =
        EngineTraceWorkload(
            durationsArray,
            cpuUsagesArray,
            gpuUsagesArray,
            gpuMemoryUsagesArray,
            maxCpuUsage,
            maxGpuUsage,
            checkpoint.interval().toMsLong(),
            checkpoint.duration().toMsLong(),
            checkpoint.scaling(),
            scaling,
            id,
            usedResources,
        )
    return SimTask(
        id,
        Timestamp.ofEpochMs(submissionTime.toMs()),
        duration,
        cpuCoreCount.toInt(),
        cpuCapacity,
        memory,
        gpuCoreCount.toInt(),
        gpuCapacity,
        gpuMemory,
        workload,
        deferrable,
        if (deadline == NO_DEADLINE) SimTask.NO_DEADLINE else Timestamp.ofEpochMs(deadline.toMs()),
        if (parents.isEmpty()) null else parents,
        if (children.isEmpty()) null else children,
        nodeCount,
    )
}

private fun ScalingPolicySpec.toEngine(): EngineScalingPolicy =
    when (this) {
        ScalingPolicySpec.NoDelay -> NoDelayScaling()
        ScalingPolicySpec.Perfect -> PerfectScaling()
    }

private fun CheckpointModelSpec?.interval(): TimeDelta = this?.interval ?: TimeDelta.zero

private fun CheckpointModelSpec?.duration(): TimeDelta = this?.duration ?: TimeDelta.zero

private fun CheckpointModelSpec?.scaling(): Double = this?.intervalScaling ?: 1.0
