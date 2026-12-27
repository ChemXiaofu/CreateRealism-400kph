package net.Realism.trains;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.signal.SignalBlock.SignalType;
import com.simibubi.create.content.trains.signal.SignalBlockEntity.SignalState;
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
                    // A brass (cross) signal showing a stop aspect is never passable, in any mode.
                    boolean occupied = isCrossSignalShowingStop(signal, primary) || (movingBlock
                            ? isOccupiedForMovingBlock(train, signal, nodes.getSecond(), entering,
                                    signalEdgeGroup, guidance)
                            : isOccupiedForScan(train, signalEdgeGroup,
                                    signal.isForcedRed(nodes.getSecond()), guidance));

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
     * True when the given side of a brass ({@link SignalType#CROSS_SIGNAL}) signal currently
     * displays a stop aspect (steady red). Its displayed state is resolved from the chained
     * signals protecting the crossing, siding or switches behind it, so it can be red for
     * reasons a plain block-occupancy check does not see (e.g. another train on a diverging
     * chained branch, or a block kept red only by moving-block separation). Such a signal
     * must never be passed - it is treated as a hard stop target in every mode.
     */
    private static boolean isCrossSignalShowingStop(SignalBoundary signal, boolean primary) {
        if (signal.types.get(primary) != SignalType.CROSS_SIGNAL)
            return false;
        return signal.cachedStates.get(primary) == SignalState.RED;
    }

    /**
     * Occupancy test for moving-block CBTC. Pure block separation (a block occupied by another
     * train) is not a stop target any more - the moving-block scout brakes towards the actual
     * train instead. What remains is everything that is not block separation:
     * <ul>
     *   <li>manually forced-red signals;</li>
     *   <li>a reservation held by another train on this or a conflicting (intersecting) block,
     *       which keeps junction route locking intact;</li>
     *   <li>cross-signal (diamond crossing) protection actually occupied by another train.</li>
     * </ul>
     * Brass signals displaying a stop aspect are handled separately by
     * {@link #isCrossSignalShowingStop(SignalBoundary, boolean)}.
     */
    private static boolean isOccupiedForMovingBlock(Train train, SignalBoundary signal, TrackNode approachNode,
                                                    UUID groupId, SignalEdgeGroup group,
                                                    RouteGuidance guidance) {
        if (group == null || groupId == null) return false;
        if (signal.isForcedRed(approachNode)) return true;
        boolean ownGroupReservation = guidance != null && guidance.reservedGroups.contains(groupId);
        if (group.reserved != null && !ownGroupReservation) return true;
        for (SignalEdgeGroup intersecting : group.intersectingResolved) {
            boolean ownReservation = guidance != null && guidance.reservedGroups.contains(intersecting.id);
            if (!ownReservation && intersecting.reserved != null) return true;
        }
        boolean primary = groupId.equals(signal.groups.getFirst());
        if (signal.types.get(primary) == SignalType.CROSS_SIGNAL && group.isOccupiedUnless(train)) {
            for (SignalEdgeGroup intersecting : group.intersectingResolved) {
                for (Train other : intersecting.trains) {
                    if (other != train) return true;
                }
            }
        }
        return false;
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
