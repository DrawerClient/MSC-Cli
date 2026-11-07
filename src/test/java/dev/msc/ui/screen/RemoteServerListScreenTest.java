package dev.msc.ui.screen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 延迟格的两条算术：分档门槛照原版（毫秒），档位号直接当 {@code ping_1..ping_5} 的下标用——
 * 这里错一格，界面上就少亮/多亮一格，而画面本身看不出「本该四格」。
 */
class RemoteServerListScreenTest {
    @Test
    void usesTheVanillaLatencyThresholds() {
        assertEquals(5, RemoteServerListScreen.bars(0));
        assertEquals(5, RemoteServerListScreen.bars(39));
        assertEquals(4, RemoteServerListScreen.bars(40));
        assertEquals(4, RemoteServerListScreen.bars(79));
        assertEquals(3, RemoteServerListScreen.bars(80));
        assertEquals(3, RemoteServerListScreen.bars(119));
        assertEquals(2, RemoteServerListScreen.bars(120));
        assertEquals(2, RemoteServerListScreen.bars(159));
        assertEquals(1, RemoteServerListScreen.bars(160));
        assertEquals(1, RemoteServerListScreen.bars(999_999), "再慢也只亮一格，不给你一根都不亮的假象");
    }

    /** 档位号落在哪张贴图上：五格最快是 ping_5，一格最慢是 ping_1，别把颜色读反。 */
    @Test
    void mapsEachLevelToItsOwnPingTexture() {
        for (long millis : new long[] {10, 50, 90, 130, 4000}) {
            String path = dev.msc.ui.UiTextures.PING_LEVELS[RemoteServerListScreen.bars(millis) - 1];
            assertEquals("textures/gui/ping_" + RemoteServerListScreen.bars(millis) + ".png", path,
                    millis + " 毫秒该用几格就贴哪张");
        }
    }

    /**
     * pinging 的五帧轮播：一秒走完一轮，帧号乘帧距必须还落在 10x39 那张竖排图里
     * （最后一帧只有 7 行，画的时候按纹理高度夹住，这里先把「不会读到纹理外面」钉住）。
     */
    @Test
    void cyclesThePingingFramesInsideTheSheet() {
        assertEquals(0, RemoteServerListScreen.pingFrame(0.0));
        assertEquals(2, RemoteServerListScreen.pingFrame(0.5));
        assertEquals(4, RemoteServerListScreen.pingFrame(0.9));
        assertEquals(0, RemoteServerListScreen.pingFrame(1.0), "一秒整回到第一帧");
        for (int frame = 0; frame < dev.msc.ui.UiTextures.PINGING_FRAMES; frame++) {
            int top = frame * dev.msc.ui.UiTextures.PINGING_FRAME_PITCH;
            assertTrue(top < 39, "第 " + frame + " 帧的起点在纹理外");
            assertTrue(Math.min(8, 39 - top) >= 7, "第 " + frame + " 帧取到的行数不够画");
        }
    }
}
