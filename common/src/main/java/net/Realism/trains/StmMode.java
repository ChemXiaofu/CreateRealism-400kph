package net.Realism.trains;

import java.util.Locale;

/**
 * Active train control / STM (Specific Transmission Module) mode.
 * Stored per train in {@link TrainSettings} so it is saved in NBT and synced
 * to all clients through the existing train settings packets.
 */
public enum StmMode {
    /** No STM transmission module: native ETCS (the default). */
    OFF,
    /** German PZB / LZB STM (reserved; shares the ETCS DMI with different elements). */
    STM_PZB_LZB,
    /** French STM (reserved; shares the ETCS DMI with different elements). */
    STM_FRANCE,
    /** CBTC: needs a different DMI layout, not implemented yet. */
    CBTC;

    /** Whether this mode can be selected on the STM page for now. */
    public boolean isSelectable() {
        return this != CBTC;
    }

    public String translationKey() {
        return "realism.etcs.stm.mode." + name().toLowerCase(Locale.ROOT);
    }

    public static StmMode fromString(String value) {
        if (value != null) {
            try {
                return StmMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return OFF;
    }
}
