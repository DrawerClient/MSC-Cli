package dev.msc.ui;

import org.lwjgl.opengl.GL11;

/** 主界面左上角的正版皮肤预览：真正的 3D 方块模型，贴 64x64 皮肤与披风。 */
public final class PlayerSkinRenderer {
    private static final int TEX = 64;

    public static void render(int x, int y, int width, int height, Sprite skin, Sprite cape,
                              float yaw, float headYaw, float headPitch,
                              int screenWidth, int screenHeight) {
        if (skin == null) {
            return;
        }
        float scale = Math.min(width / 16f, height / 32f) * 0.9f;
        float ox = x + width / 2f;
        float oy = y + height - 6;

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, screenWidth, screenHeight, 0, -200, 200);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glTranslatef(ox, oy, 0);
        GL11.glScalef(scale, -scale, scale);
        GL11.glRotatef(yaw, 0, 1, 0);
        GL11.glTranslatef(0, -16, 0);

        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.05f);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glColor4f(1f, 1f, 1f, 1f);

        if (cape != null) {
            cape.bind();
            quad(-5, 12, -2.6f, 5, 12, -2.6f, 5, 24, -2.6f, -5, 24, -2.6f,
                    0, 0, 10, 16, 64, 32);
        }

        skin.bind();
        // 头：单独绕脖子转，跟随鼠标
        GL11.glPushMatrix();
        GL11.glTranslatef(0, 28, 0);
        GL11.glRotatef(headYaw, 0, 1, 0);
        GL11.glRotatef(headPitch, 1, 0, 0);
        GL11.glTranslatef(0, -28, 0);
        box(-4, 24, -4, 4, 32, 4, new int[][]{
                {8, 8, 8, 8}, {24, 8, 8, 8}, {0, 8, 8, 8}, {16, 8, 8, 8},
                {8, 0, 8, 8}, {16, 0, 8, 8}});
        GL11.glPopMatrix();
        // 身体
        box(-4, 12, -2, 4, 24, 2, bodyUv());
        // 右臂、左臂
        box(-8, 12, -2, -4, 24, 2, armUv(40, 16));
        box(4, 12, -2, 8, 24, 2, armUv(32, 48));
        // 右腿、左腿
        box(-4, 0, -2, 0, 12, 2, legUv(0, 16));
        box(0, 0, -2, 4, 12, 2, legUv(16, 48));

        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
    }

    private static int[][] bodyUv() {
        return new int[][]{{20, 20, 8, 12}, {32, 20, 8, 12}, {16, 20, 4, 12},
                {28, 20, 4, 12}, {20, 16, 8, 4}, {28, 16, 8, 4}};
    }

    private static int[][] armUv(int u, int v) {
        return new int[][]{{u + 4, v + 4, 4, 12}, {u + 12, v + 4, 4, 12},
                {u, v + 4, 4, 12}, {u + 8, v + 4, 4, 12},
                {u + 4, v, 4, 4}, {u + 8, v, 4, 4}};
    }

    private static int[][] legUv(int u, int v) {
        return new int[][]{{u + 4, v + 4, 4, 12}, {u + 12, v + 4, 4, 12},
                {u, v + 4, 4, 12}, {u + 8, v + 4, 4, 12},
                {u + 4, v, 4, 4}, {u + 8, v, 4, 4}};
    }

    private static void box(float x0, float y0, float z0, float x1, float y1, float z1,
                            int[][] uv) {
        // front, back, right, left, top, bottom
        quad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, uv[0]);
        quad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, uv[1]);
        quad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, uv[2]);
        quad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, uv[3]);
        quad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, uv[4]);
        quad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, uv[5]);
    }

    private static void quad(float x0, float y0, float z0, float x1, float y1, float z1,
                             float x2, float y2, float z2, float x3, float y3, float z3,
                             int[] uv) {
        quad(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
                uv[0], uv[1], uv[2], uv[3], TEX, TEX);
    }

    private static void quad(float x0, float y0, float z0, float x1, float y1, float z1,
                             float x2, float y2, float z2, float x3, float y3, float z3,
                             int u, int v, int w, int h, int texW, int texH) {
        float u0 = u / (float) texW;
        float v0 = 1f - (v + h) / (float) texH;
        float u1 = (u + w) / (float) texW;
        float v1 = 1f - v / (float) texH;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u0, v1);
        GL11.glVertex3f(x0, y0, z0);
        GL11.glTexCoord2f(u1, v1);
        GL11.glVertex3f(x1, y1, z1);
        GL11.glTexCoord2f(u1, v0);
        GL11.glVertex3f(x2, y2, z2);
        GL11.glTexCoord2f(u0, v0);
        GL11.glVertex3f(x3, y3, z3);
        GL11.glEnd();
    }

    private PlayerSkinRenderer() {
    }
}
