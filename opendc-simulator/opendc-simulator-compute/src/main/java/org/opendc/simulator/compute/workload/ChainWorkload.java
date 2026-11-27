/*
 * Copyright (c) 2024 AtLarge Research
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

package org.opendc.simulator.compute.workload;

import java.util.ArrayList;

public record ChainWorkload(
        ArrayList<Workload> workloads,
        long checkpointInterval,
        long checkpointDuration,
        double checkpointIntervalScaling)
        implements Workload {

    public long failureDelay() {
        long duration_saved = 0L;

        for (Workload wl : workloads) {
            duration_saved += wl.failureDelay();
        }

        return duration_saved;
    }

    public long checkpointDelay() {
        long duration_added = 0L;

        for (Workload wl : workloads) {
            duration_added += wl.checkpointDelay();
        }

        return duration_added;
    }

    public void removeWorkloads(int numberOfWorkloads) {
        if (numberOfWorkloads <= 0) {
            return;
        }
        this.workloads.subList(0, numberOfWorkloads).clear();
    }

    /**
     * A chain is run by a {@link VirtualCluster} itself, so it can not be a step of another chain.
     */
    @Override
    public WorkloadNode startWorkload(VirtualCluster cluster) {
        throw new UnsupportedOperationException("A chain can not be a step of another chain");
    }

    @Override
    public int getLength() {
        int length = 0;

        for (Workload workload : this.workloads) {
            length += workload.getLength();
        }

        return length;
    }
}
