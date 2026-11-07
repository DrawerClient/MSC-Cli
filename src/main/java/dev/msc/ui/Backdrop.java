package dev.msc.ui;

import java.nio.ByteBuffer;

import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

/** 抓一帧游戏画面当暂停/物品栏的底图：GL 的读回是自下而上，这里翻一次再上传。 */
public final class Backdrop {
    public static Sprite capture(Window window) {
        int width = Math.max(1, window.deviceWidth());
        int height = Math.max(1, window.deviceHeight());
        ByteBuffer source = MemoryUtil.memAlloc(width * height * 4);
        ByteBuffer flipped = MemoryUtil.memAlloc(width * height * 4);
        try {
            GL11.glReadBuffer(GL11.GL_BACK);
            GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, source);
            int rowBytes = width * 4;
            for (int y = 0; y < height; y++) {
                int from = (height - 1 - y) * rowBytes;
                for (int x = 0; x < rowBytes; x++) {
                    flipped.put(flipped.position() + x, source.get(from + x));
                }
                flipped.position(flipped.position() + rowBytes);
            }
            flipped.flip();
            return Sprite.rgba(flipped, width, height);
        } finally {
            MemoryUtil.memFree(source);
            MemoryUtil.memFree(flipped);
        }
    }

    private Backdrop() {
    }
}
