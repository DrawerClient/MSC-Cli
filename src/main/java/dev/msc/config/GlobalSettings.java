package dev.msc.config;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;

import dev.msc.i18n.Lang;

/**
 * 全局设置：影响整个 MSC 进程的那些字，和服务端条目的 Paper 配置**分开放**
 * （条目里的是那台服务端自己的 server.properties 值，这里的是客户端程序的偏好）。
 *
 * 落盘在 &lt;msc.home&gt;/settings.properties，一行一条，出问题直接开文件就能看到真值。
 */
public final class GlobalSettings {
    private static final String FILE_NAME = "settings.properties";
    private static final GlobalSettings SHARED = load();

    /** auto 就是按窗口尺寸挑整数倍（Window 里那套），1/2/3 是人钉死的。 */
    public static final String[] GUI_SCALES = {"auto", "1", "2", "3"};
    /** 背景天空盒的转速默认值，和原版标题一致：6 度一秒。0 就是不转。 */
    public static final double DEFAULT_PANORAMA_SPEED = 6.0;
    /** 转速能滑到的区间（度/秒）：上限给到 20，转快了会晕，也让能停得住。 */
    public static final double MIN_PANORAMA_SPEED = 0.0;
    public static final double MAX_PANORAMA_SPEED = 20.0;
    /** 滑一格落多宽：0.5 度足够细，又不至于滑出 6.333333 这种读不清的数。 */
    public static final double PANORAMA_SPEED_STEP = 0.5;

    private final Path file;
    private String language = "zh_CN";
    private boolean panorama = true;
    private double panoramaSpeed = DEFAULT_PANORAMA_SPEED;
    private String guiScale = "auto";
    private boolean defaultOnlineMode;
    private boolean defaultEnforceSecureProfile;
    /** 音量按类目存，0..1 的比例（界面显示成百分数）；加一类目只在 {@link SoundVolume} 里加一行。 */
    private final Map<SoundVolume, Double> volumes = new EnumMap<>(SoundVolume.class);
    /** 显示字幕：原版是给游戏内音效配字幕，MSC 现在还没有游戏内音效，这一条先存住。 */
    private boolean subtitles;
    /** 悬浮提示：关掉后指上去不再冒气泡，其余规则不变。默认开。 */
    private boolean tooltips = true;

    private GlobalSettings(Path file) {
        this.file = file;
        for (SoundVolume kind : SoundVolume.values()) {
            volumes.put(kind, kind.defaultValue);
        }
    }

    public static GlobalSettings shared() {
        return SHARED;
    }

    /** MSC 自己的家目录：服务端条目放 servers/，全局设置放 settings.properties。 */
    public static Path home() {
        return Path.of(System.getProperty("msc.home", System.getProperty("user.home") + "/.msc"));
    }

    private static GlobalSettings load() {
        Path directory = home();
        GlobalSettings settings = new GlobalSettings(directory.resolve(FILE_NAME));
        if (!Files.isRegularFile(settings.file)) {
            return settings;
        }
        Properties properties = new Properties();
        try (Reader reader = new InputStreamReader(Files.newInputStream(settings.file), StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException unreadable) {
            System.err.println("[MSC] 全局设置读不动，用默认值: " + settings.file + " —— " + unreadable);
            return settings;
        }
        settings.language = properties.getProperty("language", settings.language);
        settings.panorama = Boolean.parseBoolean(properties.getProperty("panorama", "true"));
        settings.panoramaSpeed = speed(properties.getProperty("panorama-speed",
                Double.toString(DEFAULT_PANORAMA_SPEED)));
        settings.guiScale = properties.getProperty("guiScale", settings.guiScale);
        settings.defaultOnlineMode = Boolean.parseBoolean(
                properties.getProperty("defaultOnlineMode", "false"));
        settings.defaultEnforceSecureProfile = Boolean.parseBoolean(
                properties.getProperty("defaultEnforceSecureProfile", "false"));
        for (SoundVolume kind : SoundVolume.values()) {
            settings.volumes.put(kind, percent(properties.getProperty(kind.fileKey(),
                    Double.toString(kind.defaultValue)), kind.defaultValue));
        }
        settings.subtitles = Boolean.parseBoolean(properties.getProperty("subtitles", "false"));
        settings.tooltips = Boolean.parseBoolean(properties.getProperty("tooltips", "true"));
        // 词条表在第一次读界面文字之前就得是对的，所以载入即同步
        Lang.setLocale(settings.language);
        return settings;
    }

    public Path file() {
        return file;
    }

    public void save() {
        Properties properties = new Properties();
        properties.setProperty("language", language);
        properties.setProperty("panorama", Boolean.toString(panorama));
        properties.setProperty("panorama-speed", Double.toString(panoramaSpeed));
        properties.setProperty("guiScale", guiScale);
        properties.setProperty("defaultOnlineMode", Boolean.toString(defaultOnlineMode));
        properties.setProperty("defaultEnforceSecureProfile", Boolean.toString(defaultEnforceSecureProfile));
        for (SoundVolume kind : SoundVolume.values()) {
            properties.setProperty(kind.fileKey(), Double.toString(volumes.get(kind)));
        }
        properties.setProperty("subtitles", Boolean.toString(subtitles));
        properties.setProperty("tooltips", Boolean.toString(tooltips));
        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = new OutputStreamWriter(Files.newOutputStream(file), StandardCharsets.UTF_8)) {
                properties.store(writer, "MSC 全局设置（整个程序的偏好，不是某台服务端的）");
            }
        } catch (IOException unwritable) {
            System.err.println("[MSC] 全局设置无法写入，本次改动仅在当前进程生效: " + file + " —— " + unwritable);
        }
    }

    public String language() {
        return language;
    }

    /** 换语言顺带落盘；文件不存在时 Lang 会拒绝，这里也就不改。 */
    public boolean setLanguage(String wanted) {
        if (!Lang.setLocale(wanted)) {
            return false;
        }
        language = Lang.locale();
        save();
        return true;
    }

    public boolean panorama() {
        return panorama;
    }

    public void setPanorama(boolean value) {
        panorama = value;
        save();
    }

    /** 背景转速（度/秒）：主界面每帧读它，改完下一帧就生效，不用重开。 */
    public double panoramaSpeed() {
        return panoramaSpeed;
    }

    public void setPanoramaSpeed(double value) {
        panoramaSpeed = speed(Double.toString(value));
        save();
    }

    /** 手改设置文件时最容易写坏的就是这一条：读不成数字或跑出区间就回到默认，不让界面拿到 NaN。 */
    private static double speed(String raw) {
        double parsed;
        try {
            parsed = Double.parseDouble(raw.trim());
        } catch (NumberFormatException | NullPointerException malformed) {
            return DEFAULT_PANORAMA_SPEED;
        }
        if (Double.isNaN(parsed)) {
            return DEFAULT_PANORAMA_SPEED;
        }
        return Math.max(MIN_PANORAMA_SPEED, Math.min(MAX_PANORAMA_SPEED, parsed));
    }

    public String guiScale() {
        return guiScale;
    }

    public void setGuiScale(String value) {
        guiScale = value;
        save();
    }

    /** 新建服务端条目的默认在线验证；已有条目不被它改动。 */
    public boolean defaultOnlineMode() {
        return defaultOnlineMode;
    }

    public void setDefaultOnlineMode(boolean value) {
        defaultOnlineMode = value;
        save();
    }

    public boolean defaultEnforceSecureProfile() {
        return defaultEnforceSecureProfile;
    }

    public void setDefaultEnforceSecureProfile(boolean value) {
        defaultEnforceSecureProfile = value;
        save();
    }

    /** 某一类目的音量比例（0..1）。 */
    public double volume(SoundVolume kind) {
        return volumes.get(kind);
    }

    public void setVolume(SoundVolume kind, double value) {
        volumes.put(kind, percent(Double.toString(value), kind.defaultValue));
        save();
    }

    /**
     * 实际响度：主音量乘类目音量。原版就是这个关系 —— 主音量归零时下面每一类都听不见，
     * 而某一类归零不影响别的类。
     */
    public double loudnessOf(SoundVolume kind) {
        return volume(SoundVolume.MASTER) * volume(kind);
    }

    public boolean subtitles() {
        return subtitles;
    }

    public void setSubtitles(boolean value) {
        subtitles = value;
        save();
    }

    /** 悬浮提示开关：关掉后指上去不再冒气泡（其余规则不变）。 */
    public boolean tooltips() {
        return tooltips;
    }

    public void setTooltips(boolean value) {
        tooltips = value;
        save();
    }

    /** 音量最容易被人手改成 1.5 或 "abc"：跑区间就回默认，不让界面和音频线程拿到 NaN。 */
    private static double percent(String raw, double fallback) {
        double parsed;
        try {
            parsed = Double.parseDouble(raw.trim());
        } catch (NumberFormatException | NullPointerException malformed) {
            return fallback;
        }
        if (Double.isNaN(parsed)) {
            return fallback;
        }
        return Math.max(0.0, Math.min(1.0, parsed));
    }
}
