package net.Realism.trains;

import com.simibubi.create.infrastructure.config.AllConfigs;
import net.Realism.config.RealismConfig;

/** Shared client and server limits for editable train settings. */
public final class TrainSettingsLimits {
    private TrainSettingsLimits() {}

    public static double maxCustomAcceleration() {
        return RealismConfig.COMMON.AllowBiggerValuesTrains.get()
                ? 50.0
                : AllConfigs.server().trains.trainAcceleration.getF();
    }

    public static TrainSettings sanitize(TrainSettings settings) {
        TrainSettings sanitized = settings.copy();
        double acceleration = Double.isFinite(sanitized.customAcceleration) ? sanitized.customAcceleration : 1.0;
        sanitized.customAcceleration = Math.max(0, Math.min(maxCustomAcceleration(), acceleration));
        double margin = Double.isFinite(sanitized.cbtcMarginM) ? sanitized.cbtcMarginM : 0.0;
        sanitized.cbtcMarginM = Math.max(0, Math.min(MovingBlock.MAX_MARGIN_M, margin));
        // ETCS L3 only exists in native ETCS and cannot be used without AFB brake intervention.
        if (sanitized.stmMode != StmMode.OFF) {
            sanitized.etcsLevel3 = false;
        }
        if (sanitized.etcsLevel3 && !sanitized.afbEnabled) {
            sanitized.etcsLevel3 = false;
        }
        return sanitized;
    }
}
