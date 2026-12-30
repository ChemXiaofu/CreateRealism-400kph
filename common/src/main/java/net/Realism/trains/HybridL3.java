package net.Realism.trains;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * ETCS Hybrid Level 3 (virtual sub-sections inside a train-occupied block).
 * <p>
 * Hybrid L3 keeps the fixed-block signal skeleton, so signals still close, still protect
 * junctions and still define the block boundaries. Only when the scan reaches a signal whose
 * block is occupied <em>solely</em> by another train does the scan keep going past that signal:
 * the first blocking block is split into virtual sub-sections of a fixed length anchored at
 * the block entry signal, and the end of authority becomes the start of the first virtual
 * sub-section occupied by the preceding train:
 * <pre>
 *   signal      VSS         VSS         VSS
 *     |----|----|----|----|----|----|----|----|
 *              tail of the preceding train
 *     ^ EoA = start of the virtual sub-section holding its tail
 * </pre>
 * If the preceding train is not on our path (for example it is beyond a diverging junction)
 * the scan reaches the next signal without finding it and falls back to the entry signal as
 * the stop target - the same behaviour as fixed block. There is no extra safety margin: the
 * virtual sub-section boundary itself is the stand-off, as in the real Hybrid L3 concept.
 */
public final class HybridL3 {
    private HybridL3() {}

    /**
     * Snapshot of every other train's carriage end points, indexed by the edge they sit on.
     * Positions are stored in that edge's own coordinate system; the scout mirrors them when
     * the point sits on the reverse directional edge.
     */
    private static final class Presence {
        private final Map<TrackEdge, List<Double>> points = new HashMap<>();

        Presence(Train self) {
            if (self == null || self.graph == null) return;
            for (Train other : Create.RAILWAYS.trains.values()) {
                if (other == null || other == self || other.graph != self.graph) continue;
                if (other.carriages == null) continue;
                for (Carriage carriage : other.carriages) {
                    if (carriage == null) continue;
                    addPoint(carriage.getLeadingPoint());
                    addPoint(carriage.getTrailingPoint());
                }
            }
        }

        private void addPoint(TravellingPoint point) {
            if (point == null || point.edge == null) return;
            double length = point.edge.getLength();
            if (!(length > 0)) return;
            double p = Math.max(0.0, Math.min(length, point.position));
            points.computeIfAbsent(point.edge, k -> new ArrayList<>(4)).add(p);
        }

        List<Double> onEdge(TrackEdge edge) {
            return edge == null ? null : points.get(edge);
        }
    }

    /**
     * Travelling point used by the ETCS Hybrid L3 scan. Until the listener starts a refinement
     * it behaves exactly like a plain {@link TravellingPoint}. Once refining, it stops the
     * travel at the nearest other train on the path (or when the listener stops it at the next
     * signal); the caller then derives the refined stop target from the anchor signal and the
     * virtual sub-section length.
     */
    public static final class Scout extends TravellingPoint {
        private final Presence presence;
        private final double vss;
        /** True once the scan passed a purely train-occupied signal and looks for that train. */
        private boolean refining;
        /** True when the next signal was reached before any train: fall back to the signal. */
        private boolean lost;
        private double anchorDistance = Double.NaN;
        private boolean blockedByTrain;
        private double nearestTrainDistance = Double.NaN;

        public Scout(Train self, double vss) {
            this.presence = new Presence(self);
            this.vss = vss;
        }

        /** Called by the scan listener at the first signal occupied only by another train. */
        public void beginRefining(double signalDistance) {
            if (!refining) {
                refining = true;
                anchorDistance = signalDistance;
            }
        }

        /** Called by the scan listener when the next signal is reached before any train. */
        public void markLost() {
            lost = true;
        }

        /** Still looking for the blocking train beyond the anchor signal. */
        public boolean isRefining() {
            return refining && !lost && !blockedByTrain;
        }

        /** True once a refinement was started (even if it fell back to the anchor signal). */
        public boolean hasAnchor() {
            return refining;
        }

        /**
         * Stop target distance from the scan start: the start of the first virtual sub-section
         * occupied by the preceding train, or the anchor signal itself when no train was found
         * or the train's tail lies within the first sub-section (or behind the signal).
         */
        public double stopDistanceFromStart() {
            double anchor = Double.isNaN(anchorDistance) ? 0.0 : Math.max(0.0, anchorDistance);
            if (!blockedByTrain || !(vss > 0.0)) return anchor;
            double inside = nearestTrainDistance - anchor;
            if (!(inside > 0.0)) return anchor;
            double sections = Math.floor(inside / vss);
            return anchor + sections * vss;
        }

        @Override
        protected Double edgeTraversedFrom(TrackGraph graph, boolean forward,
                                           IEdgePointListener edgePointListener, ITurnListener turnListener,
                                           double prevPos, double totalDistance) {
            Double signalStop = super.edgeTraversedFrom(graph, forward, edgePointListener, turnListener,
                    prevPos, totalDistance);
            if (signalStop != null) return signalStop;
            if (!isRefining() || edge == null) return null;
            Obstacle obstacle = findObstacle(graph, forward, prevPos, totalDistance);
            if (obstacle == null) return null;
            blockedByTrain = true;
            nearestTrainDistance = obstacle.distanceFromStart;
            return obstacle.edgePosition;
        }

        /** Stop coordinate on the current edge and the matching distance from the scan start. */
        private record Obstacle(double edgePosition, double distanceFromStart) {}

        /**
         * Nearest point of another train inside the portion of the current edge traversed by
         * this step, ignoring anything at or before the anchor signal. Returns null when the
         * traversed portion holds no such point.
         */
        private Obstacle findObstacle(TrackGraph graph, boolean forward, double prevPos, double totalDistance) {
            double length = edge.getLength();
            if (!(length > 0)) return null;
            double from = forward ? prevPos : position;
            double to = forward ? position : prevPos;
            double lo = Math.max(0.0, Math.min(from, to));
            double hi = Math.min(length, Math.max(from, to));
            if (hi < lo) return null;

            TrackEdge reverse = reverseEdge(graph);
            double[] best = { forward ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY };
            search(best, presence.onEdge(edge), forward, 0.0, lo, hi, totalDistance, length);
            search(best, presence.onEdge(reverse), forward, length, lo, hi, totalDistance, length);
            double coord = best[0];
            if (forward ? coord == Double.POSITIVE_INFINITY : coord == Double.NEGATIVE_INFINITY) return null;
            if (forward ? coord > to : coord < from) return null;
            double distanceFromStart = forward ? totalDistance + coord : totalDistance + (length - coord);
            return new Obstacle(Math.max(lo, Math.min(hi, coord)), Math.max(0.0, distanceFromStart));
        }

        /**
         * Folds one edge's stored point coordinates into the nearest obstacle coordinate inside
         * the traversed segment [lo, hi]. A non-zero {@code mirror} means the points live on
         * the reverse edge and are mirrored into this edge's coordinate system as
         * {@code mirror - p}. Points whose distance from the scan start lies at or behind the
         * anchor signal (already passed) are ignored.
         */
        private void search(double[] best, List<Double> coords, boolean forward, double mirror,
                            double lo, double hi, double totalDistance, double length) {
            if (coords == null) return;
            for (double raw : coords) {
                double c = mirror > 0 ? mirror - raw : raw;
                if (c < lo - 1e-9 || c > hi + 1e-9) continue;
                double distanceFromStart = forward ? totalDistance + c : totalDistance + (length - c);
                if (distanceFromStart < anchorDistance - 1e-7) continue;
                if (forward) {
                    if (c < best[0]) best[0] = c;
                } else {
                    if (c > best[0]) best[0] = c;
                }
            }
        }

        private TrackEdge reverseEdge(TrackGraph graph) {
            if (graph == null || node1 == null || node2 == null) return null;
            Map<TrackNode, TrackEdge> from = graph.getConnectionsFrom(node2);
            if (from == null) return null;
            TrackEdge reverse = from.get(node1);
            return reverse == edge ? null : reverse;
        }
    }
}
