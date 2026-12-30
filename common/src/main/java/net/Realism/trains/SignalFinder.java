package net.Realism.trains;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.entity.TravellingPoint;
import com.simibubi.create.content.trains.graph.TrackEdge;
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
        return scanAheadForSignals(train, maxDistance, isMovingBackward, guidance, movingBlock, false);
    }

    /**
     * Same scan with the near-signal skip controlled by the caller. The legacy scan ignores
     * signals closer than 5 m once the train is faster than 0.2 blocks/tick, so a driver passing
     * a red signal at speed does not get a zero target in the last metres. That rule must stay
     * off whenever the signal itself is the stop target (CBTC quasi-moving block, ETCS Hybrid
     * L3): dropping it at 5 m makes the scan jump to the next target (or the end of the track)
     * while the train is still moving faster than 0.2 blocks/tick - the driver then loses the
     * target and drives through the signal.
     */
    public static SignalScanResult scanAheadForSignals(Train train, double maxDistance, boolean isMovingBackward,
                                                       RouteGuidance guidance, boolean movingBlock,
                                                       boolean strictSignals) {
        return scanAheadForSignals(train, maxDistance, isMovingBackward, guidance, movingBlock,
                strictSignals, 0.0);
    }

    /**
     * Full scan variant. A positive {@code hybridVssM} enables ETCS Hybrid Level 3, which keeps
     * the fixed-block scan except that a signal occupied <em>only</em> by another train does
     * not end the scan: the scan continues past it up to the next signal and the stop target
     * becomes the start of the first virtual sub-section ({@code hybridVssM} long, anchored at
     * the signal) occupied by the preceding train. Forced-red signals, reservation conflicts,
     * cross signals and the signals they chain keep the fixed-block behaviour.
     */
    public static SignalScanResult scanAheadForSignals(Train train, double maxDistance, boolean isMovingBackward,
                                                       RouteGuidance guidance, boolean movingBlock,
                                                       boolean strictSignals, double hybridVssM) {
        SignalScanResult result = new SignalScanResult();

        if (train.graph == null)
            return result;

        final HybridL3.Presence l3Presence = !movingBlock && hybridVssM > 0.0
                ? new HybridL3.Presence(train) : null;
        final HybridL3.Scout hybridScout = l3Presence != null
                ? new HybridL3.Scout(l3Presence, hybridVssM) : null;
        // Create a signal scout starting at appropriate point based on direction
        TravellingPoint scout = movingBlock ? new MovingBlock.Scout(train)
                : (hybridScout != null ? hybridScout : new TravellingPoint());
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

        TravellingPoint.SteerDirection steerDirection = train.manualSteer != null
                ? train.manualSteer
                : TravellingPoint.SteerDirection.NONE;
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

                    // Hybrid L3: once a purely train-occupied signal started a refinement, the
                    // scan runs on only to find the blocking train. Reaching the next signal
                    // first means that train is not on our path; keep the anchor signal target.
                    if (hybridScout != null && hybridScout.isRefining()) {
                        hybridScout.markLost();
                        return true;
                    }

                    // Skip signals the train is already right on top of, except where the
                    // signal itself is the stop target (CBTC quasi-moving block, Hybrid L3).
                    if (!strictSignals && train.speed > 0.2 && distance < 5) {
                        return false;
                    }

                    UUID entering = signal.getGroup(nodes.getSecond());
                    SignalEdgeGroup signalEdgeGroup = Create.RAILWAYS.signalEdgeGroups.get(entering);
                    if (signalEdgeGroup == null)
                        return false;

                    boolean primary = entering.equals(signal.groups.getFirst());
                    boolean crossSignal = signal.types.get(primary) == SignalType.CROSS_SIGNAL;
                    boolean crossSignalTracked = trackingCrossSignal.getValue() != null;
                    boolean forcedRed = signal.isForcedRed(nodes.getSecond());
                    // A brass (cross) signal and every chained signal it checks behind it keep
                    // strict fixed-block protection: moving-block headway cannot resolve route
                    // conflicts at a crossing / single-line junction, so the whole guarded chain
                    // uses the fixed-block occupancy test. All other sections use moving block.
                    boolean occupied = !movingBlock || crossSignal || crossSignalTracked
                            ? isOccupiedForScan(train, signalEdgeGroup, forcedRed, guidance)
                            : isOccupiedForMovingBlock(entering, signalEdgeGroup, guidance, forcedRed);

                    if (!crossSignalTracked) {
                        if (crossSignal) {
                            // Store the signal boundary object itself along with primary flag
                            trackingCrossSignal.setValue(Pair.of(signal, primary));
                            crossSignalDistanceTracker.setValue(distance);
                        }
                        if (occupied) {
                            // Hybrid L3: a block occupied only by another train does not end
                            // the scan - keep scanning to refine the stop target into a
                            // virtual sub-section boundary inside that block.
                            if (hybridScout != null && !crossSignal
                                    && isOccupiedByTrainsOnly(train, signalEdgeGroup, forcedRed, guidance)) {
                                hybridScout.beginRefining(distance);
                                return false;
                            }
                            result.addSignal(signal, distance, primary, occupied, crossSignal, entering);
                            return !crossSignal; // Stop at blocked entry signal
                        }
                    } else if (crossSignalTracked) {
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
        double stopDistance = Math.abs(distanceTraveled);

        // Hybrid L3: once the train is inside the occupied block, the entry signal that anchors
        // the virtual sub-sections is behind it and the signal-anchored refinement above can no
        // longer see it (the next signal ahead belongs to the next block and is usually clear),
        // so the target would vanish as soon as the train passes the entry signal. Probe the
        // current block up to the next signal for a train ahead; if one is found, re-align the
        // virtual grid to the entry signal found by a short backward scan and use the start of
        // the sub-section holding that train's tail as the stop target.
        double inBlockTarget = Double.NaN;
        if (hybridScout != null) {
            HybridL3.Probe probe = new HybridL3.Probe(l3Presence);
            probe.node1 = startPoint.node1;
            probe.node2 = startPoint.node2;
            probe.edge = startPoint.edge;
            probe.position = startPoint.position;
            TravellingPoint.ITrackSelector probeFallback = probe.steer(steerDirection, new Vec3(0, 1, 0));
            TravellingPoint.ITrackSelector probeSelector = guidance != null && !guidance.path.isEmpty()
                    ? followPath(guidance.path, probeFallback) : probeFallback;
            probe.travel(train.graph, maxDistance, probeSelector,
                    (d, couple) -> couple.getFirst() instanceof SignalBoundary,
                    (d, edge) -> { });
            double ahead = probe.trainDistance();
            if (!Double.isNaN(ahead)) {
                double behind = previousSignalDistance(train, startPoint, isMovingBackward, steerDirection);
                if (!Double.isNaN(behind)) {
                    double target = Math.floor((ahead + behind) / hybridVssM) * hybridVssM - behind;
                    inBlockTarget = Math.max(0.0, target);
                }
            }
        }

        if (movingBlock && scout instanceof MovingBlock.Scout movingScout) {
            // The travel stops at the edge where the other train was found; when its guard point
            // lies on an earlier edge, the true distance to the guard is shorter than the
            // distance to that edge's start and has to be used as the stop target.
            double guard = movingScout.guardDistance();
            if (!Double.isNaN(guard)) {
                double target = guard;
                double nearest = movingScout.nearestDistance();
                // In depots with short blocks the moving-block guard point can fall behind the
                // fixed-block signal while the preceding train has already completely passed
                // that signal. Fixed-block spacing would let us pull up to the signal there, so
                // use the signal stop point instead of the earlier guard point. Only when the
                // nearest point of the preceding train lies at least 1 m beyond the signal (it has
                // fully passed it) - otherwise the earlier guard point stays in force.
                double probeRange = Math.min(actualMaxDistance, Math.max(0.0, nearest));
                if (probeRange > 0.0 && nearest > guard + 0.05) {
                    SignalScanResult fixedProbe = scanAheadForSignals(train, probeRange,
                            isMovingBackward, guidance, false, true);
                    double fixedSignal = Double.NaN;
                    for (SignalInfo info : fixedProbe.getSignals()) {
                        if (info.occupied() && info.signalId() != null
                                && (Double.isNaN(fixedSignal) || info.distance() < fixedSignal)) {
                            fixedSignal = info.distance();
                        }
                    }
                    if (!Double.isNaN(fixedSignal) && guard < fixedSignal
                            && fixedSignal < nearest - 1.0) {
                        target = fixedSignal;
                    }
                }
                stopDistance = movingScout.blockedByTrain() ? target : Math.min(stopDistance, target);
            }
        } else if (hybridScout != null) {
            // Hybrid L3: the stop target is the start of the first virtual sub-section
            // occupied by the preceding train, or the anchor signal when the train was not
            // found before the next signal (falls back to fixed-block behaviour). The in-block
            // probe covers the same rule once the train has passed the entry signal.
            if (hybridScout.hasAnchor()) {
                stopDistance = Math.min(stopDistance, hybridScout.stopDistanceFromStart());
            }
            if (!Double.isNaN(inBlockTarget)) {
                stopDistance = Math.min(stopDistance, inBlockTarget);
            }
        }
        if (stopDistance < actualMaxDistance - 0.1){
            // Track ended before maxDistance - add artificial red signal at track end
            result.endOfTrack(stopDistance);
        }

        return result;
    }

    /** How far behind the train the Hybrid L3 scan looks for the entry signal of its block. */
    private static final double HYBRID_L3_PREV_SIGNAL_RANGE_M = 4000.0;

    /**
     * Distance (metres, positive) from the train front back to the nearest signal along the
     * track, or NaN when none is found within the search range. Used by Hybrid L3 to re-align
     * the virtual sub-section grid after the train has passed the block entry signal.
     */
    private static double previousSignalDistance(Train train, TravellingPoint startPoint, boolean isMovingBackward,
                                                 TravellingPoint.SteerDirection steerDirection) {
        TravellingPoint back = new TravellingPoint();
        back.node1 = startPoint.node1;
        back.node2 = startPoint.node2;
        back.edge = startPoint.edge;
        back.position = startPoint.position;
        TravellingPoint.ITrackSelector selector = back.steer(steerDirection, new Vec3(0, 1, 0));
        double[] found = { Double.NaN };
        back.travel(train.graph, (isMovingBackward ? 1 : -1) * HYBRID_L3_PREV_SIGNAL_RANGE_M, selector,
                (distance, couple) -> {
                    if (couple.getFirst() instanceof SignalBoundary) {
                        found[0] = Math.abs(distance);
                        return true;
                    }
                    return false;
                },
                (distance, edge) -> { });
        return found[0];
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
     * Occupancy test for moving-block CBTC on plain sections. Pure block separation (a block
     * occupied by another train) is not a stop target any more - the moving-block scout brakes
     * towards the actual train instead. What remains is everything that is not block separation:
     * <ul>
     *   <li>manually forced-red signals;</li>
     *   <li>a reservation held by another train on this or a conflicting (intersecting) block,
     *       which keeps junction route locking intact.</li>
     * </ul>
     * Brass (cross) signals and the chained signals they check do not use this test; they always
     * keep the fixed-block occupancy test in {@link #scanAheadForSignals}.
     */
    private static boolean isOccupiedForMovingBlock(UUID groupId, SignalEdgeGroup group,
                                                    RouteGuidance guidance, boolean forcedRed) {
        if (group == null || groupId == null) return false;
        if (forcedRed) return true;
        boolean ownGroupReservation = guidance != null && guidance.reservedGroups.contains(groupId);
        if (group.reserved != null && !ownGroupReservation) return true;
        for (SignalEdgeGroup intersecting : group.intersectingResolved) {
            boolean ownReservation = guidance != null && guidance.reservedGroups.contains(intersecting.id);
            if (!ownReservation && intersecting.reserved != null) return true;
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

    /**
     * True when this block is occupied because another train is physically inside it and for
     * no other reason: no forced-red signal, not because a train holds an intersecting
     * (junction / crossing) block, and no foreign reservation on an intersecting block. Only
     * this kind of occupancy may be refined into virtual sub-sections by Hybrid L3; forced
     * red, route conflicts, cross signals and intersecting occupancies keep the fixed-block
     * stop target.
     */
    private static boolean isOccupiedByTrainsOnly(Train train, SignalEdgeGroup group, boolean forcedRed,
                                                  RouteGuidance guidance) {
        if (forcedRed || group == null) return false;
        if (!hasOtherTrain(group, train)) return false;
        for (SignalEdgeGroup intersecting : group.intersectingResolved) {
            if (intersecting == group) continue;
            boolean ownReservation = guidance != null && guidance.reservedGroups.contains(intersecting.id);
            if (!ownReservation && intersecting.reserved != null) return false;
            if (hasOtherTrain(intersecting, train)) return false;
        }
        return true;
    }

    private static boolean hasOtherTrain(SignalEdgeGroup group, Train train) {
        if (group.trains == null || group.trains.isEmpty()) return false;
        for (Train other : group.trains) {
            if (other != null && other != train) return true;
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
