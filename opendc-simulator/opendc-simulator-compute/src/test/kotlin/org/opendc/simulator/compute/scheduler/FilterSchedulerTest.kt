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

package org.opendc.simulator.compute.scheduler

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.junit.jupiter.api.assertThrows
import org.opendc.common.units.DataSize
import org.opendc.common.units.Frequency
import org.opendc.common.units.TimeDelta
import org.opendc.common.units.Timestamp
import org.opendc.simulator.compute.infrastructure.SimHost
import org.opendc.simulator.compute.models.CpuModel
import org.opendc.simulator.compute.models.GpuHostModel
import org.opendc.simulator.compute.models.HostModel
import org.opendc.simulator.compute.models.HostState
import org.opendc.simulator.compute.models.MachineModel
import org.opendc.simulator.compute.models.MemoryUnit
import org.opendc.simulator.compute.power.PowerModel
import org.opendc.simulator.compute.scheduler.filters.ComputeFilter
import org.opendc.simulator.compute.scheduler.filters.DifferentHostFilter
import org.opendc.simulator.compute.scheduler.filters.HostFilter
import org.opendc.simulator.compute.scheduler.filters.InstanceCountFilter
import org.opendc.simulator.compute.scheduler.filters.RamFilter
import org.opendc.simulator.compute.scheduler.filters.SameHostFilter
import org.opendc.simulator.compute.scheduler.filters.VCpuCapacityFilter
import org.opendc.simulator.compute.scheduler.filters.VCpuFilter
import org.opendc.simulator.compute.scheduler.filters.VGpuCapacityFilter
import org.opendc.simulator.compute.scheduler.filters.VGpuFilter
import org.opendc.simulator.compute.scheduler.weights.CoreRamWeigher
import org.opendc.simulator.compute.scheduler.weights.HostWeigher
import org.opendc.simulator.compute.scheduler.weights.InstanceCountWeigher
import org.opendc.simulator.compute.scheduler.weights.RamWeigher
import org.opendc.simulator.compute.scheduler.weights.VCpuWeigher
import org.opendc.simulator.compute.task.SimTask
import org.opendc.simulator.flow.engine.FlowEngine
import org.opendc.simulator.flow.graph.FlowDistributor
import org.opendc.simulator.flow.graph.distributionPolicies.FlowDistributorFactory
import java.time.Instant
import java.time.InstantSource
import java.util.Random

/**
 * Test suite for the [FilterScheduler].
 */
internal class FilterSchedulerTest {
    @Test
    fun testNoHosts() {
        val scheduler =
            FilterScheduler(
                filters = emptyList(),
                weighers = emptyList(),
            )

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(SchedulingResultType.FAILURE, scheduler.select(mutableListOf(req).iterator()).resultType)
    }

    @Test
    fun testNoFiltersAndWeighters() {
        val scheduler =
            FilterScheduler(
                filters = emptyList(),
                weighers = emptyList(),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.DOWN
        every { hostA.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostA.isEmpty() } returns true
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        // Make sure we get the first host both times
        assertAll(
            { assertEquals(hostA, scheduler.select(mutableListOf(req).iterator()).hosts?.single()) },
            { assertEquals(hostA, scheduler.select(mutableListOf(req).iterator()).hosts?.single()) },
        )
    }

    @Test
    fun testHostIsDown() {
        val scheduler =
            FilterScheduler(
                filters = listOf(ComputeFilter()),
                weighers = emptyList(),
            )

        val host = mockk<SimHost>()
        every { host.state } returns HostState.DOWN
        every { host.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { host.isEmpty() } returns true
        every { host.isExclusive } returns false

        scheduler.addHost(host.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(SchedulingResultType.FAILURE, scheduler.select(mutableListOf(req).iterator()).resultType)
    }

    @Test
    fun testHostIsUp() {
        val scheduler =
            FilterScheduler(
                filters = listOf(ComputeFilter()),
                weighers = emptyList(),
            )

        val host = mockk<SimHost>()
        every { host.state } returns HostState.UP
        every { host.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { host.isEmpty() } returns true
        every { host.isExclusive } returns false

        scheduler.addHost(host.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(host, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testRamFilter() {
        val scheduler =
            FilterScheduler(
                filters = listOf(RamFilter(1.0)),
                weighers = emptyList(),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostA.availableMemory } returns DataSize.ofMiB(512)
        every { hostA.isEmpty() } returns false
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.availableMemory } returns DataSize.ofMiB(2048)
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(hostB, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testRamFilterOvercommit() {
        val scheduler =
            FilterScheduler(
                filters = listOf(RamFilter(1.5)),
                weighers = emptyList(),
            )

        val host = mockk<SimHost>()
        every { host.state } returns HostState.UP
        every { host.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { host.availableMemory } returns DataSize.ofMiB(2048)
        every { host.isEmpty() } returns true
        every { host.isExclusive } returns false

        scheduler.addHost(host.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(2300)
        every { req.isCancelled } returns false

        assertEquals(SchedulingResultType.FAILURE, scheduler.select(mutableListOf(req).iterator()).resultType)
    }

    @Test
    fun testVCpuFilter() {
        val scheduler =
            FilterScheduler(
                filters = listOf(VCpuFilter(1.0)),
                weighers = emptyList(),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostA.provisionedCpuCores } returns 3
        every { hostA.availableCpuCores } returns 1
        every { hostA.isEmpty() } returns false
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.provisionedCpuCores } returns 0
        every { hostB.availableCpuCores } returns 4
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(hostB, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testVCpuFilterOvercommit() {
        val scheduler =
            FilterScheduler(
                filters = listOf(VCpuFilter(16.0)),
                weighers = emptyList(),
            )

        val host = mockk<SimHost>()
        every { host.state } returns HostState.UP
        every { host.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { host.provisionedCpuCores } returns 0
        every { host.isEmpty() } returns true
        every { host.isExclusive } returns false

        scheduler.addHost(host.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 8
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(SchedulingResultType.FAILURE, scheduler.select(mutableListOf(req).iterator()).resultType)
    }

    @Test
    fun testVCpuCapacityFilter() {
        val scheduler =
            FilterScheduler(
                filters = listOf(VCpuCapacityFilter()),
                weighers = emptyList(),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(8 * 2600.0, 8, 2048)
        every { hostA.availableMemory } returns DataSize.ofMiB(512)
        every { hostA.isEmpty() } returns true
        every { hostA.isExclusive } returns false
        scheduler.addHost(hostA.withIds())

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 3200.0, 4, 2048)
        every { hostB.availableMemory } returns DataSize.ofMiB(512)
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.task.cpuCapacity } returns Frequency.ofMHz(2 * 3200.0)
        every { req.isCancelled } returns false

        assertEquals(hostB, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testInstanceCountFilter() {
        val scheduler =
            FilterScheduler(
                filters = listOf(InstanceCountFilter(limit = 2)),
                weighers = emptyList(),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostA.instanceCount } returns 2
        every { hostA.isEmpty() } returns false
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.instanceCount } returns 0
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(hostB, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    // TODO: fix SameHostFilter
    //    @Test
    fun testAffinityFilter() {
        val scheduler =
            FilterScheduler(
                filters = listOf(SameHostFilter()),
                weighers = emptyList(),
            )

        val reqA = mockk<SchedulingRequest>()
        every { reqA.task.cpuCoreCount } returns 2
        every { reqA.task.nodeCount } returns 1
        every { reqA.task.memorySize } returns DataSize.ofMiB(1024)
        every { reqA.isCancelled } returns false
        val taskA = mockk<SimTask>()
        every { taskA.id } returns Random().nextInt(1, Int.MAX_VALUE)
        every { reqA.task } returns taskA

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostA.getInstances() } returns emptySet()
        every { hostA.provisionedCpuCores } returns 3
        every { hostA.isEmpty() } returns true
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.getInstances() } returns setOf(reqA.task)
        every { hostB.provisionedCpuCores } returns 0
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val reqB = mockk<SchedulingRequest>()
        every { reqB.task.cpuCoreCount } returns 2
        every { reqB.task.nodeCount } returns 1
        every { reqB.task.memorySize } returns DataSize.ofMiB(1024)
        every { reqB.task.cpuCapacity } returns Frequency.ofMHz(0.0)
        every { reqB.isCancelled } returns false

        assertEquals(hostA, scheduler.select(mutableListOf(reqB).iterator()).hosts?.single())

//        every { reqB.task.meta } returns mapOf("scheduler_hint:same_host" to setOf(reqA.task.id))

        assertEquals(hostB, scheduler.select(mutableListOf(reqB).iterator()).hosts?.single())
    }

    // Fix DifferentHostFilter
//    @Test
    fun testAntiAffinityFilter() {
        val scheduler =
            FilterScheduler(
                filters = listOf(DifferentHostFilter()),
                weighers = emptyList(),
            )

        val reqA = mockk<SchedulingRequest>()
        every { reqA.task.cpuCoreCount } returns 2
        every { reqA.task.nodeCount } returns 1
        every { reqA.task.memorySize } returns DataSize.ofMiB(1024)
        every { reqA.isCancelled } returns false
        val taskA = mockk<SimTask>()
        every { taskA.id } returns Random().nextInt(1, Int.MAX_VALUE)
        every { reqA.task } returns taskA

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostA.getInstances() } returns setOf(reqA.task)
        every { hostA.provisionedCpuCores } returns 3
        every { hostA.isEmpty() } returns true
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.getInstances() } returns emptySet()
        every { hostB.provisionedCpuCores } returns 0
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val reqB = mockk<SchedulingRequest>()
        every { reqB.task.cpuCoreCount } returns 2
        every { reqB.task.nodeCount } returns 1
        every { reqB.task.memorySize } returns DataSize.ofMiB(1024)
        every { reqB.isCancelled } returns false

        assertEquals(hostA, scheduler.select(mutableListOf(reqB).iterator()).hosts?.single())

//        every { reqB.task.meta } returns mapOf("scheduler_hint:different_host" to setOf(taskA.id))

        assertEquals(hostB, scheduler.select(mutableListOf(reqB).iterator()).hosts?.single())
    }

    @Test
    fun testVGPUFilter() {
        val scheduler =
            FilterScheduler(
                filters = listOf(VGpuFilter(1.0)),
                weighers = emptyList(),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns
            HostModel(
                0.0,
                0,
                2048,
                listOf(
                    GpuHostModel(8 * 2600.0, 8, 0L, 0.0),
                ),
            )
        every { hostA.provisionedGpuCores } returns 0
        every { hostA.isEmpty() } returns true
        every { hostA.isExclusive } returns false
        scheduler.addHost(hostA.withIds())

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns
            HostModel(
                0.0,
                0,
                2048,
                listOf(
                    GpuHostModel(8 * 3200.0, 8, 0L, 0.0),
                    GpuHostModel(8 * 3200.0, 8, 0L, 0.0),
                ),
            )
        every { hostB.provisionedGpuCores } returns 0
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.gpuCoreCount } returns 9
        every { req.task.nodeCount } returns 1
        every { req.task.gpuCapacity } returns Frequency.ofMHz(9 * 3200.0)
        every { req.isCancelled } returns false

        // filter selects hostB because hostA does not have enough GPU capacity
        assertEquals(hostB, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testVGPUCapacityFilter() {
        val scheduler =
            FilterScheduler(
                filters = listOf(VGpuCapacityFilter()),
                weighers = emptyList(),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns
            HostModel(
                0.0,
                0,
                2048,
                listOf(
                    GpuHostModel(8 * 2600.0, 8, 0L, 0.0),
                ),
            )
        every { hostA.availableMemory } returns DataSize.ofMiB(512)
        every { hostA.isEmpty() } returns true
        every { hostA.isExclusive } returns false
        scheduler.addHost(hostA.withIds())

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns
            HostModel(
                0.0,
                0,
                2048,
                listOf(
                    GpuHostModel(8 * 3200.0, 8, 0L, 0.0),
                    GpuHostModel(8 * 3200.0, 8, 0L, 0.0),
                ),
            )
        every { hostB.availableMemory } returns DataSize.ofMiB(512)
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.gpuCoreCount } returns 8
        every { req.task.nodeCount } returns 1
        every { req.task.gpuCapacity } returns Frequency.ofMHz(8 * 3200.0)
        every { req.isCancelled } returns false

        // filter selects hostB because hostA does not have enough GPU capacity
        assertEquals(hostB, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testRamWeigher() {
        val scheduler =
            FilterScheduler(
                filters = emptyList(),
                weighers = listOf(RamWeigher(1.5)),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostA.availableMemory } returns DataSize.ofMiB(1024)
        every { hostA.availableCpuCores } returns 4
        every { hostA.isEmpty() } returns false
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.availableMemory } returns DataSize.ofMiB(512)
        every { hostB.availableCpuCores } returns 4
        every { hostB.isEmpty() } returns false
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(hostA, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testCoreRamWeigher() {
        val scheduler =
            FilterScheduler(
                filters = emptyList(),
                weighers = listOf(CoreRamWeigher(1.5)),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(12 * 2600.0, 12, 2048)
        every { hostA.availableMemory } returns DataSize.ofMiB(1024)
        every { hostA.availableCpuCores } returns 12
        every { hostA.isEmpty() } returns true
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.availableMemory } returns DataSize.ofMiB(512)
        every { hostB.availableCpuCores } returns 4
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(hostB, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testVCpuWeigher() {
        val scheduler =
            FilterScheduler(
                filters = emptyList(),
                weighers = listOf(VCpuWeigher(16.0)),
            )

        val hostA = mockk<SimHost>()
        every { hostA.state } returns HostState.UP
        every { hostA.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostA.provisionedCpuCores } returns 2
        every { hostA.availableCpuCores } returns 4
        every { hostA.isEmpty() } returns false
        every { hostA.isExclusive } returns false

        val hostB = mockk<SimHost>()
        every { hostB.state } returns HostState.UP
        every { hostB.model } returns HostModel(4 * 2600.0, 4, 2048)
        every { hostB.provisionedCpuCores } returns 0
        every { hostB.availableCpuCores } returns 4
        every { hostB.isEmpty() } returns true
        every { hostB.isExclusive } returns false

        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns 2
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(1024)
        every { req.isCancelled } returns false

        assertEquals(hostB, scheduler.select(mutableListOf(req).iterator()).hosts?.single())
    }

    @Test
    fun testEmptyHostsOfDifferentModels() {
        val scheduler = FilterScheduler(filters = listOf(VCpuFilter(1.0)), weighers = emptyList())

        val small = mockHost(cores = 2)
        val large = mockHost(cores = 8)
        scheduler.addHost(small.withIds())
        scheduler.addHost(large.withIds())

        assertEquals(large, scheduler.select(mutableListOf(mockRequest(cores = 4)).iterator()).hosts?.single())
    }

    @Test
    fun testModelIdOfDifferentModelIsRejected() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = emptyList())

        val small = mockHost(cores = 2)
        val large = mockHost(cores = 8)
        every { small.name } returns "small"
        every { large.name } returns "large"
        every { small.id } returns 0
        every { large.id } returns 1
        every { small.modelId } returns 0
        every { large.modelId } returns 0

        scheduler.addHost(small)
        assertThrows<IllegalArgumentException> { scheduler.addHost(large) }
    }

    @Test
    fun testEmptyHostsOfOneModelAreTestedOnce() {
        var tests = 0
        val countingFilter = HostFilter { _, _ -> tests++ < 0 }
        val scheduler = FilterScheduler(filters = listOf(countingFilter), weighers = emptyList())

        repeat(100) { scheduler.addHost(mockHost().withIds()) }

        assertEquals(SchedulingResultType.FAILURE, scheduler.select(mutableListOf(mockRequest()).iterator()).resultType)
        assertEquals(1, tests)
    }

    @Test
    fun testNegativeMultiplierPrefersLowestWeight() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = listOf(RamWeigher(-1.0)))

        val hostA = mockHost(availableMemory = 1024, instances = 1)
        val hostB = mockHost(availableMemory = 512, instances = 1)
        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        assertEquals(hostB, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
    }

    @Test
    fun testCoreRamWeigherNegativeMultiplier() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = listOf(CoreRamWeigher(-1.0)))

        // 1024 / 12 cores is less memory per core than 512 / 4 cores
        val hostA = mockHost(cores = 12, availableMemory = 1024, instances = 1)
        val hostB = mockHost(cores = 4, availableMemory = 512, instances = 1)
        scheduler.addHost(hostB.withIds())
        scheduler.addHost(hostA.withIds())

        assertEquals(hostA, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
    }

    @Test
    fun testWeightsDoNotCarryOverBetweenSelections() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = listOf(RamWeigher(1.0)))

        val hostA = mockHost(availableMemory = 512, instances = 1)
        val hostB = mockHost(availableMemory = 1024, instances = 1)
        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())

        assertEquals(hostB, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
        assertEquals(hostB, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())

        every { hostA.availableMemory } returns DataSize.ofMiB(1024)
        every { hostB.availableMemory } returns DataSize.ofMiB(512)
        scheduler.updateHost(hostA)
        scheduler.updateHost(hostB)

        assertEquals(hostA, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
    }

    @Test
    fun testWeighersAreCombined() {
        val scheduler =
            FilterScheduler(
                filters = emptyList(),
                weighers = listOf(RamWeigher(1.0), InstanceCountWeigher(-1.0)),
            )

        // A has the most memory, but B has almost as much and far fewer instances
        val hostA = mockHost(memory = 4096, availableMemory = 1024, instances = 3)
        val hostB = mockHost(memory = 4096, availableMemory = 900, instances = 1)
        val hostC = mockHost(memory = 4096, availableMemory = 0, instances = 2)
        scheduler.addHost(hostA.withIds())
        scheduler.addHost(hostB.withIds())
        scheduler.addHost(hostC.withIds())

        assertEquals(hostB, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
    }

    @Test
    fun testMoreHostsThanExpected() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = listOf(RamWeigher(1.0)), numHosts = 1)

        val hosts = (1..40).map { mockHost(availableMemory = it * 10L, instances = 1) }
        hosts.forEach { scheduler.addHost(it.withIds()) }

        assertEquals(hosts.last(), scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
        assertEquals(hosts.last(), scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
    }

    @Test
    fun testSelectStopsAtFirstFittingHost() {
        val tested = mutableListOf<SimHost>()
        val recordingFilter = HostFilter { host, _ -> tested.add(host) && host.availableMemory < DataSize.ofMiB(3000) }
        val scheduler = FilterScheduler(filters = listOf(recordingFilter), weighers = listOf(RamWeigher(1.0)))

        val hosts = listOf(1000L, 3000L, 2000L).map { mockHost(availableMemory = it, instances = 1) }
        hosts.forEach { scheduler.addHost(it.withIds()) }

        // The host with the most memory is rejected, the second best is taken and the third is never tested
        assertEquals(hosts[2], scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
        assertEquals(listOf(hosts[1], hosts[2]), tested)
    }

    @Test
    fun testWideningRangeRanksHostsAgain() {
        val scheduler =
            FilterScheduler(
                filters = emptyList(),
                weighers = listOf(RamWeigher(1.0), InstanceCountWeigher(-1.0)),
            )

        val hostA = mockHost(memory = 4096, availableMemory = 1000, instances = 2)
        val hostB = mockHost(memory = 4096, availableMemory = 900, instances = 1)
        val hostC = mockHost(memory = 4096, availableMemory = 800, instances = 1)
        listOf(hostA, hostB, hostC).forEach { scheduler.addHost(it.withIds()) }
        every { hostB.instanceCount } returns 0
        scheduler.updateHost(hostB)

        // Memory ranges over 200 and instances over 2: B scores 0.5, A scores 1 - 1 = 0
        assertEquals(hostB, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())

        // A host with many instances widens the instance range to 10, so instances weigh less: A scores 1 - 0.2 = 0.8
        scheduler.addHost(mockHost(memory = 4096, availableMemory = 850, instances = 10).withIds())

        assertEquals(hostA, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
    }

    @Test
    fun testEmptyHostsTakeTurnsStandingInForTheirGroup() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = listOf(RamWeigher(1.0)))

        val first = mockHost()
        val second = mockHost()
        scheduler.addHost(first.withIds())
        scheduler.addHost(second.withIds())
        assertEquals(first, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())

        // Once the first host runs a task, the second stands in for the empty hosts and has more memory
        every { first.isEmpty() } returns false
        every { first.isExclusive } returns false
        every { first.availableMemory } returns DataSize.ofMiB(1024)
        scheduler.updateHost(first)
        assertEquals(second, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())

        // When the first host is empty again, it takes over because its id is lower
        every { first.isEmpty() } returns true
        every { first.isExclusive } returns false
        every { first.availableMemory } returns DataSize.ofMiB(2048)
        scheduler.updateHost(first)
        assertEquals(first, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
    }

    @Test
    fun testFailedHostIsNotSelected() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = listOf(RamWeigher(1.0)))

        val best = mockHost(availableMemory = 2000, instances = 1)
        val other = mockHost(availableMemory = 1000, instances = 1)
        scheduler.addHost(best.withIds())
        scheduler.addHost(other.withIds())

        every { best.state } returns HostState.ERROR
        scheduler.failHost(best)
        assertEquals(other, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())

        every { best.state } returns HostState.UP
        scheduler.restartHost(best)
        assertEquals(best, scheduler.select(mutableListOf(mockRequest()).iterator()).hosts?.single())
    }

    @Test
    fun testDelayedTaskStaysQueuedWhileNextTaskIsPlaced() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = emptyList(), timeshifter = { it.deferrable })
        val host = mockHost()
        scheduler.addHost(host.withIds())

        val delayed = mockRequest()
        every { delayed.task.deferrable } returns true
        val next = mockRequest()
        every { next.task.deferrable } returns false
        val queue = mutableListOf(delayed, next)

        val result = scheduler.select(queue.iterator())

        assertEquals(next, result.req)
        assertEquals(host, result.hosts?.single())
        assertEquals(listOf(delayed), queue)
    }

    @Test
    fun testOnlyDelayedTasksLeaveNothingToSchedule() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = emptyList(), timeshifter = { true })
        scheduler.addHost(mockHost().withIds())

        val queue = mutableListOf(mockRequest(), mockRequest())

        assertEquals(SchedulingResultType.EMPTY, scheduler.select(queue.iterator()).resultType)
        assertEquals(2, queue.size)
    }

    @Test
    fun testFirstTaskThatMayStartDecidesFailure() {
        val scheduler = FilterScheduler(filters = emptyList(), weighers = emptyList(), timeshifter = { it.deferrable })

        val delayed = mockRequest()
        every { delayed.task.deferrable } returns true
        val next = mockRequest()
        every { next.task.deferrable } returns false

        val result = scheduler.select(mutableListOf(delayed, next).iterator())

        assertEquals(SchedulingResultType.FAILURE, result.resultType)
        assertEquals(next, result.req)
    }

    @Test
    fun testDistributedTaskGetsHostsOfOneModel() {
        val scheduler = FilterScheduler(filters = listOf(ComputeFilter()), weighers = emptyList())
        // Two models, alternating: 0, 2 and 4 are small, 1, 3 and 5 are large
        val hosts = List(6) { if (it % 2 == 0) realHost(it, 0, 8, 16_384) else realHost(it, 1, 16, 32_768) }
        hosts.forEach { scheduler.addHost(it) }

        // Without weighers, the model of the lowest id wins
        assertEquals(listOf(0, 2, 4), scheduler.select(realTask(0, nodes = 3))?.map { it.id })

        // Six hosts are empty, but no model has four
        assertEquals(null, scheduler.select(realTask(1, nodes = 4)))

        // Host 0 is used, so its model has two empty hosts left: too few for three nodes, so the other model is used
        scheduler.place(realTask(2), arrayOf(hosts[0]))
        assertEquals(listOf(1, 3, 5), scheduler.select(realTask(3, nodes = 3))?.map { it.id })

        // Both models have two empty hosts: the tie goes to the model whose first empty host has the lowest id
        assertEquals(listOf(1, 3), scheduler.select(realTask(4, nodes = 2))?.map { it.id })
    }

    @Test
    fun testDistributedTaskGetsHighestRankedModel() {
        val scheduler = FilterScheduler(filters = listOf(ComputeFilter()), weighers = listOf(RamWeigher(1.0)))
        val hosts = List(6) { if (it % 2 == 0) realHost(it, 0, 8, 16_384) else realHost(it, 1, 16, 32_768) }
        hosts.forEach { scheduler.addHost(it) }

        // The hosts with the most memory
        assertEquals(listOf(1, 3), scheduler.select(realTask(0, nodes = 2))?.map { it.id })
    }

    @Test
    fun testDistributedTaskWaitsForEnoughEmptyHosts() {
        val scheduler = FilterScheduler(filters = listOf(ComputeFilter()), weighers = emptyList())
        val hosts = Array(3) { realHost(it, 0, 8, 16_384) }
        hosts.forEach { scheduler.addHost(it) }

        val single = realTask(0)
        scheduler.place(single, arrayOf(hosts[1]))
        assertEquals(null, scheduler.select(realTask(1, nodes = 3)))

        scheduler.remove(single, arrayOf(hosts[1]))
        assertEquals(hosts.toList(), scheduler.select(realTask(2, nodes = 3))?.toList())
    }

    @Test
    fun testDistributedTaskOnlyGetsHostsItFits() {
        // No filter checks the cores, but every node must fit its host
        val scheduler = FilterScheduler(filters = emptyList(), weighers = emptyList())
        val small = realHost(0, 0, 4, 16_384)
        val large = List(2) { realHost(it + 1, 1, 16, 16_384) }
        scheduler.addHost(small)
        large.forEach { scheduler.addHost(it) }

        assertEquals(null, scheduler.select(realTask(0, cores = 8, nodes = 3)))
        assertEquals(large, scheduler.select(realTask(1, cores = 8, nodes = 2))?.toList())
    }

    @Test
    fun testHostsOfDistributedTaskGetNoOtherTask() {
        val scheduler = FilterScheduler(filters = listOf(ComputeFilter(), VCpuFilter(1.0)), weighers = emptyList())
        val hosts = Array(3) { realHost(it, 0, 8, 16_384) }
        hosts.forEach { scheduler.addHost(it) }

        val distributed = realTask(0, nodes = 2)
        val placed = checkNotNull(scheduler.select(distributed))
        assertEquals(hosts.toList().subList(0, 2), placed.toList())
        scheduler.place(distributed, placed)
        assertTrue(placed.all { it.isExclusive })

        val single = realTask(1)
        assertFalse(hosts[0].canFit(single))
        assertEquals(listOf(hosts[2]), scheduler.select(single)?.toList())
        scheduler.place(single, arrayOf(hosts[2]))

        // Nothing is empty, and only the hosts of the distributed task have all their cores free
        assertFalse(hosts[2].canFit(realTask(2, nodes = 2)))
        assertEquals(null, scheduler.select(realTask(3, nodes = 2)))
        assertEquals(null, scheduler.select(realTask(4, cores = 8)))

        scheduler.remove(distributed, placed)
        assertFalse(hosts[0].isExclusive)
        assertEquals(listOf(hosts[0]), scheduler.select(realTask(5, cores = 8))?.toList())
    }

    @Test
    fun testMatchesReferenceWithDistributedTasks() {
        checkAgainstReference(listOf(RamWeigher(1.0), InstanceCountWeigher(-0.5)), seed = 4, distributed = true)
    }

    @Test
    fun testMatchesReferenceWithTwoWeighers() {
        checkAgainstReference(listOf(RamWeigher(1.0), InstanceCountWeigher(-0.5)), seed = 1)
    }

    @Test
    fun testMatchesReferenceWithNegativeWeigher() {
        checkAgainstReference(listOf(CoreRamWeigher(-1.0)), seed = 2)
    }

    @Test
    fun testMatchesReferenceWithoutWeighers() {
        checkAgainstReference(emptyList(), seed = 3)
    }

    /** Real hosts with a mocked engine; tasks are placed and removed the way [SimHost.spawn] and [SimHost.delete] do. */
    private val tasksField = SimHost::class.java.getDeclaredField("tasks").apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    private fun SimHost.tasks(): MutableSet<SimTask> = tasksField.get(this) as MutableSet<SimTask>

    private fun realHost(
        id: Int,
        modelId: Int,
        cores: Int,
        memory: Long,
    ): SimHost {
        val machine =
            MachineModel(
                CpuModel(0, cores, 2600.0, "vendor", "model", "arch"),
                MemoryUnit("vendor", "model", 3200.0, memory),
                null,
                FlowDistributorFactory.DistributionPolicy.MAX_MIN_FAIRNESS,
                FlowDistributorFactory.DistributionPolicy.MAX_MIN_FAIRNESS,
            )
        val host =
            SimHost(
                id,
                "H$id",
                0,
                InstantSource.fixed(Instant.EPOCH),
                mockk<FlowEngine>(relaxed = true),
                machine,
                mockk<PowerModel>(relaxed = true),
                null,
                0.0,
                1.0,
                mockk<FlowDistributor>(relaxed = true),
            )
        host.modelId = modelId
        return host
    }

    /**
     * Places and finishes random tasks and fails and restarts random hosts, checking every selection against a naive
     * reference: test every available host, score each with the weight ranges seen so far, and take the highest score,
     * the lowest id on a tie. If [distributed], some tasks have several nodes, which take the empty hosts of the best
     * ranked model that has enough of them.
     */
    private fun checkAgainstReference(
        weighers: List<HostWeigher>,
        seed: Long,
        distributed: Boolean = false,
    ) {
        val filters = listOf(ComputeFilter(), VCpuFilter(1.0), RamFilter(1.0), InstanceCountFilter(6))
        // Small blocks, so the ranking has many of them and they are split, merged and skipped
        val scheduler = FilterScheduler(filters, weighers, numHosts = 200, blockSize = 8)
        val random = Random(seed)

        val models = listOf(8 to 16_384L, 16 to 32_768L, 32 to 65_536L)
        val hosts =
            List(200) {
                val (cores, memory) = models[it % 3]
                realHost(it, it % 3, cores, memory)
            }

        val min = DoubleArray(weighers.size) { Double.POSITIVE_INFINITY }
        val max = DoubleArray(weighers.size) { Double.NEGATIVE_INFINITY }

        fun observe(host: SimHost) {
            for ((i, weigher) in weighers.withIndex()) {
                min[i] = minOf(min[i], weigher.getWeight(host))
                max[i] = maxOf(max[i], weigher.getWeight(host))
            }
        }

        fun score(host: SimHost): Double {
            var score = 0.0
            for ((i, weigher) in weighers.withIndex()) {
                val range = max[i] - min[i]
                val factor = if (range > 0.0) weigher.multiplier / range else 0.0
                score += factor * (weigher.getWeight(host) - min[i])
            }
            return score
        }

        hosts.forEach {
            scheduler.addHost(it)
            observe(it)
        }

        // The hosts of each distributed task
        val hostsOf = HashMap<SimTask, List<SimHost>>()
        var distributedTried = 0
        var distributedPlaced = 0

        repeat(3000) { step ->
            val roll = random.nextInt(100)
            val host = hosts[random.nextInt(hosts.size)]
            when {
                roll < 60 -> {
                    val cores = 1 + random.nextInt(8)
                    // Up to 24 GiB, so memory rather than cores sometimes decides
                    val memory = 512 * (1 + random.nextInt(48))
                    // A quarter of the tasks is distributed over two to four hosts
                    val nodes = if (distributed && random.nextInt(4) == 0) 2 + random.nextInt(3) else 1
                    val task = realTask(step, cores, memory, nodes)

                    val order = compareByDescending<SimHost> { score(it) }.thenBy { it.id }
                    val expected =
                        if (nodes == 1) {
                            hosts
                                .filter { candidate -> !candidate.isExclusive && filters.all { it.test(candidate, task) } }
                                .sortedWith(order)
                                .take(1)
                                .ifEmpty { null }
                        } else {
                            // The best ranked model that has enough empty hosts, and its hosts with the lowest ids
                            hosts
                                .filter { candidate ->
                                    candidate.isEmpty() && candidate.canFit(task) && filters.all { it.test(candidate, task) }
                                }.groupBy { it.modelId }
                                .values
                                .filter { it.size >= nodes }
                                .map { group -> group.sortedBy { it.id } }
                                .minWithOrNull { a, b -> order.compare(a.first(), b.first()) }
                                ?.take(nodes)
                        }
                    val actual = scheduler.select(task)?.toList()
                    assertEquals(expected, actual) { "Different hosts chosen at step $step" }

                    for (placed in actual.orEmpty()) {
                        placed.tasks().add(task)
                        placed.reserve(task)
                        scheduler.updateHost(placed)
                        // The scheduler does not rank the hosts of a distributed task, so it does not see their weights
                        if (nodes == 1) {
                            observe(placed)
                        }
                    }
                    if (nodes > 1) {
                        distributedTried++
                    }
                    if (actual != null && nodes > 1) {
                        hostsOf[task] = actual
                        distributedPlaced++
                    }
                }
                roll < 90 && host.state == HostState.UP && !host.isEmpty() -> {
                    val task = host.tasks().first()
                    for (taskHost in hostsOf.remove(task) ?: listOf(host)) {
                        taskHost.tasks().remove(task)
                        taskHost.release(task)
                        scheduler.updateHost(taskHost)
                        observe(taskHost)
                    }
                }
                roll < 95 && host.state == HostState.UP -> {
                    // As a failing host does: it leaves the pool, then its tasks are removed
                    val tasks = host.tasks().toList()
                    host.tasks().clear()
                    host.fail()
                    scheduler.failHost(host)
                    tasks.forEach { host.release(it) }
                    scheduler.updateHost(host)

                    // A distributed task stops on all of its hosts
                    for (task in tasks) {
                        for (other in hostsOf.remove(task).orEmpty()) {
                            if (other !== host) {
                                other.tasks().remove(task)
                                other.release(task)
                                scheduler.updateHost(other)
                                observe(other)
                            }
                        }
                    }
                }
                roll >= 95 && host.state == HostState.ERROR -> {
                    host.recover()
                    scheduler.restartHost(host)
                    observe(host)
                }
            }
        }
        if (distributed) {
            // Both placing and waiting were checked
            assertTrue(distributedPlaced in 1 until distributedTried) { "$distributedPlaced of $distributedTried placed" }
        }
    }

    private fun realTask(
        id: Int,
        cores: Int = 1,
        memory: Int = 1024,
        nodes: Int = 1,
    ): SimTask =
        SimTask(
            id,
            Timestamp.zero,
            TimeDelta.ofMs(1000),
            cores,
            Frequency.ofMHz(cores * 2600.0),
            DataSize.ofMiB(memory),
            0,
            Frequency.zero,
            DataSize.zero,
            null,
            false,
            Timestamp.ofEpochMs(Long.MAX_VALUE),
            null,
            null,
            nodes,
        )

    /** The hosts selected for [task], or null if it cannot be placed now. */
    private fun FilterScheduler.select(task: SimTask): Array<SimHost>? =
        select(mutableListOf(SchedulingRequest(task, Timestamp.zero)).iterator()).hosts

    /** Spawn [task] on [hosts], and tell the scheduler, as the ComputeService does. */
    private fun FilterScheduler.place(
        task: SimTask,
        hosts: Array<SimHost>,
    ) {
        for (host in hosts) {
            host.spawn(task)
            updateHost(host)
        }
    }

    /** Delete [task] from [hosts], and tell the scheduler, as the ComputeService does. */
    private fun FilterScheduler.remove(
        task: SimTask,
        hosts: Array<SimHost>,
    ) {
        for (host in hosts) {
            host.delete(task)
            updateHost(host)
        }
    }

    /** Model ids handed out by [withIds]. */
    private val modelIds = HashMap<HostModel, Int>()
    private var nextHostId = 0

    /** Stub [SimHost.id], and [SimHost.modelId] from the stubbed model, the way the SDK's HostsProvisioningStep assigns them. */
    private fun SimHost.withIds(): SimHost {
        every { id } returns nextHostId++
        every { modelId } returns modelIds.getOrPut(model) { modelIds.size }
        return this
    }

    /** A host that is empty when it runs no [instances]. */
    private fun mockHost(
        cores: Int = 4,
        memory: Long = 2048,
        availableCores: Int = cores,
        availableMemory: Long = memory,
        instances: Int = 0,
    ): SimHost {
        val host = mockk<SimHost>()
        every { host.state } returns HostState.UP
        every { host.model } returns HostModel(cores * 2600.0, cores, memory)
        every { host.availableCpuCores } returns availableCores
        every { host.provisionedCpuCores } returns cores - availableCores
        every { host.availableMemory } returns DataSize.ofMiB(availableMemory)
        every { host.instanceCount } returns instances
        every { host.isEmpty() } returns (instances == 0)
        every { host.isExclusive } returns false
        return host
    }

    private fun mockRequest(
        cores: Int = 1,
        memory: Int = 1024,
    ): SchedulingRequest {
        val req = mockk<SchedulingRequest>()
        every { req.task.cpuCoreCount } returns cores
        every { req.task.nodeCount } returns 1
        every { req.task.memorySize } returns DataSize.ofMiB(memory)
        every { req.isCancelled } returns false
        return req
    }
}
