package net.Realism.trains.etcs;

/**
 * TVM430 (STM France) speed indication and supervision helpers.
 *
 * <p>The mod has no real block sections, so the stepped speed curve is derived from the
 * live braking curve to the next stopping point (occupied signal / end of track), using
 * the same braking model as the ETCS allowed-speed calculation. The permitted ladder is
 * 320, 300, 270, 230, 200, 160, 080, 000 km/h (zero-padded on the display).</p>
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
    private static final int[] LADDER = {320, 300, 270, 230, 200, 160, 80, 0};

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
     * Picks the ladder step for a distance to the stopping point.
     * Lower steps are always flashing warnings; 000 is steady; 320 is steady until the
     * driver has to start braking for 300 (one 320->300 braking distance before that step
     * becomes active).
     */
    public static Indication evaluate(double distance, double maxDeceleration) {
        double allowed = allowedSpeedKmh(distance, maxDeceleration);
        int speed = 0;
        for (int step : LADDER) {
            if (step <= allowed + 1.0E-6) {
                speed = step;
                break;
            }
        }
        if (speed == 0) {
            return new Indication(0, Kind.STOP, false);
        }
        if (speed == MAX_SPEED) {
            double d320 = distanceForSpeed(320, maxDeceleration);
            double d300 = distanceForSpeed(300, maxDeceleration);
            boolean flash = distance <= d320 + (d320 - d300);
            return new Indication(MAX_SPEED, Kind.LINE, flash);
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
