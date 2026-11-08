package dev.msc.ui;

import org.lwjgl.opengl.GL11;

import dev.msc.engine.render.PlayerEntityRenderer;

/**
 * 主界面左上角的 PaperDoll 皮肤预览。
 * UV 走 Minecraft 官方 geometry.humanoid 的 box 展开规则；左臂/左腿用 mirror=true 复用右侧 UV。
 */
public final class PaperDollRenderer {
    public static void render(int x, int y, int width, int height, Sprite skin, Sprite cape,
                              boolean slim, float yaw, float headYaw, float headPitch,
                              float headTilt, float armSwing, float rightArmSwing,
                              float leftArmSwing, float armTrail,
                              float rightLift, float leftLift, float capeSwing,
                              boolean hologram, float hologramFlash, boolean hologramFlashRed,
                              int hologramSide, float hologramOpacity,
                              Sprite sword, float swordOpacity,
                              float sway, float bob, float bodyPitch, float legSpread,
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
        // 待机时轻微左右摇摆/呼吸起伏
        GL11.glTranslatef(0, bob, 0);
        GL11.glRotatef(sway, 0, 0, 1);

        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.05f);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glColor4f(1f, 1f, 1f, 1f);

        PlayerEntityRenderer.renderModel(skin, cape, slim, headYaw, headPitch, headTilt,
                armSwing, rightArmSwing, leftArmSwing, armTrail, rightLift, leftLift,
                capeSwing, sword, swordOpacity, bodyPitch, legSpread);

        if (hologram) {
            // 最后再画，双面内容都完整；面片与脸同俯仰/同朝向
            GL11.glPushMatrix();
            GL11.glTranslatef(0, 28, 0);
            GL11.glRotatef(headYaw, 0, 1, 0);
            GL11.glRotatef(headPitch, 1, 0, 0);
            GL11.glRotatef(headTilt, 0, 0, 1);
            GL11.glTranslatef(0, -28, 0);
            hologramPanel(hologramFlash, hologramFlashRed, hologramSide, hologramOpacity);
            GL11.glPopMatrix();
        }

        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
    }

    private static float panelAlpha = 1f;

    private static void hologramPanel(float flash, boolean redFlash, int side, float opacity) {
        panelAlpha = Math.max(0f, Math.min(1f, opacity));
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        // 16:9 悬浮屏，比头略大，贴在脸正前方；保持深度测试，让头/手正常遮挡
        panelQuad(-6.4f, 24.3f, 6.4f, 31.5f, 9.2f, 0.16f, 0.38f, 0.48f, 0.48f);
        // 边框
        panelQuad(-6.4f, 24.3f, 6.4f, 24.55f, 9.21f, 0.35f, 0.95f, 1.0f, 0.95f);
        panelQuad(-6.4f, 31.25f, 6.4f, 31.5f, 9.21f, 0.35f, 0.95f, 1.0f, 0.95f);
        panelQuad(-6.4f, 24.3f, -6.15f, 31.5f, 9.21f, 0.35f, 0.95f, 1.0f, 0.95f);
        panelQuad(6.15f, 24.3f, 6.4f, 31.5f, 9.21f, 0.35f, 0.95f, 1.0f, 0.95f);
        // 软件界面式的分栏/列表
        panelQuad(-6.0f, 24.8f, -1.8f, 30.8f, 9.22f, 0.20f, 0.60f, 0.70f, 0.55f);
        panelQuad(-1.5f, 24.8f, 6.0f, 25.15f, 9.22f, 0.65f, 0.90f, 1.0f, 0.75f);
        panelQuad(-1.5f, 26.0f, 6.0f, 26.35f, 9.22f, 0.45f, 0.75f, 0.85f, 0.68f);
        panelQuad(-1.5f, 27.2f, 6.0f, 27.55f, 9.22f, 0.45f, 0.75f, 0.85f, 0.68f);
        panelQuad(-1.5f, 28.4f, 6.0f, 28.75f, 9.22f, 0.45f, 0.75f, 0.85f, 0.68f);
        panelQuad(-1.5f, 29.6f, 6.0f, 29.95f, 9.22f, 0.45f, 0.75f, 0.85f, 0.68f);
        // 背面再铺一层镜像 UI，内侧也能看到内容而不是只有深色底
        panelQuad(-6.4f, 24.3f, 6.4f, 31.5f, 9.18f, 0.16f, 0.38f, 0.48f, 0.48f);
        panelQuad(-6.4f, 24.3f, 6.4f, 24.55f, 9.17f, 0.35f, 0.95f, 1.0f, 0.95f);
        panelQuad(-6.4f, 31.25f, 6.4f, 31.5f, 9.17f, 0.35f, 0.95f, 1.0f, 0.95f);
        panelQuad(1.8f, 24.8f, 6.0f, 30.8f, 9.16f, 0.20f, 0.60f, 0.70f, 0.55f);
        panelQuad(-6.0f, 24.8f, 1.5f, 25.15f, 9.16f, 0.65f, 0.90f, 1.0f, 0.75f);
        panelQuad(-6.0f, 26.0f, 1.5f, 26.35f, 9.16f, 0.45f, 0.75f, 0.85f, 0.68f);
        panelQuad(-6.0f, 27.2f, 1.5f, 27.55f, 9.16f, 0.45f, 0.75f, 0.85f, 0.68f);
        panelQuad(-6.0f, 28.4f, 1.5f, 28.75f, 9.16f, 0.45f, 0.75f, 0.85f, 0.68f);
        panelQuad(-6.0f, 29.6f, 1.5f, 29.95f, 9.16f, 0.45f, 0.75f, 0.85f, 0.68f);
        if (flash > 0f) {
            // 左手砸屏变绿，右手砸屏变红；正反两面各一层，背面也看得到
            float alpha = 0.55f * Math.min(1f, flash);
            if (redFlash) {
                panelQuad(-6.4f, 24.3f, 6.4f, 31.5f, 9.23f, 1.0f, 0.18f, 0.12f, alpha);
                panelQuad(-6.4f, 24.3f, 6.4f, 31.5f, 9.18f, 1.0f, 0.18f, 0.12f, alpha);
            } else {
                panelQuad(-6.4f, 24.3f, 6.4f, 31.5f, 9.23f, 0.20f, 1.0f, 0.35f, alpha);
                panelQuad(-6.4f, 24.3f, 6.4f, 31.5f, 9.18f, 0.20f, 1.0f, 0.35f, alpha);
            }
        }
        // 点击手一侧的上角：类似编译/运行条的绿色三角
        float markerX = side < 0 ? -6.0f : 6.0f;
        float tipX = side < 0 ? -5.2f : 5.2f;
        panelQuad(markerX - 0.12f, 30.45f, markerX + 0.12f, 31.45f, 9.24f,
                0.05f, 0.10f, 0.10f, 0.80f);
        GL11.glColor4f(0.25f, 1.0f, 0.35f, 0.95f);
        // 砸击瞬间/红色事件时运行标志变灰；绿色恢复随着屏幕恢复蓝色
        boolean markerGray = redFlash || flash > 0.12f;
        if (markerGray) {
            GL11.glColor4f(0.55f, 0.55f, 0.58f, 0.95f * panelAlpha);
        } else {
            GL11.glColor4f(0.25f, 1.0f, 0.35f, 0.95f * panelAlpha);
        }
        GL11.glBegin(GL11.GL_TRIANGLES);
        GL11.glVertex3f(markerX, 30.55f, 9.25f);
        GL11.glVertex3f(markerX, 31.45f, 9.25f);
        GL11.glVertex3f(tipX, 31.0f, 9.25f);
        GL11.glEnd();
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        panelAlpha = 1f;
    }

    private static void panelQuad(float x0, float y0, float x1, float y1, float z,
                                  float r, float g, float b, float a) {
        GL11.glColor4f(r, g, b, a * panelAlpha);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex3f(x0, y0, z);
        GL11.glVertex3f(x1, y0, z);
        GL11.glVertex3f(x1, y1, z);
        GL11.glVertex3f(x0, y1, z);
        GL11.glEnd();
    }

}
