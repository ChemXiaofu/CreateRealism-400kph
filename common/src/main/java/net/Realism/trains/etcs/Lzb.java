package net.Realism.trains.etcs;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;

/**
 * LZB (Linienzugbeeinflussung) driver display for the STM PZB/LZB mode.
 * <p>
 * LZB runs on top of the ETCS bezel (the 0-400 km/h dial and mode cells stay, the ETCS
 * planning area is blanked by {@code ETCS#renderStmBackdrop}) and shows the LZB driving
 * quantities in that blank area: allowed speed (Vsoll, the live ETCS braking-curve value),
 * target speed (Vziel), target distance bar (0..4000 m) and the Ü / G status lamps.
 * <p>
 * Supervision is metric only and capped at {@link #MAX_SPEED_KMH}; overspeed only warns,
 * the mod never applies the brakes itself.
 */
public final class Lzb {
    private Lzb() {}

    /** Highest speed supervised by LZB in the mod. */
    public static final int MAX_SPEED_KMH = 300;
    /** Target distance bar range in metres; beyond this the target is the current line maximum. */
    public static final double MAX_DISTANCE_M = 4000.0;
    /** Speed above Vsoll that triggers the G lamp and the warning tone (km/h). */
    public static final double WARNING_MARGIN_KMH = 5.0;

    // Panel geometry inside the blanked planning area (x280-491, y10-250).
    private static final int PANEL_X0 = 292;
    private static final int PANEL_X1 = 482;
    private static final int BAR_Y0 = 166;
    private static final int BAR_Y1 = 182;

    private static final int COL_WHITE = 0xFFF2F2FA;
    private static final int COL_GREY = 0xFF9AA0AA;
    private static final int COL_YELLOW = 0xFFFFD066;
    private static final int COL_GREEN = 0xFF35E05A;
    private static final int COL_RED = 0xFFFF4040;

    /**
     * Next speed change point.
     *
     * @param speedKmh  target speed in km/h (000 for an occupied signal)
     * @param distanceM distance to the change point; {@link Double#POSITIVE_INFINITY} when
     *                  there is none within {@link #MAX_DISTANCE_M}
     */
    public record Target(int speedKmh, double distanceM) {
        public boolean far() {
            return !(distanceM <= MAX_DISTANCE_M);
        }
    }

    /**
     * Current allowed maximum speed: track limit from the active tram signs, capped at
     * {@link #MAX_SPEED_KMH}. Mirrors the server's {@code trackspeedlimit} derivation.
     */
    public static double currentMaxKmh(List<ETCS.SpeedLimit> limits) {
        double track = 420.0;
        if (limits != null) {
            for (ETCS.SpeedLimit s : limits) {
                if (s.distance() < 5) track = s.speedLimit();
            }
        }
        return Math.min(track, MAX_SPEED_KMH);
    }

    /**
     * Picks the nearest speed change point within {@link #MAX_DISTANCE_M}: an occupied
     * signal (red, target 000) or a lower speed-limit sign. With nothing in range the
     * target is the current allowed maximum and the distance is out of range.
     */
    public static Target target(double currentMaxKmh, double signalDistanceM, List<ETCS.SpeedLimit> limits) {
        boolean found = false;
        double bestDist = Double.POSITIVE_INFINITY;
        double bestSpeed = 0.0;
        if (!Double.isNaN(signalDistanceM) && signalDistanceM >= 0 && signalDistanceM <= MAX_DISTANCE_M) {
            found = true;
            bestDist = signalDistanceM;
            bestSpeed = 0.0;
        }
        if (limits != null) {
            for (ETCS.SpeedLimit s : limits) {
                double d = s.distance();
                double v = s.speedLimit();
                if (Double.isNaN(d) || d < 0 || d > MAX_DISTANCE_M) continue;
                if (v >= currentMaxKmh) continue; // not a reduction: no change point
                if (!found || d < bestDist || (d == bestDist && v < bestSpeed)) {
                    found = true;
                    bestDist = d;
                    bestSpeed = v;
                }
            }
        }
        if (found) return new Target((int) Math.round(bestSpeed), bestDist);
        return new Target((int) Math.round(currentMaxKmh), Double.POSITIVE_INFINITY);
    }

    /** Draws the live LZB quantities in the blanked planning area. */
    public static void render(GuiGraphics graphics, Font font, int xPos, int yPos,
                              double allowedKmh, Target target, boolean overspeed) {
        int x0 = xPos + PANEL_X0;
        int x1 = xPos + PANEL_X1;

        // Status row: Ü lamp (LZB supervision active) and G lamp (overspeed, blinking).
        drawLamp(graphics, font, x0, yPos + 18, "Ü", true, COL_GREEN);
        graphics.drawString(font, "LZB", x0 + 24, yPos + 20, COL_GREY, false);
        boolean blink = ((System.currentTimeMillis() / 450) & 1L) == 0L;
        drawLamp(graphics, font, x1 - 44, yPos + 18, "G", overspeed && blink, COL_RED);

        // Vsoll: live allowed speed.
        graphics.drawString(font, label("realism.gui.etcs.lzb.soll"), x0, yPos + 50, COL_GREY, false);
        String soll = String.format(Locale.ROOT, "%03d", (int) Math.round(Math.max(0.0, allowedKmh)));
        drawRight(graphics, font, soll, x1, yPos + 42, 2.0f, COL_YELLOW);

        // Vziel: next target speed.
        graphics.drawString(font, label("realism.gui.etcs.lzb.ziel"), x0, yPos + 92, COL_GREY, false);
        String ziel = String.format(Locale.ROOT, "%03d", Math.max(0, target.speedKmh()));
        drawRight(graphics, font, ziel, x1, yPos + 84, 3.2f, COL_WHITE);

        // Target distance bar (linear 0..4000 m, full when out of range) and distance text.
        graphics.fill(x0, yPos + BAR_Y0, x1, yPos + BAR_Y1, 0xFF0B1624);
        int frame = 0xFF2B3648;
        graphics.fill(x0, yPos + BAR_Y0, x1, yPos + BAR_Y0 + 1, frame);
        graphics.fill(x0, yPos + BAR_Y1 - 1, x1, yPos + BAR_Y1, frame);
        graphics.fill(x0, yPos + BAR_Y0, x0 + 1, yPos + BAR_Y1, frame);
        graphics.fill(x1 - 1, yPos + BAR_Y0, x1, yPos + BAR_Y1, frame);
        double frac = target.far() ? 1.0 : Math.max(0.0, Math.min(1.0, target.distanceM() / MAX_DISTANCE_M));
        int fillW = (int) Math.round((x1 - x0 - 4) * frac);
        if (fillW > 0) {
            graphics.fill(x0 + 2, yPos + BAR_Y0 + 2, x0 + 2 + fillW, yPos + BAR_Y1 - 2, COL_GREEN);
        }
        graphics.drawString(font, "0", x0, yPos + BAR_Y1 + 2, COL_GREY, false);
        String max = "4000";
        graphics.drawString(font, max, x1 - font.width(max), yPos + BAR_Y1 + 2, COL_GREY, false);

        String distText = target.far() ? "----" : ((int) Math.round(target.distanceM()) + " m");
        drawCentered(graphics, font, distText, x0 + (x1 - x0) / 2f, yPos + 208, 1.5f, COL_WHITE);
    }

    private static String label(String key) {
        return Component.translatable(key).getString();
    }

    private static void drawLamp(GuiGraphics graphics, Font font, int x, int y, String text,
                                 boolean lit, int color) {
        graphics.fill(x, y, x + 18, y + 14, lit ? color : 0xFF141E2C);
        int frame = lit ? color : 0xFF2B3648;
        graphics.fill(x, y, x + 18, y + 1, frame);
        graphics.fill(x, y + 13, x + 18, y + 14, frame);
        graphics.fill(x, y, x + 1, y + 14, frame);
        graphics.fill(x + 17, y, x + 18, y + 14, frame);
        int textColor = lit ? 0xFF05101A : COL_GREY;
        graphics.drawString(font, text, x + (18 - font.width(text)) / 2, y + 3, textColor, false);
    }

    private static void drawRight(GuiGraphics graphics, Font font, String text, int rightX, int y,
                                  float scale, int color) {
        float w = font.width(text) * scale;
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(rightX - w, y, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, text, 0, 0, color, false);
        pose.popPose();
    }

    private static void drawCentered(GuiGraphics graphics, Font font, String text, float cx, float cy,
                                     float scale, int color) {
        float w = font.width(text) * scale;
        float h = font.lineHeight * scale;
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx - w / 2f, cy - h / 2f, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, text, 0, 0, color, false);
        pose.popPose();
    }
}
