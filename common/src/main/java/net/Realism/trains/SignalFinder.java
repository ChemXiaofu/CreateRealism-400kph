package net.Realism.trains;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.signal.SignalBlock.SignalType;
import com.simibubi.create.content.trains.signal.SignalBoundary;
import com.simibubi.create.content.trains.signal.SignalEdgeGroup;
import com.simibubi.create.content.trains.signal.TrackEdgePoint;
import com.simibubi.create.content.trains.station.GlobalStation;
import net.Realism.compat.TramwaysCompat;
import net.createmod.catnip.data.Couple;
import net.createmod.catnip.data.Pair;
import net.minecraft.world.phys.Vec3;
import org.apache.commons.lang3.mutable.MutableDouble;
import org.apache.commons.lang3.mutable.MutableObject;

import java.util.*;

public class SignalFinder {

    /**
     * Scans ahead of a train for signals, automatically detecting train direction
     *
     * @param train The train to scan ahead of
     * @param maxDistance Maximum distance to scan
     * @return Information about upcoming signals
     */
    public static SignalScanResult scanAheadForSignals(Train train, double maxDistance) {
        // Determine if train is moving backward based on speed direction
        boolean isMovingBackward = train.speed < 0;
        return scanAheadForSignals(train, maxDistance, isMovingBackward);
    }

    /**
     * Scans ahead of a train for signals, assuming straight path at junctions
     *
     * @param train The train to scan ahead of
     * @param maxDistance Maximum distance to scan
     * @param isMovingBackward Whether the train is moving backward
     * @return Information about upcoming signals
     */
    public static SignalScanResult scanAheadForSignals(Train train, double maxDistance, boolean isMovingBackward) {
        return scanAheadForSignals(train, maxDistance, isMovingBackward, null);
    }

    /**
     * Scans ahead along the player's route when a {@link RouteGuidance} is supplied, stopping at the
     * selected destination station. Without guidance this behaves like the straight-path scan.
     */
    public static SignalScanResult scanAheadForSignals(Train train, double maxDistance, boolean isMovingBackward,
                                                       RouteGuidance guidance) {
        return scanAheadForSignals(train, maxDistance, isMovingBackward, guidance, false);
    }

    /**
     * Same scan with an optional moving-block mode (CBTC): blocked signal blocks that are only
     * occupied by other trains no longer stop the scan at the block boundary. Instead a
     * {@link MovingBlock.Scout} stops the travel one safety margin before the nearest other
     * train on the scanned path, so the resulting stop target moves with that train. Manual red
     * signals, conflicting route reservations and cross-signal interlocking still stop the scan.
     */
    public static SignalScanResult scanAheadForSignals(Train train, double maxDistance, boolean isMovingBackward,
                                                       RouteGuidance guidance, boolean movingBlock) {
        SignalScanResult result = new SignalScanResult();

        if (train.graph == null)
            return result;

        // Create a signal scout starting at appropriate point based on direction
        TravellingPoint scout = movingBlock ? new MovingBlock.Scout(train) : new TravellingPoint();
        TravellingPoint startPoint;

        if (isMovingBackward) {
            // When moving backward, we need to scan from the "rear" of the train
            // which is actually the back of the last carriage
            startPoint = train.carriages.get(train.carriages.size() - 1).getTrailingPoint();

            // Set up scout to look in the opposite direction the train is facing
            // No need to swap nodes - the trailing point is already oriented correctly
            // We just want to travel from this point in the direction of train movement
            scout.node1 = startPoint.node1;
            scout.node2 = startPoint.node2;
            scout.edge = startPoint.edge;
            scout.position = startPoint.position;
            // The travel() method will move in the direction from node1 to node2
            // which matches our backward movement from the train's end
            maxDistance = -maxDistance; // Reverse the distance for backward movement
        } else {
            // Use leading point of first carriage when moving forward
            startPoint = train.carriages.get(0).getLeadingPoint();
            scout.node1 = startPoint.node1;
            scout.node2 = startPoint.node2;
            scout.edge = startPoint.edge;
            scout.position = startPoint.position;
        }

        // For tracking cross signals
        MutableDouble crossSignalDistanceTracker = new MutableDouble(-1);
        // Store the actual signal boundary and primary flag instead of just the ID
        MutableObject<Pair<SignalBoundary, Boolean>> trackingCrossSignal = new MutableObject<>(null);
        Map<UUID, Pair<SignalBoundary, Boolean>> chainedGroups = new HashMap<>();

        TravellingPoint.SteerDirection steerDirection = TravellingPoint.SteerDirection.NONE;
        if (train.manualSteer != null) {
            steerDirection = train.manualSteer;
        }
        final TravellingPoint.ITrackSelector fallbackSelector = scout.steer(steerDirection, new Vec3(0, 1, 0));

        // Follow the player's route to the destination when one is set, otherwise go straight.
        TravellingPoint.ITrackSelector trackSelector = fallbackSelector;
        if (guidance != null && !guidance.path.isEmpty()) {
            trackSelector = followPath(guidance.path, fallbackSelector);
        }

        // Travel along the track
         double distanceTraveled = scout.travel(train.graph, maxDistance,
                trackSelector,
                (distance, couple) -> {
                    // Process signal points
                    Couple<TrackNode> nodes = couple.getSecond();
                    TrackEdgePoint bond = couple.getFirst();

                    if (TramwaysCompat.isTramSignPoint(bond)) {
                        // Determine if we're approaching from the primary side using compat method
                        boolean primary = TramwaysCompat.isPrimary(bond, nodes.getSecond());
                        // Pass this information when adding the tram sign
                        result.addTramSign(bond, distance, primary);
                        return false; // Continue scanning, don't stop at tram signs
                    }

                    // Stop the scan at the player's chosen destination station (hard stop target).
                    if (guidance != null && bond instanceof GlobalStation station
                            && station.id != null && station.id.equals(guidance.resolvedStationId)
                            && station.canApproachFrom(nodes.getSecond())) {
                        result.endOfTrack(Math.abs(distance));
                        return true;
                    }

                    // Handle SignalBoundary
                    if (!(bond instanceof SignalBoundary signal))
                        return false;

                    // Skip non-signal points

                    if (train.speed > 0.2 && distance < 5) {
                        return false;
                    }

                    UUID entering = signal.getGroup(nodes.getSecond());
                    SignalEdgeGroup signalEdgeGroup = Create.RAILWAYS.signalEdgeGroups.get(entering);
                    if (signalEdgeGroup == null)
                        return false;

                    boolean primary = entering.equals(signal.groups.getFirst());
                    boolean crossSignal = signal.types.get(primary) == SignalType.CROSS_SIGNAL;
                    boolean occupied = movingBlock
                            ? isOccupiedForMovingBlock(train, signal, nodes, entering,
                                    signalEdgeGroup, guidance, steerDirection)
                            : isOccupiedForScan(train, signalEdgeGroup,
                                    signal.isForcedRed(nodes.getSecond()), guidance);

                    boolean crossSignalTracked = trackingCrossSignal.getValue() != null;

                    if (!crossSignalTracked) {
                        if (crossSignal) {
                            // Store the signal boundary object itself along with primary flag
                            trackingCrossSignal.setValue(Pair.of(signal, primary));
                            crossSignalDistanceTracker.setValue(distance);
                            chainedGroups.put(entering, Pair.of(signal, primary));
                        }
                        if (occupied) {
                            result.addSignal(signal, distance, primary, occupied, crossSignal, entering);
                            return !crossSignal; // Stop at blocked entry signal
                        }
                    } else if (crossSignalTracked) {
                        chainedGroups.put(entering, Pair.of(signal, primary));
                        if (occupied) {
                            // Use the stored cross signal when adding to result
                            Pair<SignalBoundary, Boolean> crossSignalPair = trackingCrossSignal.getValue();
                            result.addSignal(crossSignalPair.getFirst(), crossSignalDistanceTracker.doubleValue(),
                                    crossSignalPair.getSecond(), occupied, true, entering);
                            if (!crossSignal)
                                return true;
                        }
                        if (!crossSignal) {
                            trackingCrossSignal.setValue(null);
                        }
                    }
                    return false;
                },
                (distance, edge) -> {
                    // Process junctions (no special handling needed - going straight)
                });
        double actualMaxDistance = Math.abs(maxDistance);
        if (Math.abs(distanceTraveled) < actualMaxDistance - 0.1){
            // Track ended before maxDistance - add artificial red signal at track end
            result.endOfTrack(Math.abs(distanceTraveled));
        }

        return result;
    }

    /**
     * Selector that follows the given route and falls back to the supplied selector once the route
     * is exhausted (or if a route edge is not among the available options). The path list is
     * copied, so the caller's route is left untouched.
     */
    public static TravellingPoint.ITrackSelector followPath(List<Couple<TrackNode>> path,
                                                             TravellingPoint.ITrackSelector fallback) {
        final List<Couple<TrackNode>> pathCopy = new ArrayList<>(path);
        return (graph, pair) -> {
            if (!pathCopy.isEmpty()) {
                TrackEdge target = graph.getConnection(pathCopy.get(0));
                if (target != null) {
                    for (Map.Entry<TrackNode, TrackEdge> option : pair.getSecond()) {
                        if (option.getValue() == target) {
                            pathCopy.remove(0);
                            return option;
                        }
                    }
                }
            }
            return fallback.apply(graph, pair);
        };
    }

    /**
     * Occupancy test for moving-block CBTC. Pure block separation (a block occupied by another
     * train) is not a stop target any more - the moving-block scout brakes towards the actual
     * train instead. What remains is everything that is not block separation:
     * <ul>
     *   <li>manually forced-red signals;</li>
     *   <li>a brass (cross) signal that must keep fixed-block protection: it guards a diamond
     *       crossing (its signal group intersects another group on the track graph), or another
     *       train ahead on the planned route is stopped or moving towards the signal;</li>
     *   <li>a reservation held by another train on this or a conflicting (intersecting) block,
     *       which keeps junction route locking intact.</li>
     * </ul>
     */
    private static boolean isOccupiedForMovingBlock(Train train, SignalBoundary signal, Couple<TrackNode> nodes,
                                                    UUID groupId, SignalEdgeGroup group,
                                                    RouteGuidance guidance,
                                                    TravellingPoint.SteerDirection steerDirection) {
        if (group == null || groupId == null) return false;
        boolean forcedRed = signal.isForcedRed(nodes.getSecond());
        if (forcedRed) return true;
        boolean primary = groupId.equals(signal.groups.getFirst());
        if (signal.types.get(primary) == SignalType.CROSS_SIGNAL
                && crossSignalRequiresFixedBlock(train, signal, group, nodes, guidance, steerDirection)) {
            // Fall back to the fixed-block occupancy test, which also honours the chained
            // signals behind a brass signal and blocks occupied by other trains.
            return isOccupiedForScan(train, group, forcedRed, guidance);
        }
        boolean ownGroupReservation = guidance != null && guidance.reservedGroups.contains(groupId);
        if (group.reserved != null && !ownGroupReservation) return true;
        for (SignalEdgeGroup intersecting : group.intersectingResolved) {
            boolean ownReservation = guidance != null && guidance.reservedGroups.contains(intersecting.id);
            if (!ownReservation && intersecting.reserved != null) return true;
        }
        return false;
    }

    /** How far beyond a brass signal the route is probed for trains ahead. */
    private static final double BRASS_PROBE_MAX_M = 2000.0;
    /** Speed below which a train counts as stopped (its travel direction is unknown). */
    private static final double BRASS_SPEED_EPS = 0.01;
    /** Tolerance when comparing the front and rear distances along the route. */
    private static final double BRASS_DIST_EPS_M = 0.05;

    /**
     * Whether a brass (cross) signal has to be treated as fixed-block boundary instead of
     * granting moving-block separation:
     * <ul>
     *   <li><b>Diamond crossing (轨道平交)</b> - the guarded signal group is linked to another
     *       group through a track intersection ({@code intersecting} / {@code intersectingResolved}).
     *       A crossing train may come from a direction the moving-block headway does not track,
     *       so fixed block always applies here.</li>
     *   <li><b>Single crossover / single line (单渡线、单线)</b> - no group intersection, so the
     *       brass signal protects a plain junction or single-track section. Only the trains
     *       actually on our planned route beyond the signal matter (branches reached through the
     *       junction do not). Their direction is read from the route distance to the signal:
     *       the front end further from the signal than the rear means the train is moving away
     *       (same direction); a front end closer to the signal (or a stopped train) means it is
     *       coming towards us, and fixed block applies.</li>
     * </ul>
     */
    private static boolean crossSignalRequiresFixedBlock(Train train, SignalBoundary signal,
                                                          SignalEdgeGroup group, Couple<TrackNode> nodes,
                                                          RouteGuidance guidance,
                                                          TravellingPoint.SteerDirection steerDirection) {
        if (group == null) return false;
        if (group.intersecting != null && !group.intersecting.isEmpty()) return true;
        for (SignalEdgeGroup other : group.intersectingResolved) {
            if (other != null && other != group) return true;
        }
        return conflictingTrainOnRoute(train, signal, nodes, guidance, steerDirection);
    }

    /**
     * Probes the planned route forward from the signal (up to the next signal boundary or the
     * destination) and reports whether any other train on that route is stopped or moving
     * towards the signal.
     * <p>
     * Direction is not derived from 3D heading vectors. Each train has a front and a rear end;
     * with Create's speed sign, a positive speed leads with the first carriage's leading point,
     * a negative speed with the last carriage's trailing point (tail first). The distance from
     * the signal to both ends is measured along the route: front farther than rear means the
     * train moves away from the signal (same direction), otherwise it is stopped or approaching.
     * A train with only one end on the route (fouling it) is treated conservatively as blocking.
     */
    private static boolean conflictingTrainOnRoute(Train train, SignalBoundary signal, Couple<TrackNode> nodes,
                                                   RouteGuidance guidance,
                                                   TravellingPoint.SteerDirection steerDirection) {
        if (train == null || train.graph == null || nodes == null) return false;
        TrackNode near = nodes.getFirst();
        TrackNode far = nodes.getSecond();
        if (near == null || far == null) return false;
        TrackGraph graph = train.graph;
        Map<TrackNode, TrackEdge> fromNear = graph.getConnectionsFrom(near);
        TrackEdge firstEdge = fromNear == null ? null : fromNear.get(far);
        if (firstEdge == null) return false;
        double firstLength = firstEdge.getLength();
        if (!(firstLength > 0)) return false;
        double signalCoord = Math.max(0.0, Math.min(firstLength, signal.getLocationOn(firstEdge)));

        List<TrackEdge> routeEdges = new ArrayList<>();
        routeEdges.add(firstEdge);

        TravellingPoint probe = new TravellingPoint();
        probe.node1 = near;
        probe.node2 = far;
        probe.edge = firstEdge;
        probe.position = signalCoord;

        TravellingPoint.ITrackSelector fallback = probe.steer(steerDirection, new Vec3(0, 1, 0));
        List<Couple<TrackNode>> remaining = remainingPath(guidance, near, far);
        TravellingPoint.ITrackSelector base = remaining.isEmpty() ? fallback : followPath(remaining, fallback);
        TravellingPoint.ITrackSelector recording = (g, pair) -> {
            Map.Entry<TrackNode, TrackEdge> chosen = base.apply(g, pair);
            if (chosen != null && chosen.getValue() != null) routeEdges.add(chosen.getValue());
            return chosen;
        };

        double probed = Math.abs(probe.travel(graph, BRASS_PROBE_MAX_M, recording,
                (distance, couple) -> {
                    if (couple.getFirst() == signal && Math.abs(distance) < 0.5) return false;
                    TrackEdgePoint bond = couple.getFirst();
                    if (bond instanceof SignalBoundary) return true;
                    return bond instanceof GlobalStation station && guidance != null
                            && station.id != null && station.id.equals(guidance.resolvedStationId)
                            && station.canApproachFrom(couple.getSecond().getSecond());
                },
                (distance, edge) -> {}));

        double[] offsets = new double[routeEdges.size()];
        double acc = 0.0;
        for (int i = 0; i < routeEdges.size(); i++) {
            offsets[i] = acc;
            TrackEdge edge = routeEdges.get(i);
            double start = i == 0 ? signalCoord : 0.0;
            acc += Math.max(0.0, edge.getLength() - start);
        }

        for (Train other : Create.RAILWAYS.trains.values()) {
            if (other == null || other == train || other.graph != graph) continue;
            if (other.carriages == null || other.carriages.isEmpty()) continue;
            TravellingPoint[] ends = extremePoints(other);
            if (ends == null) continue;
            double frontDist = distanceAlongRoute(graph, routeEdges, offsets, signalCoord, ends[0], probed);
            double rearDist = distanceAlongRoute(graph, routeEdges, offsets, signalCoord, ends[1], probed);
            if (Double.isNaN(frontDist) && Double.isNaN(rearDist)) continue; // elsewhere on the network
            if (Double.isNaN(frontDist) || Double.isNaN(rearDist)) return true; // partially fouling the route
            if (Math.abs(other.speed) < BRASS_SPEED_EPS) return true; // stopped: direction unknown
            if (frontDist <= rearDist + BRASS_DIST_EPS_M) return true; // heading towards the signal
        }
        return false;
    }

    /**
     * Front and rear endpoints of a train: with Create's speed sign, a train driving forwards
     * (speed &gt; 0) leads with its first carriage's leading point, a reversing one (speed &lt; 0)
     * leads with the last carriage's trailing point (tail first).
     */
    private static TravellingPoint[] extremePoints(Train train) {
        try {
            Carriage first = train.carriages.get(0);
            Carriage last = train.carriages.get(train.carriages.size() - 1);
            TravellingPoint firstLead = first.getLeadingPoint();
            TravellingPoint lastTrail = last.getTrailingPoint();
            if (firstLead == null || lastTrail == null) return null;
            return train.speed < 0
                    ? new TravellingPoint[]{lastTrail, firstLead}
                    : new TravellingPoint[]{firstLead, lastTrail};
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Route suffix that still lies ahead of the edge {@code near -> far} on the planned path. */
    private static List<Couple<TrackNode>> remainingPath(RouteGuidance guidance, TrackNode near, TrackNode far) {
        List<Couple<TrackNode>> rest = new ArrayList<>();
        if (guidance == null || guidance.path == null) return rest;
        List<Couple<TrackNode>> path = guidance.path;
        for (int i = 0; i < path.size(); i++) {
            Couple<TrackNode> step = path.get(i);
            if (step != null && sameNode(step.getFirst(), near) && sameNode(step.getSecond(), far)) {
                for (int j = i + 1; j < path.size(); j++) rest.add(path.get(j));
                return rest;
            }
        }
        return rest;
    }

    private static boolean sameNode(TrackNode a, TrackNode b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.getNetId() == b.getNetId() && Objects.equals(a.getLocation(), b.getLocation());
    }

    /**
     * Distance along the probed route from the signal to the given travelling point, or NaN when
     * the point is not on the probed route within the reached distance (behind the signal or
     * beyond the next signal boundary).
     */
    private static double distanceAlongRoute(TrackGraph graph, List<TrackEdge> routeEdges, double[] offsets,
                                             double signalCoord, TravellingPoint point, double probed) {
        if (point == null || point.edge == null) return Double.NaN;
        for (int i = 0; i < routeEdges.size(); i++) {
            TrackEdge edge = routeEdges.get(i);
            double length = edge.getLength();
            double coord;
            if (point.edge == edge) {
                coord = point.position;
            } else if (point.edge == reverseEdge(graph, edge)) {
                coord = length - point.position;
            } else {
                continue;
            }
            coord = Math.max(0.0, Math.min(length, coord));
            double start = i == 0 ? signalCoord : 0.0;
            if (coord < start - BRASS_DIST_EPS_M) return Double.NaN; // behind the signal
            double dist = offsets[i] + Math.max(0.0, coord - start);
            if (dist > probed + BRASS_DIST_EPS_M) continue;
            return dist;
        }
        return Double.NaN;
    }

    private static TrackEdge reverseEdge(TrackGraph graph, TrackEdge edge) {
        if (graph == null || edge == null || edge.node1 == null || edge.node2 == null) return null;
        Map<TrackNode, TrackEdge> from = graph.getConnectionsFrom(edge.node2);
        TrackEdge reverse = from == null ? null : from.get(edge.node1);
        return reverse == edge ? null : reverse;
    }

    /**
     * Occupancy test used by the ETCS scan. Matches
     * {@link SignalEdgeGroup#isOccupiedUnless(Train)} (including intersecting signal groups) except
     * that groups reserved by the scanning train's own route guidance count as clear - otherwise
     * the display would brake for blocks it just reserved. Real occupants are never ignored.
     */
    private static boolean isOccupiedForScan(Train train, SignalEdgeGroup group, boolean forcedRed,
                                              RouteGuidance guidance) {
        if (forcedRed)
            return true;
        if (!group.isOccupiedUnless(train))
            return false;
        for (SignalEdgeGroup intersecting : group.intersectingResolved) {
            boolean ownReservation = guidance != null && guidance.reservedGroups.contains(intersecting.id);
            if (!ownReservation && intersecting.reserved != null)
                return true;
            for (Train other : intersecting.trains) {
                if (other != train)
                    return true;
            }
        }
        return false;
    }

    public static class SignalScanResult {
        private final List<SignalInfo> signals = new ArrayList<>();
        private final List<TramSignInfo> tramSigns = new ArrayList<>();

        public void addSignal(SignalBoundary signal, double distance, boolean primary,
                              boolean occupied, boolean isCrossSignal, UUID groupId) {
            signals.add(new SignalInfo(signal.id, groupId, distance, primary, occupied, isCrossSignal));
        }

        public void addTramSign(Object tramSign, double distance, boolean primary) {
            if (!TramwaysCompat.isLoaded()) return;

            Object tramSignInfo = TramwaysCompat.createTramSignInfo(
                    (UUID)getFieldValue(tramSign, "id"), distance, tramSign, primary);
            if (tramSignInfo != null) {
                tramSigns.add((TramSignInfo)tramSignInfo);
            }
        }

        private Object getFieldValue(Object obj, String fieldName) {
            try {
                java.lang.reflect.Field field = obj.getClass().getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(obj);
            } catch (Exception e) {
                return null;
            }
        }

        public List<SignalInfo> getSignals() {
            return signals;
        }

        public List<TramSignInfo> getTramSigns() {
            return tramSigns;
        }

        public TramSignInfo getClosestTramSign() {
            return tramSigns.stream()
                    .min(Comparator.comparing(TramSignInfo::getDistance))
                    .orElse(null);
        }

        public SignalInfo getClosestOccupiedSignal() {
            return signals.stream()
                    .filter(SignalInfo::occupied)
                    .min(Comparator.comparing(SignalInfo::distance))
                    .orElse(null);
        }

        public boolean hasBlockedPath() {
            return getClosestOccupiedSignal() != null;
        }

        public double getDistanceToClosestOccupiedSignal() {
            SignalInfo signal = getClosestOccupiedSignal();
            return signal != null ? signal.distance() : Double.MAX_VALUE;
        }

        public void endOfTrack(double distance) {
            signals.add(new SignalInfo(null, null, distance, true, true, false));
        }
    }

    public record SignalInfo(UUID signalId, UUID groupId, double distance, boolean primary, boolean occupied,
                             boolean isCrossSignal) {
    }

    public static class TramSignInfo {
        private final UUID signId;
        private final double distance;
        private final Object signType; // Changed from TramSignPoint
        private final boolean primary;

        public TramSignInfo(UUID signId, double distance, Object signType, boolean primary) {
            this.signId = signId;
            this.distance = distance;
            this.signType = signType;
            this.primary = primary;
        }

        public Object getSign() { // Changed return type
            return signType;
        }

        public UUID getSignId() {
            return signId;
        }

        public double getDistance() {
            return distance;
        }

        public boolean getPrimary() {
            return primary;
        }
    }
}
