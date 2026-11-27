/*
 * Copyright (c) 2026 AtLarge Research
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

package org.opendc.sdk.runner.telemetry.table.task

import org.opendc.simulator.compute.service.ComputeService
import org.opendc.simulator.compute.task.SimTask
import org.opendc.simulator.compute.task.TaskState
import java.time.Instant

public class TaskSampler(
    private val service: ComputeService,
) {
    public fun sample(
        now: Instant,
        task: SimTask,
    ): TaskSample {
        val timestamp = now

        val numFailures = task.numFailures
        val numPauses = task.numPauses
        val scheduleTime = task.scheduledAt?.toEpochMs()?.toLong()
        val finishTime = task.finishedAt?.toEpochMs()?.toLong()

        val schedulingDelay = task.schedulingDelay.toMsLong()
        val workload = checkNotNull(task.workload) { "Task ${task.id} has no workload" }
        val failureDelay = workload.failureDelay()
        val checkpointDelay = workload.checkpointDelay()

        val taskState = task.state

        // A task that does not run uses and demands nothing. The machine of a run that just ended still reports its last
        // usage and demand, so these are only taken from it while the task runs.
        val isRunning = taskState == TaskState.RUNNING

        // The totals over the nodes of the task. A node reports nothing once it left its host.
        var cpuUsage = 0.0
        var cpuDemand = 0.0
        var cpuActiveTime = 0L
        var cpuIdleTime = 0L
        var cpuStealTime = 0L
        var cpuLostTime = 0L

        var gpuUsage = 0.0
        var gpuDemand = 0.0
        var gpuActiveTime = 0L
        var gpuIdleTime = 0L
        var gpuStealTime = 0L
        var gpuLostTime = 0L

        val hosts = task.hosts
        if (hosts != null) {
            for (node in hosts.indices) {
                val host = hosts[node]

                val cpuStats = host.getCpuStats(task, node)
                if (cpuStats != null) {
                    if (isRunning) {
                        cpuUsage += cpuStats.usage
                        cpuDemand += cpuStats.demand
                    }
                    cpuActiveTime += cpuStats.activeTime
                    cpuIdleTime += cpuStats.idleTime
                    cpuStealTime += cpuStats.stealTime
                    cpuLostTime += cpuStats.lostTime
                }

                val gpuStats = host.getGpuStats(task, node)
                if (gpuStats != null) {
                    if (isRunning) {
                        gpuUsage += gpuStats.usage
                        gpuDemand += gpuStats.demand
                    }
                    gpuActiveTime += gpuStats.activeTime
                    gpuIdleTime += gpuStats.idleTime
                    gpuStealTime += gpuStats.stealTime
                    gpuLostTime += gpuStats.lostTime
                }
            }
        }

        // The ids are kept after the task left its hosts, so the last samples of a task still say where it ran
        val hostIds = task.hostIds

        return TaskSample(
            taskId = task.id,
            hostId = hostIds?.get(0),
            hostIds = hostIds?.asList(),
            timestamp = timestamp,
            numFailures = numFailures,
            numPauses = numPauses,
            scheduleTime = scheduleTime,
            finishTime = finishTime,
            schedulingDelay = schedulingDelay,
            failureDelay = failureDelay,
            checkpointDelay = checkpointDelay,
            taskState = taskState,
            cpuUsage = cpuUsage,
            cpuDemand = cpuDemand,
            cpuActiveTime = cpuActiveTime,
            cpuIdleTime = cpuIdleTime,
            cpuStealTime = cpuStealTime,
            cpuLostTime = cpuLostTime,
            gpuUsage = gpuUsage,
            gpuDemand = gpuDemand,
            gpuActiveTime = gpuActiveTime,
            gpuIdleTime = gpuIdleTime,
            gpuStealTime = gpuStealTime,
            gpuLostTime = gpuLostTime,
        )
    }
}
