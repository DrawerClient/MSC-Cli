package dev.msc.engine.render;

import dev.msc.ui.Sprite;
import org.lwjgl.opengl.GL11;

/** 纯净手持物品渲染：按贴图 alpha 包围盒绘制 1px 厚薄片，可给游戏内实体复用。 */
public final class ItemRenderer {
    private ItemRenderer() {
    }

    private static final java.util.Map<Integer, int[]> SWORD_BOUNDS = new java.util.HashMap<>();

    /** 原版 item/handheld 第三人称 display transform 的近似值。 */
    private record Display(float tx, float ty, float tz, float rx, float ry, float rz,
                           float scale) {
    }

    private static final Display THIRD_RIGHT =
            new Display(1.13f, 3.2f, 1.13f, 0f, -90f, 55f, 0.9f);
    private static final Display THIRD_LEFT =
            new Display(-1.13f, 3.2f, 1.13f, 0f, 90f, -55f, 0.9f);

    public static void renderHeldItem(Sprite item, float opacity, float handX, boolean leftHand) {
        if (item == null || opacity <= 0.01f) {
            return;
        }
        int[] bounds = SWORD_BOUNDS.computeIfAbsent(item.textureId(), id -> item.opaqueBounds());
        float w = (bounds[2] - bounds[0] + 1) * 0.9f;
        float h = (bounds[3] - bounds[1] + 1) * 0.9f;
        float u0 = bounds[0] / (float) item.width();
        float u1 = (bounds[2] + 1) / (float) item.width();
        float v0 = 1f - (bounds[3] + 1) / (float) item.height();
        float v1 = 1f - bounds[1] / (float) item.height();
        item.bind();
        Display display = leftHand ? THIRD_LEFT : THIRD_RIGHT;

        GL11.glPushMatrix();
        // 手部挂点：手臂末端中心；物品以自身中心为原点，再套原版 display transform
        GL11.glTranslatef(handX, 10f, 0f);
        GL11.glTranslatef(display.tx(), display.ty(), display.tz());
        GL11.glRotatef(display.rx(), 1f, 0f, 0f);
        GL11.glRotatef(display.ry(), 0f, 1f, 0f);
        GL11.glRotatef(display.rz(), 0f, 0f, 1f);
        GL11.glScalef(display.scale(), display.scale(), display.scale());

        GL11.glColor4f(1f, 1f, 1f, Math.min(1f, opacity));
        float x0 = -w / 2f;
        float x1 = w / 2f;
        float y0 = -h / 2f;
        float y1 = h / 2f;
        float z = 0.5f;
        // 正反两面同贴图同方向；厚度侧边使用紧邻边缘的 1px 贴图条
        swordQuad(x0, y0, z, x1, y1, z, u0, v0, u1, v1);
        swordQuad(x0, y0, -z, x1, y1, -z, u0, v0, u1, v1);
        swordQuad(x0, y0, -z, x0, y1, z, u0, v0, u0, v1);
        swordQuad(x1, y0, z, x1, y1, -z, u1, v0, u1, v1);
        swordQuad(x0, y1, z, x1, y1, -z, u0, v0, u1, v0);
        swordQuad(x0, y0, -z, x1, y0, z, u0, v1, u1, v1);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glPopMatrix();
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
