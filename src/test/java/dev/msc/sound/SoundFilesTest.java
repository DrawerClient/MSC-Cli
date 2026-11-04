package dev.msc.sound;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 音频素材这一头的三件实事：类目目录能枚举到、Ogg 能解出正确的格式、
 * 不能播的容器要报错并说清为什么（不能静默当没这个文件）。
 */
class SoundFilesTest {
    @Test
    void bundledMenuMusicIsFound() {
        List<SoundFiles.Item> items = SoundFiles.list(SoundFiles.MENU_MUSIC);
        assertTrue(items.stream().anyMatch(item -> item.name().equals("end.ogg")),
                "sound/music/menu 里应该能枚举到内置的 end.ogg，实际=" + items);
    }

    @Test
    void bundledUiSoundIsFound() {
        List<SoundFiles.Item> items = SoundFiles.list(SoundFiles.UI);
        assertTrue(items.stream().anyMatch(item -> item.name().equals("click.ogg")),
                "sound/ui 里应该能枚举到内置的 click.ogg，实际=" + items);
    }

    /** 声道与采样率是从 stb 的 info 里取的，读错一个数整首就变调，所以钉死在这里。 */
    @Test
    void decodesBundledTrackWithItsRealFormat() throws Exception {
        SoundFiles.Item item = SoundFiles.list(SoundFiles.MENU_MUSIC).stream()
                .filter(each -> each.name().equals("end.ogg"))
                .findFirst()
                .orElseThrow();
        try (Vorbis stream = Vorbis.open(item.bytes())) {
            assertEquals(2, stream.channels());
            assertEquals(44100, stream.sampleRate());
            ByteBuffer chunk = ByteBuffer.allocateDirect(Vorbis.outputCapacityBytes());
            int bytes = stream.decodeInto(chunk, 1.0);
            assertTrue(bytes > 0, "第一句就该解出样本来");
            assertEquals(0, bytes % 4, "双声道 16 位下每次写的字节数应是 4 的整数倍");
        }
    }

    /** 音量是乘法：归零要真静音，半量要真减半，且不越界。 */
    @Test
    void gainScalesSamples() throws Exception {
        SoundFiles.Item item = SoundFiles.list(SoundFiles.MENU_MUSIC).stream()
                .filter(each -> each.name().equals("end.ogg"))
                .findFirst()
                .orElseThrow();
        short[] loud = firstPeak(item, 1.0);
        short[] half = firstPeak(item, 0.5);
        short[] mute = firstPeak(item, 0.0);
        assertNotNull(loud);
        assertTrue(half[0] <= loud[0], "半量不该比原样响：" + half[0] + " vs " + loud[0]);
        assertEquals(0, mute[0], "音量 0 就必须是静音");
    }

    private static short[] firstPeak(SoundFiles.Item item, double gain) throws Exception {
        try (Vorbis stream = Vorbis.open(item.bytes())) {
            ByteBuffer chunk = ByteBuffer.allocateDirect(Vorbis.outputCapacityBytes());
            int bytes = stream.decodeInto(chunk, gain);
            short peak = 0;
            for (int index = 0; index + 1 < bytes; index += 2) {
                peak = (short) Math.max(peak, Math.abs(chunk.getShort()));
            }
            return new short[] {peak};
        }
    }

    /** FMOD 音色库（FSB5）不是能直接播的容器：要认出来说清楚，别让按钮声那一格安静地空着。 */
    @Test
    void fsbBankIsReportedNotSilentlySkipped(@TempDir Path dir) throws Exception {
        // 内置素材已经换成 click.ogg，这里自己造一个 FSB5 头的文件：认容器靠的是头四个字节，不用真音色库
        Path bank = dir.resolve("sample.fsb");
        Files.write(bank, new byte[] {'F', 'S', 'B', '5', 0, 0, 0, 0});
        SoundFiles.Item item = new SoundFiles.Item("sample.fsb", "自检", bank, null);
        SoundFormatException broken = assertThrows(SoundFormatException.class, () -> SoundClip.decode(item));
        assertTrue(broken.getMessage().contains("FSB5"), "要说清是 FSB5，实际=" + broken.getMessage());
    }
}
