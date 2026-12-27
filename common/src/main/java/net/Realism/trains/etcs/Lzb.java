package net.Realism.trains.etcs;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;

import java.util.List;
import java.util.Locale;

/**
 * LZB (Linienzugbeeinflussung) driver display for the STM PZB/LZB mode, laid out like the
 * ICE 4 <b>MFD</b> (colour display, not the ICE 2 MFA LED unit) on top of the ETCS bezel:
 * <ul>
 *   <li>target distance: column <b>left of the dial</b> - solid yellow bar on the
 *       non-linear 0..4000 m scale, white scale labels, four slanted yellow seven-segment
 *       digits above the bar;</li>
 *   <li>speedometer dial moved right by {@link #DIAL_SHIFT} to make room for that column
 *       (the baked dial art is re-blitted from the base texture, needle follows; no kph
 *       plate in LZB mode);</li>
 *   <li>target speed (Vziel): large slanted yellow seven-segment digits <b>inside the
 *       lower part of the dial face</b> (under the needle hub);</li>
 *   <li>allowed speed (Vsoll): a single red equilateral triangle on the dial rim at the live ETCS
 *       braking-curve value. No outer speed arc in LZB mode; the yellow marker on the real
 *       MFD is the AFB cruise speed and is not drawn;</li>
 *   <li>status tiles in the cell row under the dial: blue B (LZB ready) and red G
 *       (overspeed); the Ü lamp is a standalone round blue lamp outside the panel, upper-left.</li>
 * </ul>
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

    // ---- dial art shift in the base texture (used by ETCS#renderDmi / #renderLzbDialShift) ----
    /** Texture pixels the dial art moves right so the distance column fits on its left. */
    public static final int DIAL_SHIFT = 30;
    /** Source rect of the baked dial art inside the 536x401 zoom texture. */
    public static final int DIAL_SRC_X = 44;
    public static final int DIAL_SRC_Y = 20;
    public static final int DIAL_SRC_W = 202;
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

    // ---- MFD seven-segment readouts (narrow, slanted, chamfered strokes with dark outline) ----
    private static final float ITALIC = 0.17f;
    private static final int DIST_DIGIT_W = 6;
    private static final int DIST_DIGIT_H = 12;
    private static final int DIST_THICK = 2;
    private static final int DIST_GAP = 2;
    private static final int DIST_OUTLINE = 1;
    /** Target speed is embedded in the lower part of the dial face, on the dial centre line. */
    private static final int ZIEL_CENTER_X = 173;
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

    // ---- square blue B (LZB ready) / red G (overspeed) tiles inside the cell frames under
    // the dial. The bezel's cell frames are at x 60/122/151/180/242 and y 215/242: the 26 px
    // squares sit in the frame interior (y 216-241), B against the left frame line x=60 and
    // G against the right frame line x=242, so the frame lines stay visible ----
    private static final int TILE_SIZE = 26;
    private static final int TILE_Y0 = 216;
    private static final int TILE_Y1 = TILE_Y0 + TILE_SIZE;
    private static final int TILE_B_X0 = 61;
    private static final int TILE_B_X1 = TILE_B_X0 + TILE_SIZE;
    private static final int TILE_G_X0 = 242 - TILE_SIZE;
    private static final int TILE_G_X1 = 242;

    // ---- Vsoll marker on the dial (dial centre after the shift, same scale as the ETCS dial) ----
    private static final float DIAL_CX = 173f;
    private static final float DIAL_CY = 124f;
    /** Equilateral triangle (height 9, side 9 * 2 / sqrt(3) ~= 10.4), apex pointing inward. */
    private static final float MARK_APEX_R = 104f;
    private static final float MARK_BASE_R = 113f;
    private static final float MARK_HALF_W = 5.2f;

    private static final int COL_GREY = 0xFF9AA0AA;
    private static final int COL_LABEL = 0xFFE8EBF2;
    private static final int COL_YELLOW = 0xFFFFD84A;
    private static final int COL_OUTLINE = 0xFF06080A;
    private static final int COL_GREEN = 0xFF35E05A;
    private static final int COL_RED = 0xFFFF4040;
    private static final int COL_FRAME = 0xFF2B3648;
    private static final int COL_PLATE = 0xFF141B26;
    private static final int COL_TILE_BLUE = 0xFF00A2E8;
    private static final int COL_LAMP_BLUE = 0xFF00B4E8;
    private static final int COL_TILE_RED = 0xFFED1C24;
    private static final int COL_TILE_OFF = 0xFF10151D;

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

    /**
     * Draws the red Vsoll triangle on the speedometer rim at the allowed speed (dial centre
     * is {@link #DIAL_CX}/{@link #DIAL_CY} after the shift). This is the only marker on the
     * LZB dial; there is no outer speed arc and no yellow AFB marker.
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

    /** Angle on the 400 km/h dial in degrees (0.9 deg/kmh up to 200, 0.5 up to 420). */
    private static double dialAngleDeg(double speedKmh) {
        double v = Math.max(0.0, Math.min(420.0, speedKmh));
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
                              double allowedKmh, Target target, boolean overspeed) {
        // Standalone Ü lamp (LZB transmission active) outside the panel, upper-left.
        drawUlamp(graphics, font, xPos + U_LAMP_CX, yPos + U_LAMP_CY);

        // Status tiles in the cell row under the dial: B (blue, LZB ready) and G (red when
        // the train is travelling too fast, dark otherwise).
        drawTile(graphics, font, xPos + TILE_B_X0, yPos + TILE_Y0, xPos + TILE_B_X1, yPos + TILE_Y1,
                "B", COL_TILE_BLUE, true);
        drawTile(graphics, font, xPos + TILE_G_X0, yPos + TILE_Y0, xPos + TILE_G_X1, yPos + TILE_Y1,
                "G", COL_TILE_RED, overspeed);

        // ---- distance column left of the dial ----
        String distText = target.far()
                ? "----"
                : String.format(Locale.ROOT, "%04d", Math.min(9999, Math.max(0, (int) Math.round(target.distanceM()))));
        int distW = distText.length() * DIST_DIGIT_W + (distText.length() - 1) * DIST_GAP;
        drawSevenSegBlock(graphics, xPos + BAR_X1 - distW, yPos + DIST_TOP, distText,
                DIST_DIGIT_W, DIST_DIGIT_H, DIST_THICK, DIST_GAP, DIST_OUTLINE, COL_YELLOW);

        int bx0 = xPos + BAR_X0;
        int bx1 = xPos + BAR_X1;
        int yTop = yPos + BAR_TOP;
        int yBottom = yPos + BAR_BOTTOM;
        for (int i = 0; i < BAR_SCALE_M.length; i++) {
            float tickY = barY(yBottom - yTop, i) + yTop;
            String label = Integer.toString(BAR_SCALE_M[i]);
            drawRight(graphics, font, label, bx0 - 4, tickY - font.lineHeight * LABEL_SCALE / 2f,
                    LABEL_SCALE, COL_LABEL);
            int ty = Math.round(tickY);
            graphics.fill(bx0 - 2, ty, bx0, ty + 1, COL_LABEL);
        }

        // Solid yellow bar (no LED segmentation on the MFD) over a dark plate.
        graphics.fill(bx0, yTop, bx1, yBottom, COL_PLATE);
        float frac = target.far() ? 1f : barFrac(target.distanceM());
        int litTop = Math.round(yBottom - frac * (yBottom - yTop));
        if (litTop < yBottom && litTop > yTop) {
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

    /** Y coordinate of scale label {@code index} inside a bar of the given height. */
    private static float barY(int barHeight, int index) {
        return -BAR_SCALE_FRAC[index] * barHeight;
    }

    /** Square soft-key tile with a bold white letter, lit or dark. */
    private static void drawTile(GuiGraphics graphics, Font font, int x0, int y0, int x1, int y1,
                                 String letter, int color, boolean lit) {
        graphics.fill(x0, y0, x1, y1, lit ? color : COL_TILE_OFF);
        if (!lit) {
            graphics.fill(x0, y0, x1, y0 + 1, COL_FRAME);
            graphics.fill(x0, y1 - 1, x1, y1, COL_FRAME);
            graphics.fill(x0, y0, x0 + 1, y1, COL_FRAME);
            graphics.fill(x1 - 1, y0, x1, y1, COL_FRAME);
        }
        float scale = 1.6f;
        float tw = font.width(letter) * scale;
        float th = font.lineHeight * scale;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate((x0 + x1) / 2f - tw / 2f, (y0 + y1) / 2f - th / 2f, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, letter, 0, 0, lit ? 0xFFFFFFFF : COL_GREY, false);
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
     * on the ICE 4 MFD. {@code leftX} is the left edge of the upright base box; the top
     * leans right by {@code ITALIC * h}.
     */
    private static void drawSevenSegBlock(GuiGraphics graphics, float leftX, float topY, String text,
                                          int w, int h, int t, int gap, int outlineR, int color) {
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(leftX + ITALIC * h, topY, 0f);
        // Shear x' = x - ITALIC * y so the top of each digit leans right. PoseStack in this
        // version only accepts Quaternions, so the shear is multiplied into a copy of the
        // current pose matrix and passed straight to the vertex buffer.
        Matrix4f shear = new Matrix4f().m01(-ITALIC);
        Matrix4f matrix = new Matrix4f(pose.last().pose()).mul(shear);

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        Tesselator tesselator = Tesselator.getInstance();
        BufferBuilder buffer = tesselator.getBuilder();
        buffer.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (int ox = -outlineR; ox <= outlineR; ox++) {
            for (int oy = -outlineR; oy <= outlineR; oy++) {
                if (ox == 0 && oy == 0) continue;
                emitDigits(buffer, matrix, text, w, h, t, gap, ox, oy, COL_OUTLINE);
            }
        }
        emitDigits(buffer, matrix, text, w, h, t, gap, 0, 0, color);
        tesselator.end();
        RenderSystem.disableBlend();
        pose.popPose();
    }

    private static void emitDigits(BufferBuilder buffer, Matrix4f m, String text, int w, int h, int t,
                                   int gap, float dx, float dy, int color) {
        float r = ((color >> 16) & 0xFF) / 255f;
        float g = ((color >> 8) & 0xFF) / 255f;
        float b = (color & 0xFF) / 255f;
        float a = ((color >>> 24) & 0xFF) / 255f;
        float hw = h / 2f;
        float bev = t / 2f;
        for (int i = 0; i < text.length(); i++) {
            float X = dx + i * (w + gap);
            float Y = dy;
            char c = text.charAt(i);
            if (c == '1') {
                // A single bar instead of two half segments: no notch in the middle.
                emitOctagon(buffer, m, X + w - t, Y, X + w, Y + h, bev, r, g, b, a);
                continue;
            }
            String segs;
            if (c >= '0' && c <= '9') {
                segs = SEVEN_SEG[c - '0'];
            } else if (c == '-') {
                segs = "g";
            } else {
                continue;
            }
            for (int s = 0; s < segs.length(); s++) {
                switch (segs.charAt(s)) {
                    case 'a' -> emitOctagon(buffer, m, X, Y, X + w, Y + t, bev, r, g, b, a);
                    case 'g' -> emitOctagon(buffer, m, X, Y + hw - t / 2f, X + w, Y + hw + t / 2f, bev, r, g, b, a);
                    case 'd' -> emitOctagon(buffer, m, X, Y + h - t, X + w, Y + h, bev, r, g, b, a);
                    case 'b' -> emitOctagon(buffer, m, X + w - t, Y, X + w, Y + hw, bev, r, g, b, a);
                    case 'c' -> emitOctagon(buffer, m, X + w - t, Y + hw, X + w, Y + h, bev, r, g, b, a);
                    case 'f' -> emitOctagon(buffer, m, X, Y, X + t, Y + hw, bev, r, g, b, a);
                    case 'e' -> emitOctagon(buffer, m, X, Y + hw, X + t, Y + h, bev, r, g, b, a);
                    default -> { }
                }
            }
        }
    }

    /** Emits a rectangle with chamfered (45 degree) corners as a triangle fan. */
    private static void emitOctagon(BufferBuilder buffer, Matrix4f m, float x0, float y0, float x1, float y1,
                                    float bev, float r, float g, float b, float a) {
        float be = Math.min(bev, Math.min((x1 - x0) / 3f, (y1 - y0) / 3f));
        float[] xs = {x0 + be, x1 - be, x1, x1, x1 - be, x0 + be, x0, x0};
        float[] ys = {y0, y0, y0 + be, y1 - be, y1, y1, y1 - be, y0 + be};
        for (int i = 1; i < 7; i++) {
            vertex(buffer, m, xs[0], ys[0], r, g, b, a);
            vertex(buffer, m, xs[i], ys[i], r, g, b, a);
            vertex(buffer, m, xs[i + 1], ys[i + 1], r, g, b, a);
        }
    }

    private static void vertex(BufferBuilder buffer, Matrix4f m, float x, float y,
                               float r, float g, float b, float a) {
        buffer.vertex(m, x, y, 0f).color(r, g, b, a).endVertex();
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
