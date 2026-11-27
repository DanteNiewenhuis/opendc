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

package org.opendc.simulator.compute.workload.trace;

import java.util.Arrays;
import org.opendc.simulator.compute.workload.VirtualCluster;
import org.opendc.simulator.compute.workload.Workload;
import org.opendc.simulator.compute.workload.WorkloadNode;
import org.opendc.simulator.compute.workload.trace.scaling.ScalingPolicy;
import org.opendc.simulator.core.ResourceType;

public class TraceWorkload implements Workload {
    private final long checkpointInterval;
    private final long checkpointDuration;
    private final double checkpointIntervalScaling;
    private final double[] maxCpuDemand; // per node
    private final double[] maxGpuDemand; // per node, null if no node uses a GPU
    private final int maxGpuMemoryDemand;
    private final int taskId;

    public boolean[] getUsedResourceTypes() {
        return usedResourceTypes;
    }

    private final boolean[] usedResourceTypes;

    public long checkpointDelay = 0;
    public long failureDelay = 0;

    // The nodes run in lockstep, so a fragment has a single duration. The usages are indexed as [node][fragment],
    // because this needs one array per node instead of one per fragment, and tasks have more fragments than nodes.
    private final long[] durations;
    private final double[][] cpuUsages;
    private final double[][] gpuUsages; // null if no node uses a GPU
    private final int[] gpuMemoryUsages;

    /**
     * The number of nodes this workload is distributed over.
     */
    public int getNodeCount() {
        return cpuUsages.length;
    }

    public int getLength() {
        return length;
    }

    private final int length;

    private int startingIndex = 0;

    public ScalingPolicy getScalingPolicy() {
        return scalingPolicy;
    }

    private final ScalingPolicy scalingPolicy;

    public TraceWorkload(
            long[] durations,
            double[][] cpuUsages,
            double[][] gpuUsages,
            int[] gpuMemoryUsages,
            double[] maxCpuDemand,
            double[] maxGpuDemand,
            long checkpointInterval,
            long checkpointDuration,
            double checkpointIntervalScaling,
            ScalingPolicy scalingPolicy,
            int taskId,
            boolean[] usedResourceTypes) {
        this.durations = durations;
        this.cpuUsages = cpuUsages;
        this.gpuUsages = gpuUsages;
        this.gpuMemoryUsages = gpuMemoryUsages;

        this.length = durations.length;

        this.checkpointInterval = checkpointInterval;
        this.checkpointDuration = checkpointDuration;
        this.checkpointIntervalScaling = checkpointIntervalScaling;
        this.scalingPolicy = scalingPolicy;
        this.taskId = taskId;

        // TODO: remove if we decide not to use it.
        this.maxCpuDemand = maxCpuDemand;
        this.maxGpuDemand = maxGpuDemand;
        this.maxGpuMemoryDemand = 0; // TODO: add GPU memory demand to the trace fragments

        this.usedResourceTypes = usedResourceTypes;
    }

    /**
     * Build and return a [TraceFragment] at the given index for the given node
     *
     * @param index index of the fragment in the workload
     * @param node index of the node
     * @return
     */
    public TraceFragment getFragment(int index, int node) {
        double gpuUsage = 0.0;
        int gpuMemoryUsage = 0;

        if (this.usedResourceTypes[ResourceType.GPU.ordinal()]) {
            gpuUsage = this.gpuUsages[node][index];
            gpuMemoryUsage = this.gpuMemoryUsages[index];
        }

        return new TraceFragment(this.durations[index], this.cpuUsages[node][index], gpuUsage, gpuMemoryUsage);
    }

    /**
     * Check if the workload has a fragment at the given index
     *
     * @param index
     * @return
     */
    public boolean hasFragmentAt(int index) {
        return index < this.durations.length;
    }

    /**
     * Update the values of the fragment at the given index for the given node. The duration is shared by all nodes.
     *
     * @param index
     * @param node
     * @param duration
     * @param cpuUsage
     * @param gpuUsage
     * @param gpuMemoryUsage
     */
    public void updateFragment(
            int index, int node, long duration, double cpuUsage, double gpuUsage, int gpuMemoryUsage) {
        this.durations[index] = duration;
        this.cpuUsages[node][index] = cpuUsage;

        // The GPU arrays are null for workloads that do not use a GPU
        if (this.usedResourceTypes[ResourceType.GPU.ordinal()]) {
            this.gpuUsages[node][index] = gpuUsage;
            this.gpuMemoryUsages[index] = gpuMemoryUsage;
        }
    }

    @Override
    public long checkpointInterval() {
        return checkpointInterval;
    }

    @Override
    public long checkpointDuration() {
        return checkpointDuration;
    }

    @Override
    public double checkpointIntervalScaling() {
        return checkpointIntervalScaling;
    }

    public double getMaxCpuDemand(int node) {
        return maxCpuDemand[node];
    }

    public double getMaxGpuDemand(int node) {
        return maxGpuDemand == null ? 0.0 : maxGpuDemand[node];
    }

    public int getMaxGpuMemoryDemand() {
        return maxGpuMemoryDemand;
    }

    public int getTaskId() {
        return taskId;
    }

    public long failureDelay() {
        return failureDelay;
    }

    public long checkpointDelay() {
        return checkpointDelay;
    }

    @Override
    public WorkloadNode startWorkload(VirtualCluster cluster) {
        return new TraceWorkloadNode(cluster, this);
    }

    public static EfficientBuilder efficientBuilder(
            long checkpointInterval,
            long checkpointDuration,
            double checkpointIntervalScaling,
            ScalingPolicy scalingPolicy,
            int taskId,
            int nodeCount,
            int numFragments) {
        return new EfficientBuilder(
                checkpointInterval,
                checkpointDuration,
                checkpointIntervalScaling,
                scalingPolicy,
                taskId,
                nodeCount,
                numFragments);
    }

    public static Builder builder(
            long checkpointInterval,
            long checkpointDuration,
            double checkpointIntervalScaling,
            ScalingPolicy scalingPolicy,
            int taskId,
            int nodeCount) {
        return new Builder(
                checkpointInterval, checkpointDuration, checkpointIntervalScaling, scalingPolicy, taskId, nodeCount);
    }

    private static void checkNodeCount(int taskId, int nodeCount) {
        if (nodeCount < 1) {
            throw new IllegalArgumentException(
                    "Task " + taskId + " should have at least one node, but has " + nodeCount);
        }
    }

    /**
     * Check that a fragment has the usage of each node. The GPU usages may be left out if no GPU is used.
     */
    private static void checkUsages(int taskId, int nodeCount, double[] cpuUsage, double[] gpuUsage) {
        if (cpuUsage.length != nodeCount) {
            throw new IllegalArgumentException("Task " + taskId + " has " + nodeCount
                    + " node(s), but one of its fragments has the CPU usage of " + cpuUsage.length);
        }
        if (gpuUsage.length != 0 && gpuUsage.length != nodeCount) {
            throw new IllegalArgumentException("Task " + taskId + " has " + nodeCount
                    + " node(s), but one of its fragments has the GPU usage of " + gpuUsage.length);
        }
    }

    public int getStartingIndex() {
        return startingIndex;
    }

    public void setStartingIndex(int startingIndex) {
        this.startingIndex = startingIndex;
    }

    public static final class Builder {
        private static final int INITIAL_CAPACITY = 8;

        private final long checkpointInterval;
        private final long checkpointDuration;
        private final double checkpointIntervalScaling;
        private final ScalingPolicy scalingPolicy;
        private final int taskId;
        private final boolean[] usedResourceTypes = new boolean[ResourceType.values().length];

        private long[] durations;
        private double[][] cpuUsages;
        private double[][] gpuUsages;
        private int[] gpuMemoryUsages;
        private int size = 0;

        private final double[] maxCpuDemand;
        private final double[] maxGpuDemand;

        /**
         * Construct a new {@link Builder} instance.
         */
        private Builder(
                long checkpointInterval,
                long checkpointDuration,
                double checkpointIntervalScaling,
                ScalingPolicy scalingPolicy,
                int taskId,
                int nodeCount) {
            checkNodeCount(taskId, nodeCount);

            this.checkpointInterval = checkpointInterval;
            this.checkpointDuration = checkpointDuration;
            this.checkpointIntervalScaling = checkpointIntervalScaling;
            this.scalingPolicy = scalingPolicy;
            this.taskId = taskId;

            this.usedResourceTypes[ResourceType.CPU.ordinal()] = true;

            this.durations = new long[INITIAL_CAPACITY];
            this.cpuUsages = new double[nodeCount][INITIAL_CAPACITY];
            this.gpuUsages = new double[nodeCount][INITIAL_CAPACITY];
            this.gpuMemoryUsages = new int[INITIAL_CAPACITY];
            this.maxCpuDemand = new double[nodeCount];
            this.maxGpuDemand = new double[nodeCount];
        }

        /**
         * Add a fragment to the trace.
         *
         * @param duration The timestamp at which the fragment ends (in epoch millis).
         * @param cpuUsage The CPU usage of each node at this fragment.
         * @param gpuUsage The GPU usage of each node at this fragment, or an empty array if no GPU is used.
         * @param gpuMemoryUsage The GPU memory usage at this fragment.
         */
        public void add(long duration, double[] cpuUsage, double[] gpuUsage, int gpuMemoryUsage) {
            checkUsages(taskId, cpuUsages.length, cpuUsage, gpuUsage);

            if (size == durations.length) {
                grow();
            }

            durations[size] = duration;
            gpuMemoryUsages[size] = gpuMemoryUsage;

            for (int node = 0; node < cpuUsage.length; node++) {
                cpuUsages[node][size] = cpuUsage[node];

                if (cpuUsage[node] > maxCpuDemand[node]) {
                    maxCpuDemand[node] = cpuUsage[node];
                }
            }

            for (int node = 0; node < gpuUsage.length; node++) {
                gpuUsages[node][size] = gpuUsage[node];

                if (gpuUsage[node] > 0.0) {
                    this.usedResourceTypes[ResourceType.GPU.ordinal()] = true;
                }

                if (gpuUsage[node] > maxGpuDemand[node]) {
                    maxGpuDemand[node] = gpuUsage[node];
                }
            }

            size++;
        }

        /**
         * Grow the backing arrays by 1.5x (the same growth factor {@code java.util.ArrayList} uses),
         * avoiding the boxing overhead of storing fragments in {@code ArrayList<Long>}/{@code Double}/{@code Integer}.
         */
        private void grow() {
            int newCapacity = durations.length + (durations.length >> 1);

            durations = Arrays.copyOf(durations, newCapacity);
            gpuMemoryUsages = Arrays.copyOf(gpuMemoryUsages, newCapacity);
            cpuUsages = copyUsages(cpuUsages, newCapacity);
            gpuUsages = copyUsages(gpuUsages, newCapacity);
        }

        /**
         * Copy the usages of each node into new arrays of the given length.
         */
        private static double[][] copyUsages(double[][] usages, int length) {
            double[][] copy = new double[usages.length][];
            for (int node = 0; node < usages.length; node++) {
                copy[node] = Arrays.copyOf(usages[node], length);
            }
            return copy;
        }

        /**
         * Build the {@link TraceWorkload} instance.
         */
        public TraceWorkload build() {
            long[] duration_array = Arrays.copyOf(durations, size);
            double[][] cpuUsage_array = copyUsages(cpuUsages, size);

            double[][] gpuUsage_array = null;
            int[] gpuMemoryUsage_array = null;
            double[] maxGpuDemand_array = null;
            if (this.usedResourceTypes[ResourceType.GPU.ordinal()]) {
                gpuUsage_array = copyUsages(gpuUsages, size);
                gpuMemoryUsage_array = Arrays.copyOf(gpuMemoryUsages, size);
                maxGpuDemand_array = maxGpuDemand;
            }

            return new TraceWorkload(
                    duration_array,
                    cpuUsage_array,
                    gpuUsage_array,
                    gpuMemoryUsage_array,
                    maxCpuDemand,
                    maxGpuDemand_array,
                    this.checkpointInterval,
                    this.checkpointDuration,
                    this.checkpointIntervalScaling,
                    this.scalingPolicy,
                    this.taskId,
                    this.usedResourceTypes);
        }
    }

    public static final class EfficientBuilder {
        private final long checkpointInterval;
        private final long checkpointDuration;
        private final double checkpointIntervalScaling;
        private final ScalingPolicy scalingPolicy;
        private final int taskId;
        private final boolean[] usedResourceTypes = new boolean[ResourceType.values().length];

        private final long[] durations;
        private final double[][] cpuUsages;
        private double[][] gpuUsages;
        private int[] gpuMemoryUsages;

        private final int numFragments;
        private int size = 0;

        private final double[] maxCpuDemand;
        private double[] maxGpuDemand;

        /**
         * Construct a new {@link Builder} instance.
         */
        private EfficientBuilder(
                long checkpointInterval,
                long checkpointDuration,
                double checkpointIntervalScaling,
                ScalingPolicy scalingPolicy,
                int taskId,
                int nodeCount,
                int numFragments) {
            checkNodeCount(taskId, nodeCount);

            this.checkpointInterval = checkpointInterval;
            this.checkpointDuration = checkpointDuration;
            this.checkpointIntervalScaling = checkpointIntervalScaling;
            this.scalingPolicy = scalingPolicy;
            this.taskId = taskId;

            this.usedResourceTypes[ResourceType.CPU.ordinal()] = true;

            this.numFragments = numFragments;
            this.durations = new long[numFragments];
            this.cpuUsages = new double[nodeCount][numFragments];
            this.gpuUsages = new double[nodeCount][numFragments];
            this.gpuMemoryUsages = new int[numFragments];
            this.maxCpuDemand = new double[nodeCount];
            this.maxGpuDemand = new double[nodeCount];
        }

        /**
         * Add a fragment to the trace.
         *
         * @param duration The timestamp at which the fragment ends (in epoch millis).
         * @param cpuUsage The CPU usage of each node at this fragment.
         * @param gpuUsage The GPU usage of each node at this fragment, or an empty array if no GPU is used.
         * @param gpuMemoryUsage The GPU memory usage at this fragment.
         */
        public void add(long duration, double[] cpuUsage, double[] gpuUsage, int gpuMemoryUsage) {
            checkUsages(taskId, cpuUsages.length, cpuUsage, gpuUsage);

            durations[size] = duration;
            gpuMemoryUsages[size] = gpuMemoryUsage;

            for (int node = 0; node < cpuUsage.length; node++) {
                cpuUsages[node][size] = cpuUsage[node];

                if (cpuUsage[node] > maxCpuDemand[node]) {
                    maxCpuDemand[node] = cpuUsage[node];
                }
            }

            for (int node = 0; node < gpuUsage.length; node++) {
                gpuUsages[node][size] = gpuUsage[node];

                if (gpuUsage[node] > 0.0) {
                    this.usedResourceTypes[ResourceType.GPU.ordinal()] = true;
                }

                if (gpuUsage[node] > maxGpuDemand[node]) {
                    maxGpuDemand[node] = gpuUsage[node];
                }
            }

            size++;
        }

        /**
         * Build the {@link TraceWorkload} instance.
         */
        public TraceWorkload build() throws Exception {
            if (size != numFragments) {
                throw new Exception("The number of Fragments does not match the actual number of values");
            }

            if (!this.usedResourceTypes[ResourceType.GPU.ordinal()]) {
                gpuUsages = null;
                gpuMemoryUsages = null;
                maxGpuDemand = null;
            }

            return new TraceWorkload(
                    durations,
                    cpuUsages,
                    gpuUsages,
                    gpuMemoryUsages,
                    maxCpuDemand,
                    maxGpuDemand,
                    this.checkpointInterval,
                    this.checkpointDuration,
                    this.checkpointIntervalScaling,
                    this.scalingPolicy,
                    this.taskId,
                    this.usedResourceTypes);
        }
    }
}
