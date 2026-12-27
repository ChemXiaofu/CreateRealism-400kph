package net.Realism.trains.etcs;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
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
