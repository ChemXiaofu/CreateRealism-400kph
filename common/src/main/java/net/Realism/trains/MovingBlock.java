package net.Realism.trains;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import net.Realism.Interfaces.ITrainInterface;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Moving-block (移动闭塞) support for the CBTC scan.
 * <p>
 * A {@link Scout} is a {@link TravellingPoint} that walks the scanned path exactly like the
 * plain ETCS scan, but stops the travel one safety margin before the nearest other train on
 * that path. The caller then uses the travelled distance as the stop target, so the braking
 * curve closes to zero at the guard point instead of at a fixed block boundary.
 * <p>
 * The margin is at least two carriage lengths of the driving train (measured from the train's
 * own total along-track length per carriage). If that cannot be measured, the fixed fallback
 * carriage length is used. A manual value configured in the CBTC settings menu can only raise
 * the margin, never lower it below the two-carriage minimum.
 */
public final class MovingBlock {
    private MovingBlock() {}

    /** Fallback guard distance (a typical carriage length) when nothing can be measured. */
    public static final double FALLBACK_MARGIN_M = 25.0;
    /** Automatic safety margin, in carriage lengths. Also the hard lower bound for manual values. */
    public static final double MIN_MARGIN_FACTOR = 2.0;
    /** Manual margin limits, in metres. Zero means "automatic". */
    public static final double MAX_MARGIN_M = 200.0;

    /**
     * Automatic safety margin in metres: {@link #MIN_MARGIN_FACTOR} carriage lengths on top of
     * the measured carriage length (or the fallback length when unreadable).
     */
    public static double autoMargin(Train train) {
        return Math.min(MAX_MARGIN_M, carriageLength(train) * MIN_MARGIN_FACTOR);
    }

    /** Hard minimum margin (metres) that neither automatic nor manual values may go below. */
    public static double minimumMargin(Train train) {
        return autoMargin(train);
    }

    /**
     * Effective safety margin for the given train in metres: at least two carriage lengths;
     * a manually configured value only applies when it is larger than that minimum.
     */
    public static double marginFor(Train train) {
        double minimum = autoMargin(train);
        TrainSettings settings = train instanceof ITrainInterface rtrain ? rtrain.realism$getSettings() : null;
        double configured = settings != null && settings.cbtcMarginM > 0 ? settings.cbtcMarginM : minimum;
        return Math.max(minimum, Math.min(MAX_MARGIN_M, configured));
    }

    /** Smallest per-carriage length accepted as real geometry; anything shorter is bogus. */
    private static final double MIN_CARRIAGE_LENGTH_M = 2.0;

    /**
     * Measured carriage length in metres, used as the unit of the safety margin.
     * <p>
     * Uses the train's total along-track length divided by its carriage count. Create computes
     * that total from the bogey layout (bogey spacings plus the couplings between carriages), so
     * it is the real carriage pitch and works for any bogey arrangement without depending on
     * how the first carriage's leading/trailing travelling points happen to relate to each other.
     * Falls back to {@link #FALLBACK_MARGIN_M} when the geometry is unavailable or implausibly
     * short.
     */
    public static double carriageLength(Train train) {
        if (train == null || train.carriages == null || train.carriages.isEmpty() || train.graph == null) {
            return FALLBACK_MARGIN_M;
        }
        try {
            int count = train.carriages.size();
            double total = train.getTotalLength();
            if (count > 0 && total > 0) {
                double perCarriage = total / count;
                if (perCarriage > MIN_CARRIAGE_LENGTH_M) {
                    return perCarriage;
                }
            }
        } catch (RuntimeException e) {
            // fall through to the fallback length
        }
        return FALLBACK_MARGIN_M;
    }

    /**
     * Snapshot of every other train's carriage end points, indexed by the edge they sit on.
     * Positions are stored in that edge's own coordinate system; the scout mirrors them when
     * the point sits on the reverse directional edge.
     */
    private static final class Presence {
        private final Map<TrackEdge, List<Double>> points = new HashMap<>();
        private final double margin;

        Presence(Train self, double margin) {
            this.margin = margin;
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

        double margin() {
            return margin;
        }
    }

    /**
     * Travelling point used by the moving-block CBTC scan. It behaves like the plain point
     * until an obstacle is reached, where it stops the travel at the guard point.
     */
    public static final class Scout extends TravellingPoint {
        private final Presence presence;
        private boolean blockedByTrain;
        /** Guard distance measured from the scan start; NaN until another train is met. */
        private double guardDistance = Double.NaN;
        /** Distance from the scan start to the nearest point of the other train (obstacle). */
        private double nearestDistance = Double.NaN;

        public Scout(Train self) {
            this.presence = new Presence(self, marginFor(self));
        }

        /**
         * Distance from the scan start (our leading end) to the moving-block guard point, or NaN
         * when no other train lies on the scanned path. Unlike the edge coordinate returned by
         * {@link #travel}, this is exact even when the guard point falls on an edge before the
         * one the obstacle was found on.
         */
        public double guardDistance() {
            return guardDistance;
        }

        /** Distance from the scan start to the nearest point of the other train; NaN if none. */
        public double nearestDistance() {
            return nearestDistance;
        }

        /** True when the travel was stopped by another train's guard point. */
        public boolean blockedByTrain() {
            return blockedByTrain;
        }

        @Override
        protected Double edgeTraversedFrom(TrackGraph graph, boolean forward,
                                           IEdgePointListener edgePointListener, ITurnListener turnListener,
                                           double prevPos, double totalDistance) {
            Double signalStop = super.edgeTraversedFrom(graph, forward, edgePointListener, turnListener,
                    prevPos, totalDistance);
            if (blockedByTrain || edge == null) return signalStop;
            Obstacle obstacle = findObstacle(graph, forward, prevPos, totalDistance);
            if (obstacle == null) return signalStop;
            // A blocking signal before the guard point stays the stop target; otherwise the train
            // (and its guard point) limits the scan.
            if (signalStop != null && (forward ? signalStop <= obstacle.edgePosition
                    : signalStop >= obstacle.edgePosition)) {
                return signalStop;
            }
            blockedByTrain = true;
            guardDistance = obstacle.distanceFromStart;
            nearestDistance = obstacle.nearestDistance;
            return obstacle.edgePosition;
        }

        /** Stop coordinate on the current edge and the matching distances from the scan start. */
        private record Obstacle(double edgePosition, double distanceFromStart, double nearestDistance) {}

        /**
         * Checks the portion of the current edge traversed by this step for other trains.
         * Returns the stop coordinate on this edge plus the guard's distance from the scan start,
         * or null when nothing blocks the travel.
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
            double margin = presence.margin();
            if (forward) {
                double nearest = Double.POSITIVE_INFINITY;
                nearest = collect(nearest, presence.onEdge(edge), from, true, 0.0);
                nearest = collect(nearest, presence.onEdge(reverse), from, true, length);
                if (nearest == Double.POSITIVE_INFINITY) return null;
                double guard = nearest - margin;
                if (guard > to) return null; // guard point lies beyond this travel step
                // A guard point before the start of this edge (the other train's tail is less
                // than one margin past a track node) lies on an edge already left behind by the
                // scan. Clamp the travel stop to the edge start but keep the true guard distance
                // from the scan start - stopping at the node itself would leave only the tail's
                // offset behind the node as the gap, far less than the safety margin.
                double distanceFromStart = Math.max(0.0, totalDistance + guard);
                double nearestDistance = Math.max(0.0, totalDistance + nearest);
                return new Obstacle(Math.max(lo, Math.min(hi, guard)), distanceFromStart, nearestDistance);
            }
            double nearest = Double.NEGATIVE_INFINITY;
            nearest = collect(nearest, presence.onEdge(edge), to, false, 0.0);
            nearest = collect(nearest, presence.onEdge(reverse), to, false, length);
            if (nearest == Double.NEGATIVE_INFINITY) return null;
            double guard = nearest + margin;
            if (guard < from) return null; // guard point lies beyond this travel step
            double distanceFromStart = Math.max(0.0, totalDistance + (length - guard));
            double nearestDistance = Math.max(0.0, totalDistance + (length - nearest));
            return new Obstacle(Math.max(lo, Math.min(hi, guard)), distanceFromStart, nearestDistance);
        }

        private TrackEdge reverseEdge(TrackGraph graph) {
            if (graph == null || node1 == null || node2 == null) return null;
            Map<TrackNode, TrackEdge> from = graph.getConnectionsFrom(node2);
            if (from == null) return null;
            TrackEdge reverse = from.get(node1);
            return reverse == edge ? null : reverse;
        }

        /**
         * Folds one edge's stored point coordinates into the nearest obstacle coordinate.
         * A non-zero {@code mirror} means the points live on the reverse edge and are mirrored
         * into this edge's coordinate system as {@code mirror - p}.
         */
        private static double collect(double best, List<Double> coords, double limit, boolean forward,
                                      double mirror) {
            if (coords == null) return best;
            for (double raw : coords) {
                double c = mirror > 0 ? mirror - raw : raw;
                if (forward) {
                    if (c < limit || c >= best) continue;
                    best = c;
                } else {
                    if (c > limit || c <= best) continue;
                    best = c;
                }
            }
            return best;
        }
    }
}
