package net.Realism.trains.etcs;

/**
 * TVM430 (STM France) speed indication and supervision helpers.
 *
 * <p>The mod has no real block sections, so the stepped speed curve is derived from the
 * live braking curve to the next stopping point (occupied signal / end of track), using
 * the same braking model as the ETCS allowed-speed calculation. The permitted ladder is
 * 320, 300, 270, 230, 200, 160, 130, 080, 000 km/h (zero-padded on the display).</p>
 *
 * <p>When the line speed limit is below the 320 km/h ceiling, the displayed speed is the
 * highest ladder step not above that limit. If the line limit is below 80 km/h the display
 * shows the attention aspect: 80 km/h flashing.</p>
 *
 * <p>Indication semantics, as on the real TVM430 cab display:
 * <ul>
 *   <li>Green badges: line speed (the 320 km/h cap). Steady while running normally;
 *       flashing once braking for the next step must begin.</li>
 *   <li>White diamond badges: warning (avertissement) - reduce to the indicated step;
 *       flashing because further reductions follow.</li>
 *   <li>Red cells with white diamond badges: 000, stop at the target; never flashes.</li>
 * </ul>
 */
public final class Tvm430 {

    /** Highest permitted speed in TVM430 mode. */
    public static final int MAX_SPEED = 320;

    /** Permitted speed ladder, descending. */
    private static final int[] LADDER = {320, 300, 270, 230, 200, 160, 130, 80, 0};
    /** Lowest speed step of the ladder; a line limit below this shows the attention aspect. */
    private static final int MIN_STEP = 80;

    /** Same braking constants as the ETCS allowed-speed curve. */
    private static final double SERVICE_FACTOR = 0.9;
    private static final double SAFETY_FACTOR = 1.2;

    public enum Kind {
        /** Green line-speed indication. */
        LINE,
        /** White diamond warning indication. */
        WARNING,
        /** Red stop indication "000". */
        STOP
    }

    /**
     * @param speed    displayed speed in km/h (always a ladder value, formatted %03d)
     * @param kind     colour/shape family of the indication
     * @param flashing whether the indication blinks
     */
    public record Indication(int speed, Kind kind, boolean flashing) {
    }

    private Tvm430() {
    }

    /**
     * Continuous supervised speed at a distance from the stopping point, capped at the
     * 320 km/h line speed. Mirrors the ETCS signal-based allowed speed formula.
     */
    public static double allowedSpeedKmh(double distance, double maxDeceleration) {
        if (Double.isNaN(distance) || distance <= 0 || maxDeceleration <= 0) return 0;
        if (Double.isInfinite(distance) || distance > 1.0E9) return MAX_SPEED;
        double speed = Math.sqrt(2.0 * maxDeceleration * SERVICE_FACTOR * distance) * 3.6 / SAFETY_FACTOR;
        return Math.min(MAX_SPEED, speed);
    }

    /** Distance from the stopping point at which the allowed curve equals {@code kmh}. */
    private static double distanceForSpeed(double kmh, double maxDeceleration) {
        double v = kmh * SAFETY_FACTOR / 3.6;
        return (v * v) / (2.0 * maxDeceleration * SERVICE_FACTOR);
    }

    /**
     * Current line speed limit in km/h: the active speed-limit sign (within 5 m), or the
     * unrestricted default, capped at the TVM430 maximum of 320 km/h. Mirrors the ETCS
     * {@code trackspeedlimit} derivation.
     */
    public static double currentLineLimitKmh(java.util.List<ETCS.SpeedLimit> limits) {
        double track = 400.0;
        if (limits != null) {
            for (ETCS.SpeedLimit s : limits) {
                if (s.distance() < 5) track = s.speedLimit();
            }
        }
        return Math.max(0.0, Math.min(MAX_SPEED, track));
    }

    /**
     * Picks the ladder step for a distance to the stopping point.
     * <ul>
     *   <li>Line limit below 80 km/h: attention aspect, 80 km/h flashing.</li>
     *   <li>Line limit below 320 km/h: the displayed speed never exceeds the highest ladder
     *       step not above the line limit (e.g. a 100 km/h line shows 080).</li>
     *   <li>The line step is a steady green indication until braking for the next lower step
     *       must begin; lower steps (and 80 km/h) are flashing white warnings; 000 is a
     *       steady red stop indication.</li>
     * </ul>
     */
    public static Indication evaluate(double distance, double maxDeceleration, double lineLimitKmh) {
        double line = Math.max(0.0, Math.min(MAX_SPEED, lineLimitKmh));
        if (line < MIN_STEP) {
            // Line speed below the lowest ladder step: attention (avertissement), 80 flashing.
            return new Indication(MIN_STEP, Kind.WARNING, true);
        }
        int lineStep = 0;
        int lineIndex = 0;
        for (int i = 0; i < LADDER.length; i++) {
            if (LADDER[i] <= line + 1.0E-6) {
                lineStep = LADDER[i];
                lineIndex = i;
                break;
            }
        }

        double allowed = allowedSpeedKmh(distance, maxDeceleration);
        int speed = 0;
        for (int step : LADDER) {
            if (step <= allowed + 1.0E-6) {
                speed = step;
                break;
            }
        }
        if (speed > lineStep) {
            speed = lineStep;
        }
        if (speed == 0) {
            return new Indication(0, Kind.STOP, false);
        }
        if (speed == lineStep) {
            // Line speed: steady green until braking for the next lower step must begin.
            double dLine = distanceForSpeed(lineStep, maxDeceleration);
            int next = lineIndex + 1 < LADDER.length ? LADDER[lineIndex + 1] : 0;
            double dNext = distanceForSpeed(next, maxDeceleration);
            boolean flash = distance <= dLine + (dLine - dNext);
            return new Indication(lineStep, Kind.LINE, flash);
        }
        return new Indication(speed, Kind.WARNING, true);
    }

    /** TVM430 tolerances: 5 km/h below 80, 10 up to 160, 15 above. */
    public static double speedTolerance(double allowedKmh) {
        if (allowedKmh < 80) return 5;
        if (allowedKmh <= 160) return 10;
        return 15;
    }

    /** True when the train exceeds the supervised speed plus its TVM tolerance. */
    public static boolean isOverspeed(double actualKmh, double allowedKmh) {
        return actualKmh > allowedKmh + speedTolerance(allowedKmh);
    }
}
