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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.opendc.simulator.compute.workload.VirtualCluster;
import org.opendc.simulator.compute.workload.VirtualMachineNode;
import org.opendc.simulator.compute.workload.WorkloadNode;
import org.opendc.simulator.compute.workload.trace.scaling.ScalingPolicy;
import org.opendc.simulator.core.ResourceType;
import org.opendc.simulator.flow.engine.FlowEngine;
import org.opendc.simulator.flow.graph.FlowConsumer;
import org.opendc.simulator.flow.graph.FlowEdge;

/**
 * Runs a {@link TraceWorkload} on the virtual machines of a {@link VirtualCluster}, node {@code n} of the workload on
 * virtual machine {@code n}.
 * <p>
 * The nodes run in lockstep: they all run the same fragment, and the next fragment starts when every node has finished
 * the current one. A node that finishes early keeps its demand until then.
 * <p>
 * The edges to the virtual machine of node {@code n} carry {@code n} as their supplier index.
 */
public class TraceWorkloadNode extends WorkloadNode implements FlowConsumer {
    // Cached so ordinal -> ResourceType lookups don't repeatedly clone the array via ResourceType.values()
    private static final ResourceType[] RESOURCE_TYPES = ResourceType.values();

    private final VirtualCluster cluster;
    private TraceWorkload workload;
    private final int nodeCount;
    private int fragmentIndex;

    // The fragment each node is running, or null once the workload is stopped
    private TraceFragment[] currentFragments;
    private long startOfFragment;

    // The ordinals of the ResourceTypes actually used by this workload's fragments
    private final int[] usedResourceTypesOrdinals;

    // The state of each node, indexed [node][resource type ordinal]

    // The edges to the virtual machine of each node
    private final FlowEdge[][] machineResourceEdges;

    // the currently supplied resources
    private final double[][] resourcesSupplied;

    // The demands per resource type
    private final double[][] resourcesDemand;

    // The remaining work of the current fragment per resource type (depends on the scaling policy)
    private final double[][] remainingWork;

    // The remaining time for each resource type
    private final long[][] remainingTime;

    // Finished resources for the current fragment
    private final boolean[][] resourceFinished;

    // The total remaining work of the current fragment of each node across its resources, used to determine the end of
    // the fragment
    private final double[] totalRemainingWork;

    private final long checkpointDuration;
    private boolean makingSnapshot = false;

    private final ScalingPolicy scalingPolicy;
    private final int taskId;

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Basic Getters and Setters
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    public long getPassedTime(long now) {
        return now - this.startOfFragment;
    }

    public TraceWorkload getSnapshot() {
        return this.workload;
    }

    public long getFailureDelay() {
        return this.workload.failureDelay;
    }

    public long getCheckpointDelay() {
        return this.workload.checkpointDelay;
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Constructors
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Start {@code workload} as the running step of {@code cluster}, each node on its own virtual machine.
     *
     * @throws IllegalArgumentException if the cluster does not have a virtual machine for each node of the workload.
     */
    public TraceWorkloadNode(VirtualCluster cluster, TraceWorkload workload) {
        super(engineOf(cluster, workload));

        this.cluster = cluster;
        this.workload = workload;
        this.nodeCount = workload.getNodeCount();
        this.checkpointDuration = workload.checkpointDuration();
        this.scalingPolicy = workload.getScalingPolicy();
        this.taskId = workload.getTaskId();

        int typeCount = RESOURCE_TYPES.length;
        this.machineResourceEdges = new FlowEdge[this.nodeCount][typeCount];
        this.resourcesSupplied = new double[this.nodeCount][typeCount];
        this.resourcesDemand = new double[this.nodeCount][typeCount];
        this.remainingWork = new double[this.nodeCount][typeCount];
        this.remainingTime = new long[this.nodeCount][typeCount];
        this.resourceFinished = new boolean[this.nodeCount][typeCount];
        this.totalRemainingWork = new double[this.nodeCount];

        // One edge to each resource type the virtual machine provides, also the ones the workload does not use
        VirtualMachineNode[] virtualMachines = cluster.getVirtualMachines();
        for (int node = 0; node < this.nodeCount; node++) {
            for (ResourceType resourceType : virtualMachines[node].getUsedResourceTypes()) {
                new FlowEdge(this, virtualMachines[node], resourceType, -1, node);
            }
        }

        // The resources required are those used by the fragments, not those provided by the VM
        this.usedResourceTypesOrdinals = trueIndices(workload.getUsedResourceTypes());

        this.startOfFragment = this.clock.millis();
        this.fragmentIndex = workload.getStartingIndex();
        this.startFragment(this.getFragments(this.fragmentIndex));
    }

    /**
     * Get the engine of {@code cluster}, after checking that it has a virtual machine for each node of
     * {@code workload}. This runs before the node is registered with the engine.
     */
    private static FlowEngine engineOf(VirtualCluster cluster, TraceWorkload workload) {
        VirtualMachineNode[] virtualMachines = cluster.getVirtualMachines();
        if (virtualMachines.length != workload.getNodeCount()) {
            throw new IllegalArgumentException("Task " + workload.getTaskId() + " has " + workload.getNodeCount()
                    + " nodes, but the cluster has " + virtualMachines.length + " virtual machines");
        }
        return virtualMachines[0].getEngine();
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Fragment related functionality
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Check if all resources of all nodes have finished their work for the current fragment
     */
    public boolean getAllResourcesFinished() {
        for (int node = 0; node < this.nodeCount; node++) {
            for (int ordinal : this.usedResourceTypesOrdinals) {
                if (!this.resourceFinished[node][ordinal]) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Check if every node has finished the current fragment across all its resources
     */
    private boolean isFragmentFinished() {
        for (int node = 0; node < this.nodeCount; node++) {
            if ((int) this.totalRemainingWork[node] > 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Use the ScalingPolicy, time since the last update, demands and supplied resources
     * to update the remaining work for each resource of each node
     *
     * @param passedTime Time passed since the last update in milliseconds
     */
    private void updateRemainingWork(long passedTime) {
        for (int node = 0; node < this.nodeCount; node++) {
            for (int ordinal : this.usedResourceTypesOrdinals) {
                // The amount of work done since last update
                double finishedWork = this.scalingPolicy.getFinishedWork(
                        this.resourcesDemand[node][ordinal], this.resourcesSupplied[node][ordinal], passedTime);

                this.remainingWork[node][ordinal] = Math.max(0, this.remainingWork[node][ordinal] - finishedWork);

                this.totalRemainingWork[node] -= finishedWork;

                if (this.remainingWork[node][ordinal] <= 0) {
                    this.resourceFinished[node][ordinal] = true;
                }
            }
        }
    }

    /**
     * Update the remaining time for each resource of each node using the ScalingPolicy, remaining work and supplied
     * resources
     */
    private void updateRemainingTime() {
        for (int node = 0; node < this.nodeCount; node++) {
            for (int ordinal : this.usedResourceTypesOrdinals) {
                this.remainingTime[node][ordinal] = this.scalingPolicy.getRemainingDuration(
                        this.resourcesDemand[node][ordinal],
                        this.resourcesSupplied[node][ordinal],
                        this.remainingWork[node][ordinal]);
            }
        }
    }

    /**
     * Get the next update time based on the remaining time of each resource
     * The next update time is when the fastest resource that is not yet finished will finish, on any node
     *
     * @param now Current time in milliseconds
     * @return The next update time in milliseconds
     */
    private long getNextUpdateTime(long now) {
        if (this.getAllResourcesFinished()) {
            return now;
        }

        long timeUntilNextUpdate = Long.MAX_VALUE;

        for (int node = 0; node < this.nodeCount; node++) {
            for (int ordinal : this.usedResourceTypesOrdinals) {
                long remainingTime = this.remainingTime[node][ordinal];

                // The next update should happen when the fastest resource is done
                if (!this.resourceFinished[node][ordinal] && remainingTime < timeUntilNextUpdate) {
                    timeUntilNextUpdate = remainingTime;
                }
            }
        }

        return timeUntilNextUpdate == Long.MAX_VALUE ? Long.MAX_VALUE : now + timeUntilNextUpdate;
    }

    /**
     * Handle an update event for this workload
     * <p>
     * There are three possible scenarios:
     * <ol>
     *     <li>The fragment is completed by all nodes across all resources: start the next fragment and call onUpdate
     *     again</li>
     *     <li>The fragment is not yet completed: push new demands and update remaining time</li>
     *     <li>The workload is completed: stop the workload</li>
     * </ol>
     *
     * @param now The virtual timestamp in milliseconds at which the update is occurring.
     * @return The next update time in milliseconds.
     */
    @Override
    public long onUpdate(long now) {
        long passedTime = getPassedTime(now);
        this.startOfFragment = now;

        this.updateRemainingWork(passedTime);
        this.updateRemainingTime();

        if (this.isFragmentFinished()) {
            this.startNextFragment();

            if (this.nodeState == NodeState.CLOSING || this.nodeState == NodeState.CLOSED) {
                return Long.MAX_VALUE;
            }

            return this.onUpdate(now);
        }

        return getNextUpdateTime(this.startOfFragment);
    }

    /**
     * Start running {@code fragments}: one fragment for each node.
     */
    private void startFragment(TraceFragment[] fragments) {
        this.currentFragments = fragments;

        for (int node = 0; node < this.nodeCount; node++) {
            TraceFragment fragment = fragments[node];

            // Reset the remaining work for all resources
            this.totalRemainingWork[node] = 0.0;

            // Set the remaining Work of each resource based on the given Fragment.
            for (int ordinal : this.usedResourceTypesOrdinals) {
                ResourceType resourceType = RESOURCE_TYPES[ordinal];
                double demand = fragment.getResourceUsage(resourceType);

                this.remainingWork[node][ordinal] = this.scalingPolicy.getRemainingWork(demand, fragment.duration());
                this.totalRemainingWork[node] += this.remainingWork[node][ordinal];
                this.resourceFinished[node][ordinal] = false;

                if (this.machineResourceEdges[node][ordinal] != null) {
                    this.pushOutgoingDemand(this.machineResourceEdges[node][ordinal], demand, resourceType);
                }
            }
        }

        this.updateRemainingTime();
    }

    /**
     * Get the fragment at {@code index} of each node.
     */
    private TraceFragment[] getFragments(int index) {
        TraceFragment[] fragments = new TraceFragment[this.nodeCount];
        for (int node = 0; node < this.nodeCount; node++) {
            fragments[node] = this.workload.getFragment(index, node);
        }
        return fragments;
    }

    /**
     * Get the next fragments to be executed, one for each node
     *
     * @return The next fragment of each node, or null if there are no more fragments
     */
    private TraceFragment[] getNextFragments() {

        // If the previous fragment was making a snapshot, set makingSnapshot to false.
        // If the previous fragment was a normal fragment, increment fragment index.
        if (this.makingSnapshot) {
            this.makingSnapshot = false;
        } else {
            this.fragmentIndex++;
        }

        if (!this.workload.hasFragmentAt(this.fragmentIndex)) {
            return null;
        }

        return this.getFragments(this.fragmentIndex);
    }

    /**
     * Start the next fragment by resetting the remaining work and pushing new demands to the VMs
     *
     * If no more fragments are left, stopWorkload is called.
     */
    private void startNextFragment() {
        TraceFragment[] nextFragments = this.getNextFragments();
        if (nextFragments == null) {
            this.stopWorkload();
            return;
        }

        this.startFragment(nextFragments);
    }

    /**
     * Stop the workload and clean up resources. The edges to all virtual machines are closed. Stopping again does
     * nothing.
     * <p>
     * stopWorkload can be called in two scenarios:
     * <ol>
     *     <li>The workload has completed successfully</li>
     *     <li>The workload is stopped because the task is paused of the host has failed
     * </ol>
     * <p>
     * On failure, the wasted time is calculated for bookkeeping purposes.
     */
    @Override
    public void stopWorkload() {
        // The workload has already been stopped
        if (this.workload == null) {
            return;
        }

        long now = this.clock.millis();

        // Time spent working on the current fragment
        long passedTime = now - this.startOfFragment;

        // update Remaining Work
        this.updateRemainingWork(passedTime);

        // If the workload is stopped while it still has work left, it is because of a Failure.
        if (this.hasRemainingWork() || this.workload.hasFragmentAt(this.fragmentIndex + 1)) {
            // The duration of a fragment is the same for all nodes
            for (int i = this.workload.getStartingIndex(); i < this.fragmentIndex; i++) {
                this.workload.failureDelay += this.workload.getFragment(i, 0).duration();
            }
            this.workload.failureDelay += passedTime;
        }

        // TODO: Maybe move this to the end
        this.closeNode();

        for (int node = 0; node < this.nodeCount; node++) {
            Arrays.fill(this.machineResourceEdges[node], null);
            Arrays.fill(this.resourceFinished[node], true);
        }

        this.workload = null;
        this.currentFragments = null;

        this.cluster.onWorkloadStopped(this);
    }

    /**
     * Check if any node has work left in the current fragment
     */
    private boolean hasRemainingWork() {
        for (double work : this.totalRemainingWork) {
            if (work > 0.0) {
                return true;
            }
        }
        return false;
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // Checkpoint related functionality
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Create a snapshot of the current state of the workload
     * <p>
     * First calculate the remaining work of the current fragment based on the time passed since the last update.
     * Then, Create a new fragment based on the current fragment and the remaining work.
     * Finally, update the snapshot and the remaining fragments.
     * <p>
     * The snapshot contains all remaining fragments, with the current fragment adjusted to only include the remaining
     * work. Every node then runs a checkpoint fragment at its own maximum demand.
     *
     * @param now Current time in milliseconds
     */
    public void makeSnapshot(long now) {

        // Update the remaining time and work
        long passedTime = getPassedTime(now);
        this.startOfFragment = now;

        this.updateRemainingWork(passedTime);
        this.updateRemainingTime();

        // TODO: Does this line still do anything?
        long remainingDuration = Arrays.stream(this.remainingTime)
                .flatMapToLong(Arrays::stream)
                .max()
                .orElseThrow();

        // If this is the end of the Task, don't make a snapshot
        if (this.currentFragments == null
                || (remainingDuration <= 0 && !workload.hasFragmentAt(this.fragmentIndex + 1))) {
            return;
        }

        // Update the starting index of the workload so it will not rerun the whole workload after a failure
        this.workload.setStartingIndex(this.fragmentIndex);

        TraceFragment[] snapshotFragments = new TraceFragment[this.nodeCount];
        for (int node = 0; node < this.nodeCount; node++) {
            TraceFragment currentFragment = this.currentFragments[node];

            // Update the duration of the current fragment so only the remaining time has to be run.
            this.workload.updateFragment(
                    this.fragmentIndex,
                    node,
                    remainingDuration,
                    currentFragment.cpuUsage(),
                    currentFragment.gpuUsage(),
                    currentFragment.gpuMemoryUsage());

            // Add a checkpointing fragment
            snapshotFragments[node] = new TraceFragment(
                    this.checkpointDuration,
                    this.workload.getMaxCpuDemand(node),
                    this.workload.getMaxGpuDemand(node),
                    this.workload.getMaxGpuMemoryDemand());
        }

        // Add delay for bookkeeping
        this.workload.checkpointDelay += this.checkpointDuration;

        this.makingSnapshot = true;
        this.startFragment(snapshotFragments);

        // Update the index and start the checkpointing fragment
        // TODO: see if this is still needed
        this.invalidate();
    }

    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////
    // FlowGraph Related functionality
    ////////////////////////////////////////////////////////////////////////////////////////////////////////////////////

    /**
     * Handle updates in supply from a Virtual Machine
     *
     * @param supplierEdge edge to the VM of the node
     * @param newSupply The new demand that needs to be sent to the VM
     */
    @Override
    public void handleIncomingSupply(FlowEdge supplierEdge, double newSupply) {
        int node = supplierEdge.getSupplierIndex();
        ResourceType suppliedResourceType = ResourceType.CPU;
        if (this.resourcesSupplied[node][suppliedResourceType.ordinal()] == newSupply) {
            return;
        }

        this.resourcesSupplied[node][suppliedResourceType.ordinal()] = newSupply;

        // TODO: Change this to just update deadline
        this.invalidate();
    }

    /**
     * Handle updates in supply from a Virtual Machine
     *
     * @param supplierEdge edge to the VM of the node
     * @param newSupply The new demand that needs to be sent to the VM
     */
    @Override
    public void handleIncomingSupply(FlowEdge supplierEdge, double newSupply, ResourceType resourceType) {

        // for cases where equal share or fixed share is used and the resource is provided despite not being used
        if (!this.usesResourceType(resourceType)) {
            return;
        }
        int node = supplierEdge.getSupplierIndex();
        if (this.resourcesSupplied[node][resourceType.ordinal()] == newSupply) {
            return;
        }

        this.resourcesSupplied[node][resourceType.ordinal()] = newSupply;

        long now = this.clock.millis();
        long passedTime = getPassedTime(now);
        this.startOfFragment = now;

        this.updateRemainingWork(passedTime);
        this.updateRemainingTime();

        long next_deadline = this.getNextUpdateTime(now);

        // Remove stage from the timer queue
        this.setDeadline(next_deadline);
        this.engine.scheduleDelayedInContext(this);
    }

    /**
     * Determine whether the given resource type is used by this workload's fragments.
     */
    private boolean usesResourceType(ResourceType resourceType) {
        for (int ordinal : this.usedResourceTypesOrdinals) {
            if (ordinal == resourceType.ordinal()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Push a new CPU demand to a Virtual Machine
     * This function does not specify the type of resources demanded and thus defaults to CPU
     * TODO: Maybe delete this function because it creates confusion. It also does not have better performance
     *
     * @param supplierEdge edge to the VM of the node
     * @param newDemand The new demand that needs to be sent to the VM
     */
    @Override
    public void pushOutgoingDemand(FlowEdge supplierEdge, double newDemand) {
        int node = supplierEdge.getSupplierIndex();
        ResourceType demandedResourceType = ResourceType.CPU;
        if (this.resourcesDemand[node][demandedResourceType.ordinal()] == newDemand) {
            return;
        }

        this.resourcesDemand[node][demandedResourceType.ordinal()] = newDemand;
        this.machineResourceEdges[node][demandedResourceType.ordinal()].pushDemand(newDemand);
    }

    /**
     * Push a new demand to a Virtual Machine
     *
     * @param supplierEdge edge to the VM of the node
     * @param newDemand The new demand that needs to be sent to the VM
     */
    @Override
    public void pushOutgoingDemand(FlowEdge supplierEdge, double newDemand, ResourceType resourceType) {
        int node = supplierEdge.getSupplierIndex();
        if (this.resourcesDemand[node][resourceType.ordinal()] == newDemand) {
            return;
        }

        this.resourcesDemand[node][resourceType.ordinal()] = newDemand;
        this.machineResourceEdges[node][resourceType.ordinal()].pushDemand(newDemand, false, resourceType);
    }

    /**
     * Add a connection to a Virtual Machine
     *
     * @param supplierEdge edge to the VM of the node given by its supplier index
     */
    @Override
    public void addSupplierEdge(FlowEdge supplierEdge) {
        int node = supplierEdge.getSupplierIndex();
        this.machineResourceEdges[node][supplierEdge.getResourceType().ordinal()] = supplierEdge;
    }

    /**
     * Handle the removal of a connection by a Virtual Machine. Without its virtual machine a node can not run, so the
     * workload stops.
     *
     * @param supplierEdge edge to the VM of the node given by its supplier index
     */
    @Override
    public void removeSupplierEdge(FlowEdge supplierEdge) {
        FlowEdge[] edges = this.machineResourceEdges[supplierEdge.getSupplierIndex()];
        int ordinal = supplierEdge.getResourceType().ordinal();
        if (edges[ordinal] != supplierEdge) {
            return;
        }

        // The edge is already closed, so stopping must not close it again
        edges[ordinal] = null;
        this.stopWorkload();
    }

    /**
     * Get all connected edges to this workload
     *
     * @return The edges to the virtual machines of all nodes, as consuming edges.
     */
    @Override
    public Map<FlowEdge.NodeType, List<FlowEdge>> getConnectedEdges() {
        List<FlowEdge> edges = new ArrayList<>();
        for (FlowEdge[] nodeEdges : this.machineResourceEdges) {
            for (FlowEdge edge : nodeEdges) {
                if (edge != null) {
                    edges.add(edge);
                }
            }
        }
        return Map.of(FlowEdge.NodeType.CONSUMING, edges);
    }

    /**
     * Get the indices at which the given array is {@code true}.
     *
     * @param flags An array indexed by {@link ResourceType#ordinal()}.
     * @return The ordinals for which {@code flags} is {@code true}.
     */
    private static int[] trueIndices(boolean[] flags) {
        int count = 0;
        for (boolean flag : flags) {
            if (flag) {
                count++;
            }
        }

        int[] indices = new int[count];
        int idx = 0;
        for (int i = 0; i < flags.length; i++) {
            if (flags[i]) {
                indices[idx++] = i;
            }
        }
        return indices;
    }
}
