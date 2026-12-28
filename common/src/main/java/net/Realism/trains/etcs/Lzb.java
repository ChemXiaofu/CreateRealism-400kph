package net.Realism.trains.etcs;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * LZB (Linienzugbeeinflussung) driver display for the STM PZB/LZB mode, laid out like the
 * ICE 4 <b>MFD</b> (colour display, not the ICE 2 MFA LED unit) on top of the ETCS bezel:
 * <ul>
 *   <li>target distance: column <b>left of the dial</b> - solid yellow bar on the
 *       non-linear 0..4000 m ICE 4 scale (full beyond 4000 m), white scale labels, slanted
 *       yellow seven-segment readout above the bar stepping in 5 m (&le;100 m), 50 m
 *       (&le;1000 m) and 200 m (&gt;1000 m) increments and saturating at 12800 m;</li>
 *   <li>speedometer dial moved right by {@link #DIAL_SHIFT} to make room for that column
 *       (the baked dial art is re-blitted from the base texture, needle follows; no kph
 *       plate in LZB mode);</li>
 *   <li>target speed (Vziel): large slanted yellow seven-segment digits <b>inside the
 *       lower part of the dial face</b> (under the needle hub);</li>
 *   <li>allowed speed (Vsoll): a single red equilateral triangle on the dial rim at the live ETCS
 *       braking-curve value. No outer speed arc in LZB mode; the yellow diamond cruise
 *       marker (scroll-wheel throttle) is drawn on the same rim;</li>
 *   <li>status tile in the cell row under the dial: blue B (LZB ready) always; the red G
 *       lamp has three states - off (not drawn at all, no grey placeholder), steady
 *       (deceleration coming up) and blinking (decelerate now, combined with the warning
 *       tone); the Ü lamp is a standalone round blue lamp outside the panel, upper-left.</li>
 * </ul>
 * Supervision is metric only and capped at {@link #MAX_SPEED_KMH}; overspeed only warns,
 * the mod never applies the brakes itself.
 */
public final class Lzb {
    private Lzb() {}

    /** Highest speed supervised by LZB in the mod. */
    public static final int MAX_SPEED_KMH = 300;
    /**
     * Highest target distance shown by LZB in metres (12.8 km). The bar keeps the ICE 4 MFD
     * 0..4000 m scale and is simply full beyond 4000 m, but the digits keep counting up to
     * MAX_DISTANCE_M; targets further away (or none) are shown as MAX_DISTANCE_M.
     */
    public static final double MAX_DISTANCE_M = 12800.0;
    /**
     * G lamp thresholds against the permitted speed (Vsoll): steady when the train is within
     * 30 km/h of Vsoll while a braking point is ahead or Vsoll is running down; flashing when
     * it is within 10 km/h of Vsoll or already above it while decelerating.
     */
    public static final double G_STEADY_GAP_KMH = 30.0;
    public static final double G_FLASH_GAP_KMH = 10.0;
    /** Half period of the blinking G lamp (ms), same cadence as the TVM flashing indication. */
    private static final long G_FLASH_HALF_PERIOD_MS = 450;

    /**
     * G (Geschwindigkeitsüberschreitung) lamp states. OFF draws nothing at all; STEADY
     * (lit, red) warns that deceleration is coming up; FLASHING (red, blinking) demands
     * immediate deceleration and is accompanied by the warning tone.
     */
    public enum GState { OFF, STEADY, FLASHING }

    // ---- dial art shift in the base texture (used by ETCS#renderDmi / #renderLzbDialShift) ----
    /**
     * Texture pixels the dial art moves right so the distance column fits on its left. The
     * dial compartment ends at the divider line x=277; the art reaches x=246 and the red
     * marker sticks out to radius 113.5 from the dial centre, so the shift is capped at 16
     * (246+16 = 262, marker at 300 km/h reaches x~274) to keep both left of the divider.
     */
    public static final int DIAL_SHIFT = 16;
    /** Source rect of the baked dial art inside the 536x401 zoom texture (x 41..247 incl. the
     *  dim horizontal line left of the dial at x 42-57). */
    public static final int DIAL_SRC_X = 41;
    public static final int DIAL_SRC_Y = 20;
    public static final int DIAL_SRC_W = 206;
    public static final int DIAL_SRC_H = 192;

    // ---- distance column left of the dial ----
    private static final int BAR_X0 = 44;
    private static final int BAR_X1 = 51;
    private static final int BAR_TOP = 54;    // 4000 m
    private static final int BAR_BOTTOM = 210; // 0 m
    /** Non-linear ICE 4 bar scale: distance (m) and its height fraction from the bottom. */
    private static final int[] BAR_SCALE_M = {0, 100, 250, 500, 750, 1000, 2000, 3000, 4000};
    private static final float[] BAR_SCALE_FRAC = {0f, 0.09f, 0.19f, 0.32f, 0.43f, 0.55f, 0.69f, 0.84f, 1f};
    private static final float LABEL_SCALE = 0.65f;
    private static final int DIST_TOP = 34;
    /** LZB display increments (m) per range; the value counts down in these steps. */
    private static final int DIST_STEP_FINE = 5;   // up to 100 m
    private static final int DIST_STEP_MID = 50;   // up to 1000 m
    private static final int DIST_STEP_COARSE = 200; // above 1000 m

    // ---- MFD seven-segment readouts (narrow, slanted, chamfered strokes with dark outline) ----
    private static final float ITALIC = 0.17f;
    private static final int DIST_DIGIT_W = 6;
    private static final int DIST_DIGIT_H = 12;
    private static final int DIST_THICK = 2;
    private static final int DIST_GAP = 2;
    private static final int DIST_OUTLINE = 1;
    /** Target speed is embedded in the lower part of the dial face, on the dial centre line. */
    private static final int ZIEL_CENTER_X = 161;
    private static final int ZIEL_CENTER_Y = 187;
    private static final int ZIEL_DIGIT_W = 10;
    private static final int ZIEL_DIGIT_H = 24;
    private static final int ZIEL_THICK = 4;
    private static final int ZIEL_GAP = 3;
    private static final int ZIEL_OUTLINE = 2;

    // ---- standalone Ü lamp outside the panel, upper-left (panel coords x < 0) ----
    private static final int U_LAMP_CX = -22;
    private static final int U_LAMP_CY = 20;
    private static final int U_LAMP_R = 10;

    // ---- square blue B (LZB ready) / red G (overspeed, only while lit) tiles inside the cell
    // frames under the dial. The bezel's cell frames are at x 60/122/151/180/242 and y 215/242:
    // the 26 px squares sit in the frame interior (y 216-241), B against the left frame line
    // x=60 and G against the right frame line x=242, so the frame lines stay visible ----
    private static final int TILE_SIZE = 26;
    private static final int TILE_Y0 = 216;
    private static final int TILE_Y1 = TILE_Y0 + TILE_SIZE;
    private static final int TILE_B_X0 = 61;
    private static final int TILE_B_X1 = TILE_B_X0 + TILE_SIZE;
    private static final int TILE_G_X0 = 242 - TILE_SIZE;
    private static final int TILE_G_X1 = 242;

    // ---- Vsoll marker on the dial (dial centre after the shift, same scale as the ETCS dial) ----
    private static final float DIAL_CX = 161f;
    private static final float DIAL_CY = 124f;
    /** Equilateral triangle (height 9, side 9 * 2 / sqrt(3) ~= 10.4), apex pointing inward. */
    private static final float MARK_APEX_R = 104f;
    private static final float MARK_BASE_R = 113f;
    private static final float MARK_HALF_W = 5.2f;

    private static final int COL_LABEL = 0xFFE8EBF2;
    private static final int COL_YELLOW = 0xFFFFD84A;
    private static final int COL_OUTLINE = 0xFF06080A;
    private static final int COL_RED = 0xFFFF4040;
    private static final int COL_FRAME = 0xFF2B3648;
    private static final int COL_PLATE = 0xFF141B26;
    private static final int COL_TILE_BLUE = 0xFF00A2E8;
    private static final int COL_LAMP_BLUE = 0xFF00B4E8;
    private static final int COL_TILE_RED = 0xFFED1C24;

    /** Seven-segment pattern per digit ('0'..'9'); '-' lights only the middle bar. */
    private static final String[] SEVEN_SEG = {
            "abcdef", "bc", "abged", "abgcd", "fgbc", "afgcd", "afgedc", "abc", "abcdefg", "abcdfg"
    };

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
     * Target distance as shown on the LZB readout: rounded <b>down</b> to the display step
     * (5 m up to 100 m, 50 m up to 1000 m, 200 m above that) and saturated at
     * {@link #MAX_DISTANCE_M} (12800 m). A far/absent target therefore reads 12800.
     */
    public static int displayDistance(double distanceM) {
        if (!(distanceM < MAX_DISTANCE_M)) return (int) MAX_DISTANCE_M;
        if (distanceM <= 0) return 0;
        int d = (int) Math.floor(distanceM);
        if (d <= 100) return (d / DIST_STEP_FINE) * DIST_STEP_FINE;
        if (d <= 1000) return (d / DIST_STEP_MID) * DIST_STEP_MID;
        return (d / DIST_STEP_COARSE) * DIST_STEP_COARSE;
    }

    /**
     * Current allowed maximum speed: track limit from the active tram signs, capped at
     * {@link #MAX_SPEED_KMH}. Mirrors the server's {@code trackspeedlimit} derivation.
     */
    public static double currentMaxKmh(List<ETCS.SpeedLimit> limits) {
        double track = 400.0;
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

    /**
     * G lamp state for the current situation.
     * <ul>
     *   <li>Overspeed above Vsoll: {@link GState#FLASHING} (decelerate immediately).</li>
     *   <li>No deceleration announcement ({@code curveDropping} and
     *       {@code approachingBrakingZone} both false, i.e. the ETCS braking curve is steady
     *       / the limit is white): {@link GState#OFF}, even when the actual speed is close to
     *       Vsoll.</li>
     *   <li>Decelerating ({@code curveDropping}) and within {@link #G_FLASH_GAP_KMH} of Vsoll:
     *       {@link GState#FLASHING}; otherwise within {@link #G_STEADY_GAP_KMH}:
     *       {@link GState#STEADY} (deceleration coming up or in progress).</li>
     *   <li>Otherwise {@link GState#OFF}.</li>
     * </ul>
     *
     * @param curveDropping          {@code true} while the permitted speed (Vsoll) is falling on
     *                               the braking curve for an upcoming target
     * @param approachingBrakingZone {@code true} inside the ETCS warning braking distance
     */
    public static GState gLamp(double actualKmh, double allowedKmh, boolean curveDropping,
                               boolean approachingBrakingZone) {
        if (actualKmh > allowedKmh) return GState.FLASHING;
        if (!curveDropping && !approachingBrakingZone) return GState.OFF;
        double gap = allowedKmh - actualKmh;
        if (curveDropping && gap < G_FLASH_GAP_KMH) return GState.FLASHING;
        if (gap < G_STEADY_GAP_KMH) return GState.STEADY;
        return GState.OFF;
    }

    /**
     * Draws the red Vsoll triangle on the speedometer rim at the allowed speed (dial centre
     * is {@link #DIAL_CX}/{@link #DIAL_CY} after the shift). There is no outer speed arc;
     * the yellow diamond cruise marker is drawn separately by
     * {@link ETCStools#renderCruiseMarker}.
     */
    public static void renderAllowedMarker(GuiGraphics graphics, int xPos, int yPos, double allowedKmh) {
        double a = Math.toRadians(dialAngleDeg(allowedKmh));
        float ux = (float) Math.cos(a), uy = (float) Math.sin(a);
        float px = -uy, py = ux;
        float cx = xPos + DIAL_CX, cy = yPos + DIAL_CY;
        float ax = cx + ux * MARK_APEX_R, ay = cy + uy * MARK_APEX_R;
        float bx = cx + ux * MARK_BASE_R + px * MARK_HALF_W, by = cy + uy * MARK_BASE_R + py * MARK_HALF_W;
        float ex = cx + ux * MARK_BASE_R - px * MARK_HALF_W, ey = cy + uy * MARK_BASE_R - py * MARK_HALF_W;
        fillTriangle(graphics, ax, ay, bx, by, ex, ey, COL_RED);
    }

    /** Angle on the 400 km/h dial in degrees (0.9 deg/kmh up to 200, 0.5 up to 400). */
    private static double dialAngleDeg(double speedKmh) {
        double v = Math.max(0.0, Math.min(400.0, speedKmh));
        if (v <= 200.0) return -233.5 + 0.9 * v;
        return -53.5 + 0.5 * (v - 200.0);
    }

    /** Scanline-filled triangle in GUI units (no pose rotation needed). */
    private static void fillTriangle(GuiGraphics graphics, float ax, float ay,
                                     float bx, float by, float cx, float cy, int color) {
        float minY = Math.min(ay, Math.min(by, cy));
        float maxY = Math.max(ay, Math.max(by, cy));
        int y0 = (int) Math.floor(minY);
        int y1 = (int) Math.ceil(maxY);
        float[] xs = {ax, bx, cx};
        float[] ys = {ay, by, cy};
        for (int y = y0; y < y1; y++) {
            float py = y + 0.5f;
            float xMin = Float.MAX_VALUE, xMax = -Float.MAX_VALUE;
            for (int i = 0; i < 3; i++) {
                float x1 = xs[i], y1e = ys[i];
                float x2 = xs[(i + 1) % 3], y2e = ys[(i + 1) % 3];
                if ((py >= y1e && py < y2e) || (py >= y2e && py < y1e)) {
                    float t = (py - y1e) / (y2e - y1e);
                    float x = x1 + (x2 - x1) * t;
                    xMin = Math.min(xMin, x);
                    xMax = Math.max(xMax, x);
                }
            }
            if (xMin < xMax) {
                graphics.fill(Math.round(xMin), y, Math.round(xMax), y + 1, color);
            }
        }
    }

    /**
     * Draws the ICE 4 MFD style LZB quantities: standalone Ü lamp outside the panel, blue B /
     * red G status tiles under the dial, the distance column and the target speed.
     */
    public static void render(GuiGraphics graphics, Font font, int xPos, int yPos,
                              double allowedKmh, Target target, GState gLamp) {
        // Standalone Ü lamp (LZB transmission active) outside the panel, upper-left.
        drawUlamp(graphics, font, xPos + U_LAMP_CX, yPos + U_LAMP_CY);

        // Status tiles in the cell row under the dial: blue B is always lit (LZB ready). The
        // red G lamp is drawn only when it is on: steady while deceleration is coming up,
        // blinking (450 ms on/off) when the train must decelerate immediately. Off = nothing
        // is drawn at all (no grey placeholder).
        drawTile(graphics, font, xPos + TILE_B_X0, yPos + TILE_Y0, xPos + TILE_B_X1, yPos + TILE_Y1,
                "B", COL_TILE_BLUE);
        boolean gVisible = gLamp == GState.STEADY
                || (gLamp == GState.FLASHING && ((System.currentTimeMillis() / G_FLASH_HALF_PERIOD_MS) & 1L) == 0L);
        if (gVisible) {
            drawTile(graphics, font, xPos + TILE_G_X0, yPos + TILE_Y0, xPos + TILE_G_X1, yPos + TILE_Y1,
                    "G", COL_TILE_RED);
        }

        // ---- distance column left of the dial ----
        String distText = String.format(Locale.ROOT, "%04d", displayDistance(target.distanceM()));
        int distW = distText.length() * DIST_DIGIT_W + (distText.length() - 1) * DIST_GAP;
        drawSevenSegBlock(graphics, xPos + BAR_X1 - distW, yPos + DIST_TOP, distText,
                DIST_DIGIT_W, DIST_DIGIT_H, DIST_THICK, DIST_GAP, DIST_OUTLINE, COL_YELLOW);

        int bx0 = xPos + BAR_X0;
        int bx1 = xPos + BAR_X1;
        int yTop = yPos + BAR_TOP;
        int yBottom = yPos + BAR_BOTTOM;
        for (int i = 0; i < BAR_SCALE_M.length; i++) {
            // 0 m sits at the bottom of the bar, 4000 m at the top.
            float tickY = yBottom - BAR_SCALE_FRAC[i] * (yBottom - yTop);
            String label = Integer.toString(BAR_SCALE_M[i]);
            drawRight(graphics, font, label, bx0 - 4, tickY - font.lineHeight * LABEL_SCALE / 2f,
                    LABEL_SCALE, COL_LABEL);
            int ty = Math.round(tickY);
            graphics.fill(bx0 - 2, ty, bx0, ty + 1, COL_LABEL);
        }

        // Solid yellow bar (no LED segmentation on the MFD) over a dark plate. The bar scale
        // tops out at 4000 m; anything beyond (up to the 12800 m readout maximum) fills it.
        graphics.fill(bx0, yTop, bx1, yBottom, COL_PLATE);
        float frac = target.far() ? 1f : barFrac(target.distanceM());
        int litTop = Math.round(yBottom - frac * (yBottom - yTop));
        if (litTop < yBottom) {
            graphics.fill(bx0 + 1, litTop, bx1 - 1, yBottom - 1, COL_YELLOW);
        }
        graphics.fill(bx0, yTop, bx1, yTop + 1, COL_FRAME);
        graphics.fill(bx0, yBottom - 1, bx1, yBottom, COL_FRAME);
        graphics.fill(bx0, yTop, bx0 + 1, yBottom, COL_FRAME);
        graphics.fill(bx1 - 1, yTop, bx1, yBottom, COL_FRAME);

        // ---- target speed (Vziel) embedded in the lower part of the dial face ----
        String ziel = String.format(Locale.ROOT, "%03d", Math.max(0, Math.min(999, target.speedKmh())));
        float baseW = ziel.length() * ZIEL_DIGIT_W + (ziel.length() - 1) * ZIEL_GAP;
        float leftX = xPos + ZIEL_CENTER_X - (baseW + ITALIC * ZIEL_DIGIT_H) / 2f;
        drawSevenSegBlock(graphics, leftX, yPos + ZIEL_CENTER_Y - ZIEL_DIGIT_H / 2f, ziel,
                ZIEL_DIGIT_W, ZIEL_DIGIT_H, ZIEL_THICK, ZIEL_GAP, ZIEL_OUTLINE, COL_YELLOW);
    }

    /** Height fraction (0..1 from the bottom) of a distance on the non-linear bar scale. */
    private static float barFrac(double distanceM) {
        double d = Math.max(0.0, Math.min(MAX_DISTANCE_M, distanceM));
        for (int i = 1; i < BAR_SCALE_M.length; i++) {
            if (d <= BAR_SCALE_M[i]) {
                float f0 = BAR_SCALE_FRAC[i - 1], f1 = BAR_SCALE_FRAC[i];
                return f0 + (f1 - f0) * (float) ((d - BAR_SCALE_M[i - 1]) / (double) (BAR_SCALE_M[i] - BAR_SCALE_M[i - 1]));
            }
        }
        return 1f;
    }

    /** Square soft-key tile with a bold white letter (always lit). */
    private static void drawTile(GuiGraphics graphics, Font font, int x0, int y0, int x1, int y1,
                                 String letter, int color) {
        graphics.fill(x0, y0, x1, y1, color);
        float scale = 1.6f;
        float tw = font.width(letter) * scale;
        float th = font.lineHeight * scale;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate((x0 + x1) / 2f - tw / 2f, (y0 + y1) / 2f - th / 2f, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, letter, 0, 0, 0xFFFFFFFF, false);
        pose.popPose();
    }

    /** Standalone round blue Ü lamp (metal ring, like the ICE 4 desk lamp) outside the panel. */
    private static void drawUlamp(GuiGraphics graphics, Font font, int cx, int cy) {
        fillDisc(graphics, cx, cy, U_LAMP_R + 2, 0xFF969CA5);
        fillDisc(graphics, cx, cy, U_LAMP_R + 1, 0xFF5C626C);
        fillDisc(graphics, cx, cy, U_LAMP_R, 0xFF0E2030);
        fillDisc(graphics, cx, cy, U_LAMP_R - 1, COL_LAMP_BLUE);
        fillDisc(graphics, cx, cy, U_LAMP_R - 4, 0xFF46D6F8);
        fillDisc(graphics, cx - 3, cy - 4, 2, 0xFFAAF0FF);
        float tw = font.width("Ü");
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx - tw / 2f, cy - font.lineHeight / 2f + 1f, 0f);
        graphics.drawString(font, "Ü", 0, 0, 0xFFFFFFFF, false);
        pose.popPose();
    }

    private static void fillDisc(GuiGraphics graphics, int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.floor(Math.sqrt(r * r - dy * dy));
            graphics.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
        }
    }

    // -------------------------------------------------------------------- MFD seven-segment digits

    /**
     * Draws a slanted seven-segment readout with a dark outline, built from chamfered bars
     * (octagons) that meet at the corners so each digit reads as one continuous stroke, as
     * on the ICE 4 MFD. {@code leftX} is the left edge of the upright base box (bottom of the
     * digits); the top leans right by {@code ITALIC * h}.
     *
     * <p>The octagons are rasterised in Java into a small coverage grid (face plus every
     * outline offset in the -outlineR..outlineR square) and each covered run is drawn with
     * {@link GuiGraphics#fill}. The earlier Tesselator/vertex-buffer path with a sheared
     * model matrix produced no visible pixels in-game, so the proven fill path is used.</p>
     */
    private static void drawSevenSegBlock(GuiGraphics graphics, float leftX, float topY, String text,
                                          int w, int h, int t, int gap, int outlineR, int color) {
        List<float[][]> polys = new ArrayList<>();
        float baseX = leftX + ITALIC * h;
        for (int i = 0; i < text.length(); i++) {
            appendDigitPolys(polys, text.charAt(i), baseX + i * (w + gap), topY, w, h, t);
        }
        if (polys.isEmpty()) return;

        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (float[][] poly : polys) {
            for (int i = 0; i < poly[0].length; i++) {
                minX = Math.min(minX, poly[0][i]);
                maxX = Math.max(maxX, poly[0][i]);
                minY = Math.min(minY, poly[1][i]);
                maxY = Math.max(maxY, poly[1][i]);
            }
        }
        int gx0 = (int) Math.floor(minX) - outlineR - 1;
        int gy0 = (int) Math.floor(minY) - outlineR - 1;
        int cols = (int) Math.ceil(maxX) + outlineR + 1 - gx0 + 1;
        int rows = (int) Math.ceil(maxY) + outlineR + 1 - gy0 + 1;
        boolean[] cover = new boolean[cols * rows];
        // 1) dark outline: every offset in the (2r+1)^2 square except the centre, in COL_OUTLINE.
        if (outlineR > 0) {
            for (int oy = -outlineR; oy <= outlineR; oy++) {
                for (int ox = -outlineR; ox <= outlineR; ox++) {
                    if (ox == 0 && oy == 0) continue;
                    for (float[][] poly : polys) {
                        markPolygon(cover, cols, rows, gx0, gy0, poly, ox, oy);
                    }
                }
            }
            paintRuns(graphics, cover, cols, rows, gx0, gy0, COL_OUTLINE);
        }
        // 2) yellow face on top of the outline.
        Arrays.fill(cover, false);
        for (float[][] poly : polys) {
            markPolygon(cover, cols, rows, gx0, gy0, poly, 0, 0);
        }
        paintRuns(graphics, cover, cols, rows, gx0, gy0, color);
    }

    /** Fills every covered run of the grid with one {@link GuiGraphics#fill} call per run. */
    private static void paintRuns(GuiGraphics graphics, boolean[] cover, int cols, int rows,
                                  int gx0, int gy0, int color) {
        for (int r = 0; r < rows; r++) {
            int c = 0;
            while (c < cols) {
                if (!cover[r * cols + c]) {
                    c++;
                    continue;
                }
                int start = c;
                while (c < cols && cover[r * cols + c]) c++;
                graphics.fill(gx0 + start, gy0 + r, gx0 + c, gy0 + r + 1, color);
            }
        }
    }

    /** Adds the octagons of one seven-segment character, sheared and placed at (originX, topY). */
    private static void appendDigitPolys(List<float[][]> out, char c, float originX, float topY,
                                         int w, int h, int t) {
        float hw = h / 2f;
        float bev = t / 2f;
        if (c == '1') {
            // A single bar instead of two half segments: no notch in the middle.
            addOctagon(out, originX, topY, w - t, 0, w, h, bev);
            return;
        }
        String segs;
        if (c >= '0' && c <= '9') {
            segs = SEVEN_SEG[c - '0'];
        } else if (c == '-') {
            segs = "g";
        } else {
            return;
        }
        for (int s = 0; s < segs.length(); s++) {
            switch (segs.charAt(s)) {
                case 'a' -> addOctagon(out, originX, topY, 0, 0, w, t, bev);
                case 'g' -> addOctagon(out, originX, topY, 0, hw - t / 2f, w, hw + t / 2f, bev);
                case 'd' -> addOctagon(out, originX, topY, 0, h - t, w, h, bev);
                case 'b' -> addOctagon(out, originX, topY, w - t, 0, w, hw, bev);
                case 'c' -> addOctagon(out, originX, topY, w - t, hw, w, h, bev);
                case 'f' -> addOctagon(out, originX, topY, 0, 0, t, hw, bev);
                case 'e' -> addOctagon(out, originX, topY, 0, hw, t, h, bev);
                default -> { }
            }
        }
    }

    /**
     * Builds one chamfered rectangle (45 degree corners) in screen coordinates: the block is
     * placed at ({@code originX}, {@code topY}) and sheared so x grows by ITALIC per pixel
     * of height counted from the bottom (the top leans right).
     */
    private static void addOctagon(List<float[][]> out, float originX, float topY,
                                   float x0, float y0, float x1, float y1, float bev) {
        float be = Math.min(bev, Math.min((x1 - x0) / 3f, (y1 - y0) / 3f));
        float[] lx = {x0 + be, x1 - be, x1, x1, x1 - be, x0 + be, x0, x0};
        float[] ly = {y0, y0, y0 + be, y1 - be, y1, y1, y1 - be, y0 + be};
        float[] sx = new float[8];
        float[] sy = new float[8];
        for (int i = 0; i < 8; i++) {
            sx[i] = originX + lx[i] - ITALIC * ly[i];
            sy[i] = topY + ly[i];
        }
        out.add(new float[][]{sx, sy});
    }

    /** Marks the pixels of a convex polygon shifted by ({@code dx}, {@code dy}) in the grid. */
    private static void markPolygon(boolean[] lit, int cols, int rows, int gx0, int gy0,
                                    float[][] poly, int dx, int dy) {
        float[] xs = poly[0], ys = poly[1];
        int n = xs.length;
        float polyMinY = Float.MAX_VALUE, polyMaxY = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            polyMinY = Math.min(polyMinY, ys[i] + dy);
            polyMaxY = Math.max(polyMaxY, ys[i] + dy);
        }
        int rStart = Math.max(0, (int) Math.floor(polyMinY) - gy0);
        int rEnd = Math.min(rows, (int) Math.ceil(polyMaxY) - gy0);
        for (int r = rStart; r < rEnd; r++) {
            float py = gy0 + r + 0.5f - dy; // polygon-local scanline height
            float xMin = Float.MAX_VALUE, xMax = -Float.MAX_VALUE;
            boolean hit = false;
            for (int i = 0; i < n; i++) {
                int j = (i + 1) % n;
                float y1 = ys[i], y2 = ys[j];
                if ((py >= y1 && py < y2) || (py >= y2 && py < y1)) {
                    float x = xs[i] + (xs[j] - xs[i]) * (py - y1) / (y2 - y1);
                    xMin = Math.min(xMin, x);
                    xMax = Math.max(xMax, x);
                    hit = true;
                }
            }
            if (!hit) continue;
            int a = Math.max(0, Math.round(xMin) + dx - gx0);
            int b = Math.min(cols, Math.round(xMax) + dx - gx0);
            for (int c = a; c < b; c++) {
                lit[r * cols + c] = true;
            }
        }
    }

    private static void drawRight(GuiGraphics graphics, Font font, String text, float rightX, float y,
                                  float scale, int color) {
        float w = font.width(text) * scale;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(rightX - w, y, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, text, 0, 0, color, false);
        pose.popPose();
    }
}
