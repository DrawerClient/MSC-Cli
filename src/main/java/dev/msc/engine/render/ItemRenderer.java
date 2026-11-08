package dev.msc.engine.render;

import dev.msc.config.ItemMountSettings;
import dev.msc.ui.Sprite;
import org.lwjgl.opengl.GL11;

/** 纯净手持物品渲染：按贴图 alpha 包围盒绘制 1px 厚薄片，可给游戏内实体复用。 */
public final class ItemRenderer {
    private ItemRenderer() {
    }

    private static final java.util.Map<Integer, int[]> SWORD_BOUNDS = new java.util.HashMap<>();
    private static final java.util.Map<Integer, int[]> SWORD_PIXELS = new java.util.HashMap<>();
    private static ItemMountSettings.Mount previewMount;
    private static ItemMountSettings.Pose previewPose;

    /** 编辑器预览用：只影响当前预览挂点，不写设置。 */
    public static void setPreview(ItemMountSettings.Mount mount, ItemMountSettings.Pose pose) {
        previewMount = mount;
        previewPose = pose;
    }

    public static void clearPreview() {
        previewMount = null;
        previewPose = null;
    }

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
        ItemMountSettings.Mount handMount = leftHand
                ? ItemMountSettings.Mount.LEFT_HAND : ItemMountSettings.Mount.RIGHT_HAND;
        ItemMountSettings.Pose pose = previewMount == handMount && previewPose != null
                ? previewPose : ItemMountSettings.shared().pose(handMount);

        GL11.glPushMatrix();
        // 手部挂点：手臂末端中心；物品以自身中心为原点，再套编辑器保存的挂载变换
        GL11.glTranslatef(handX, 10f, 0f);
        GL11.glTranslatef(pose.tx(), pose.ty(), pose.tz());
        GL11.glRotatef(pose.rx(), 1f, 0f, 0f);
        GL11.glRotatef(pose.ry(), 0f, 1f, 0f);
        GL11.glRotatef(pose.rz(), 0f, 0f, 1f);
        GL11.glScalef(pose.scale(), pose.scale(), pose.scale());

        GL11.glColor4f(1f, 1f, 1f, Math.min(1f, opacity));
        float x0 = -w / 2f;
        float x1 = w / 2f;
        float y0 = -h / 2f;
        float y1 = h / 2f;
        float z = 0.5f;
        // 正反两面同贴图同方向；厚度侧边使用紧邻边缘的 1px 贴图条
        swordQuad(x0, y0, z, x1, y1, z, u0, v0, u1, v1);
        swordQuad(x0, y0, -z, x1, y1, -z, u0, v0, u1, v1);
        // 侧面必须沿真实不透明轮廓取色；直接采包围盒边缘会全是透明像素
        int[] pixels = SWORD_PIXELS.computeIfAbsent(item.textureId(), id -> item.pixels());
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1f, 1f, 1f, Math.min(1f, opacity));
        float centerX = (bounds[0] + bounds[2] + 1) / 2f;
        float centerY = (bounds[1] + bounds[3] + 1) / 2f;
        GL11.glBegin(GL11.GL_QUADS);
        for (int py = bounds[1]; py <= bounds[3]; py++) {
            int left = -1;
            int right = -1;
            for (int px = bounds[0]; px <= bounds[2]; px++) {
                if ((pixels[py * item.width() + px] >>> 24) > 8) {
                    if (left < 0) left = px;
                    right = px;
                }
            }
            if (left < 0) continue;
            float top = (centerY - py) * 0.9f;
            float bottom = (centerY - py - 1) * 0.9f;
            int lc = pixels[py * item.width() + left];
            GL11.glColor4f(((lc >> 16) & 0xFF) / 255f, ((lc >> 8) & 0xFF) / 255f,
                    (lc & 0xFF) / 255f, Math.min(1f, opacity));
            float lx = (left - centerX) * 0.9f;
            sideQuad(lx, top, bottom, z);
            int rc = pixels[py * item.width() + right];
            GL11.glColor4f(((rc >> 16) & 0xFF) / 255f, ((rc >> 8) & 0xFF) / 255f,
                    (rc & 0xFF) / 255f, Math.min(1f, opacity));
            float rx = (right - centerX + 1) * 0.9f;
            sideQuad(rx, top, bottom, z);
        }
        for (int px = bounds[0]; px <= bounds[2]; px++) {
            int top = -1;
            int bottom = -1;
            for (int py = bounds[1]; py <= bounds[3]; py++) {
                if ((pixels[py * item.width() + px] >>> 24) > 8) {
                    if (top < 0) top = py;
                    bottom = py;
                }
            }
            if (top < 0) continue;
            float left = (px - centerX) * 0.9f;
            float right = (px - centerX + 1) * 0.9f;
            int tc = pixels[top * item.width() + px];
            GL11.glColor4f(((tc >> 16) & 0xFF) / 255f, ((tc >> 8) & 0xFF) / 255f,
                    (tc & 0xFF) / 255f, Math.min(1f, opacity));
            float ty = (centerY - top) * 0.9f;
            topSideQuad(left, right, ty, z);
            int bc = pixels[bottom * item.width() + px];
            GL11.glColor4f(((bc >> 16) & 0xFF) / 255f, ((bc >> 8) & 0xFF) / 255f,
                    (bc & 0xFF) / 255f, Math.min(1f, opacity));
            float by = (centerY - bottom - 1) * 0.9f;
            bottomSideQuad(left, right, by, z);
        }
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glPopMatrix();
    }

    private static void sideQuad(float x, float top, float bottom, float z) {
        GL11.glVertex3f(x, top, -z);
        GL11.glVertex3f(x, top, z);
        GL11.glVertex3f(x, bottom, z);
        GL11.glVertex3f(x, bottom, -z);
    }

    private static void topSideQuad(float left, float right, float y, float z) {
        GL11.glVertex3f(left, y, z);
        GL11.glVertex3f(right, y, z);
        GL11.glVertex3f(right, y, -z);
        GL11.glVertex3f(left, y, -z);
    }

    private static void bottomSideQuad(float left, float right, float y, float z) {
        GL11.glVertex3f(left, y, -z);
        GL11.glVertex3f(right, y, -z);
        GL11.glVertex3f(right, y, z);
        GL11.glVertex3f(left, y, z);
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
