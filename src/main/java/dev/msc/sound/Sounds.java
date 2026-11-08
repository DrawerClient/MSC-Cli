package dev.msc.sound;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

import org.lwjgl.system.MemoryUtil;

import dev.msc.config.GlobalSettings;
import dev.msc.config.SoundVolume;

/**
 * 声音的门面：主界面背景音乐 + 按键声，两路各管各的。
 *
 * 三条约定：
 * <ul>
 *   <li>音量每段现读设置，所以滑条拖完下一段就是新响度，不用重开这一首；</li>
 *   <li>文件按类目分文件夹（见 {@link SoundFiles}），随机播的是 `sound/music/menu` 里的全部；</li>
 *   <li>播不出去的地方不装作播过了 —— 记进 {@link #problems()}，界面提示行和日志里都能看见。</li>
 * </ul>
 *
 * 离屏出图（`-Dmsc.ui.hidden`）和 `-Dmsc.audio=off` 时整套路不启动，自检截图不会唱歌。
 */
public final class Sounds {
    private static final Sounds SHARED = new Sounds();

    private final List<String> problems = new CopyOnWriteArrayList<>();
    private final Map<String, SoundClip> decoded = new ConcurrentHashMap<>();
    private final Set<String> unusable = Collections.synchronizedSet(new HashSet<>());
    private final List<SoundFiles.Item> menuFiles = new ArrayList<>();
    private final List<SoundFiles.Item> uiFiles = new ArrayList<>();
    private final Random random = new Random();
    private final ExecutorService oneShot = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "MSC 按键声");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean musicWanted;
    private volatile boolean whiteNoiseWanted;
    private Thread whiteNoiseThread;
    private final java.util.concurrent.atomic.AtomicLong oneShotGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    private volatile boolean audioUsable = true;
    private volatile boolean probed;
    private int menuCount;
    private int uiCount;

    private Sounds() {
    }

    public static Sounds shared() {
        return SHARED;
    }

    /** 按钮点一下：放 `sound/ui` 里第一个解得开的文件。 */
    public void playClick() {
        if (silent()) {
            return;
        }
        double gain = GlobalSettings.shared().loudnessOf(SoundVolume.UI);
        if (gain <= 0.0005) {
            return;
        }
        SoundClip clip = clickClip();
        if (clip == null) {
            return;
        }
        long generation = oneShotGeneration.incrementAndGet();
        oneShot.submit(() -> playOneShot(clip, gain, generation));
    }

    private void playOneShot(SoundClip clip, double gain, long generation) {
        try {
            clip.play(gain, () -> generation != oneShotGeneration.get());
        } catch (RuntimeException broken) {
            note(broken.getMessage());
        }
    }

    /** PaperDoll 点击全息屏：绿屏的普通点击声。 */
    public void playPaperDollClick() {
        if (!GlobalSettings.shared().paperDollSounds()) {
            return;
        }
        playEffect("paperdoll/click");
    }

    /** PaperDoll 红屏警报。 */
    public void playPaperDollAlarm() {
        if (!GlobalSettings.shared().paperDollSounds()) {
            return;
        }
        playEffect("paperdoll/alarm");
    }

    private void playEffect(String category) {
        if (silent()) {
            return;
        }
        double gain = GlobalSettings.shared().loudnessOf(SoundVolume.UI);
        if (gain <= 0.0005) {
            return;
        }
        List<SoundFiles.Item> items = SoundFiles.list(category);
        if (items.isEmpty()) {
            note("sound/" + category + " 中没有音频文件");
            return;
        }
        SoundFiles.Item item = items.get(0);
        SoundClip clip = decoded.get(item.origin());
        if (clip == null) {
            if (unusable.contains(item.origin())) {
                return;
            }
            try {
                clip = SoundClip.decode(item);
                decoded.put(item.origin(), clip);
            } catch (IOException | RuntimeException broken) {
                unusable.add(item.origin());
                note(item.name() + ": " + broken.getMessage());
                return;
            }
        }
        SoundClip ready = clip;
        long generation = oneShotGeneration.incrementAndGet();
        oneShot.submit(() -> playOneShot(ready, gain, generation));
    }

    /**
     * 主界面背景音乐：把 `sound/music/menu` 里的全部洗一遍牌轮着放，轮完再洗一次。
     * 幂等 —— 主界面每次 init 都会调，已经开着就什么都不做。
     */
    public void startMenuMusic() {
        if (silent() || musicWanted) {
            return;
        }
        musicWanted = true;
        Thread thread = new Thread(this::musicLoop, "MSC 主界面音乐");
        thread.setDaemon(true);
        thread.start();
    }

    public void stopMenuMusic() {
        musicWanted = false;
    }

    /** 主界面白噪音：开关和音量都读全局设置，随机淡入淡出播放。 */
    public void updateWhiteNoise() {
        if (silent() || !GlobalSettings.shared().whiteNoise()) {
            whiteNoiseWanted = false;
            return;
        }
        if (!whiteNoiseWanted) {
            whiteNoiseWanted = true;
            whiteNoiseThread = new Thread(this::whiteNoiseLoop, "MSC 白噪音");
            whiteNoiseThread.setDaemon(true);
            whiteNoiseThread.start();
        }
    }

    private void whiteNoiseLoop() {
        try {
            probe();
            while (whiteNoiseWanted) {
                List<SoundFiles.Item> items = SoundFiles.list("whitenoise/menu");
                if (items.isEmpty()) {
                    note("sound/whitenoise/menu 中没有音频文件");
                    return;
                }
                Collections.shuffle(items, random);
                boolean any = false;
                for (SoundFiles.Item item : items) {
                    if (!whiteNoiseWanted) {
                        return;
                    }
                    SoundClip clip;
                    try {
                        clip = SoundClip.decode(item);
                    } catch (IOException | RuntimeException broken) {
                        note(item.name() + ": " + broken.getMessage());
                        continue;
                    }
                    try {
                        double gain = GlobalSettings.shared().whiteNoiseVolume() / 100.0
                                * GlobalSettings.shared().loudnessOf(SoundVolume.MASTER);
                        any = true;
                        clip.play(gain, () -> !whiteNoiseWanted, 2.0);
                    } catch (RuntimeException broken) {
                        note(broken.getMessage());
                    }
                }
                if (!any) {
                    whiteNoiseWanted = false;
                    return;
                }
            }
        } finally {
            whiteNoiseWanted = false;
        }
    }

    private void musicLoop() {
        ByteBuffer chunk = MemoryUtil.memAlloc(Vorbis.outputCapacityBytes());
        try {
            probe();
            if (menuFiles.isEmpty()) {
                note("sound/music/menu 中无音频文件");
                return;
            }
            while (musicWanted) {
                List<SoundFiles.Item> round = new ArrayList<>(menuFiles);
                Collections.shuffle(round, random);
                int audible = 0;
                for (SoundFiles.Item item : round) {
                    if (!musicWanted) {
                        return;
                    }
                    if (playTrack(item, chunk)) {
                        audible++;
                    }
                }
                if (audible == 0) {
                    // 一整轮没有一个出声：继续只是每秒钟刷一遍同样的提示
                    return;
                }
            }
        } finally {
            MemoryUtil.memFree(chunk);
        }
    }

    /** 真的往声卡写过东西才算这首成了，返回值用来判断整轮是不是全哑。 */
    private boolean playTrack(SoundFiles.Item item, ByteBuffer chunk) {
        byte[] raw;
        try {
            raw = item.bytes();
        } catch (IOException unreadable) {
            note(item.name() + " 读不动: " + unreadable.getMessage());
            return false;
        }
        if (!item.name().toLowerCase().endsWith(".ogg")) {
            note(item.name() + ": 背景音乐只支持 .ogg（其余格式未做流式解码）");
            return false;
        }
        try (Vorbis stream = Vorbis.open(raw)) {
            AudioFormat format = new AudioFormat(stream.sampleRate(), 16, stream.channels(), true, false);
            SourceDataLine line = (SourceDataLine) AudioSystem.getLine(
                    new DataLine.Info(SourceDataLine.class, format));
            line.open(format);
            line.start();
            boolean played = false;
            // SourceDataLine 只吃 byte[]（没有 ByteBuffer 版的 write），所以每段从直接缓冲拷一次再写
            byte[] frame = new byte[Vorbis.outputCapacityBytes()];
            try {
                while (musicWanted) {
                    int written = stream.decodeInto(chunk, GlobalSettings.shared().loudnessOf(SoundVolume.MUSIC));
                    if (written == 0) {
                        break;
                    }
                    chunk.get(frame, 0, written);
                    line.write(frame, 0, written);
                    played = true;
                }
            } finally {
                line.stop();
                line.close();
            }
            return played;
        } catch (LineUnavailableException | IllegalArgumentException unavailable) {
            audioUsable = false;
            note("声卡开不出线: " + unavailable.getMessage());
        } catch (RuntimeException broken) {
            note(item.name() + ": " + broken.getMessage());
        }
        return false;
    }

    /** 取第一个解得开的按键声；解不开的记下原因，不再一遍遍重试。 */
    private SoundClip clickClip() {
        probe();
        for (SoundFiles.Item item : uiFiles) {
            SoundClip cached = decoded.get(item.origin());
            if (cached != null) {
                return cached;
            }
            if (unusable.contains(item.origin())) {
                continue;
            }
            try {
                SoundClip clip = SoundClip.decode(item);
                decoded.put(item.origin(), clip);
                return clip;
            } catch (IOException | RuntimeException broken) {
                unusable.add(item.origin());
                note(item.name() + ": " + broken.getMessage());
            }
        }
        return null;
    }

    /** 探一次两个类目各有什么文件。多线程会撞这里，所以只探一遍。 */
    private synchronized void probe() {
        if (probed) {
            return;
        }
        menuFiles.clear();
        menuFiles.addAll(SoundFiles.list(SoundFiles.MENU_MUSIC));
        uiFiles.clear();
        uiFiles.addAll(SoundFiles.list(SoundFiles.UI));
        menuCount = menuFiles.size();
        uiCount = uiFiles.size();
        probed = true;
    }

    private boolean silent() {
        return disabled() || !audioUsable;
    }

    public static boolean disabled() {
        return Boolean.getBoolean("msc.ui.hidden") || "off".equals(System.getProperty("msc.audio", "on"));
    }

    private void note(String message) {
        if (problems.size() < 8) {
            problems.add(message);
        }
        System.err.println("[MSC] 音频: " + message);
    }

    public List<String> problems() {
        return problems;
    }

    /** 调试行：各类目探到几个文件，播不出去的几个也一并带出来。 */
    public String describe() {
        probe();
        return "audio menu=" + menuCount + " tracks, ui=" + uiCount + " sounds"
                + (problems.isEmpty() ? "" : ", problems=" + problems.size());
    }
}
