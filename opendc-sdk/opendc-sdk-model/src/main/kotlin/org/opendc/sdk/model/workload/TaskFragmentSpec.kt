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

package org.opendc.sdk.model.workload

import kotlinx.serialization.Serializable
import org.opendc.common.units.DataSize
import org.opendc.common.units.Frequency
import org.opendc.common.units.TimeDelta

/**
 * A contiguous slice of a task's execution during which the resource demand is constant.
 *
 * A task with several nodes ([TaskSpec.nodeCount]) runs the slice on all its nodes at the same time, for the same
 * duration. Each node demands [cpuUsage] and [gpuUsage], unless [cpuUsages] or [gpuUsages] give a demand per node.
 *
 * @property duration How long this slice lasts. The default unit is millisecond: a bare number such as `1000`
 *   means 1000 ms.
 * @property cpuUsage The CPU demand held constant over the slice, of every node. Ignored when [cpuUsages] is set. The
 *   default unit is MHz: a bare number such as `2100` means 2100 MHz.
 * @property gpuUsage The GPU compute demand held constant over the slice, of every node. Ignored when [gpuUsages] is
 *   set. The default unit is MHz: a bare number such as `2100` means 2100 MHz.
 * @property gpuMemory The GPU memory demand held constant over the slice. The default unit is MiB: a bare number such
 *   as `1024` means 1024 MiB.
 * @property cpuUsages The CPU demand of each node, or `null` if every node demands [cpuUsage]. Has one entry per node
 *   of the task.
 * @property gpuUsages The GPU compute demand of each node, or `null` if every node demands [gpuUsage]. Has one entry
 *   per node of the task.
 */
@Serializable
public data class TaskFragmentSpec(
    public val duration: TimeDelta,
    public val cpuUsage: Frequency,
    public val gpuUsage: Frequency = Frequency.ofMHz(0),
    public val gpuMemory: DataSize = DataSize.ofBytes(0),
    public val cpuUsages: List<Frequency>? = null,
    public val gpuUsages: List<Frequency>? = null,
) {
    /** The CPU demand of node [node]. */
    public fun cpuUsageOf(node: Int): Frequency = cpuUsages?.get(node) ?: cpuUsage

    /** The GPU compute demand of node [node]. */
    public fun gpuUsageOf(node: Int): Frequency = gpuUsages?.get(node) ?: gpuUsage
}
