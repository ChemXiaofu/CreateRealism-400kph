package net.Realism.trains.etcs;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.infrastructure.config.AllConfigs;
import net.Realism.config.RealismConfig;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

public class ETCStools {
    /**
     * Calculate the needle rotation angle based on current train speed.
     * Client-only: it reads the client's km/h-vs-mph preference, so it must be
     * called at render time and never from the train tick.
     */
    public static float calculateNeedleRotation(double trainSpeed) {
        return calculateNeedleRotation(trainSpeed, RealismConfig.CLIENT.ETCSMPH.get());
    }

    /**
     * @param useMph true only for native ETCS; STM systems are metric only
     */
    public static float calculateNeedleRotation(double trainSpeed, boolean useMph) {
        float rotationDegrees;
        float speed = Math.abs((float) trainSpeed * 20 * 3.6f);
        // ETCS supervises at most 400 km/h; clamp before the mph conversion so mph mode
        // stops at the same 400 km/h point on the dial.
        if (speed > 400f) {
            speed = 400f;
        }
        if (useMph){
            speed =  speed * 0.621371192f;
        }
        // 400kph DMI dial scale: 0.9 deg/kmh up to 200, 0.5 deg/kmh up to the 400 end stop
        if (speed <= 200f) {
            rotationDegrees = -151.5f + (0.9f) * speed;
        } else {
            rotationDegrees = 28.5f + (0.5f) * (speed - 200f);
        }

        return rotationDegrees;
    }

    /**
     * Digital current-speed readout in a round hub at the needle pivot, like the CBTC dial:
     * white outer ring, dark face and a centred white number.
     */
    public static void renderSpeedReadout(GuiGraphics graphics, net.minecraft.client.gui.Font font,
                                          float cx, float cy, double speedKmh) {
        int r = 28;
        for (int dy = -r; dy <= r; dy++) {
            int half = (int) Math.sqrt(r * r - dy * dy);
            graphics.fill((int) cx - half, (int) cy + dy, (int) cx + half + 1, (int) cy + dy + 1, 0xFFFFFFFF);
        }
        int ri = 26;
        for (int dy = -ri; dy <= ri; dy++) {
            int half = (int) Math.sqrt(ri * ri - dy * dy);
            graphics.fill((int) cx - half, (int) cy + dy, (int) cx + half + 1, (int) cy + dy + 1, 0xFF05101C);
        }
        String text = String.valueOf((int) Math.round(Math.max(0.0, speedKmh)));
        float scale = 1.7f;
        float w = font.width(text) * scale;
        float h = font.lineHeight * scale;
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx - w / 2f, cy - h / 2f, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, text, 0, 0, 0xFFFFFFFF, false);
        pose.popPose();
    }

    public static void renderElement(GuiGraphics graphics, ResourceLocation path, int x, int y, int width, int height) {
        RenderSystem.setShaderTexture(0, path);
        graphics.blit(path, x, y, 0, 0, width, height, width, height);
    }

    /**
     * Resulting rotation direction for the 400 km/h dial scale (0.9 deg/kmh up to 200,
     * 0.5 deg/kmh from 200 to 400), in degrees measured clockwise from the -233.5 deg
     * zero position.
     */
    private static double dialAngleDeg(double speed) {
        double v = Math.max(0.0, Math.min(400.0, speed));
        if (v <= 200.0) return -233.5 + 0.9 * v;
        return -53.5 + 0.5 * (v - 200.0);
    }

    // ---- yellow diamond: cruise speed set by Create's scroll-wheel throttle ----
    /** Centre radius of the diamond on the dial rim (same ring as the braking arc / LZB triangle). */
    private static final float CRUISE_MARK_RADIUS = 108.5f;
    /** Half diagonal of the diamond (tip-to-centre distance). */
    private static final float CRUISE_MARK_HALF_DIAG = 5.5f;
    private static final int COL_CRUISE_MARK = 0xFFFFD84A;

    /**
     * Cruise speed in km/h for the current throttle setting. Matches Create's manual driving
     * cap: {@code maxSpeed() * manualTrainSpeedModifier} scaled by {@code train.throttle}
     * (1/18 .. 1, set with the mouse wheel). The modifier is a server config value, so it is
     * read live on every call rather than baked in.
     */
    public static double cruiseSpeedKmh(Train train) {
        if (train == null) return 0.0;
        double modifier = AllConfigs.server().trains.manualTrainSpeedModifier.getF();
        double throttle = Math.max(0.0, Math.min(1.0, train.throttle));
        return train.maxSpeed() * modifier * throttle * 20.0 * 3.6;
    }

    /**
     * Draws the yellow diamond cruise marker on the dial rim at the given cruise speed.
     * The dial geometry is the shared 400 km/h scale; in ETCS mph mode the speed follows the
     * needle (clamped at 400 km/h before the mph conversion). The marker is always drawn
     * while a player is driving, including at full throttle.
     */
    public static void renderCruiseMarker(GuiGraphics graphics, float cx, float cy,
                                          double cruiseKmh, boolean useMph) {
        double speed = Math.abs(cruiseKmh);
        if (speed > 400.0) speed = 400.0;
        if (useMph) speed *= 0.621371192;
        double a = Math.toRadians(dialAngleDeg(speed));
        float ux = (float) Math.cos(a), uy = (float) Math.sin(a);
        float tx = -uy, ty = ux;
        float h = CRUISE_MARK_HALF_DIAG;
        float r = CRUISE_MARK_RADIUS;
        float[] xs = {
                cx + ux * (r + h), cx + ux * r + tx * h, cx + ux * (r - h), cx + ux * r - tx * h
        };
        float[] ys = {
                cy + uy * (r + h), cy + uy * r + ty * h, cy + uy * (r - h), cy + uy * r - ty * h
        };
        float minY = Math.min(Math.min(ys[0], ys[1]), Math.min(ys[2], ys[3]));
        float maxY = Math.max(Math.max(ys[0], ys[1]), Math.max(ys[2], ys[3]));
        int y0 = (int) Math.floor(minY);
        int y1 = (int) Math.ceil(maxY);
        for (int y = y0; y < y1; y++) {
            float py = y + 0.5f;
            float xMin = Float.MAX_VALUE, xMax = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                float ya = ys[i], yb = ys[j];
                if ((py >= ya && py < yb) || (py >= yb && py < ya)) {
                    float x = xs[i] + (xs[j] - xs[i]) * (py - ya) / (yb - ya);
                    xMin = Math.min(xMin, x);
                    xMax = Math.max(xMax, x);
                }
            }
            if (xMin < xMax) {
                graphics.fill(Math.round(xMin), y, Math.round(xMax), y + 1, COL_CRUISE_MARK);
            }
        }
    }

    public static void optimizedRenderSpeedCurve(GuiGraphics graphics, PoseStack poseStack, int centerX, int centerY, double maxSpeed, int color) {
        optimizedRenderSpeedCurve(graphics, poseStack, centerX, centerY, maxSpeed, color,
                RealismConfig.CLIENT.ETCSMPH.get());
    }

    /**
     * @param useMph true only for native ETCS; STM systems (LZB, TVM, CBTC) are metric only
     */
    public static void optimizedRenderSpeedCurve(GuiGraphics graphics, PoseStack poseStack, int centerX, int centerY, double maxSpeed, int color, boolean useMph) {
        // Arc parameters
        int radius = 115;
        int arcWidth = 7;

        // Determine angle range based on speed
        float startAngleRad = -233.5f * (float)(Math.PI / 180);
        float endAngleRad;

        if(maxSpeed > 400) {
            maxSpeed = 400;
        }
        if(useMph) {
            maxSpeed =  (maxSpeed * 0.621371192);
        }

        if (maxSpeed <= 200) {
            endAngleRad = (float) ((-233.5f + (0.9f * maxSpeed)) * (float)(Math.PI / 180));
        } else {
            endAngleRad = (float) ((-53.5f + (0.5f * (maxSpeed - 200f))) * (float)(Math.PI / 180));
        }

        // Extract color components
        float r = ((color >> 16) & 0xFF) / 255.0f;
        float g = ((color >> 8) & 0xFF) / 255.0f;
        float b = (color & 0xFF) / 255.0f;
        float a = ((color >> 24) & 0xFF) / 255.0f;

        // Use fewer segments - GPU interpolation will smooth it out
        int segments = 64;

        poseStack.pushPose();
        poseStack.translate(centerX, centerY, 0);
        Matrix4f matrix = poseStack.last().pose();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Tesselator tesselator = Tesselator.getInstance();
        BufferBuilder buffer = tesselator.getBuilder();

        // Draw arc as a triangle strip
        buffer.begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);

        for (int i = 0; i <= segments; i++) {
            float ratio = (float)i / segments;
            float angle = startAngleRad + (endAngleRad - startAngleRad) * ratio;

            float cos = (float)Math.cos(angle);
            float sin = (float)Math.sin(angle);

            // Outer vertex
            float outerX = cos * radius;
            float outerY = sin * radius;
            buffer.vertex(matrix, outerX, outerY, 0).color(r, g, b, a).endVertex();

            // Inner vertex
            float innerX = cos * (radius - arcWidth);
            float innerY = sin * (radius - arcWidth);
            buffer.vertex(matrix, innerX, innerY, 0).color(r, g, b, a).endVertex();
        }

        tesselator.end();

        // Draw the inward indicator at the end
        float endX = (float)Math.cos(endAngleRad) * (radius - (float) arcWidth / 2);
        float endY = (float)Math.sin(endAngleRad) * (radius - (float) arcWidth / 2);
        float innerEndX = (float)Math.cos(endAngleRad) * (radius - arcWidth - 16);
        float innerEndY = (float)Math.sin(endAngleRad) * (radius - arcWidth - 16);

        // Calculate perpendicular for width
        float perpX = -(endY - innerEndY);
        float perpY = (endX - innerEndX);
        float perpLen = (float)Math.sqrt(perpX * perpX + perpY * perpY);
        perpX = (perpX / perpLen) * 2; // 4 pixel width (2 on each side)
        perpY = (perpY / perpLen) * 2;

        buffer.begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
        buffer.vertex(matrix, endX + perpX, endY + perpY, 0).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, endX - perpX, endY - perpY, 0).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, innerEndX + perpX, innerEndY + perpY, 0).color(r, g, b, a).endVertex();
        buffer.vertex(matrix, innerEndX - perpX, innerEndY - perpY, 0).color(r, g, b, a).endVertex();
        tesselator.end();

        RenderSystem.disableBlend();

        poseStack.popPose();
    }






}
