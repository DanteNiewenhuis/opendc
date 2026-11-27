/*
 * Copyright (c) 2022 AtLarge Research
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

package org.opendc.simulator.compute.task

import mu.KotlinLogging
import org.opendc.common.units.DataSize
import org.opendc.common.units.Frequency
import org.opendc.common.units.TimeDelta
import org.opendc.common.units.Timestamp
import org.opendc.simulator.compute.TaskWatcher
import org.opendc.simulator.compute.infrastructure.SimHost
import org.opendc.simulator.compute.scheduler.SchedulingRequest
import org.opendc.simulator.compute.service.ComputeService
import org.opendc.simulator.compute.workload.ChainWorkload
import org.opendc.simulator.compute.workload.VirtualCluster
import org.opendc.simulator.compute.workload.Workload

/**
 * A task managed by the [ComputeService], which runs on a [SimHost] once it is scheduled.
 *
 * A task can be distributed over several nodes, which each run on a different host. The core counts, capacities, and
 * memory sizes of a task are those of a single node.
 *
 * Millions of instances can be alive during a simulation, so the fields are kept as small as possible: primitive
 * arrays instead of lists, and narrow types behind wider public properties. Avoid nullable primitives (`Long?`,
 * `Int?`) and `List<Int>` here, as they box every value.
 */
public class SimTask(
    public val id: Int,
    submissionTime: Timestamp,
    public val duration: TimeDelta,
    cpuCoreCount: Int,
    public val cpuCapacity: Frequency,
    memorySize: DataSize,
    gpuCoreCount: Int,
    public val gpuCapacity: Frequency,
    gpuMemorySize: DataSize,
    workload: Workload?,
    public val deferrable: Boolean,
    public var deadline: Timestamp,
    parents: IntArray?,
    children: IntArray?,
    nodeCount: Int = 1,
) {
    // ==================================================================================
    // Fields
    // Specification, dependencies, state, placement, and statistics of the task.
    // ==================================================================================

    // The node and core counts are stored as Shorts but exposed as Ints. The public properties have no backing field,
    // so they do not add to the size of a task.
    private val _nodeCount: Short = nodeCount.toShort()
    public val nodeCount: Int get() = _nodeCount.toInt()

    private val _cpuCoreCount: Short = cpuCoreCount.toShort()
    public val cpuCoreCount: Int get() = _cpuCoreCount.toInt()

    private val _gpuCoreCount: Short = gpuCoreCount.toShort()
    public val gpuCoreCount: Int get() = _gpuCoreCount.toInt()

    // The memory sizes are stored as Ints (in MiB) instead of DataSizes, which hold a Double, to save space. An Int can
    // still hold up to ~2 petabytes, which should be enough for any task.
    private val _memorySize: Int = memorySize.toMiB().toInt()
    public val memorySize: DataSize get() = DataSize.ofMiB(_memorySize)

    private val _gpuMemorySize: Int = gpuMemorySize.toMiB().toInt()
    public val gpuMemorySize: DataSize get() = DataSize.ofMiB(_gpuMemorySize)

    /**
     * Ids of the parent tasks that must complete before this task may start.
     * `null` means no (remaining) parents. Stored as a primitive array (instead of a
     * boxed `List<Int>`) to avoid per-element boxing and collection overhead, since
     * a large fraction of tasks in a workload have no dependencies at all.
     */
    public var parents: IntArray? = if (parents == null || parents.isEmpty()) null else parents
        private set

    /**
     * Ids of the child tasks that depend on this task. `null` means no children.
     * Never mutated after construction, so unlike [parents] this can be a `val`.
     */
    public val children: IntArray? = if (children == null || children.isEmpty()) null else children

    /**
     * The service this task is submitted to. Set by [ComputeService.submitTask].
     */
    public var service: ComputeService? = null
        internal set

    /**
     * The workload of the task. Replaced by a snapshot when the task is rescheduled, and cleared when it is deleted.
     */
    public var workload: Workload? = workload
        private set

    /**
     * The scheduling request of this task, while it waits in the queue of the [service].
     */
    private var request: SchedulingRequest? = null

    /**
     * A task only ever has a single watcher in practice, so this is stored directly instead of
     * in a `List`, avoiding an extra `ArrayList` + backing array allocation per task.
     */
    private var watcher: TaskWatcher? = null

    /**
     * The state of the task. Every change is reported to the [watcher] before it is applied, and to the [hosts] and the
     * watchers of the [service] after, and failures and pauses are counted.
     */
    public var state: TaskState = TaskState.CREATED
        private set(newState) {
            if (field == newState) {
                return
            }

            watcher?.onStateChanged(this, newState)
            if (newState == TaskState.FAILED) {
                _numFailures++
            } else if (newState == TaskState.PAUSED) {
                _numPauses++
            }

            if (newState == TaskState.COMPLETED || newState == TaskState.FAILED || newState == TaskState.TERMINATED) {
                finishedAt = Timestamp.ofEpochMs(service!!.clock.millis())
            }

            val oldState = field
            field = newState
            hosts?.forEach { it.onTaskStateCountChanged(this, oldState) }
            service?.onTaskStateChanged(this)
        }

    /**
     * The host of each node of this task, or `null` when the task is not placed. A task is always placed completely or
     * not at all.
     */
    public var hosts: Array<SimHost>? = null
        private set

    /**
     * The ids of the last [hosts] of this task, which are kept when the task is removed from them.
     *
     * TODO: This is currently needed because hosts gets cleared before the final exporting. When exporting has been
     * updated, remove hostIds.
     */
    public var hostIds: IntArray? = null
        private set

    /**
     * The virtual machines running this task on its [hosts], one for each node, or `null` when the task is not running.
     */
    public var virtualCluster: VirtualCluster? = null
        private set

    // The submission time is shifted by the workload loaders, so unlike the other statistics it can be set from outside.
    public var submittedAt: Timestamp = submissionTime

    /**
     * The last time the task was placed on a host, or `null` if it has never been placed.
     */
    public var scheduledAt: Timestamp? = null
        private set

    /**
     * The last time the task completed, failed or was terminated, or `null` if none of these happened yet.
     */
    public var finishedAt: Timestamp? = null
        private set

    public var schedulingDelay: TimeDelta = TimeDelta.zero
        private set

    private var _numFailures: Short = 0
    public val numFailures: Int get() = _numFailures.toInt()

    private var _numPauses: Short = 0
    public val numPauses: Int get() = _numPauses.toInt()

    // ==================================================================================
    // Lifecycle
    // Scheduling, rescheduling, terminating, and deleting the task. Driven by the ComputeService.
    // ==================================================================================

    /**
     * Put the task in the scheduling queue of the [service]. Called when the task is submitted, and when it is
     * rescheduled after a pause or failure.
     */
    internal fun start() {
        when (state) {
            TaskState.PROVISIONING -> {
                LOGGER.debug { "Tried to start task $id, but it is already waiting to be scheduled" }
            }
            TaskState.RUNNING -> {
                LOGGER.debug { "Tried to start task $id, but it is already running" }
            }
            TaskState.COMPLETED, TaskState.TERMINATED -> {
                LOGGER.warn { "Tried to start task $id, but it has already finished" }
                throw IllegalStateException("Task $id has already finished")
            }
            TaskState.CREATED -> {
                LOGGER.info { "Scheduling task $id" }
                state = TaskState.PROVISIONING
                assert(request == null) { "Scheduling request already active" }
                request = service!!.schedule(this)
            }
            TaskState.PAUSED, TaskState.FAILED -> {
                LOGGER.info { "Rescheduling task $id after it was ${state.name.lowercase()}" }
                state = TaskState.PROVISIONING
                request = service!!.schedule(this)
            }
            else -> {}
        }
    }

    /**
     * Reschedule the task, continuing from [workload]. Called by [ComputeService.rescheduleTask].
     */
    internal fun reschedule(workload: Workload) {
        hosts = null
        this.workload = workload
        start()
    }

    /**
     * Place the task on [hosts], one for each node, right before it is spawned there. [queuedAt] is the time the task
     * entered the scheduling queue, which is added to the [schedulingDelay].
     */
    internal fun onScheduled(
        hosts: Array<SimHost>,
        queuedAt: Timestamp,
    ) {
        require(hosts.size == nodeCount) { "Task $id has $nodeCount nodes, but is placed on ${hosts.size} hosts" }
        val now = Timestamp.ofEpochMs(service!!.clock.millis())

        this.hosts = hosts
        hostIds = IntArray(hosts.size) { hosts[it].id }
        scheduledAt = now
        schedulingDelay += now timeDelta queuedAt
    }

    /**
     * Take the task off its [hosts]. This detaches the [virtualCluster], so a callback from it that arrives later is
     * ignored. Called by [SimHost.delete].
     */
    internal fun clearPlacement() {
        hosts = null
        virtualCluster = null
    }

    /**
     * Terminate the task, because it failed too often or does not fit on any host, or because one of its parents
     * was terminated.
     */
    internal fun terminate() {
        state = TaskState.TERMINATED
    }

    /**
     * Remove the task from its [hosts] and from the [service]. Called by [ComputeService.deleteTask].
     */
    internal fun delete() {
        cancelProvisioningRequest()
        hosts?.forEach { it.delete(this) }
        service!!.unregisterTask(this)

        workload = null

        state = TaskState.DELETED

        watcher = null
    }

    // ==================================================================================
    // Runs
    // A run is one execution of this task on its hosts: it starts once the task is spawned on all of them, and ends when
    // the workload stops, or when the task is removed from its hosts. A task can have several runs, for example after a
    // host failure.
    // ==================================================================================

    /**
     * Start running this task on its [hosts], node `n` on `hosts[n]`. Called by the [ComputeService] once the task is
     * spawned on all of them. The run reports to the first host.
     */
    internal fun startRun() {
        assert(virtualCluster == null) { "Concurrent job is already running" }
        val hosts = checkNotNull(hosts) { "Task $id is not placed" }
        val host = hosts[0]

        state = TaskState.RUNNING
        host.onTaskStateChanged(this)

        val workload = checkNotNull(workload) { "Task $id has no workload" }
        val chainWorkload =
            workload as? ChainWorkload
                ?: ChainWorkload(
                    ArrayList(listOf(workload)),
                    workload.checkpointInterval(),
                    workload.checkpointDuration(),
                    workload.checkpointIntervalScaling(),
                )

        // The cluster calls the callback once, when the run stops. This can happen before start returns.
        lateinit var cluster: VirtualCluster
        cluster =
            VirtualCluster(chainWorkload, Array(hosts.size) { hosts[it].simMachine }) { cause ->
                // Ignore the callback of an earlier run, which could arrive after the task was removed from its hosts.
                if (virtualCluster !== cluster) {
                    return@VirtualCluster
                }
                onRunStopped(host, if (cause != null) TaskState.FAILED else TaskState.COMPLETED)
            }

        virtualCluster = cluster
        cluster.start()
    }

    /**
     * Stop the current run and put the task into [target] state, [TaskState.FAILED] or [TaskState.PAUSED].
     * Does nothing if the task is not running. Called by [SimHost] when the host fails or pauses its tasks.
     */
    internal fun stopRun(target: TaskState) {
        if (state != TaskState.RUNNING) {
            return
        }

        assert(virtualCluster != null) { "Invalid job state" }
        // Stopping the cluster can clear the field through the listeners, so keep it here
        val virtualCluster = this.virtualCluster ?: return

        // Set the state before stopping the cluster: it reports the stop as a completion, which onRunStopped ignores
        // because the task is no longer running.
        state = target
        virtualCluster.stop(if (target == TaskState.FAILED) Exception("Task has failed") else null)

        this.virtualCluster = null
    }

    /**
     * Called when the workload of the current run on [host] stopped, with [target] the state the machine reports.
     */
    private fun onRunStopped(
        host: SimHost,
        target: TaskState,
    ) {
        // If the task is no longer running, the run was stopped through stopRun and that state is kept.
        if (state == TaskState.RUNNING) {
            state = target
        }
        host.onTaskStateChanged(this)
    }

    // ==================================================================================
    // Dependencies
    // Tracking the parent tasks that must complete before this task can be scheduled.
    // ==================================================================================

    public fun hasParents(): Boolean = parents?.isNotEmpty() == true

    public fun hasChildren(): Boolean = children != null && children.isNotEmpty()

    /**
     * Remove [completedTask] from the parents of this task, as it no longer has to wait for it.
     */
    internal fun removeFromParents(completedTask: Int) {
        val current = parents ?: return

        val idx = current.indexOf(completedTask)
        if (idx == -1) {
            return
        }

        if (current.size == 1) {
            parents = null
            return
        }

        val updated = IntArray(current.size - 1)
        System.arraycopy(current, 0, updated, 0, idx)
        System.arraycopy(current, idx + 1, updated, idx, current.size - idx - 1)
        parents = updated
    }

    // ==================================================================================
    // Watchers
    // Notifying an external TaskWatcher of state changes.
    // ==================================================================================

    public fun watch(watcher: TaskWatcher) {
        this.watcher = watcher
    }

    // ==================================================================================
    // Object overrides
    // ==================================================================================

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || javaClass != other.javaClass) return false
        other as SimTask
        return service == other.service && id == other.id
    }

    // Deliberately not Objects.hash(service, id): that allocates a varargs array and boxes the id
    // on every call, and tasks are used as HashMap keys on hot lookup paths. Ids are unique within
    // a service, so they alone satisfy the equals/hashCode contract.
    override fun hashCode(): Int = id

    override fun toString(): String = "Task[uid=$id,state=$state]"

    // ==================================================================================
    // Internals
    // ==================================================================================

    /**
     * Cancel the provisioning request if active.
     */
    private fun cancelProvisioningRequest() {
        val request = this.request ?: return
        this.request = null
        request.isCancelled = true
    }

    public companion object {
        @JvmStatic
        private val LOGGER = KotlinLogging.logger {}

        /**
         * Sentinel [deadline] meaning the task has no deadline. Used instead of a nullable [Timestamp] so the field
         * stays an unboxed primitive.
         */
        public val NO_DEADLINE: Timestamp = Timestamp.ofEpochMs(-1)
    }
}
