package net.Realism.trains;

import java.util.Locale;

/**
 * Active train control / STM (Specific Transmission Module) mode.
 * Stored per train in {@link TrainSettings} so it is saved in NBT and synced
 * to all clients through the existing train settings packets.
 */
public enum StmMode {
    /** No STM transmission module: native ETCS (the default). */
    OFF(null, null),
    /** German PZB / LZB STM (reserved; uses the DMI frame without the ETCS supervision art). */
    STM_PZB_LZB(null, null),
    /** French TVM430 STM (cab signalling); uses the DMI frame without the ETCS elements. */
    STM_FRANCE("STM", "France"),
    /** CBTC: has its own separate DMI layout, not implemented yet; no indicator is drawn. */
    CBTC(null, null);

    private final String indicatorTop;
    private final String indicatorBottom;

    StmMode(String indicatorTop, String indicatorBottom) {
        this.indicatorTop = indicatorTop;
        this.indicatorBottom = indicatorBottom;
    }

    /** Whether this mode can be selected on the STM page for now. */
    public boolean isSelectable() {
        return this != CBTC;
    }

    /** True for the PZB/LZB STM, drawn as "PZB" over a rising diagonal over "LZB". */
    public boolean isPzbLzb() {
        return this == STM_PZB_LZB;
    }

    /** True for native ETCS, i.e. no STM module is engaged. */
    public boolean isEtcs() {
        return this == OFF;
    }

    /**
     * Top line of the mode indicator drawn in the first mode cell ("STM" for STM France).
     * Null leaves the cell blank.
     */
    public String indicatorTop() {
        return indicatorTop;
    }

    /**
     * Second line of the same mode-indicator cell, under {@link #indicatorTop()}
     * (the system name, e.g. "France"). Null leaves the cell blank.
     */
    public String indicatorBottom() {
        return indicatorBottom;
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
