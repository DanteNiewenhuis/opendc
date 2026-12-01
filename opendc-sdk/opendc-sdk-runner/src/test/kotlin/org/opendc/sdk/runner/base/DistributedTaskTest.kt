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

package org.opendc.sdk.runner.base

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.opendc.common.units.DataSize
import org.opendc.common.units.Frequency
import org.opendc.common.units.Power
import org.opendc.common.units.TimeDelta
import org.opendc.sdk.model.failure.FailureSpec
import org.opendc.sdk.model.failure.InlineTraceBasedFailureSpec
import org.opendc.sdk.model.scheduler.FilterAllocationPolicySpec
import org.opendc.sdk.model.scheduler.TaskStopperSpec
import org.opendc.sdk.model.scheduler.TimeshiftSpec
import org.opendc.sdk.model.topology.ClusterSpec
import org.opendc.sdk.model.topology.CpuSpec
import org.opendc.sdk.model.topology.DataCenterSpec
import org.opendc.sdk.model.topology.GpuSpec
import org.opendc.sdk.model.topology.HostSpec
import org.opendc.sdk.model.topology.LinearPowerModelSpec
import org.opendc.sdk.model.topology.MemorySpec
import org.opendc.sdk.model.topology.TopologySpec
import org.opendc.sdk.model.workload.TaskSpec
import org.opendc.sdk.runner.base.harness.FULL_LOAD_POWER
import org.opendc.sdk.runner.base.harness.HALF_LOAD_POWER
import org.opendc.sdk.runner.base.harness.HOST
import org.opendc.sdk.runner.base.harness.IDLE_POWER
import org.opendc.sdk.runner.base.harness.MINUTE
import org.opendc.sdk.runner.base.harness.SECOND
import org.opendc.sdk.runner.base.harness.assertDelays
import org.opendc.sdk.runner.base.harness.carbonTopology
import org.opendc.sdk.runner.base.harness.carbonTrace
import org.opendc.sdk.runner.base.harness.checkpointEveryMinute
import org.opendc.sdk.runner.base.harness.createTestTask
import org.opendc.sdk.runner.base.harness.defaultPolicy
import org.opendc.sdk.runner.base.harness.energy
import org.opendc.sdk.runner.base.harness.fragment
import org.opendc.sdk.runner.base.harness.runTest
import org.opendc.sdk.runner.base.harness.singleClusterTopology
import org.opendc.sdk.runner.base.harness.singleFailure

/**
 * Integration tests for distributed tasks: tasks with several nodes, each of which runs on its own host.
 *
 * The nodes of a task run in lockstep: they all start a fragment at the same time, and the task finishes when all of
 * them have finished. A distributed task gets whole hosts of a single model, so it only starts when it has as many empty
 * hosts of one model as it has nodes, and no other task runs next to it.
 *
 * Unless stated otherwise, the tests run on two hosts with one 2 GHz core each ([singleClusterTopology]). With the
 * scheduler of the tests, node `n` of a task runs on the `n`th host it gets, in the order of the hosts in the topology.
 */
class DistributedTaskTest {
    private val topology = singleClusterTopology(hostCount = 2)

    /** The names of the hosts of [topology]: the second host with a name gets suffix `-0`. */
    private val hosts = listOf(HOST, "$HOST-0")

    /** One of the two hosts of [topology] fails after 5 min, for 5 min. */
    private val singleHostFailure =
        InlineTraceBasedFailureSpec(listOf(FailureSpec(TimeDelta.ofMin(5), TimeDelta.ofMin(5), 0.5)), repeat = false)

    /** All hosts fail after every 5 min of uptime, for 5 min. */
    private val repeatedFailures = singleFailure.copy(repeat = true)

    /**
     * A 10 min task with two nodes, each running at 1000 MHz, runs on both hosts at the same time.
     * Both hosts run at half load for 10 min, and the task completes once.
     */
    @Test
    fun `a distributed task runs on all its hosts at the same time`() {
        val monitor = runTest(topology, listOf(tenMinuteTask()))

        val runtime = 10 * MINUTE
        val activeTime = runtime / 2
        val energyUsage = energy(HALF_LOAD_POWER, runtime)

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(1, monitor.tasksCompleted) { "Number of completed tasks incorrect" } },
            {
                assertAll(
                    hosts.map { host ->
                        {
                            assertAll(
                                "Host $host",
                                { assertEquals(activeTime, monitor.hostCpuActiveTimes.getValue(host).last()) { "Active time incorrect" } },
                                {
                                    assertEquals(
                                        energyUsage,
                                        monitor.hostEnergyUsages.getValue(host).last(),
                                    ) { "Total energy usage incorrect" }
                                },
                            )
                        }
                    },
                )
            },
            { assertDelays(monitor, taskId = 0, scheduling = 0, failure = 0, checkpoint = 0) },
        )
    }

    /**
     * A 10 min task with two nodes: node 0 runs at 1000 MHz and node 1 at 2000 MHz.
     * Each node runs its own usage on its own host, so the first host runs at half load and the second at full load.
     * The task reports the total usage of its nodes, 3000 MHz.
     */
    @Test
    fun `each node runs its own usage on its own host`() {
        val workload = listOf(createTestTask(id = 0, nodeCount = 2, fragments = listOf(fragment(10 * MINUTE, listOf(1000.0, 2000.0)))))

        val monitor = runTest(topology, workload)

        val runtime = 10 * MINUTE

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(HALF_LOAD_POWER, monitor.hostPowerDraws.getValue(hosts[0])[0]) { "Power draw of ${hosts[0]} incorrect" } },
            { assertEquals(FULL_LOAD_POWER, monitor.hostPowerDraws.getValue(hosts[1])[0]) { "Power draw of ${hosts[1]} incorrect" } },
            {
                assertEquals(energy(HALF_LOAD_POWER, runtime), monitor.hostEnergyUsages.getValue(hosts[0]).last()) {
                    "Total energy usage of ${hosts[0]} incorrect"
                }
            },
            {
                assertEquals(energy(FULL_LOAD_POWER, runtime), monitor.hostEnergyUsages.getValue(hosts[1]).last()) {
                    "Total energy usage of ${hosts[1]} incorrect"
                }
            },
            { assertEquals(3000.0, monitor.taskCpuDemands.getValue(0)[0]) { "CPU demand of the task incorrect" } },
            { assertEquals(3000.0, monitor.taskCpuSupplied.getValue(0)[0]) { "CPU usage of the task incorrect" } },
        )
    }

    /**
     * Like `each node runs its own usage on its own host`, but for the GPUs: every host has one 2 GHz GPU, node 0 uses
     * 500 MHz of its GPU and node 1 1500 MHz. Both nodes use 1000 MHz of their CPU.
     * The task reports the total GPU usage of its nodes, 2000 MHz.
     */
    @Test
    fun `each node runs its own GPU usage on its own host`() {
        val gpuTopology = topology(host(HOST, count = 2, gpuCount = 1))
        val workload =
            listOf(
                createTestTask(
                    id = 0,
                    nodeCount = 2,
                    gpuCoreCount = 1,
                    fragments = listOf(fragment(10 * MINUTE, listOf(1000.0, 1000.0), listOf(500.0, 1500.0))),
                ),
            )

        val monitor = runTest(gpuTopology, workload)

        assertAll(
            { assertEquals(10 * MINUTE, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(listOf(500.0), monitor.hostGpuSupplied.getValue(hosts[0])[0]) { "GPU usage of ${hosts[0]} incorrect" } },
            { assertEquals(listOf(1500.0), monitor.hostGpuSupplied.getValue(hosts[1])[0]) { "GPU usage of ${hosts[1]} incorrect" } },
            { assertEquals(2000.0, monitor.taskGpuSupplied.getValue(0)[0]) { "GPU usage of the task incorrect" } },
            { assertEquals(2000.0, monitor.taskCpuSupplied.getValue(0)[0]) { "CPU usage of the task incorrect" } },
        )
    }

    /**
     * Task 0 runs on one node for 10 min, and task 1 on two nodes. Both are submitted at the start.
     * Task 0 takes one of the hosts, so task 1 has to wait until both hosts are empty again, after 10 min.
     */
    @Test
    fun `a distributed task waits until enough hosts are empty`() {
        val workload = listOf(tenMinuteTask(id = 0, nodeCount = 1), tenMinuteTask(id = 1))

        val monitor = runTest(topology, workload)

        val expectedSchedulingDelay1 = 10 * MINUTE

        val runtime = 20 * MINUTE
        // Task 0 keeps one host at half load for the first 10 min, while the other host is idle. Task 1 then keeps both
        // hosts at half load for 10 min.
        val energyUsage = energy(HALF_LOAD_POWER, 3 * 10 * MINUTE) + energy(IDLE_POWER, 10 * MINUTE)

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(energyUsage, hosts.sumOf { monitor.hostEnergyUsages.getValue(it).last() }) { "Total energy usage incorrect" } },
            { assertDelays(monitor, taskId = 0, scheduling = 0, failure = 0, checkpoint = 0) },
            { assertDelays(monitor, taskId = 1, scheduling = expectedSchedulingDelay1, failure = 0, checkpoint = 0) },
        )
    }

    /**
     * Task 0 runs on two nodes for 10 min, and task 1 on one node. Both are submitted at the start, and each node uses
     * one core.
     * The hosts have two cores, so task 1 would fit next to a node of task 0. A distributed task gets whole hosts,
     * though, so task 1 has to wait until task 0 has finished.
     */
    @Test
    fun `a task does not share a host with a distributed task`() {
        val twoCoreTopology = topology(host(HOST, count = 2, coreCount = 2))
        val workload = listOf(tenMinuteTask(id = 0), tenMinuteTask(id = 1, nodeCount = 1))

        val monitor = runTest(twoCoreTopology, workload)

        val expectedSchedulingDelay1 = 10 * MINUTE

        assertAll(
            { assertEquals(20 * MINUTE, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertDelays(monitor, taskId = 0, scheduling = 0, failure = 0, checkpoint = 0) },
            { assertDelays(monitor, taskId = 1, scheduling = expectedSchedulingDelay1, failure = 0, checkpoint = 0) },
        )
    }

    /**
     * Task 0 has three nodes, but there are only two hosts, so it can never run and is terminated.
     * Task 1 runs on one node for 10 min, and is not held up by task 0.
     */
    @Test
    fun `a distributed task with more nodes than hosts is terminated`() {
        val workload = listOf(tenMinuteTask(id = 0, nodeCount = 3), tenMinuteTask(id = 1, nodeCount = 1))

        val monitor = runTest(topology, workload)

        assertAll(
            { assertEquals(10 * MINUTE, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(1, monitor.tasksTerminated) { "Number of terminated tasks incorrect" } },
            { assertEquals(1, monitor.tasksCompleted) { "Number of completed tasks incorrect" } },
            { assertDelays(monitor, taskId = 1, scheduling = 0, failure = 0, checkpoint = 0) },
        )
    }

    /**
     * The topology has one host of model A, with 256 GB of memory, and two hosts of model B, with 128 GB. The models
     * have the same CPU and power model.
     * A host of model A ranks highest, as it has the most memory, but a distributed task only runs on hosts of a single
     * model. The task with two nodes therefore runs on the two hosts of model B, and the host of model A stays idle.
     */
    @Test
    fun `a distributed task only runs on hosts of one model`() {
        val twoModelTopology = topology(host("A", count = 1, memory = DataSize.ofGB(256)), host("B", count = 2))

        val monitor = runTest(twoModelTopology, listOf(tenMinuteTask()))

        val runtime = 10 * MINUTE

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            {
                assertEquals(
                    energy(IDLE_POWER, runtime),
                    monitor.hostEnergyUsages.getValue("A").last(),
                ) { "Total energy usage of A incorrect" }
            },
            {
                assertEquals(
                    energy(HALF_LOAD_POWER, runtime),
                    monitor.hostEnergyUsages.getValue("B").last(),
                ) { "Total energy usage of B incorrect" }
            },
            {
                assertEquals(energy(HALF_LOAD_POWER, runtime), monitor.hostEnergyUsages.getValue("B-0").last()) {
                    "Total energy usage of B-0 incorrect"
                }
            },
        )
    }

    /**
     * The topology has one host of model A and one of model B (see `a distributed task only runs on hosts of one model`).
     * There are two hosts, but no model has two, so task 0 with two nodes can never run and is terminated.
     * Task 1 runs on one node for 10 min.
     */
    @Test
    fun `a distributed task is terminated if no model has enough hosts`() {
        val twoModelTopology = topology(host("A", count = 1, memory = DataSize.ofGB(256)), host("B", count = 1))
        val workload = listOf(tenMinuteTask(id = 0), tenMinuteTask(id = 1, nodeCount = 1))

        val monitor = runTest(twoModelTopology, workload)

        assertAll(
            { assertEquals(10 * MINUTE, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(1, monitor.tasksTerminated) { "Number of terminated tasks incorrect" } },
            { assertEquals(1, monitor.tasksCompleted) { "Number of completed tasks incorrect" } },
        )
    }

    /**
     * A 10 min task with two nodes makes a 1 s snapshot after every minute of work, without any failures.
     * Node 0 runs at 2000 MHz for 5 min and then at 1000 MHz for 5 min; node 1 runs at 1000 MHz throughout.
     *
     * The nodes make their snapshots together, so the task makes 9 snapshots, which add 9 s to the runtime once.
     * Each node runs its snapshots at its own peak demand: the first host at full load and the second at half load.
     */
    @Test
    fun `each node makes its snapshots at its own peak demand`() {
        val workload =
            listOf(
                createTestTask(
                    id = 0,
                    nodeCount = 2,
                    fragments = listOf(fragment(5 * MINUTE, listOf(2000.0, 1000.0)), fragment(5 * MINUTE, listOf(1000.0, 1000.0))),
                ),
            )

        val monitor = runTest(topology, workload, checkpointModel = checkpointEveryMinute)

        val expectedCheckpointDelay = 9 * SECOND

        val runtime = 10 * MINUTE + expectedCheckpointDelay
        val energyUsage0 = energy(FULL_LOAD_POWER, 5 * MINUTE + expectedCheckpointDelay) + energy(HALF_LOAD_POWER, 5 * MINUTE)
        val energyUsage1 = energy(HALF_LOAD_POWER, runtime)

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            {
                assertEquals(
                    energyUsage0,
                    monitor.hostEnergyUsages.getValue(hosts[0]).last(),
                ) { "Total energy usage of ${hosts[0]} incorrect" }
            },
            {
                assertEquals(
                    energyUsage1,
                    monitor.hostEnergyUsages.getValue(hosts[1]).last(),
                ) { "Total energy usage of ${hosts[1]} incorrect" }
            },
            { assertDelays(monitor, taskId = 0, scheduling = 0, failure = 0, checkpoint = expectedCheckpointDelay) },
        )
    }

    /**
     * A 10 min task with two nodes is interrupted after 5 min by a failure of one of its two hosts.
     * Without checkpointing, the work of both nodes is lost, and the task leaves both hosts. It needs two empty hosts to
     * restart, so it waits 5 min until the failed host recovers, and restarts on both hosts at min 10.
     * Whichever host fails, both hosts are idle while the task waits.
     */
    @Test
    fun `a failure of one of its hosts restarts the task on all its hosts`() {
        val monitor = runTest(topology, listOf(tenMinuteTask()), singleHostFailure)

        val expectedSchedulingDelay = 5 * MINUTE
        val expectedFailureDelay = 5 * MINUTE

        // The task runs for its 10 min plus the work it redoes. While it waits, both hosts are idle.
        val runningTime = 10 * MINUTE + expectedFailureDelay
        val runtime = runningTime + expectedSchedulingDelay
        val energyUsage = energy(HALF_LOAD_POWER, runningTime) + energy(IDLE_POWER, expectedSchedulingDelay)

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            {
                assertAll(
                    hosts.map { host ->
                        {
                            assertAll(
                                "Host $host",
                                {
                                    assertEquals(
                                        HALF_LOAD_POWER,
                                        monitor.hostPowerDraws.getValue(host)[2],
                                    ) { "Power draw at sample 2 incorrect" }
                                },
                                {
                                    assertEquals(
                                        IDLE_POWER,
                                        monitor.hostPowerDraws.getValue(host)[7],
                                    ) { "Power draw at sample 7 incorrect" }
                                },
                                {
                                    assertEquals(
                                        HALF_LOAD_POWER,
                                        monitor.hostPowerDraws.getValue(host)[12],
                                    ) { "Power draw at sample 12 incorrect" }
                                },
                                {
                                    assertEquals(
                                        energyUsage,
                                        monitor.hostEnergyUsages.getValue(host).last(),
                                    ) { "Total energy usage incorrect" }
                                },
                            )
                        }
                    },
                )
            },
            { assertDelays(monitor, taskId = 0, scheduling = expectedSchedulingDelay, failure = expectedFailureDelay, checkpoint = 0) },
        )
    }

    /**
     * Like `a failure of one of its hosts restarts the task on all its hosts`, but both hosts of the task fail at the
     * same time. This is one failure of the task: its lost work is counted once, and it is rescheduled once.
     */
    @Test
    fun `a failure of all its hosts counts as one failure`() {
        val monitor = runTest(topology, listOf(tenMinuteTask()), singleFailure)

        val expectedSchedulingDelay = 5 * MINUTE
        val expectedFailureDelay = 5 * MINUTE

        val runtime = 10 * MINUTE + expectedFailureDelay + expectedSchedulingDelay

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(1, monitor.tasksCompleted) { "Number of completed tasks incorrect" } },
            { assertEquals(1, monitor.taskNumFailures.getValue(0).last()) { "Number of failures incorrect" } },
            { assertDelays(monitor, taskId = 0, scheduling = expectedSchedulingDelay, failure = expectedFailureDelay, checkpoint = 0) },
        )
    }

    /**
     * A 10 min task with two nodes makes a 1 s snapshot after every minute of work, and is interrupted after 5 min by a
     * failure of one of its hosts.
     * As for a task with one node, the last snapshot before the failure covers 4 min of work and finishes at 244 s, so
     * only the 56 s of work since then is lost. When the failed host recovers after 5 min, the task resumes from that
     * snapshot on both hosts.
     */
    @Test
    fun `a checkpointed distributed task only redoes the work since its last snapshot`() {
        val monitor = runTest(topology, listOf(tenMinuteTask()), singleHostFailure, checkpointModel = checkpointEveryMinute)

        val expectedSchedulingDelay = 5 * MINUTE
        val expectedFailureDelay = 56 * SECOND
        val expectedCheckpointDelay = 9 * SECOND

        // The task runs for its 10 min plus the work it redoes and its snapshots. While it waits, both hosts are idle.
        val runningTime = 10 * MINUTE + expectedFailureDelay + expectedCheckpointDelay
        val runtime = runningTime + expectedSchedulingDelay
        val energyUsage = energy(HALF_LOAD_POWER, runningTime) + energy(IDLE_POWER, expectedSchedulingDelay)

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            {
                assertAll(
                    hosts.map { host ->
                        {
                            assertEquals(
                                energyUsage,
                                monitor.hostEnergyUsages.getValue(host).last(),
                            ) { "Total energy usage of $host incorrect" }
                        }
                    },
                )
            },
            {
                assertDelays(
                    monitor,
                    taskId = 0,
                    scheduling = expectedSchedulingDelay,
                    failure = expectedFailureDelay,
                    checkpoint = expectedCheckpointDelay,
                )
            },
        )
    }

    /**
     * A 10 min task with two nodes runs while all hosts fail after every 5 min of uptime, for 5 min.
     * Like a task with one node, it never runs long enough to finish, and is terminated at its 10th failure: every
     * failure of both hosts counts as one failure of the task.
     */
    @Test
    fun `a distributed task is terminated after ten failures`() {
        val monitor = runTest(topology, listOf(tenMinuteTask()), repeatedFailures)

        // The task waits 5 min for the hosts to recover after every failure but the last, when it is terminated.
        // All work of its 10 runs of 5 min is lost.
        val expectedSchedulingDelay = 9 * 5 * MINUTE
        val expectedFailureDelay = 10 * 5 * MINUTE

        val runtime = expectedFailureDelay + expectedSchedulingDelay

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(1, monitor.tasksTerminated) { "Number of terminated tasks incorrect" } },
            { assertDelays(monitor, taskId = 0, scheduling = expectedSchedulingDelay, failure = expectedFailureDelay, checkpoint = 0) },
        )
    }

    /**
     * A 10 min task with two nodes runs with a task stopper, which pauses the running tasks when the carbon intensity
     * rises above the average of the intensities so far. The intensity rises from 100 to 300 gCO2/kWh after 4 min, so
     * the task is paused then, from a snapshot of its 4 min of work.
     *
     * The task is paused once, on both hosts, and not once for each host. It is not deferrable, so the scheduler places
     * it again right away, and both nodes resume from the snapshot: no work is lost, and the task still finishes after
     * 10 min, without any delays.
     */
    @Test
    fun `the task stopper pauses a distributed task once`() {
        val carbonTopology = carbonTopology(carbonTrace(0L to 100.0, 4 * MINUTE to 300.0), hostCount = 2)
        val allocationPolicy =
            (defaultPolicy as FilterAllocationPolicySpec).copy(
                timeshift = TimeshiftSpec(forecast = false, taskStopper = TaskStopperSpec(forecast = false)),
            )

        val monitor = runTest(carbonTopology, listOf(tenMinuteTask()), allocationPolicy = allocationPolicy)

        val runtime = 10 * MINUTE
        val energyUsage = energy(HALF_LOAD_POWER, runtime)

        assertAll(
            { assertEquals(runtime, monitor.maxTimestamp) { "Total runtime incorrect" } },
            { assertEquals(1, monitor.tasksCompleted) { "Number of completed tasks incorrect" } },
            { assertEquals(1, monitor.taskNumPauses.getValue(0).last()) { "Number of pauses incorrect" } },
            {
                assertAll(
                    hosts.map { host ->
                        {
                            assertEquals(
                                energyUsage,
                                monitor.hostEnergyUsages.getValue(host).last(),
                            ) { "Total energy usage of $host incorrect" }
                        }
                    },
                )
            },
            { assertDelays(monitor, taskId = 0, scheduling = 0, failure = 0, checkpoint = 0) },
        )
    }

    /**
     * A 10 min task with [nodeCount] nodes, each running on one core at 1000 MHz.
     * This is half of the capacity of a host of [topology], so each host is active for half of the time the task runs.
     */
    private fun tenMinuteTask(
        id: Int = 0,
        nodeCount: Int = 2,
    ): TaskSpec = createTestTask(id = id, nodeCount = nodeCount, fragments = listOf(fragment(10 * MINUTE, 1000.0)))

    /** A topology with a single datacenter and cluster with [hosts]. */
    private fun topology(vararg hosts: HostSpec): TopologySpec =
        TopologySpec(datacenters = listOf(DataCenterSpec(clusters = listOf(ClusterSpec(name = "C01", hosts = hosts.toList())))))

    /**
     * [count] hosts named [name], with [coreCount] 2 GHz cores and [gpuCount] GPUs with one 2 GHz core. Like the hosts of
     * [singleClusterTopology], their power model goes linearly from [IDLE_POWER] to [FULL_LOAD_POWER].
     */
    private fun host(
        name: String,
        count: Int,
        coreCount: Int = 1,
        memory: DataSize = DataSize.ofGB(128),
        gpuCount: Int = 0,
    ): HostSpec =
        HostSpec(
            name = name,
            count = count,
            cpu = CpuSpec(coreCount = coreCount, coreSpeed = Frequency.ofGHz(2)),
            memory = MemorySpec(size = memory),
            gpu = if (gpuCount > 0) GpuSpec(coreCount = 1, coreSpeed = Frequency.ofGHz(2), count = gpuCount) else null,
            cpuPowerModel = LinearPowerModelSpec(idlePower = Power.ofWatts(IDLE_POWER), maxPower = Power.ofWatts(FULL_LOAD_POWER)),
        )
}
