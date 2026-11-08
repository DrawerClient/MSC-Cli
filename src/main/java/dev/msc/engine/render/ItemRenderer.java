package dev.msc.engine.render;

import dev.msc.ui.Sprite;
import org.lwjgl.opengl.GL11;

/** 纯净手持物品渲染：按贴图 alpha 包围盒绘制 1px 厚薄片，可给游戏内实体复用。 */
public final class ItemRenderer {
    private ItemRenderer() {
    }

    private static final java.util.Map<Integer, int[]> SWORD_BOUNDS = new java.util.HashMap<>();
    private static final java.util.Map<Integer, Integer> SWORD_EDGE = new java.util.HashMap<>();

    public static void renderHeldItem(Sprite sword, float opacity, float centerX) {
        if (sword == null || opacity <= 0.01f) {
            return;
        }
        int[] bounds = SWORD_BOUNDS.computeIfAbsent(sword.textureId(), id -> sword.opaqueBounds());
        float w = (bounds[2] - bounds[0] + 1) * 0.9f;
        float h = (bounds[3] - bounds[1] + 1) * 0.9f;
        float u0 = bounds[0] / (float) sword.width();
        float u1 = (bounds[2] + 1) / (float) sword.width();
        float v0 = 1f - (bounds[3] + 1) / (float) sword.height();
        float v1 = 1f - bounds[1] / (float) sword.height();
        sword.bind();
        GL11.glColor4f(1f, 1f, 1f, Math.min(1f, opacity));
        float x0 = centerX - w / 2f;
        float x1 = centerX + w / 2f;
        float y1 = 12f;
        float y0 = y1 - h;
        float z = 0.55f;
        // 正反两面使用完全相同的贴图和方向；厚度 1px 的侧边用深灰近似材质边缘
        swordQuad(x0, y0, z, x1, y1, z, u0, v0, u1, v1);
        swordQuad(x0, y0, -z, x1, y1, -z, u0, v0, u1, v1);
        int edge = SWORD_EDGE.computeIfAbsent(sword.textureId(), id ->
                sword.pixelColor(bounds[0] + 1, (bounds[1] + bounds[3]) / 2));
        GL11.glColor4f(((edge >> 16) & 0xFF) / 255f, ((edge >> 8) & 0xFF) / 255f,
                (edge & 0xFF) / 255f, Math.min(1f, opacity));
        swordQuad(x0, y0, -z, x0, y1, z, u0, v0, u0, v1);
        swordQuad(x1, y0, z, x1, y1, -z, u1, v0, u1, v1);
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    private static void swordQuad(float x0, float y0, float z0, float x1, float y1, float z1,
                                  float u0, float v0, float u1, float v1) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u0, v1);
        GL11.glVertex3f(x0, y0, z0);
        GL11.glTexCoord2f(u1, v1);
        GL11.glVertex3f(x1, y0, z1);
        GL11.glTexCoord2f(u1, v0);
        GL11.glVertex3f(x1, y1, z1);
        GL11.glTexCoord2f(u0, v0);
        GL11.glVertex3f(x0, y1, z0);
        GL11.glEnd();
    }

}
