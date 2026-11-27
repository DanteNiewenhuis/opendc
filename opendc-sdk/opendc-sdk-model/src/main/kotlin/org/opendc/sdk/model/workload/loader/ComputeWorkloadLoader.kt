/*
 * Copyright (c) 2021 AtLarge Research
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

package org.opendc.sdk.model.workload.loader

import mu.KotlinLogging
import org.opendc.common.units.DataSize
import org.opendc.common.units.Frequency
import org.opendc.common.units.TimeDelta
import org.opendc.common.units.Timestamp
import org.opendc.common.utils.ifNaN
import org.opendc.simulator.compute.task.SimTask
import org.opendc.simulator.compute.workload.trace.TraceWorkload
import org.opendc.simulator.compute.workload.trace.scaling.NoDelayScaling
import org.opendc.simulator.compute.workload.trace.scaling.ScalingPolicy
import org.opendc.trace.Trace
import org.opendc.trace.conv.FRAGMENT_CPU_USAGE
import org.opendc.trace.conv.FRAGMENT_DURATION
import org.opendc.trace.conv.FRAGMENT_GPU_USAGE
import org.opendc.trace.conv.TABLE_FRAGMENTS
import org.opendc.trace.conv.TABLE_TASKS
import org.opendc.trace.conv.TASK_CHILDREN
import org.opendc.trace.conv.TASK_CPU_CAPACITY
import org.opendc.trace.conv.TASK_CPU_COUNT
import org.opendc.trace.conv.TASK_DEADLINE
import org.opendc.trace.conv.TASK_DEFERRABLE
import org.opendc.trace.conv.TASK_DURATION
import org.opendc.trace.conv.TASK_GPU_CAPACITY
import org.opendc.trace.conv.TASK_GPU_COUNT
import org.opendc.trace.conv.TASK_ID
import org.opendc.trace.conv.TASK_MEM_CAPACITY
import org.opendc.trace.conv.TASK_NODE_COUNT
import org.opendc.trace.conv.TASK_PARENTS
import org.opendc.trace.conv.TASK_SUBMISSION_TIME
import java.io.File
import java.lang.ref.SoftReference
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * A helper class for loading compute workload traces into memory.
 *
 */
public class ComputeWorkloadLoader(
    private val pathToFile: File,
    private val submissionTime: String? = null,
    private val checkpointInterval: TimeDelta = TimeDelta.zero,
    private val checkpointDuration: TimeDelta = TimeDelta.zero,
    private val checkpointIntervalScaling: Double = 1.0,
    private val scalingPolicy: ScalingPolicy = NoDelayScaling(),
    private val deferAll: Boolean = false,
) : WorkloadLoader(submissionTime) {
    /**
     * The logger for this instance.
     */
    private val logger = KotlinLogging.logger {}

    /**
     * The cache of workloads.
     */
    private val cache = ConcurrentHashMap<File, SoftReference<List<SimTask>>>()

    /**
     * Read the fragments into memory.
     */
    private fun parseFragments(trace: Trace): Map<Int, Builder> {
        val reader = checkNotNull(trace.getTable(TABLE_FRAGMENTS)).newReader()

        val idCol = reader.resolve(TASK_ID)
        val durationCol = reader.resolve(FRAGMENT_DURATION)
        val cpuUsageCol = reader.resolve(FRAGMENT_CPU_USAGE)
        val gpuUsageCol = reader.resolve(FRAGMENT_GPU_USAGE)

        val fragments = mutableMapOf<Int, Builder>()

        return try {
            while (reader.nextRow()) {
                val id = reader.getInt(idCol)
                val durationMs = reader.getDuration(durationCol)!!

                val cpuUsages = reader.getList(cpuUsageCol, Double::class.java)!!.toDoubleArray()
                val gpuUsageList = reader.getList(gpuUsageCol, Double::class.java).orEmpty()
                val gpuUsages = DoubleArray(gpuUsageList.size) { gpuUsageList[it] ifNaN 0.0 } // Empty if not present
                val gpuMemory = 0 // Default to 0 if not present

                val builder =
                    fragments.computeIfAbsent(
                        id,
                    ) { Builder(checkpointInterval, checkpointDuration, checkpointIntervalScaling, scalingPolicy, id, cpuUsages.size) }
                builder.add(durationMs, cpuUsages, gpuUsages, gpuMemory)
            }

            fragments
        } finally {
            reader.close()
        }
    }

    /**
     * Read the metadata into a workload.
     */
    private fun parseTasks(
        trace: Trace,
        fragments: Map<Int, Builder>,
    ): List<SimTask> {
        val reader = checkNotNull(trace.getTable(TABLE_TASKS)).newReader()

        val idCol = reader.resolve(TASK_ID)
        val submissionTimeCol = reader.resolve(TASK_SUBMISSION_TIME)
        val durationCol = reader.resolve(TASK_DURATION)
        val cpuCountCol = reader.resolve(TASK_CPU_COUNT)
        val cpuCapacityCol = reader.resolve(TASK_CPU_CAPACITY)
        val memCol = reader.resolve(TASK_MEM_CAPACITY)
        val nodeCountCol = reader.resolve(TASK_NODE_COUNT)
        val gpuCapacityCol = reader.resolve(TASK_GPU_CAPACITY) // Assuming GPU capacity is also present
        val gpuCoreCountCol = reader.resolve(TASK_GPU_COUNT) // Assuming GPU cores are also present
        val parentsCol = reader.resolve(TASK_PARENTS)
        val childrenCol = reader.resolve(TASK_CHILDREN)
        val deferrableCol = reader.resolve(TASK_DEFERRABLE)
        val deadlineCol = reader.resolve(TASK_DEADLINE)

        val entries = mutableListOf<SimTask>()

        return try {
            while (reader.nextRow()) {
                val id = reader.getInt(idCol)

                if (!fragments.containsKey(id)) {
                    continue
                }

                val submissionTime = reader.getInstant(submissionTimeCol)!!.toEpochMilli()
                val duration = reader.getLong(durationCol)
                val cpuCoreCount = reader.getInt(cpuCountCol)
                val cpuCapacity = reader.getDouble(cpuCapacityCol)
                val memUsage = reader.getDouble(memCol)
                val nodeCount = reader.getInt(nodeCountCol)
                val gpuCapacity = reader.getDouble(gpuCapacityCol) ifNaN 0.0 // Default to 0 if not present
                val gpuCoreCount = reader.getInt(gpuCoreCountCol) // Default to 0 if not present
                val gpuMemory = 0 // currently not implemented

                val parents = reader.getSet(parentsCol, Int::class.java) // No dependencies in the trace
                val children = reader.getSet(childrenCol, Int::class.java) // No dependencies in the trace

                val parentsOutput: IntArray? = if (parents.isNullOrEmpty()) null else parents.toIntArray()
                val childrenOutput: IntArray? = if (children.isNullOrEmpty()) null else children.toIntArray()

                var deferrable = reader.getBoolean(deferrableCol)
                var deadline = reader.getLong(deadlineCol)
                if (deferAll) {
                    deferrable = true
                    deadline = submissionTime + (3 * duration)
                }

                val workload = fragments.getValue(id).build() // Get all fragments related to this VM
                require(workload.nodeCount == nodeCount) {
                    "Task $id has $nodeCount node(s), but its fragments have the usage of ${workload.nodeCount}"
                }

                entries.add(
                    SimTask(
                        id,
                        Timestamp.ofEpochMs(submissionTime),
                        TimeDelta.ofMs(duration),
                        cpuCoreCount,
                        Frequency.ofMHz(cpuCapacity),
                        DataSize.ofMiB(memUsage.roundToInt()),
                        gpuCoreCount,
                        Frequency.ofMHz(gpuCapacity),
                        DataSize.ofMiB(gpuMemory),
                        workload,
                        deferrable,
                        Timestamp.ofEpochMs(deadline),
                        parentsOutput,
                        childrenOutput,
                        nodeCount,
                    ),
                )
            }

            // Make sure the virtual machines are ordered by start time
            entries.sortBy { it.submittedAt }

            entries
        } catch (e: Exception) {
            e.printStackTrace()
            throw e
        } finally {
            reader.close()
        }
    }

    /**
     * Load the trace at the specified [pathToFile].
     */
    override fun load(): List<SimTask> {
        val trace = Trace.open(pathToFile, "workload")
        val fragments = parseFragments(trace)

        val vms = parseTasks(trace, fragments)

        return vms
    }

    /**
     * Clear the workload cache.
     */
    public fun reset() {
        cache.clear()
    }

    /**
     * A builder for a VM trace.
     *
     */
    private class Builder(
        checkpointInterval: TimeDelta,
        checkpointDuration: TimeDelta,
        checkpointIntervalScaling: Double,
        scalingPolicy: ScalingPolicy,
        taskId: Int,
        nodeCount: Int,
    ) {
        /**
         * The internal builder for the trace.
         */
        private val builder =
            TraceWorkload.builder(
                checkpointInterval.toMsLong(),
                checkpointDuration.toMsLong(),
                checkpointIntervalScaling,
                scalingPolicy,
                taskId,
                nodeCount,
            )

        /**
         * Add a fragment to the trace.
         *
         * @param duration The duration of the fragment (in epoch millis).
         * @param cpuUsages CPU usage of each node during this fragment.
         * @param gpuUsages GPU usage of each node during this fragment, or empty if no GPU is used.
         * @param gpuMemoryUsage GPU memory usage of this fragment.
         *
         * TODO:
         */
        fun add(
            duration: Duration,
            cpuUsages: DoubleArray,
            gpuUsages: DoubleArray,
            gpuMemoryUsage: Int = 0,
        ) {
            if (duration == Duration.ofMillis(0)) {
                return
            }
            builder.add(duration.toMillis(), cpuUsages, gpuUsages, gpuMemoryUsage)
        }

        /**
         * Build the trace.
         */
        fun build(): TraceWorkload = builder.build()
    }
}
