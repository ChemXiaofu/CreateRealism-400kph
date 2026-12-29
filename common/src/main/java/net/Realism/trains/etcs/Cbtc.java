package net.Realism.trains.etcs;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.Realism.trains.RouteSchematic;
import net.minecraft.resources.ResourceLocation;

import java.util.Locale;

/**
 * CBTC driver-machine interface, following 附件A of
 * 《城市轨道交通信号系统运营技术规范（试行）》 (25 display zones).
 * <p>
 * The static artwork (dial ticks 0-160 km/h, log distance scale, zone outlines) lives in
 * {@code textures/cbtc.png}; live values, the needle, the limit/recommended markers and the
 * bottom menu bar are drawn here. CBTC is a completely separate screen from ETCS, not a
 * variant of the ETCS bezel.
 */
public final class Cbtc {
    private Cbtc() {}

    /** Highest speed supervised by CBTC in the mod. */
    public static final int MAX_SPEED_KMH = 160;
    /** Recommended speed is the speed limit minus this margin (km/h). */
    public static final int RECOMMENDED_MARGIN_KMH = 5;
    /** The distance bar is logarithmic from 1 m to this maximum. */
    public static final double MAX_DISTANCE_M = 1000.0;

    // Dial geometry, kept in sync with make_cbtc_texture.py.
    private static final int DIAL_CX = 264;
    private static final int DIAL_CY = 196;
    private static final int R_ARC = 140;
    private static final double R_MARKER_BASE = 153.0;
    private static final double R_MARKER_APEX = 141.0;
    private static final double MARKER_HALF_WIDTH = 6.0;

    // 2区 bar geometry, kept in sync with make_cbtc_texture.py.
    private static final int BAR_X0 = 54;
    private static final int BAR_X1 = 76;
    private static final int BAR_Y0 = 112;
    private static final int BAR_Y1 = 292;

    // 12区 menu button geometry (shared with the click zone in ETCSGui).
    public static final int MENU_X = 432;
    public static final int MENU_Y = 18;
    public static final int MENU_W = 88;
    public static final int MENU_H = 40;

    // Bottom menu bar geometry (shared with the click zones in ETCSGui).
    public static final int BAR_TOP = 354;
    public static final int BTN_Y = 360;
    public static final int BTN_H = 34;
    public static final int TIME_X = 8;
    public static final int TIME_W = 98;
    public static final int BTN_MAIN_X = 110;
    public static final int BTN_MAIN_W = 62;
    public static final int BTN_ROUTE_X = 174;
    public static final int BTN_ROUTE_W = 64;
    public static final int BTN_TRAIN_X = 240;
    public static final int BTN_TRAIN_W = 64;
    public static final int BTN_STM_X = 306;
    public static final int BTN_STM_W = 62;
    public static final int BTN_UP_X = 372;
    public static final int BTN_DOWN_X = 408;
    public static final int BTN_OK_X = 444;
    public static final int BTN_NAV_W = 34;
    /** ATO (automatic train operation) toggle, right of the OK key. */
    public static final int BTN_ATO_X = 480;
    public static final int BTN_ATO_W = 48;

    // Information prompt area (same role as the ETCS message window), bottom-right above the
    // bottom menu bar, at the position of the yellow box in 附件A 图2.
    private static final int INFO_X = 350;
    private static final int INFO_Y = 292;
    private static final int INFO_W = 172;
    private static final int INFO_H = 58;

    private static final int COL_WHITE = 0xFFFFFFFF;
    private static final int COL_GREY = 0xFF9AA0AA;
    private static final int COL_DARK = 0xFF020A14;
    private static final int COL_ORANGE = 0xFFEA9100;
    private static final int COL_RED = 0xFFBD0000;
    private static final int COL_YELLOW = 0xFFFFF200;
    private static final int COL_GREEN = 0xFF2D9033;
    private static final int COL_DEEP_BLUE = 0xFF2597E6;

    /**
     * 11区 skip-stop icon (跳停), extracted unchanged from the specification's Table 10 icon.
     * Shown under the CTC level label (13/14区 column) when the destination differs from the
     * next station; the spec's blank initial state is represented by drawing nothing.
     */
    private static final ResourceLocation SKIP_STOP_ICON =
            new ResourceLocation("realism:textures/cbtc_skip.png");
    private static final int SKIP_ICON_X = 445;
    private static final int SKIP_ICON_Y = 157;
    private static final int SKIP_ICON_W = 62;
    private static final int SKIP_ICON_H = 29;

    /** Clamps a synced allowed speed to the CBTC ceiling. Negative/unsynced values mean 160. */
    public static double clampLimit(double limitKmh) {
        if (Double.isNaN(limitKmh) || limitKmh < 0) return MAX_SPEED_KMH;
        return Math.min(MAX_SPEED_KMH, limitKmh);
    }

    /** Recommended speed (yellow marker): speed limit minus 5 km/h, never below zero. */
    public static double recommendedSpeed(double limitKmh) {
        return Math.max(0.0, limitKmh - RECOMMENDED_MARGIN_KMH);
    }

    /**
     * Draws the whole live CBTC screen on top of the cbtc.png background.
     *
     * @param actualSpeedKmh  current train speed
     * @param limitKmh        current speed limit (red marker / target speed), already clamped
     * @param targetDistanceM distance to the next restriction in metres (may be huge/infinite)
     * @param destination     route destination station name, empty when none
     * @param nextStation     next station along the route, empty when unknown
     * @param dayTimeTicks    world day time in ticks (for 23区 clock)
     * @param overlayOpen     true while a menu overlay covers the screen (hides messages)
     * @param atoEnabled      whether CBTC ATO automatic train operation is engaged
     * @param shortestStopM   shortest stopping distance (m) at the current speed, for the band
     */
    public static void render(GuiGraphics graphics, int xPos, int yPos, double actualSpeedKmh,
                              double limitKmh, double targetDistanceM, String destination,
                              String nextStation, long dayTimeTicks, boolean overlayOpen,
                              boolean atoEnabled, boolean showSchematic, RouteSchematic schematic,
                              double shortestStopM) {
        Font font = net.minecraft.client.Minecraft.getInstance().font;
        double limit = clampLimit(limitKmh);
        double recommended = recommendedSpeed(limit);
        double speed = Math.max(0.0, actualSpeedKmh);

        renderOverspeedBlock(graphics, xPos, yPos, speed, limit, recommended);
        renderTargetSpeedAndDistance(graphics, font, xPos, yPos, limit, targetDistanceM);
        // In AM mode the recommended speed marker is not displayed (标准 A.2.3).
        renderDial(graphics, font, xPos, yPos, speed, limit, recommended, !atoEnabled);
        renderStationNames(graphics, font, xPos, yPos, destination, nextStation);
        renderModeLabels(graphics, font, xPos, yPos, atoEnabled);
        renderSkipStopIcon(graphics, xPos, yPos, destination, nextStation);
        renderBottomBar(graphics, font, xPos, yPos, dayTimeTicks, atoEnabled);
        if (!overlayOpen) {
            renderMessageWindow(graphics, font, xPos, yPos);
        }
        if (showSchematic) {
            renderSchematic(graphics, xPos, yPos, schematic, shortestStopM, targetDistanceM);
        }
    }

    /**
     * 11区 skip-stop icon, placed below the CTC control-level label as requested. Visible only
     * when the destination is known, the next station is known, and the two differ (i.e. the
     * train will pass the next station without stopping). The specification's initial state
     * is empty, so nothing is drawn otherwise.
     */
    private static void renderSkipStopIcon(GuiGraphics graphics, int xPos, int yPos,
                                           String destination, String nextStation) {
        if (destination == null || nextStation == null) return;
        String dest = destination.trim();
        String next = nextStation.trim();
        if (dest.isEmpty() || next.isEmpty() || dest.equals(next)) return;
        graphics.blit(SKIP_STOP_ICON, xPos + SKIP_ICON_X, yPos + SKIP_ICON_Y, 0, 0,
                SKIP_ICON_W, SKIP_ICON_H, SKIP_ICON_W, SKIP_ICON_H);
    }

    /** 1区: dark when normal, orange above recommended speed, red above the limit. */
    private static void renderOverspeedBlock(GuiGraphics graphics, int xPos, int yPos,
                                             double speed, double limit, double recommended) {
        int color;
        boolean overLimit = limit <= 0.0 ? speed > 0.0 : speed > limit;
        if (overLimit) {
            color = COL_RED;
        } else if (speed > recommended) {
            color = COL_ORANGE;
        } else {
            color = COL_DARK;
        }
        graphics.fill(xPos + 18, yPos + 12, xPos + 93, yPos + 61, color);
    }

    /**
     * 2区: target speed digits above the logarithmic distance bar, distance digits below.
     * Bar colour follows Table 2 (target speed v and distance s).
     */
    private static void renderTargetSpeedAndDistance(GuiGraphics graphics, Font font, int xPos, int yPos,
                                                     double limit, double targetDistanceM) {
        String target = String.valueOf((int) Math.round(limit));
        drawCentered(graphics, font, target, xPos + 65, yPos + 82, 2.0f, COL_WHITE);

        boolean far = Double.isNaN(targetDistanceM) || targetDistanceM > 1_000_000;
        double distance = far ? Double.POSITIVE_INFINITY : Math.max(0.0, targetDistanceM);

        // Bar fill: logarithmic between 1 m and 1000 m, clamped at both ends.
        int barHeight = BAR_Y1 - BAR_Y0;
        int filled;
        if (far || distance >= MAX_DISTANCE_M) {
            filled = barHeight;
        } else if (distance <= 1.0) {
            filled = 0;
        } else {
            filled = (int) Math.round(Math.log10(distance) / Math.log10(MAX_DISTANCE_M) * barHeight);
        }
        if (filled > 0) {
            int color = barColor(limit, distance);
            graphics.fill(xPos + BAR_X0 + 2, yPos + BAR_Y1 - filled,
                    xPos + BAR_X1 - 1, yPos + BAR_Y1, color);
        }

        String distanceText = far ? "----" : ((int) Math.round(distance)) + " m";
        drawCentered(graphics, font, fit(font, distanceText, 92), xPos + 65, yPos + 303, 1.0f, COL_WHITE);
    }

    /** Table 2: bar colour from target speed v and target distance s. */
    private static int barColor(double limit, double distance) {
        boolean far = Double.isInfinite(distance);
        if (limit >= 60.0) return COL_GREEN;
        if (limit >= 25.0) {
            // 25 <= v < 60: green for s > 300 and 150 <= s <= 300, yellow below 150.
            return (!far && distance < 150.0) ? COL_YELLOW : COL_GREEN;
        }
        if (limit > 0.0) {
            // 0 < v < 25: green for s > 300, yellow otherwise.
            return (!far && distance > 300.0) ? COL_GREEN : COL_YELLOW;
        }
        // v == 0: green for s > 300, yellow 150..300, red below 150.
        if (far || distance > 300.0) return COL_GREEN;
        if (distance >= 150.0) return COL_YELLOW;
        return COL_RED;
    }

    /** 3区: 0-160 dial with red limit arc, optional yellow recommended / red limit triangles, needle and digital speed. */
    private static void renderDial(GuiGraphics graphics, Font font, int xPos, int yPos,
                                   double speed, double limit, double recommended, boolean showRecommended) {
        int cx = xPos + DIAL_CX;
        int cy = yPos + DIAL_CY;

        // Red arc from the emergency-brake trigger speed (limit) up to the dial maximum.
        for (double v = Math.min(limit, MAX_SPEED_KMH); v <= MAX_SPEED_KMH; v += 0.6) {
            double[] p = polar(DIAL_CX, DIAL_CY, R_ARC, speedAngle(v));
            int px = xPos + (int) Math.round(p[0]);
            int py = yPos + (int) Math.round(p[1]);
            graphics.fill(px - 1, py - 1, px + 2, py + 2, COL_RED);
        }

        // Limit marker (red) and recommended marker (yellow). Recommended is drawn first so the
        // limit stays on top if both fall close together. Automatic (AM) driving hides the
        // recommended marker.
        if (showRecommended) {
            drawMarker(graphics, xPos, yPos, recommended, COL_YELLOW);
        }
        drawMarker(graphics, xPos, yPos, limit, COL_RED);

        // Needle: local up direction rotated clockwise by (speed - 80) * 1.5 degrees.
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx, cy, 0f);
        float rotation = (float) ((Math.min(speed, MAX_SPEED_KMH) - 80.0) * 1.5);
        pose.mulPose(Axis.ZP.rotationDegrees(rotation));
        graphics.fill(-2, -130, 2, -26, COL_WHITE);
        pose.popPose();

        // Hub circle with the digital actual speed.
        fillCircle(graphics, cx, cy, 28, COL_WHITE);
        fillCircle(graphics, cx, cy, 26, 0xFF05101C);
        drawCentered(graphics, font, String.valueOf((int) Math.round(speed)), cx, cy, 1.7f, COL_WHITE);
        // Speed unit below the dial.
        drawCentered(graphics, font, "km/h", cx, cy + 96, 1.0f, COL_WHITE);
    }

    private static void drawMarker(GuiGraphics graphics, int xPos, int yPos, double speed, int color) {
        double ang = Math.toRadians(speedAngle(speed));
        double ux = Math.cos(ang), uy = -Math.sin(ang);
        double tx = -uy, ty = ux;
        double ax = DIAL_CX + ux * R_MARKER_APEX;
        double ay = DIAL_CY + uy * R_MARKER_APEX;
        double bx = DIAL_CX + ux * R_MARKER_BASE;
        double by = DIAL_CY + uy * R_MARKER_BASE;
        fillTriangle(graphics,
                xPos + (int) Math.round(ax), yPos + (int) Math.round(ay),
                xPos + (int) Math.round(bx + tx * MARKER_HALF_WIDTH),
                yPos + (int) Math.round(by + ty * MARKER_HALF_WIDTH),
                xPos + (int) Math.round(bx - tx * MARKER_HALF_WIDTH),
                yPos + (int) Math.round(by - ty * MARKER_HALF_WIDTH), color);
    }

    /** Math angle for a speed on the dial: 0 at 210 deg (lower-left), 160 at -30 deg (lower-right). */
    private static double speedAngle(double v) {
        return 210.0 - 240.0 * (v / MAX_SPEED_KMH);
    }

    /** 8区 destination and 9区 next station (deep blue names). */
    private static void renderStationNames(GuiGraphics graphics, Font font, int xPos, int yPos,
                                           String destination, String nextStation) {
        String destLabel = net.minecraft.network.chat.Component
                .translatable("realism.gui.etcs.cbtc.destination").getString();
        String nextLabel = net.minecraft.network.chat.Component
                .translatable("realism.gui.etcs.cbtc.next_station").getString();
        graphics.drawString(font, destLabel, xPos + 104, yPos + 9, COL_DEEP_BLUE, false);
        graphics.drawString(font, nextLabel, xPos + 268, yPos + 9, COL_DEEP_BLUE, false);
        if (destination != null && !destination.isBlank()) {
            drawFitted(graphics, font, destination, xPos + 104, yPos + 25, 142, 1.15f, COL_DEEP_BLUE);
        }
        if (nextStation != null && !nextStation.isBlank()) {
            drawFitted(graphics, font, nextStation, xPos + 268, yPos + 25, 142, 1.15f, COL_DEEP_BLUE);
        }
    }

    // 12区 CBTC settings menu (opened by the MENU key). It is CBTC's own menu, independent of
    // the ETCS route / train / STM settings pages, and configures the CBTC-specific options
    // such as the block system (moving vs quasi-moving block) and the safety margin.
    public static final int MENU_PANEL_X = 148;
    public static final int MENU_PANEL_Y = 92;
    public static final int MENU_PANEL_W = 240;
    public static final int MENU_PANEL_H = 178;
    public static final int MENU_ROWS_Y = MENU_PANEL_Y + 34;
    public static final int MENU_ROW_H = 26;
    public static final int MENU_ROW_COUNT = 4;

    /** Row index under a click inside the CBTC menu panel, or -1 outside any row. */
    public static int menuRowAt(double dmiX, double dmiY) {
        if (dmiX < MENU_PANEL_X || dmiX >= MENU_PANEL_X + MENU_PANEL_W
                || dmiY < MENU_PANEL_Y || dmiY >= MENU_PANEL_Y + MENU_PANEL_H) {
            return -1;
        }
        int row = (int) Math.floor((dmiY - (MENU_ROWS_Y - 4)) / MENU_ROW_H);
        return row >= 0 && row < MENU_ROW_COUNT ? row : -1;
    }

    /** Whether the point lies inside the menu panel (used to swallow panel clicks). */
    public static boolean menuPanelHit(double dmiX, double dmiY) {
        return dmiX >= MENU_PANEL_X && dmiX < MENU_PANEL_X + MENU_PANEL_W
                && dmiY >= MENU_PANEL_Y && dmiY < MENU_PANEL_Y + MENU_PANEL_H;
    }

    /**
     * Draws the CBTC settings menu: block system toggle, safety margin (automatic = 2
     * carriage lengths, or a manually edited value that can only be larger), and Back.
     *
     * @param effectiveMarginM margin currently in force (metres)
     * @param marginAuto       true when the margin follows the automatic minimum
     * @param autoMarginM      automatic minimum margin in metres (2 carriage lengths)
     * @param editingMargin    true while the margin row is being edited
     * @param draftMarginM     value being edited; 0 means automatic
     */
    public static void renderMenu(GuiGraphics graphics, Font font, int xPos, int yPos,
                                  boolean movingBlock, double effectiveMarginM, boolean marginAuto,
                                  double autoMarginM, boolean showSchematic, int selectedIndex,
                                  boolean editingMargin, double draftMarginM) {
        int x0 = xPos + MENU_PANEL_X;
        int y0 = yPos + MENU_PANEL_Y;
        int w = MENU_PANEL_W;
        int h = MENU_PANEL_H;
        final int amber = 0xFFFFB300;

        graphics.fill(x0, y0, x0 + w, y0 + h, 0xF008101C);
        graphics.fill(x0, y0, x0 + w, y0 + 1, 0xFF2B3648);
        graphics.fill(x0, y0 + h - 1, x0 + w, y0 + h, 0xFF2B3648);
        graphics.fill(x0, y0, x0 + 1, y0 + h, 0xFF2B3648);
        graphics.fill(x0 + w - 1, y0, x0 + w, y0 + h, 0xFF2B3648);

        String title = Component.translatable("realism.gui.etcs.cbtc.menu.title").getString();
        graphics.drawString(font, title, x0 + 8, y0 + 7, COL_DEEP_BLUE, false);
        graphics.fill(x0 + 6, y0 + 20, x0 + w - 6, y0 + 21, 0xFF2B3648);

        int rowY = y0 + (MENU_ROWS_Y - MENU_PANEL_Y);
        String blockLabel = Component.translatable("realism.gui.etcs.cbtc.menu.moving_block").getString();
        String blockValue = Component.translatable(movingBlock ? "realism.etcs.cbtc.block.moving"
                : "realism.etcs.cbtc.block.quasi").getString();
        drawMenuRow(graphics, font, x0, w, rowY, blockLabel, blockValue, selectedIndex == 0, false, amber);

        String marginLabel = Component.translatable("realism.gui.etcs.cbtc.menu.margin").getString();
        double shownMargin = editingMargin ? draftMarginM : effectiveMarginM;
        boolean shownAuto = editingMargin ? draftMarginM <= 0 : marginAuto;
        String marginValue = shownAuto
                ? Component.translatable("realism.etcs.cbtc.margin.auto", formatMeters(autoMarginM)).getString()
                : Component.translatable("realism.etcs.cbtc.margin.manual", formatMeters(shownMargin)).getString();
        drawMenuRow(graphics, font, x0, w, rowY + MENU_ROW_H, marginLabel, marginValue, selectedIndex == 1,
                editingMargin, amber);

        String schematicLabel = Component.translatable("realism.gui.etcs.cbtc.menu.schematic").getString();
        String schematicValue = Component.translatable(showSchematic
                ? "realism.etcs.cbtc.toggle.on" : "realism.etcs.cbtc.toggle.off").getString();
        drawMenuRow(graphics, font, x0, w, rowY + 2 * MENU_ROW_H, schematicLabel, schematicValue,
                selectedIndex == 2, false, amber);

        String backLabel = Component.translatable("realism.gui.etcs.cbtc.menu.back").getString();
        drawMenuRow(graphics, font, x0, w, rowY + 3 * MENU_ROW_H, backLabel, "", selectedIndex == 3, false, amber);

        String hint = Component.translatable(editingMargin ? "realism.etcs.cbtc.menu.hint_edit"
                : "realism.etcs.cbtc.menu.hint").getString();
        graphics.drawString(font, hint, x0 + 8, y0 + h - 14, COL_GREY, false);
    }

    // ------------------------------------------------------------------ ahead schematic strip

    /** The schematic strip is appended directly below the 401 px CBTC screen when enabled. */
    public static final int SCHEMATIC_Y = 401;
    public static final int SCHEMATIC_HEIGHT = 58;
    private static final float SCHEMATIC_X0 = 26f;
    private static final float SCHEMATIC_X1 = 528f;
    private static final float SCHEMATIC_LINE_Y = 31f;
    private static final float SCHEMATIC_UP_Y = 15f;
    private static final float SCHEMATIC_DOWN_Y = 46f;
    private static final float SCHEMATIC_CURVE_W = 24f;
    private static final double SCHEMATIC_RANGE_M = RouteSchematic.RANGE_M;

    private static final int SCH_BG = 0xFF000C19;
    private static final int SCH_BORDER = 0xFF1E2C3E;
    private static final int SCH_TRACK = 0xFFD6DCE2;
    private static final int SCH_BRANCH = 0xFF5C6B81;
    private static final int SCH_SIGNAL_GREEN = 0xFF34C45C;
    private static final int SCH_SIGNAL_RED = 0xFFE84A50;
    private static final int SCH_SIGNAL_YELLOW = 0xFFFFC83C;
    private static final int SCH_TRAIN_FILL = 0xFFF2B01E;
    private static final int SCH_TRAIN_EDGE = 0xFFFFDC78;
    private static final int SCH_GUARD = 0xFFE84A50;
    /** Yellow upright triangle below the track marking the ATP target stop point shown by the distance bar. */
    private static final int SCH_TARGET_STOP = 0xFFFFC83C;
    /** Translucent green glow along the route covering the shortest stopping distance at the current speed. */
    private static final int SCH_STOP_BAND = 0x592BD889;
    /** Bright end bar marking where the safe-stop band ends (stopping point within range). */
    private static final int SCH_STOP_CAP = 0xFF6BF0A8;
    /** Length over which the band fades out when the range ends without a stop target. */
    private static final float SCH_STOP_FADE = 26f;

    private static float schematicX(double distance) {
        double clamped = Math.max(0.0, Math.min(SCHEMATIC_RANGE_M, distance));
        return (float) (SCHEMATIC_X0 + clamped / SCHEMATIC_RANGE_M * (SCHEMATIC_X1 - SCHEMATIC_X0));
    }

    private static float schematicLane(boolean up) {
        return up ? SCHEMATIC_UP_Y : SCHEMATIC_DOWN_Y;
    }

    private static float schematicSmooth(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3f - 2f * t);
    }

    /** Lane height of the planned route at local x, following the first active (diverging) fork. */
    private static float routeLaneY(float localX, RouteSchematic.ForkMark activeFork) {
        if (activeFork == null) return SCHEMATIC_LINE_Y;
        float xf = schematicX(activeFork.distance);
        if (localX <= xf) return SCHEMATIC_LINE_Y;
        float lane = schematicLane(activeFork.up);
        float t = (localX - xf) / SCHEMATIC_CURVE_W;
        if (t >= 1f) return lane;
        return SCHEMATIC_LINE_Y + (lane - SCHEMATIC_LINE_Y) * schematicSmooth(t);
    }

    private static void schSegment(GuiGraphics g, float x0, float y0, float x1, float y1,
                                   int thickness, int color) {
        float dx = x1 - x0, dy = y1 - y0;
        int steps = Math.max(1, (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)) * 1.5f));
        int size = Math.max(1, thickness);
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            int x = Math.round(x0 + dx * t - (size - 1) / 2f);
            int y = Math.round(y0 + dy * t - (size - 1) / 2f);
            g.fill(x, y, x + size, y + size, color);
        }
    }

    private static void schCurve(GuiGraphics g, int ox, int oy, float xf, float baseY,
                                 float targetY, int color) {
        float prevX = xf, prevY = baseY;
        for (int i = 1; i <= 14; i++) {
            float t = i / 14f;
            float x = xf + SCHEMATIC_CURVE_W * t;
            float y = baseY + (targetY - baseY) * schematicSmooth(t);
            schSegment(g, ox + prevX, oy + prevY, ox + x, oy + y, 1, color);
            prevX = x;
            prevY = y;
        }
    }

    private static void schFade(GuiGraphics g, int ox, int oy, float x0, float x1, float y,
                                int color, float fadeLen) {
        float span = x1 - x0;
        if (span <= 0f) return;
        for (float x = x0; x < x1; x += 1.5f) {
            float xe = Math.min(x + 1.5f, x1);
            float k = (xe > x1 - fadeLen) ? Math.max(0f, (x1 - xe) / fadeLen) : 1f;
            int r = (int) (((color >> 16) & 0xFF) * k + ((SCH_BG >> 16) & 0xFF) * (1f - k));
            int gr = (int) (((color >> 8) & 0xFF) * k + ((SCH_BG >> 8) & 0xFF) * (1f - k));
            int b = (int) ((color & 0xFF) * k + (SCH_BG & 0xFF) * (1f - k));
            int blended = 0xFF000000 | (r << 16) | (gr << 8) | b;
            int ix0 = Math.round(ox + x);
            int ix1 = Math.round(ox + xe);
            if (ix1 <= ix0) ix1 = ix0 + 1;
            int iy = Math.round(oy + y);
            g.fill(ix0, iy, ix1, iy + 2, blended);
        }
    }

    /**
     * Fills a translucent band along the planned route lane between local x0 and x1. The band
     * follows the same fork curve as the track so it stays centred on the route. With a positive
     * {@code fadeLen} the last {@code fadeLen} pixels fade to transparent. Used for the CBTC
     * safe-stop light band (shortest stopping distance at the current speed).
     */
    private static void schStopBand(GuiGraphics g, int ox, int oy, float x0, float x1,
                                    float fadeLen, RouteSchematic.ForkMark activeFork) {
        if (x1 <= x0) return;
        int start = (int) Math.floor(ox + x0);
        int end = (int) Math.ceil(ox + x1);
        int alpha = (SCH_STOP_BAND >>> 24) & 0xFF;
        for (int x = start; x < end; x++) {
            float lx = x - ox + 0.5f;
            if (lx < x0 || lx > x1) continue;
            float y = routeLaneY(lx, activeFork);
            int color = SCH_STOP_BAND;
            if (fadeLen > 0f) {
                float remain = x1 - lx;
                if (remain < fadeLen) {
                    float k = Math.max(0f, Math.min(1f, remain / fadeLen));
                    color = (color & 0x00FFFFFF) | (((int) (alpha * k)) << 24);
                }
            }
            int iy0 = Math.round(oy + y - 5f);
            int iy1 = Math.round(oy + y + 5f);
            if (iy1 <= iy0) iy1 = iy0 + 1;
            g.fill(x, iy0, x + 1, iy1, color);
        }
    }

    private static void schDiamond(GuiGraphics g, int cx, int cy, int radius, int color) {
        fillTriangle(g, cx, cy - radius, cx - radius, cy, cx + radius, cy, color);
        fillTriangle(g, cx - radius, cy, cx + radius, cy, cx, cy + radius, color);
    }

    private static void schCircle(GuiGraphics g, int cx, int cy, int radius, int color) {
        for (int dy = -radius; dy <= radius; dy++) {
            int half = (int) Math.sqrt(radius * radius - dy * dy);
            g.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
        }
    }

    /**
     * Draws the ahead-track schematic strip below the CBTC screen: own train at the left, bright
     * planned route, dim side branches at turnouts, signal lamps (brass = diamond), preceding
     * trains as amber carriage rectangles at their true positions, and the red inverted triangle
     * marking the moving-block guard point behind the nearest preceding train and the green
     * safe-stop band spanning the shortest stopping distance needed at the current speed. The
     * yellow upright triangle below the track marks the ATP stop point shown by the target
     * distance bar. No distance text.
     */
    private static void renderSchematic(GuiGraphics graphics, int xPos, int yPos,
                                        RouteSchematic schematic, double shortestStopM,
                                        double targetDistanceM) {
        int ox = xPos;
        int oy = yPos + SCHEMATIC_Y;
        graphics.fill(ox, oy, ox + 536, oy + SCHEMATIC_HEIGHT, SCH_BG);
        graphics.fill(ox, oy, ox + 536, oy + 1, SCH_BORDER);

        if (schematic == null) schematic = RouteSchematic.empty();
        RouteSchematic.ForkMark activeFork = null;
        for (RouteSchematic.ForkMark f : schematic.forks) {
            if (f.active) {
                activeFork = f;
                break;
            }
        }

        // 0) safe-stop light band: green glow from our train covering the shortest braking
        // distance needed at the current speed. Ends with a bright bar at the stopping point,
        // or runs to the end of the strip and fades out when that distance exceeds the range.
        if (Double.isFinite(shortestStopM) && shortestStopM >= 0.0) {
            boolean stopInRange = shortestStopM <= SCHEMATIC_RANGE_M;
            float bandEnd = stopInRange ? schematicX(shortestStopM) : SCHEMATIC_X1;
            schStopBand(graphics, ox, oy, SCHEMATIC_X0, bandEnd,
                    stopInRange ? 0f : SCH_STOP_FADE, activeFork);
            if (stopInRange && bandEnd > SCHEMATIC_X0 + 0.5f) {
                int cx = Math.round(ox + bandEnd);
                int cy = Math.round(oy + routeLaneY(bandEnd, activeFork));
                graphics.fill(cx - 1, cy - 6, cx + 1, cy + 7, SCH_STOP_CAP);
            }
        }

        // 1) dim branches / unused directions
        for (RouteSchematic.ForkMark f : schematic.forks) {
            if (f == activeFork) continue;
            float xf = schematicX(f.distance);
            boolean afterActive = activeFork != null && f.distance > activeFork.distance;
            float baseY = afterActive ? schematicLane(activeFork.up) : SCHEMATIC_LINE_Y;
            float targetY = afterActive ? SCHEMATIC_LINE_Y : schematicLane(f.up);
            schCurve(graphics, ox, oy, xf, baseY, targetY, SCH_BRANCH);
            float stubStart = xf + SCHEMATIC_CURVE_W;
            schFade(graphics, ox, oy, stubStart, Math.min(stubStart + 42f, SCHEMATIC_X1),
                    targetY, SCH_BRANCH, 22f);
            int sx = Math.round(ox + xf), sy = Math.round(oy + baseY);
            graphics.fill(sx - 1, sy - 1, sx + 2, sy + 2, SCH_TRACK);
        }

        // 2) planned route in bright track colour
        if (activeFork != null) {
            float xf = schematicX(activeFork.distance);
            int ly = Math.round(oy + SCHEMATIC_LINE_Y);
            graphics.fill(Math.round(ox + SCHEMATIC_X0), ly - 1,
                    Math.round(ox + xf), ly + 1, SCH_TRACK);
            float lane = schematicLane(activeFork.up);
            float prevX = xf, prevY = SCHEMATIC_LINE_Y;
            for (int i = 1; i <= 14; i++) {
                float t = i / 14f;
                float x = xf + SCHEMATIC_CURVE_W * t;
                float y = SCHEMATIC_LINE_Y + (lane - SCHEMATIC_LINE_Y) * schematicSmooth(t);
                schSegment(graphics, ox + prevX, oy + prevY, ox + x, oy + y, 2, SCH_TRACK);
                prevX = x;
                prevY = y;
            }
            int laneScreen = Math.round(oy + lane);
            graphics.fill(Math.round(ox + xf + SCHEMATIC_CURVE_W), laneScreen - 1,
                    Math.round(ox + SCHEMATIC_X1), laneScreen + 1, SCH_TRACK);
            int fx = Math.round(ox + xf), fy = Math.round(oy + SCHEMATIC_LINE_Y);
            graphics.fill(fx - 1, fy - 1, fx + 2, fy + 2, SCH_TRACK);
            // unused straight continuation after the diverging fork fades out as a dim stub
            schFade(graphics, ox, oy, xf, Math.min(xf + 46f, SCHEMATIC_X1),
                    SCHEMATIC_LINE_Y, SCH_BRANCH, 22f);
        } else {
            int ly = Math.round(oy + SCHEMATIC_LINE_Y);
            graphics.fill(Math.round(ox + SCHEMATIC_X0), ly - 1,
                    Math.round(ox + SCHEMATIC_X1), ly + 1, SCH_TRACK);
        }

        // 3) own train marker (fixed at the left)
        fillTriangle(graphics, ox + 7, oy + 21, ox + 7, oy + 41, ox + 23, oy + 31, COL_WHITE);

        // 4) preceding trains, carriage by carriage at their real relative position
        for (RouteSchematic.TrainMark train : schematic.trains) {
            for (RouteSchematic.CarSpan span : train.spans) {
                float xs = schematicX(span.start);
                float xe = schematicX(span.end);
                if (xs >= SCHEMATIC_X1) continue;
                float center = (xs + xe) * 0.5f;
                float yc = routeLaneY(center, activeFork);
                int x0 = Math.round(ox + xs);
                int x1 = Math.round(ox + xe);
                if (x1 - x0 < 3) x1 = x0 + 3;
                int cy = Math.round(oy + yc);
                graphics.fill(x0, cy - 4, x1, cy + 5, SCH_TRAIN_FILL);
                graphics.fill(x0, cy - 5, x1, cy - 4, SCH_TRAIN_EDGE);
                graphics.fill(x0, cy + 5, x1, cy + 6, SCH_TRAIN_EDGE);
                graphics.fill(x0 - 1, cy - 4, x0, cy + 5, SCH_TRAIN_EDGE);
                graphics.fill(x1, cy - 4, x1 + 1, cy + 5, SCH_TRAIN_EDGE);
            }
        }

        // 5) moving-block guard point: red inverted triangle above the route line
        if (!Double.isNaN(schematic.guardDistance) && schematic.guardDistance >= 0.0
                && schematic.guardDistance <= SCHEMATIC_RANGE_M) {
            float gx = schematicX(schematic.guardDistance);
            float gy = routeLaneY(gx, activeFork);
            int cx = Math.round(ox + gx);
            int tip = Math.round(oy + gy - 3);
            fillTriangle(graphics, cx - 5, tip - 9, cx + 5, tip - 9, cx, tip, SCH_GUARD);
        }

        // 6) ATP target stop point from the distance bar: yellow upright triangle below the
        // route line (mirrored layout of the signal/guard markers above the line).
        if (Double.isFinite(targetDistanceM) && targetDistanceM >= 0.0
                && targetDistanceM <= SCHEMATIC_RANGE_M) {
            float tx = schematicX(targetDistanceM);
            float ty = routeLaneY(tx, activeFork);
            int cx = Math.round(ox + tx);
            int tip = Math.round(oy + ty + 1);
            fillTriangle(graphics, cx - 5, tip + 9, cx + 5, tip + 9, cx, tip, SCH_TARGET_STOP);
        }

        // 7) signals (normal = round lamp, brass/cross = diamond lamp), colour = current aspect
        for (RouteSchematic.SignalMark signal : schematic.signals) {
            float xs = schematicX(signal.distance);
            if (xs < SCHEMATIC_X0 || xs > SCHEMATIC_X1) continue;
            float ys = routeLaneY(xs, activeFork);
            int sx = Math.round(ox + xs);
            int stemTop = Math.round(oy + ys - 6);
            int stemBottom = Math.round(oy + ys);
            graphics.fill(sx, stemTop, sx + 1, stemBottom, 0xFF8C98AA);
            int cy = Math.round(oy + ys - 8.5f);
            int color = signal.color == RouteSchematic.COLOR_GREEN ? SCH_SIGNAL_GREEN
                    : signal.color == RouteSchematic.COLOR_YELLOW ? SCH_SIGNAL_YELLOW
                    : SCH_SIGNAL_RED;
            if (signal.cross) {
                schDiamond(graphics, sx, cy, 5, 0xFFFFE88C);
                schDiamond(graphics, sx, cy, 4, color);
            } else {
                schCircle(graphics, sx, cy, 4, 0xFF060F1C);
                schCircle(graphics, sx, cy, 3, color);
            }
        }
    }

    private static void drawMenuRow(GuiGraphics graphics, Font font, int x0, int w, int y,
                                    String label, String value, boolean selected, boolean editing, int amber) {
        if (selected) {
            graphics.fill(x0 + 4, y - 4, x0 + w - 5, y + 10, 0x332597E6);
            graphics.fill(x0 + 4, y - 4, x0 + 5, y + 10, amber);
        }
        String displayValue = editing ? "< " + value + " >" : value;
        int valueWidth = Math.min(font.width(displayValue), (w - 20) / 2);
        String fittedLabel = fitText(font, label, w - 20 - valueWidth);
        graphics.drawString(font, fittedLabel, x0 + 8, y, selected ? 0xFFFFD066 : 0xFFD6D9DF, false);
        if (!displayValue.isEmpty()) {
            String fittedValue = fitText(font, displayValue, valueWidth + 10);
            graphics.drawString(font, fittedValue, x0 + w - 8 - font.width(fittedValue), y,
                    editing ? amber : (selected ? 0xFFFFD066 : COL_WHITE), false);
        }
    }

    private static String fitText(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        String trimmed = text;
        while (trimmed.length() > 1 && font.width(trimmed + "...") > maxWidth) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed + "...";
    }

    private static String formatMeters(double meters) {
        return String.format(Locale.ROOT, "%.1f", meters);
    }

    /** 5区 highest preset mode, 12区 menu button, 13区 current mode, 14区 control level (CTC). */
    private static void renderModeLabels(GuiGraphics graphics, Font font, int xPos, int yPos, boolean atoEnabled) {
        // Under ATO the current mode is AM (automatic) and the highest preset is CBTC-level AM;
        // manual CBTC driving shows CM / CM-C.
        drawCentered(graphics, font, atoEnabled ? "AM-C" : "CM-C", xPos + 150, yPos + 324, 1.7f, COL_WHITE);
        drawCentered(graphics, font, atoEnabled ? "AM" : "CM", xPos + 476, yPos + 102, 2.2f, COL_WHITE);
        drawCentered(graphics, font, "CTC", xPos + 476, yPos + 142, 1.9f, COL_WHITE);

        String menu = net.minecraft.network.chat.Component
                .translatable("realism.gui.etcs.cbtc.menu").getString();
        drawCentered(graphics, font, menu, xPos + MENU_X + MENU_W / 2f, yPos + MENU_Y + MENU_H / 2f,
                1.3f, COL_WHITE);
    }

    /**
     * Information prompt area (bottom-right, above the menu bar; 附件A 图2 reference
     * position): severity-coloured frame, HH:MM timestamp and up to two wrapped lines of
     * the newest onboard message, like the ETCS message window under its dial.
     */
    private static void renderMessageWindow(GuiGraphics graphics, Font font, int xPos, int yPos) {
        ETCSMessages.Entry entry = ETCSMessages.current();
        if (entry == null) return;
        int x0 = xPos + INFO_X;
        int y0 = yPos + INFO_Y;
        int x1 = x0 + INFO_W;
        int y1 = y0 + INFO_H;
        graphics.fill(x0, y0, x1, y1, 0xFF000C19);
        int border = entry.severity().border;
        graphics.fill(x0, y0, x1, y0 + 1, border);
        graphics.fill(x0, y1 - 1, x1, y1, border);
        graphics.fill(x0, y0, x0 + 1, y1, border);
        graphics.fill(x1 - 1, y0, x1, y1, border);

        graphics.drawString(font, entry.time(), x0 + 6, y0 + 5, COL_GREY, false);
        var lines = font.split(Component.literal(entry.text()), INFO_W - 12);
        int ty = y0 + 19;
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            graphics.drawString(font, lines.get(i), x0 + 6, ty, COL_WHITE, false);
            ty += 12;
        }
        int archived = ETCSMessages.archiveCount();
        if (archived > 1) {
            String more = ETCSMessages.displayPosition() + "/" + archived;
            graphics.drawString(font, more, x1 - 6 - font.width(more), y1 - 13, COL_GREY, false);
        }
    }

    /** Bottom bar: 23区 clock plus the re-implemented soft-key row (including ATO). */
    private static void renderBottomBar(GuiGraphics graphics, Font font, int xPos, int yPos,
                                        long dayTimeTicks, boolean atoEnabled) {
        // Time box (23区).
        drawButton(graphics, xPos + TIME_X, yPos + BTN_Y, TIME_W, BTN_H);
        drawCentered(graphics, font, formatGameTime(dayTimeTicks), xPos + TIME_X + TIME_W / 2f,
                yPos + BTN_Y + BTN_H / 2f, 1.2f, COL_WHITE);

        drawLabelButton(graphics, font, xPos, yPos, BTN_MAIN_X, BTN_MAIN_W, "Main", COL_WHITE);
        drawLabelButton(graphics, font, xPos, yPos, BTN_ROUTE_X, BTN_ROUTE_W, "Route", COL_WHITE);
        drawLabelButton(graphics, font, xPos, yPos, BTN_TRAIN_X, BTN_TRAIN_W, "Train", COL_WHITE);
        drawLabelButton(graphics, font, xPos, yPos, BTN_STM_X, BTN_STM_W, "STM", COL_ORANGE);

        drawButton(graphics, xPos + BTN_UP_X, yPos + BTN_Y, BTN_NAV_W, BTN_H);
        fillTriangle(graphics, xPos + BTN_UP_X + BTN_NAV_W / 2, yPos + BTN_Y + 11,
                xPos + BTN_UP_X + BTN_NAV_W / 2 - 6, yPos + BTN_Y + 22,
                xPos + BTN_UP_X + BTN_NAV_W / 2 + 6, yPos + BTN_Y + 22, COL_WHITE);

        drawButton(graphics, xPos + BTN_DOWN_X, yPos + BTN_Y, BTN_NAV_W, BTN_H);
        fillTriangle(graphics, xPos + BTN_DOWN_X + BTN_NAV_W / 2, yPos + BTN_Y + 23,
                xPos + BTN_DOWN_X + BTN_NAV_W / 2 - 6, yPos + BTN_Y + 12,
                xPos + BTN_DOWN_X + BTN_NAV_W / 2 + 6, yPos + BTN_Y + 12, COL_WHITE);

        drawLabelButton(graphics, font, xPos, yPos, BTN_OK_X, BTN_NAV_W, "OK", COL_WHITE);

        // ATO toggle: green label while automatic train operation is engaged.
        drawButton(graphics, xPos + BTN_ATO_X, yPos + BTN_Y, BTN_ATO_W, BTN_H);
        if (atoEnabled) {
            graphics.fill(xPos + BTN_ATO_X + 2, yPos + BTN_Y + 2,
                    xPos + BTN_ATO_X + BTN_ATO_W - 2, yPos + BTN_Y + BTN_H - 2, 0xFF0F3A1A);
        }
        drawCentered(graphics, font, "ATO", xPos + BTN_ATO_X + BTN_ATO_W / 2f,
                yPos + BTN_Y + BTN_H / 2f, 0.95f, atoEnabled ? COL_GREEN : COL_GREY);
    }

    private static void drawLabelButton(GuiGraphics graphics, Font font, int xPos, int yPos,
                                        int x, int w, String label, int color) {
        drawButton(graphics, xPos + x, yPos + BTN_Y, w, BTN_H);
        drawCentered(graphics, font, label, xPos + x + w / 2f, yPos + BTN_Y + BTN_H / 2f, 0.95f, color);
    }

    private static void drawButton(GuiGraphics graphics, int x, int y, int w, int h) {
        graphics.fill(x, y, x + w, y + h, 0xFF0A1524);
        int border = 0xFF2B3648;
        graphics.fill(x, y, x + w, y + 1, border);
        graphics.fill(x, y + h - 1, x + w, y + h, border);
        graphics.fill(x, y, x + 1, y + h, border);
        graphics.fill(x + w - 1, y, x + w, y + h, border);
    }

    /** Game clock as HH:MM:SS, using the world day time (0 ticks = 06:00). */
    public static String formatGameTime(long dayTimeTicks) {
        long ticks = Math.floorMod(dayTimeTicks, 24000L);
        long seconds = (ticks * 86400L / 24000L + 6L * 3600L) % 86400L;
        long h = seconds / 3600L;
        long m = (seconds % 3600L) / 60L;
        long s = seconds % 60L;
        return String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s);
    }

    private static double[] polar(double cx, double cy, double r, double deg) {
        double rad = Math.toRadians(deg);
        return new double[]{cx + r * Math.cos(rad), cy - r * Math.sin(rad)};
    }

    private static void fillCircle(GuiGraphics graphics, int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.sqrt(r * r - dy * dy);
            graphics.fill(cx - half, cy + dy, cx + half + 1, cy + dy + 1, color);
        }
    }

    private static void fillTriangle(GuiGraphics graphics, int x0, int y0, int x1, int y1, int x2, int y2,
                                     int color) {
        int minY = Math.min(y0, Math.min(y1, y2));
        int maxY = Math.max(y0, Math.max(y1, y2));
        int[][] edges = {{x0, y0, x1, y1}, {x1, y1, x2, y2}, {x2, y2, x0, y0}};
        for (int y = minY; y <= maxY; y++) {
            int xa = Integer.MAX_VALUE;
            int xb = Integer.MIN_VALUE;
            for (int[] e : edges) {
                int ey0 = e[1], ey1 = e[3];
                if (ey0 == ey1) {
                    if (y == ey0) {
                        xa = Math.min(xa, Math.min(e[0], e[2]));
                        xb = Math.max(xb, Math.max(e[0], e[2]));
                    }
                    continue;
                }
                if (y < Math.min(ey0, ey1) || y > Math.max(ey0, ey1)) continue;
                double t = (y - ey0) / (double) (ey1 - ey0);
                int x = (int) Math.round(e[0] + t * (e[2] - e[0]));
                xa = Math.min(xa, x);
                xb = Math.max(xb, x);
            }
            if (xa <= xb) graphics.fill(xa, y, xb + 1, y + 1, color);
        }
    }

    private static void drawCentered(GuiGraphics graphics, Font font, String text, float cx, float cy,
                                     float scale, int color) {
        float width = font.width(text) * scale;
        float height = font.lineHeight * scale;
        drawScaled(graphics, font, text, cx - width / 2f, cy - height / 2f, scale, color);
    }

    private static void drawFitted(GuiGraphics graphics, Font font, String text, int x, int y,
                                   int maxWidth, float scale, int color) {
        String fitted = fit(font, text, (int) (maxWidth / scale));
        drawScaled(graphics, font, fitted, x, y, scale, color);
    }

    private static void drawScaled(GuiGraphics graphics, Font font, String text, float x, float y,
                                   float scale, int color) {
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(x, y, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, text, 0, 0, color, false);
        pose.popPose();
    }

    private static String fit(Font font, String text, int maxWidth) {
        if (maxWidth <= 0 || font.width(text) <= maxWidth) return text;
        String ellipsis = "...";
        String trimmed = text;
        while (trimmed.length() > 1 && font.width(trimmed + ellipsis) > maxWidth) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed + ellipsis;
    }
}
