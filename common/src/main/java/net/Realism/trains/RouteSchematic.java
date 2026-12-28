package net.Realism.trains;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.signal.SignalBlock.SignalType;
import com.simibubi.create.content.trains.signal.SignalBlockEntity.SignalState;
import com.simibubi.create.content.trains.signal.SignalBoundary;
import com.simibubi.create.content.trains.signal.TrackEdgePoint;
import com.simibubi.create.content.trains.station.GlobalStation;
import net.createmod.catnip.data.Couple;
import net.createmod.catnip.data.Pair;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Track schematic shown under the CBTC DMI when the driver enables it in the CBTC menu.
 * <p>
 * It walks the planned route (or the default straight steering when no destination is set)
 * for {@link #RANGE_M} metres ahead and collects, entirely server-side:
 * <ul>
 *   <li>every signal position with its current aspect and whether it is a brass (cross) signal;</li>
 *   <li>junctions within range: whether the planned route diverges there and to which side the
 *       branch leaves the route;</li>
 *   <li>the nearest {@value #MAX_TRAINS} preceding trains within range, as carriage spans
 *       (distance from our front to each carriage's two ends) so they can be drawn in their
 *       actual position and length inside the section;</li>
 *   <li>the moving-block guard point before the nearest preceding train (red inverted triangle).</li>
 * </ul>
 * Distances are measured along the route from our leading end (or trailing end when driving
 * backwards) and capped at {@link #RANGE_M}. No numeric distances are shown on the DMI.
 */
public class RouteSchematic {
    public static final double RANGE_M = 400.0;
    public static final int MAX_SIGNALS = 12;
    public static final int MAX_FORKS = 3;
    public static final int MAX_TRAINS = 2;
    public static final int MAX_CARS_PER_TRAIN = 16;

    public static final int COLOR_GREEN = 0;
    public static final int COLOR_RED = 1;
    public static final int COLOR_YELLOW = 2;

    /** Angle above which an outgoing edge is treated as a diverging branch, not straight-through. */
    private static final double DIVERGE_ANGLE_DEG = 10.0;
    private static final Vec3 UP = new Vec3(0, 1, 0);

    public static class SignalMark {
        public final double distance;
        public final int color;
        public final boolean cross;

        public SignalMark(double distance, int color, boolean cross) {
            this.distance = distance;
            this.color = color;
            this.cross = cross;
        }
    }

    public static class ForkMark {
        public final double distance;
        /** true = branch leaves to the upper lane (left turn relative to travel). */
        public final boolean up;
        /** true = the planned route itself diverges onto this branch; false = route goes straight. */
        public final boolean active;

        public ForkMark(double distance, boolean up, boolean active) {
            this.distance = distance;
            this.up = up;
            this.active = active;
        }
    }

    public static class CarSpan {
        public final double start;
        public final double end;

        public CarSpan(double start, double end) {
            this.start = start;
            this.end = end;
        }
    }

    public static class TrainMark {
        public final List<CarSpan> spans;
        public final double nearest;

        public TrainMark(List<CarSpan> spans, double nearest) {
            this.spans = spans;
            this.nearest = nearest;
        }
    }

    public List<SignalMark> signals = new ArrayList<>();
    public List<ForkMark> forks = new ArrayList<>();
    public List<TrainMark> trains = new ArrayList<>();
    /** Moving-block guard point distance; NaN when there is no train ahead or not in moving block. */
    public double guardDistance = Double.NaN;
    /**
     * Safe-stop target distance reported by the ATP scan (guard point before a preceding train in
     * moving block, a red signal, the destination station or the end of the track — whichever is
     * closest). NaN when there is no stop target within {@link #RANGE_M}. Drawn as the safe-stop
     * light band on the schematic.
     */
    public double stopDistance = Double.NaN;
    public boolean valid = false;

    private RouteSchematic() {}

    public static RouteSchematic empty() {
        return new RouteSchematic();
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeBoolean(valid);
        buf.writeFloat((float) guardDistance);
        buf.writeFloat((float) stopDistance);
        buf.writeInt(signals.size());
        for (SignalMark s : signals) {
            buf.writeFloat((float) s.distance);
            buf.writeByte((s.color & 3) | (s.cross ? 4 : 0));
        }
        buf.writeInt(forks.size());
        for (ForkMark f : forks) {
            buf.writeFloat((float) f.distance);
            buf.writeByte((f.up ? 1 : 0) | (f.active ? 2 : 0));
        }
        buf.writeInt(trains.size());
        for (TrainMark t : trains) {
            buf.writeInt(t.spans.size());
            for (CarSpan c : t.spans) {
                buf.writeFloat((float) c.start);
                buf.writeFloat((float) c.end);
            }
        }
    }

    public static RouteSchematic read(FriendlyByteBuf buf) {
        RouteSchematic out = new RouteSchematic();
        out.valid = buf.readBoolean();
        out.guardDistance = buf.readFloat();
        out.stopDistance = buf.readFloat();
        int signalCount = Math.max(0, Math.min(MAX_SIGNALS, buf.readInt()));
        for (int i = 0; i < signalCount; i++) {
            float distance = buf.readFloat();
            int flags = buf.readByte() & 0xFF;
            out.signals.add(new SignalMark(distance, flags & 3, (flags & 4) != 0));
        }
        int forkCount = Math.max(0, Math.min(MAX_FORKS, buf.readInt()));
        for (int i = 0; i < forkCount; i++) {
            float distance = buf.readFloat();
            int flags = buf.readByte() & 0xFF;
            out.forks.add(new ForkMark(distance, (flags & 1) != 0, (flags & 2) != 0));
        }
        int trainCount = Math.max(0, Math.min(MAX_TRAINS, buf.readInt()));
        for (int i = 0; i < trainCount; i++) {
            int carCount = Math.max(0, Math.min(MAX_CARS_PER_TRAIN, buf.readInt()));
            List<CarSpan> spans = new ArrayList<>();
            double nearest = Double.POSITIVE_INFINITY;
            for (int j = 0; j < carCount; j++) {
                float start = buf.readFloat();
                float end = buf.readFloat();
                spans.add(new CarSpan(start, end));
                nearest = Math.min(nearest, start);
            }
            out.trains.add(new TrainMark(spans, nearest));
        }
        return out;
    }

    // ------------------------------------------------------------------ server-side builder

    private static final class PointRef {
        final double offset;
        final double sign;

        PointRef(double offset, double sign) {
            this.offset = offset;
            this.sign = sign;
        }

        double distanceOf(double position) {
            return offset + sign * position;
        }
    }

    /** TravellingPoint that remembers how each traversed edge maps to distance along the route. */
    private static final class Walker extends TravellingPoint {
        final Map<TrackEdge, PointRef> refs = new IdentityHashMap<>();
        double lastEndDistance = -1.0;

        @Override
        protected Double edgeTraversedFrom(TrackGraph graph, boolean forward,
                                           IEdgePointListener edgePointListener, ITurnListener turnListener,
                                           double prevPos, double totalDistance) {
            Double stop = super.edgeTraversedFrom(graph, forward, edgePointListener, turnListener,
                    prevPos, totalDistance);
            if (edge == null) return stop;
            double length = edge.getLength();
            double base = totalDistance;
            // Distance of a point stored on this edge at coordinate p: base + p (forward travel)
            // or base + (length - p) (backward travel). The reverse directional edge stores
            // coordinate length - p, which flips the sign and offset accordingly.
            refs.putIfAbsent(edge, forward ? new PointRef(base, 1.0)
                    : new PointRef(base + length, -1.0));
            try {
                TrackEdge reverse = graph.getConnectionsFrom(node2).get(node1);
                if (reverse != null && reverse != edge) {
                    refs.putIfAbsent(reverse, forward ? new PointRef(base + length, -1.0)
                            : new PointRef(base, 1.0));
                }
            } catch (Throwable ignored) {
            }
            lastEndDistance = base + length;
            return stop;
        }
    }

    public static RouteSchematic build(Train train, RouteGuidance guidance, boolean backward,
                                       boolean movingBlock, double atpStopDistance) {
        RouteSchematic result = new RouteSchematic();
        result.valid = true;
        if (Double.isFinite(atpStopDistance) && atpStopDistance >= 0.0 && atpStopDistance <= RANGE_M) {
            result.stopDistance = atpStopDistance;
        }
        if (train == null || train.graph == null || train.carriages == null || train.carriages.isEmpty()) {
            return result;
        }
        try {
            Walker walker = new Walker();
            TravellingPoint startPoint;
            double travelDistance = RANGE_M;
            if (backward) {
                startPoint = train.carriages.get(train.carriages.size() - 1).getTrailingPoint();
                travelDistance = -RANGE_M;
            } else {
                startPoint = train.carriages.get(0).getLeadingPoint();
            }
            if (startPoint == null || startPoint.edge == null || startPoint.node1 == null
                    || startPoint.node2 == null) {
                return result;
            }
            walker.node1 = startPoint.node1;
            walker.node2 = startPoint.node2;
            walker.edge = startPoint.edge;
            walker.position = startPoint.position;

            TravellingPoint.SteerDirection steerDirection = train.manualSteer != null
                    ? train.manualSteer : TravellingPoint.SteerDirection.NONE;
            TravellingPoint.ITrackSelector fallback = walker.steer(steerDirection, UP);
            TravellingPoint.ITrackSelector baseSelector = guidance != null && !guidance.path.isEmpty()
                    ? SignalFinder.followPath(guidance.path, fallback) : fallback;
            List<ForkMark> rawForks = new ArrayList<>();
            TravellingPoint.ITrackSelector selector = forkRecordingSelector(baseSelector, walker, rawForks);

            UUID destinationId = guidance != null ? guidance.resolvedStationId : null;
            walker.travel(train.graph, travelDistance, selector, (distance, couple) -> {
                TrackEdgePoint point = couple.getFirst();
                if (distance < 0 || distance > RANGE_M) return false;
                Couple<TrackNode> nodes = couple.getSecond();
                if (destinationId != null && point instanceof GlobalStation station
                        && station.id != null && station.id.equals(destinationId)
                        && station.canApproachFrom(nodes.getSecond())) {
                    return true;
                }
                if (!(point instanceof SignalBoundary signal)) return false;
                if (train.speed > 0.2 && distance < 5.0) return false;
                if (result.signals.size() >= MAX_SIGNALS) return false;
                try {
                    TrackNode approachNode = nodes.getSecond();
                    boolean primary = signal.isPrimary(approachNode);
                    SignalState state = signal.cachedStates.get(primary);
                    int color = state == SignalState.GREEN ? COLOR_GREEN
                            : state == SignalState.YELLOW ? COLOR_YELLOW : COLOR_RED;
                    boolean cross = signal.types.get(primary) == SignalType.CROSS_SIGNAL;
                    result.signals.add(new SignalMark(distance, color, cross));
                } catch (Throwable ignored) {
                }
                return false;
            });

            result.signals.sort(Comparator.comparingDouble(s -> s.distance));

            // Junctions: sort, deduplicate and cap.
            rawForks.sort(Comparator.comparingDouble(f -> f.distance));
            for (ForkMark f : rawForks) {
                if (result.forks.size() >= MAX_FORKS) break;
                if (f.distance < 1.0 || f.distance > RANGE_M) continue;
                if (!result.forks.isEmpty()
                        && f.distance - result.forks.get(result.forks.size() - 1).distance < 2.0) {
                    continue;
                }
                result.forks.add(f);
            }

            // Preceding trains on the same graph, projected onto the walked path.
            List<TrainMark> found = new ArrayList<>();
            double nearestEnd = Double.POSITIVE_INFINITY;
            if (Create.RAILWAYS != null && Create.RAILWAYS.trains != null) {
                for (Train other : Create.RAILWAYS.trains.values()) {
                    if (other == null || other == train || other.graph != train.graph
                            || other.carriages == null) {
                        continue;
                    }
                    List<CarSpan> spans = new ArrayList<>();
                    double trainNearest = Double.POSITIVE_INFINITY;
                    for (Carriage carriage : other.carriages) {
                        if (carriage == null || spans.size() >= MAX_CARS_PER_TRAIN) continue;
                        double lead = pointDistance(carriage.getLeadingPoint(), walker.refs);
                        double trail = pointDistance(carriage.getTrailingPoint(), walker.refs);
                        if (Double.isNaN(lead) || Double.isNaN(trail)) continue;
                        double s = Math.max(0.0, Math.min(lead, trail));
                        double e = Math.min(RANGE_M, Math.max(lead, trail));
                        if (e <= 0.0 || s >= RANGE_M || e - s < 0.05) continue;
                        spans.add(new CarSpan(s, e));
                        trainNearest = Math.min(trainNearest, s);
                    }
                    if (!spans.isEmpty()) {
                        spans.sort(Comparator.comparingDouble(c -> c.start));
                        found.add(new TrainMark(spans, trainNearest));
                        nearestEnd = Math.min(nearestEnd, trainNearest);
                    }
                }
            }
            found.sort(Comparator.comparingDouble(t -> t.nearest));
            for (int i = 0; i < Math.min(MAX_TRAINS, found.size()); i++) {
                result.trains.add(found.get(i));
            }
            if (movingBlock && Double.isFinite(nearestEnd) && nearestEnd <= RANGE_M) {
                double guard = nearestEnd - MovingBlock.marginFor(train);
                if (guard < 0.0) guard = 0.0;
                if (guard <= RANGE_M) result.guardDistance = guard;
            }
        } catch (Throwable ignored) {
            // Keep whatever was collected so far.
        }
        return result;
    }

    private static double pointDistance(TravellingPoint point, Map<TrackEdge, PointRef> refs) {
        if (point == null || point.edge == null) return Double.NaN;
        PointRef ref = refs.get(point.edge);
        if (ref == null) return Double.NaN;
        return ref.distanceOf(point.position);
    }

    private static TravellingPoint.ITrackSelector forkRecordingSelector(TravellingPoint.ITrackSelector delegate,
                                                                        Walker walker, List<ForkMark> out) {
        return (graph, pair) -> {
            Map.Entry<TrackNode, TrackEdge> chosen = delegate.apply(graph, pair);
            try {
                List<Map.Entry<TrackNode, TrackEdge>> options = pair.getSecond();
                if (chosen != null && options != null && options.size() > 1 && walker.edge != null) {
                    double distance = walker.lastEndDistance;
                    if (distance >= 0.0 && distance <= RANGE_M) {
                        boolean forward = Boolean.TRUE.equals(pair.getFirst());
                        TrackNode prev = forward ? walker.node1 : walker.node2;
                        TrackNode at = forward ? walker.node2 : walker.node1;
                        TrackEdge incoming = walker.edge;
                        double[] chosenTurn = turnInfo(incoming, prev, at, chosen.getValue(), chosen.getKey());
                        boolean chosenDiverges = chosenTurn != null && chosenTurn[0] >= DIVERGE_ANGLE_DEG;
                        if (chosenDiverges) {
                            boolean up = !(chosenTurn[1] > 0.0);
                            out.add(new ForkMark(distance, up, true));
                        } else {
                            double[] bestAlt = null;
                            for (Map.Entry<TrackNode, TrackEdge> option : options) {
                                if (option == chosen || option.getValue() == chosen.getValue()) continue;
                                double[] turn = turnInfo(incoming, prev, at, option.getValue(), option.getKey());
                                if (turn == null || turn[0] < DIVERGE_ANGLE_DEG) continue;
                                if (bestAlt == null || turn[0] > bestAlt[0]) bestAlt = turn;
                            }
                            if (bestAlt != null) {
                                boolean up = !(bestAlt[1] > 0.0);
                                out.add(new ForkMark(distance, up, false));
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return chosen;
        };
    }

    /** Returns {angleDeg, sideSign} where sideSign < 0 is LEFT (drawn upward), > 0 is RIGHT. */
    private static double[] turnInfo(TrackEdge incoming, TrackNode prev, TrackNode at,
                                     TrackEdge out, TrackNode next) {
        try {
            Vec3 inVec = orientedIncoming(incoming, prev, at);
            Vec3 outVec = orientedOutgoing(out, at, next);
            if (inVec.lengthSqr() < 1e-6 || outVec.lengthSqr() < 1e-6) return null;
            inVec = inVec.normalize();
            outVec = outVec.normalize();
            double dot = Math.max(-1.0, Math.min(1.0, inVec.dot(outVec)));
            double angle = Math.acos(dot) * 180.0 / Math.PI;
            double side = inVec.cross(UP).dot(outVec);
            return new double[]{angle, side};
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Vec3 orientedIncoming(TrackEdge edge, TrackNode from, TrackNode to) {
        if (edge.node1 == from && edge.node2 == to) return edge.getDirection(false);
        if (edge.node2 == from && edge.node1 == to) return edge.getDirection(true).scale(-1);
        try {
            Vec3 a = from.getLocation().getLocation();
            Vec3 b = to.getLocation().getLocation();
            return b.subtract(a);
        } catch (Throwable ignored) {
            return edge.getDirection(true);
        }
    }

    private static Vec3 orientedOutgoing(TrackEdge edge, TrackNode from, TrackNode to) {
        if (edge.node1 == from && edge.node2 == to) return edge.getDirection(true);
        if (edge.node2 == from && edge.node1 == to) return edge.getDirection(false).scale(-1);
        try {
            Vec3 a = from.getLocation().getLocation();
            Vec3 b = to.getLocation().getLocation();
            return b.subtract(a);
        } catch (Throwable ignored) {
            return edge.getDirection(true);
        }
    }
}
