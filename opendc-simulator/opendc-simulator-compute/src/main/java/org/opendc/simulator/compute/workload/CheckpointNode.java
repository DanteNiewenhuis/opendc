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

import java.util.List;
import java.util.Map;
import org.jetbrains.annotations.NotNull;
import org.opendc.simulator.flow.engine.FlowEngine;
import org.opendc.simulator.flow.graph.FlowEdge;
import org.opendc.simulator.flow.graph.FlowNode;

/**
 * An interval based model that periodically triggers a {@link VirtualCluster} to make a snapshot, using the checkpoint
 * settings of its chain.
 */
public class CheckpointNode extends FlowNode {
    private VirtualCluster cluster;
    private long checkpointInterval;
    private final long checkpointDuration;
    private final double checkpointIntervalScaling;

    private long startOfInterval;

    public CheckpointNode(FlowEngine engine, @NotNull VirtualCluster cluster) {
        super(engine);

        ChainWorkload workload = cluster.getSnapshot();
        this.checkpointInterval = workload.checkpointInterval();
        this.checkpointDuration = workload.checkpointDuration();
        this.checkpointIntervalScaling = workload.checkpointIntervalScaling();
        this.cluster = cluster;

        this.startOfInterval = this.clock.millis();
    }

    @Override
    public long onUpdate(long now) {
        if (this.cluster == null) {
            return Long.MAX_VALUE;
        }

        long passedTime = now - startOfInterval;
        long remainingTime = this.checkpointInterval - passedTime;

        // Interval not completed
        if (remainingTime > 0) {
            return now + remainingTime;
        }

        cluster.makeSnapshot(now);

        // start new fragment
        this.startOfInterval = now;

        // Scale the interval time between checkpoints based on the provided scaling
        this.checkpointInterval = (long) (this.checkpointInterval * this.checkpointIntervalScaling);

        return now + this.checkpointInterval + this.checkpointDuration;
    }

    public void start() {
        this.invalidate();
    }

    public void close() {
        this.closeNode();

        this.cluster = null;
    }

    @Override
    public Map<FlowEdge.NodeType, List<FlowEdge>> getConnectedEdges() {
        return Map.of();
    }
}
