package dev.msc.ui;

import org.lwjgl.opengl.GL11;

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

        if (cape != null) {
            GL11.glPushMatrix();
            upperTransform(bodyPitch);
            // 披风只向后摆，不向前扫进身体
            GL11.glTranslatef(0, 24, 0);
            GL11.glRotatef(capeSwing, 1, 0, 0);
            GL11.glTranslatef(0, -24, 0);
            cape.bind();
            // 披风在背面（-Z）；skinview3d 的 cape 也挂在 z=-2 附近
            box(-5, 8, -3, 5, 24, -2, 0, 0, false, 64, 32);
            GL11.glPopMatrix();
        }

        skin.bind();
        int texH = skin.height();
        float armEdge = slim ? 7 : 8;

        // 上半身（头、躯干、手臂）可以绕腰部前倾；腿保持站立
        GL11.glPushMatrix();
        upperTransform(bodyPitch);

        // head: origin [-4,24,-4], size 8³, uv [0,0]
        GL11.glPushMatrix();
        GL11.glTranslatef(0, 28, 0);
        GL11.glRotatef(headYaw, 0, 1, 0);
        GL11.glRotatef(headPitch, 1, 0, 0);
        GL11.glRotatef(headTilt, 0, 0, 1);
        GL11.glTranslatef(0, -28, 0);
        boxUv(-4, 24, -4, 4, 32, 4, 0, 0, 8, 8, 8, false, true, 64, texH);
        GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
        GL11.glPolygonOffset(-1f, -1f);
        boxUv(-4.5f, 23.5f, -4.5f, 4.5f, 32.5f, 4.5f, 32, 0, 8, 8, 8, false, true,
                64, texH);
        GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
        GL11.glPopMatrix();

        // body: origin [-4,12,-2], size [8,12,4], uv [16,16]
        box(-4, 12, -2, 4, 24, 2, 16, 16, false, 64, texH);
        // rightArm uv [40,16]（slim 手臂宽度 3）
        GL11.glPushMatrix();
        armTransform(-5, armSwing + rightArmSwing + armTrail, rightLift);
        box(-armEdge, 12, -2, -4, 24, 2, 40, 16, false, 64, texH);
        drawSword(sword, swordOpacity, (-armEdge - 4) / 2f);
        skin.bind();
        GL11.glPopMatrix();
        // leftArm：skinview3d 用独立的左侧 UV [32,48]，不是右侧 mirror
        GL11.glPushMatrix();
        armTransform(5, -armSwing + leftArmSwing + armTrail, leftLift);
        box(4, 12, -2, armEdge, 24, 2, 32, 48, false, 64, texH);
        drawSword(sword, swordOpacity, (4 + armEdge) / 2f);
        skin.bind();
        GL11.glPopMatrix();

        // 外套上半身
        GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
        GL11.glPolygonOffset(-1f, -1f);
        boxUv(-4.25f, 11.75f, -2.25f, 4.25f, 24.25f, 2.25f, 16, 32, 8, 12, 4,
                false, 64, texH);
        float armBaseWidth = armEdge - 4f;
        float armOuter = armBaseWidth + 0.5f;
        float rightCenter = (-armEdge - 4f) / 2f;
        float leftCenter = (armEdge + 4f) / 2f;
        GL11.glPushMatrix();
        armTransform(-5, armSwing + rightArmSwing + armTrail, rightLift);
        boxUv(rightCenter - armOuter / 2f, 11.75f, -2.25f, rightCenter + armOuter / 2f,
                24.25f, 2.25f, 40, 32, armBaseWidth, 12, 4, false, 64, texH);
        GL11.glPopMatrix();
        GL11.glPushMatrix();
        armTransform(5, -armSwing + leftArmSwing + armTrail, leftLift);
        boxUv(leftCenter - armOuter / 2f, 11.75f, -2.25f, leftCenter + armOuter / 2f,
                24.25f, 2.25f, 48, 48, armBaseWidth, 12, 4, false, 64, texH);
        GL11.glPopMatrix();
        GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
        GL11.glPopMatrix();

        // 双腿绕髋部稍微分开
        GL11.glPushMatrix();
        legTransform(-1.9f, -legSpread);
        box(-3.9f, 0, -2, 0.1f, 12, 2, 0, 16, false, 64, texH);
        GL11.glPopMatrix();
        GL11.glPushMatrix();
        legTransform(1.9f, legSpread);
        box(-0.1f, 0, -2, 3.9f, 12, 2, 16, 48, false, 64, texH);
        GL11.glPopMatrix();

        // 外套裤腿
        GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
        GL11.glPolygonOffset(-1f, -1f);
        GL11.glPushMatrix();
        legTransform(-1.9f, -legSpread);
        boxUv(-4.15f, -0.25f, -2.25f, 0.35f, 12.25f, 2.25f, 0, 32, 4, 12, 4,
                false, 64, texH);
        GL11.glPopMatrix();
        GL11.glPushMatrix();
        legTransform(1.9f, legSpread);
        boxUv(-0.35f, -0.25f, -2.25f, 4.15f, 12.25f, 2.25f, 0, 48, 4, 12, 4,
                false, 64, texH);
        GL11.glPopMatrix();
        GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);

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

    private static void upperTransform(float pitch) {
        GL11.glTranslatef(0, 12, 0);
        GL11.glRotatef(pitch, 1, 0, 0);
        GL11.glTranslatef(0, -12, 0);
    }

    private static void legTransform(float pivotX, float spread) {
        GL11.glTranslatef(pivotX, 12, 0);
        GL11.glRotatef(spread, 0, 0, 1);
        GL11.glTranslatef(-pivotX, -12, 0);
    }

    private static void armTransform(float pivotX, float swing, float lift) {
        // 抬手时把整条手臂向身体外侧推一点，避免肩部和躯干/外套互相穿插
        GL11.glTranslatef(pivotX < 0 ? -0.45f : 0.45f, 0, 0);
        GL11.glTranslatef(pivotX, 22, 0);
        GL11.glRotatef(swing, 1, 0, 0);
        GL11.glRotatef(lift, 0, 0, 1);
        GL11.glTranslatef(-pivotX, -22, 0);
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

    private static final java.util.Map<Integer, int[]> SWORD_BOUNDS = new java.util.HashMap<>();
    private static final java.util.Map<Integer, Integer> SWORD_EDGE = new java.util.HashMap<>();

    private static void drawSword(Sprite sword, float opacity, float centerX) {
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

    private static void box(float x0, float y0, float z0, float x1, float y1, float z1,
                            int u, int v, boolean mirror, int texW, int texH) {
        boxUv(x0, y0, z0, x1, y1, z1, u, v, x1 - x0, y1 - y0, z1 - z0, mirror, texW, texH);
    }

    /** 外套层几何被放大，但 UV 展开仍按内层尺寸算，不能拿放大后的边长当 UV。 */
    private static void boxUv(float x0, float y0, float z0, float x1, float y1, float z1,
                              int u, int v, float uw, float uh, float ud, boolean mirror,
                              int texW, int texH) {
        boxUv(x0, y0, z0, x1, y1, z1, u, v, uw, uh, ud, mirror, false, texW, texH);
    }

    /** 外套头部左右侧在 UV 网里与 base 左右相反，swapSides 单独处理。 */
    private static void boxUv(float x0, float y0, float z0, float x1, float y1, float z1,
                              int u, int v, float uw, float uh, float ud, boolean mirror,
                              boolean swapSides, int texW, int texH) {
        int leftU = swapSides ? (int) (u + ud + uw) : u;
        int rightU = swapSides ? u : (int) (u + ud + uw);
        // 顶点按 TL、TR、BR、BL（从外侧看）排列，UV 才不会倒/转 90°
        face(x0, y1, z1, x0, y1, z0, x0, y0, z0, x0, y0, z1,
                leftU, v + ud, ud, uh, mirror, texW, texH);
        face(x1, y1, z0, x1, y1, z1, x1, y0, z1, x1, y0, z0,
                rightU, v + ud, ud, uh, mirror, texW, texH);
        face(x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1,
                u + ud, v, uw, ud, mirror, texW, texH);
        faceBottom(x0, y0, z1, x1, y0, z1, x1, y0, z0, x0, y0, z0,
                u + ud + uw, v, uw, ud, texW, texH);
        face(x0, y1, z1, x1, y1, z1, x1, y0, z1, x0, y0, z1,
                u + ud, v + ud, uw, uh, mirror, texW, texH);
        face(x1, y1, z0, x0, y1, z0, x0, y0, z0, x1, y0, z0,
                u + ud + uw + ud, v + ud, uw, uh, mirror, texW, texH);
    }

    /** 底面从模型下方看会把纹理前后看反；旋转 180° 才对得上原版。 */
    private static void faceBottom(float x0, float y0, float z0, float x1, float y1, float z1,
                                   float x2, float y2, float z2, float x3, float y3, float z3,
                                   float u, float v, float w, float h, int texW, int texH) {
        float u0 = u / texW;
        float u1 = (u + w) / texW;
        float vTop = v / texH;
        float vBottom = (v + h) / texH;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u1, vBottom);
        GL11.glVertex3f(x0, y0, z0);
        GL11.glTexCoord2f(u0, vBottom);
        GL11.glVertex3f(x1, y1, z1);
        GL11.glTexCoord2f(u0, vTop);
        GL11.glVertex3f(x2, y2, z2);
        GL11.glTexCoord2f(u1, vTop);
        GL11.glVertex3f(x3, y3, z3);
        GL11.glEnd();
    }

    private static void face(float x0, float y0, float z0, float x1, float y1, float z1,
                             float x2, float y2, float z2, float x3, float y3, float z3,
                             float u, float v, float w, float h, boolean mirror,
                             int texW, int texH) {
        float u0 = u / texW;
        float u1 = (u + w) / texW;
        if (mirror) {
            float swap = u0;
            u0 = u1;
            u1 = swap;
        }
        // 皮肤 UV 的起点是左上角；Sprite 上传时第一行就在 v=0，所以这里不再翻 V
        float vTop = v / texH;
        float vBottom = (v + h) / texH;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u0, vTop);
        GL11.glVertex3f(x0, y0, z0);
        GL11.glTexCoord2f(u1, vTop);
        GL11.glVertex3f(x1, y1, z1);
        GL11.glTexCoord2f(u1, vBottom);
        GL11.glVertex3f(x2, y2, z2);
        GL11.glTexCoord2f(u0, vBottom);
        GL11.glVertex3f(x3, y3, z3);
        GL11.glEnd();
    }

    private PaperDollRenderer() {
    }
}
