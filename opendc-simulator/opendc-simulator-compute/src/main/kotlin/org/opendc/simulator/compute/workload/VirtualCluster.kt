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

package org.opendc.simulator.compute.workload

import org.opendc.simulator.compute.machine.SimMachine
import java.util.LinkedList

/**
 * The virtual machines that run one task together, one for each node of the task on the machine of its host, and the
 * run of the task's [ChainWorkload] on them.
 *
 * The virtual machines only pass demand and supply between the workload and their machine, and count what passes.
 * The cluster runs the steps of the chain one after the other, each step on all of its virtual machines. It makes the
 * checkpoints, and reports to [completion] once: when the last step is done, or when the cluster is stopped.
 *
 * @param snapshot The chain to run. Every checkpoint updates it ([makeSnapshot]), so the task can continue from it after
 *   the run stops.
 * @param machines The machine of each node.
 * @param completion Called once when the run stops, with the cause if it failed.
 */
public class VirtualCluster(
    public val snapshot: ChainWorkload,
    machines: Array<SimMachine>,
    private var completion: ((Exception?) -> Unit)?,
) {
    /**
     * The virtual machine of each node.
     */
    public val virtualMachines: Array<VirtualMachineNode> = Array(machines.size) { machines[it].startVirtualMachine(this) }

    /**
     * The steps of the chain that have not started yet.
     */
    private val workloads = LinkedList(snapshot.workloads())

    /**
     * The position of the running step in the [snapshot]. The steps before it are done, and are removed from the
     * snapshot at the next checkpoint.
     */
    private var workloadIndex = -1

    /**
     * The running step, or null once the cluster is stopped.
     */
    private var activeWorkload: WorkloadNode? = null

    private var checkpointNode: CheckpointNode? =
        if (snapshot.checkpointInterval() > 0) CheckpointNode(machines[0].engine, this) else null

    private var isStopped = false

    /**
     * The cause of the failure that stopped the cluster, if any.
     */
    private var stopCause: Exception? = null

    /**
     * Start the checkpoints and the first step of the chain. The run can stop before this returns.
     */
    public fun start() {
        if (workloads.isEmpty()) {
            stop()
            return
        }

        checkpointNode?.start()
        activeWorkload = nextWorkload().startWorkload(this)
    }

    /**
     * Called by a step when it stops. When the step finished by itself, the next step starts, or the run stops after the
     * last one.
     */
    public fun onWorkloadStopped(workload: WorkloadNode) {
        // The cluster stopped the step itself
        if (isStopped) {
            return
        }

        activeWorkload = null
        if (workloads.isNotEmpty()) {
            activeWorkload = nextWorkload().startWorkload(this)
            return
        }

        stop()
    }

    /**
     * Stop the run: the checkpoints, the running step and the virtual machines. [cause] is the failure that stopped it,
     * if any. Stopping again does nothing.
     */
    public fun stop(cause: Exception? = null) {
        if (cause != null) {
            stopCause = cause
        }
        isStopped = true

        checkpointNode?.close()
        checkpointNode = null

        val workload = activeWorkload
        activeWorkload = null
        workload?.stopWorkload()

        for (virtualMachine in virtualMachines) {
            virtualMachine.closeNode()
        }

        val completion = completion ?: return
        this.completion = null
        completion(stopCause)
    }

    /**
     * Update the [snapshot] to the state at [now]: remove the steps that are done, and let the running step record its
     * progress.
     */
    public fun makeSnapshot(now: Long) {
        snapshot.removeWorkloads(workloadIndex)
        workloadIndex = 0
        activeWorkload?.makeSnapshot(now)
    }

    private fun nextWorkload(): Workload {
        workloadIndex++
        return workloads.pop()
    }
}
