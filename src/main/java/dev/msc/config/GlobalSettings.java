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
import java.util.LinkedHashMap;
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
    /** 必须在 SHARED 之前初始化：load() 会构造 GlobalSettings，构造函数里要用这张默认表。 */
    private static final Map<String, Integer> KEY_DEFAULTS = Map.ofEntries(
            Map.entry("forward", 87), Map.entry("back", 83), Map.entry("left", 65),
            Map.entry("right", 68), Map.entry("sneak", 340), Map.entry("sprint", 341),
            Map.entry("jump", 32), Map.entry("fly", 70),
            Map.entry("hotbar1", 49), Map.entry("hotbar2", 50), Map.entry("hotbar3", 51),
            Map.entry("hotbar4", 52), Map.entry("hotbar5", 53), Map.entry("hotbar6", 54),
            Map.entry("hotbar7", 55), Map.entry("hotbar8", 56), Map.entry("hotbar9", 57),
            Map.entry("inventory", 69),
            // 1000 + GLFW 鼠标键：左键攻击、右键使用
            Map.entry("attack", 1000), Map.entry("break", 1000),
            Map.entry("use", 1001), Map.entry("place", 1001),
            Map.entry("debugInfo", 292), Map.entry("avatarManager", 295),
            Map.entry("chat", 84), Map.entry("command", 47),
            // 1000 + GLFW_MOUSE_BUTTON_MIDDLE：鼠标键在键位表里也用整数存
            Map.entry("hotbarCycle", 1002));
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
    /**
     * 强制使用 Unicode 字体：原版语言页上那个开关。开了之后拉丁字符也走 MC 自带的位图字库
     * （unifont），七段像素字体的字模不再参与 —— 这就是原版「Force Unicode Font」做的事。
     */
    private boolean forceUnicode;
    /** 世界画面：反转鼠标（原版「鼠标反转」）与灵敏度倍率（0..2，1 = 默认）。 */
    private boolean invertMouse;
    private double mouseSensitivity = 1.0;
    /** 破坏/放置的交互距离（格）。 */
    private double reach = 6.0;
    /** 客户端视频：遮挡 0关/1中心射线/2严格，粒子 0全部/1少量/2无。 */
    private int occlusionMode = 1;
    private double fov = 70.0;
    private int particleMode;
    private int entityDistancePercent = 100;
    private double brightness = 1.0;
    /** 全局界面亮度：连按钮和 GUI 一起压暗，和世界亮度分开。 */
    private double uiBrightness = 1.0;
    private boolean fullscreen;
    /** F3 调试信息总开关；坐标可以单独常显。 */
    private boolean debugInfoVisible = true;
    private boolean coordinateAlwaysVisible = true;
    private boolean avatarKeepSynced = true;
    /** 全屏动效（红色闪屏等）；默认关闭，可访问性里开。 */
    private boolean clientEffects = false;
    /** 纸娃娃动作音效；默认开启。 */
    private boolean paperDollSounds = true;
    /** 主界面白噪音（预留）。 */
    private boolean whiteNoise = false;
    private int whiteNoiseVolume = 80;
    private int chatKeepCount = 10;
    private int chatOpacity = 50;
    /** 焦点聊天/命令身份：0 MSC实例、1 Avatar、2 控制台、3 Focus。 */
    private int focusIdentity;
    private String minecraftDir = "";
    private String drawerApiUrl = "http://127.0.0.1:8765";
    private String launchJava = "";
    private int launchMemoryMb = 2048;
    private int launchPerformance = 0;
    private int launchWindow = 0;
    private int skinIndex;
    private boolean touchscreen;
    private boolean autoJump = true;
    /** 焦点客户端代理实体：给同一服务端的其他客户端看。 */
    private boolean avatarEnabled = false;
    /** Avatar 代理昵称前缀；实际玩家名是 前缀_焦点昵称。 */
    private String avatarName = "AVT";
    /** 登录方式：verify 正版验证 / offline 离线 / skin 常用皮肤站 / local 本机连接。 */
    private String loginMode = "offline";
    /** 离线昵称：在「登录选项」里点确定后固定下来。 */
    private String offlineName = "MSC";
    /** 资源包选择：路径用 ; 分隔。UI 包影响界面贴图，游戏包影响世界材质。 */
    private String uiPacks = "";
    private String gamePacks = "";
    /** 存储上限：-1 = 无限制，0 = 不保存本程序更改，其余是字节数。 */
    private long storageCap = -1;
    /** 各存储位置的覆盖值；键见 StorageScreen，没覆盖就走默认。 */
    private final Map<String, String> storagePaths = new LinkedHashMap<>();
    /** 键位：动作名 → GLFW 键码；默认值就是原版那一套。 */
    private final Map<String, Integer> keys = new LinkedHashMap<>();

    private GlobalSettings(Path file) {
        this.file = file;
        for (SoundVolume kind : SoundVolume.values()) {
            volumes.put(kind, kind.defaultValue);
        }
        keys.putAll(KEY_DEFAULTS);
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
        settings.forceUnicode = Boolean.parseBoolean(properties.getProperty("forceUnicode", "false"));
        settings.invertMouse = Boolean.parseBoolean(properties.getProperty("invertMouse", "false"));
        settings.mouseSensitivity = sensitivity(properties.getProperty("mouseSensitivity", "1.0"));
        settings.reach = reach(properties.getProperty("reach", "6.0"));
        settings.occlusionMode = integer(properties.getProperty("occlusionMode", "1"), 1, 0, 2);
        settings.fov = boundedDouble(properties.getProperty("fov", "70.0"), 70.0, 0.0, 200.0);
        settings.particleMode = integer(properties.getProperty("particleMode", "0"), 0, 0, 2);
        settings.entityDistancePercent = integer(
                properties.getProperty("entityDistancePercent", "100"), 100, 50, 500);
        settings.brightness = boundedDouble(properties.getProperty("brightness", "1.0"), 1.0,
                0.0, 1.0);
        settings.uiBrightness = boundedDouble(properties.getProperty("uiBrightness", "1.0"),
                1.0, 0.0, 1.0);
        settings.fullscreen = Boolean.parseBoolean(properties.getProperty("fullscreen", "false"));
        settings.debugInfoVisible = Boolean.parseBoolean(
                properties.getProperty("debugInfoVisible", "true"));
        settings.coordinateAlwaysVisible = Boolean.parseBoolean(
                properties.getProperty("coordinateAlwaysVisible", "true"));
        settings.avatarKeepSynced = Boolean.parseBoolean(
                properties.getProperty("avatarKeepSynced", "true"));
        settings.clientEffects = Boolean.parseBoolean(
                properties.getProperty("clientEffects", "false"));
        settings.paperDollSounds = Boolean.parseBoolean(
                properties.getProperty("paperDollSounds", "true"));
        settings.whiteNoise = Boolean.parseBoolean(
                properties.getProperty("whiteNoise", "false"));
        settings.whiteNoiseVolume = integer(properties.getProperty("whiteNoiseVolume", "80"),
                80, 0, 200);
        settings.chatKeepCount = integer(properties.getProperty("chatKeepCount", "10"),
                10, 0, 50);
        settings.chatOpacity = integer(properties.getProperty("chatOpacity", "50"),
                50, 0, 100);
        settings.focusIdentity = integer(properties.getProperty("focusIdentity", "0"),
                0, 0, 3);
        settings.minecraftDir = properties.getProperty("minecraftDir", "");
        settings.drawerApiUrl = properties.getProperty("drawerApiUrl",
                "http://127.0.0.1:8765");
        settings.launchJava = properties.getProperty("launchJava", "");
        settings.launchMemoryMb = integer(properties.getProperty("launchMemoryMb", "2048"),
                2048, 512, 16384);
        settings.launchPerformance = integer(properties.getProperty("launchPerformance", "0"),
                0, 0, 2);
        settings.launchWindow = integer(properties.getProperty("launchWindow", "0"),
                0, 0, 1);
        settings.skinIndex = integer(properties.getProperty("skinIndex", "0"), 0, 0, 2);
        settings.touchscreen = Boolean.parseBoolean(properties.getProperty("touchscreen", "false"));
        settings.autoJump = Boolean.parseBoolean(properties.getProperty("autoJump", "true"));
        settings.avatarEnabled = Boolean.parseBoolean(properties.getProperty("avatarEnabled", "false"));
        settings.avatarName = properties.getProperty("avatarName", "AVT");
        settings.loginMode = properties.getProperty("loginMode", "offline");
        settings.offlineName = properties.getProperty("offlineName", "MSC");
        settings.uiPacks = properties.getProperty("uiPacks", "");
        settings.gamePacks = properties.getProperty("gamePacks", "");
        settings.storageCap = parseLong(properties.getProperty("storageCap", "-1"), -1);
        for (String key : properties.stringPropertyNames()) {
            if (key.startsWith("storage.path.")) {
                settings.storagePaths.put(key.substring("storage.path.".length()),
                        properties.getProperty(key));
            }
        }
        for (String action : KEY_DEFAULTS.keySet()) {
            settings.keys.put(action,
                    readInt(properties.getProperty("key." + action), KEY_DEFAULTS.get(action)));
        }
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
        properties.setProperty("forceUnicode", Boolean.toString(forceUnicode));
        properties.setProperty("invertMouse", Boolean.toString(invertMouse));
        properties.setProperty("mouseSensitivity", Double.toString(mouseSensitivity));
        properties.setProperty("reach", Double.toString(reach));
        properties.setProperty("occlusionMode", Integer.toString(occlusionMode));
        properties.setProperty("fov", Double.toString(fov));
        properties.setProperty("particleMode", Integer.toString(particleMode));
        properties.setProperty("entityDistancePercent", Integer.toString(entityDistancePercent));
        properties.setProperty("brightness", Double.toString(brightness));
        properties.setProperty("uiBrightness", Double.toString(uiBrightness));
        properties.setProperty("fullscreen", Boolean.toString(fullscreen));
        properties.setProperty("debugInfoVisible", Boolean.toString(debugInfoVisible));
        properties.setProperty("coordinateAlwaysVisible", Boolean.toString(coordinateAlwaysVisible));
        properties.setProperty("avatarKeepSynced", Boolean.toString(avatarKeepSynced));
        properties.setProperty("clientEffects", Boolean.toString(clientEffects));
        properties.setProperty("paperDollSounds", Boolean.toString(paperDollSounds));
        properties.setProperty("whiteNoise", Boolean.toString(whiteNoise));
        properties.setProperty("whiteNoiseVolume", Integer.toString(whiteNoiseVolume));
        properties.setProperty("chatKeepCount", Integer.toString(chatKeepCount));
        properties.setProperty("chatOpacity", Integer.toString(chatOpacity));
        properties.setProperty("focusIdentity", Integer.toString(focusIdentity));
        properties.setProperty("minecraftDir", minecraftDir == null ? "" : minecraftDir);
        properties.setProperty("drawerApiUrl", drawerApiUrl == null ? "" : drawerApiUrl);
        properties.setProperty("launchJava", launchJava == null ? "" : launchJava);
        properties.setProperty("launchMemoryMb", Integer.toString(launchMemoryMb));
        properties.setProperty("launchPerformance", Integer.toString(launchPerformance));
        properties.setProperty("launchWindow", Integer.toString(launchWindow));
        properties.setProperty("skinIndex", Integer.toString(skinIndex));
        properties.setProperty("touchscreen", Boolean.toString(touchscreen));
        properties.setProperty("autoJump", Boolean.toString(autoJump));
        properties.setProperty("avatarEnabled", Boolean.toString(avatarEnabled));
        properties.setProperty("avatarName", avatarName);
        properties.setProperty("loginMode", loginMode);
        properties.setProperty("offlineName", offlineName);
        properties.setProperty("uiPacks", uiPacks);
        properties.setProperty("gamePacks", gamePacks);
        properties.setProperty("storageCap", Long.toString(storageCap));
        for (Map.Entry<String, String> entry : storagePaths.entrySet()) {
            properties.setProperty("storage.path." + entry.getKey(), entry.getValue());
        }
        for (Map.Entry<String, Integer> key : keys.entrySet()) {
            properties.setProperty("key." + key.getKey(), Integer.toString(key.getValue()));
        }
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

    /** 强制 Unicode 字体：界面每取一个字都现读，所以开关一按下一帧就换字形。 */
    public boolean forceUnicode() {
        return forceUnicode;
    }

    public void setForceUnicode(boolean value) {
        forceUnicode = value;
        save();
    }

    /** 世界画面查键位：动作名 forward/back/left/right/sneak/sprint。 */
    public int key(String action) {
        return keys.getOrDefault(action, KEY_DEFAULTS.getOrDefault(action, 0));
    }

    public int defaultKey(String action) {
        return KEY_DEFAULTS.getOrDefault(action, 0);
    }

    public void setKey(String action, int code) {
        keys.put(action, code);
        save();
    }

    public void resetKey(String action) {
        keys.put(action, defaultKey(action));
        save();
    }

    public void resetKeys() {
        keys.putAll(KEY_DEFAULTS);
        save();
    }

    public boolean invertMouse() {
        return invertMouse;
    }

    public void setInvertMouse(boolean value) {
        invertMouse = value;
        save();
    }

    public double mouseSensitivity() {
        return mouseSensitivity;
    }

    public void setMouseSensitivity(double value) {
        mouseSensitivity = Math.max(0.0, Math.min(2.0, value));
        save();
    }

    public double reach() {
        return reach;
    }

    public void setReach(double value) {
        reach = Math.max(1.0, Math.min(64.0, value));
        save();
    }

    public int occlusionMode() {
        return occlusionMode;
    }

    public void setOcclusionMode(int value) {
        occlusionMode = Math.max(0, Math.min(2, value));
        save();
    }

    public double fov() {
        return fov;
    }

    public void setFov(double value) {
        fov = Math.max(0.0, Math.min(200.0, value));
        save();
    }

    public int particleMode() {
        return particleMode;
    }

    public void setParticleMode(int value) {
        particleMode = Math.max(0, Math.min(2, value));
        save();
    }

    public int entityDistancePercent() {
        return entityDistancePercent;
    }

    public void setEntityDistancePercent(int value) {
        entityDistancePercent = Math.max(50, Math.min(500, value));
        save();
    }

    public double brightness() {
        return brightness;
    }

    public void setBrightness(double value) {
        brightness = Math.max(0.0, Math.min(1.0, value));
        save();
    }

    public double uiBrightness() {
        return uiBrightness;
    }

    public void setUiBrightness(double value) {
        uiBrightness = Math.max(0.0, Math.min(1.0, value));
        save();
    }

    public boolean fullscreen() {
        return fullscreen;
    }

    public void setFullscreen(boolean value) {
        fullscreen = value;
        save();
    }

    public boolean debugInfoVisible() {
        return debugInfoVisible;
    }

    public void setDebugInfoVisible(boolean value) {
        debugInfoVisible = value;
        save();
    }

    public boolean coordinateAlwaysVisible() {
        return coordinateAlwaysVisible;
    }

    public void setCoordinateAlwaysVisible(boolean value) {
        coordinateAlwaysVisible = value;
        save();
    }

    public boolean avatarKeepSynced() {
        return avatarKeepSynced;
    }

    public boolean clientEffects() {
        return clientEffects;
    }

    public boolean paperDollSounds() {
        return paperDollSounds;
    }

    public void setPaperDollSounds(boolean value) {
        paperDollSounds = value;
        save();
    }

    public boolean whiteNoise() {
        return whiteNoise;
    }

    public void setWhiteNoise(boolean value) {
        whiteNoise = value;
        save();
    }

    public int whiteNoiseVolume() {
        return whiteNoiseVolume;
    }

    public void setWhiteNoiseVolume(int value) {
        whiteNoiseVolume = Math.max(0, Math.min(200, value));
        save();
    }

    public int chatKeepCount() {
        return chatKeepCount;
    }

    public void setChatKeepCount(int value) {
        chatKeepCount = Math.max(0, Math.min(50, value));
        save();
    }

    public int chatOpacity() {
        return chatOpacity;
    }

    public void setChatOpacity(int value) {
        chatOpacity = Math.max(0, Math.min(100, value));
        save();
    }

    public int focusIdentity() {
        return focusIdentity;
    }

    public void setFocusIdentity(int value) {
        focusIdentity = Math.max(0, Math.min(3, value));
        save();
    }

    public String minecraftDir() {
        return minecraftDir == null ? "" : minecraftDir;
    }

    public void setMinecraftDir(String value) {
        minecraftDir = value == null ? "" : value;
        save();
    }

    public String drawerApiUrl() {
        return drawerApiUrl == null || drawerApiUrl.isBlank()
                ? "http://127.0.0.1:8765" : drawerApiUrl;
    }

    public void setDrawerApiUrl(String value) {
        drawerApiUrl = value == null ? "" : value;
        save();
    }

    public String launchJava() {
        return launchJava == null ? "" : launchJava;
    }

    public void setLaunchJava(String value) {
        launchJava = value == null ? "" : value;
        save();
    }

    public int launchMemoryMb() {
        return launchMemoryMb;
    }

    public void setLaunchMemoryMb(int value) {
        launchMemoryMb = Math.max(512, Math.min(16384, value));
        save();
    }

    public int launchPerformance() {
        return launchPerformance;
    }

    public void setLaunchPerformance(int value) {
        launchPerformance = Math.max(0, Math.min(2, value));
        save();
    }

    public int launchWindow() {
        return launchWindow;
    }

    public void setLaunchWindow(int value) {
        launchWindow = Math.max(0, Math.min(1, value));
        save();
    }

    public void setClientEffects(boolean value) {
        clientEffects = value;
        save();
    }

    public void setAvatarKeepSynced(boolean value) {
        avatarKeepSynced = value;
        save();
    }

    public int skinIndex() {
        return skinIndex;
    }

    public void setSkinIndex(int value) {
        skinIndex = Math.max(0, Math.min(2, value));
        save();
    }

    public boolean touchscreen() {
        return touchscreen;
    }

    public void setTouchscreen(boolean value) {
        touchscreen = value;
        save();
    }

    public boolean autoJump() {
        return autoJump;
    }

    public void setAutoJump(boolean value) {
        autoJump = value;
        save();
    }

    public boolean avatarEnabled() {
        return avatarEnabled;
    }

    public void setAvatarEnabled(boolean value) {
        avatarEnabled = value;
        save();
    }

    public String avatarName() {
        return avatarName == null || avatarName.isBlank() ? "AVT" : avatarName;
    }

    public void setAvatarName(String value) {
        avatarName = value == null || value.isBlank() ? "AVT" : value.trim();
        save();
    }

    public String loginMode() {
        return loginMode;
    }

    public void setLoginMode(String mode) {
        if ("verify".equals(mode) || "offline".equals(mode) || "skin".equals(mode)
                || "local".equals(mode) || "drawer".equals(mode)) {
            loginMode = mode;
            save();
        }
    }

    public String offlineName() {
        return offlineName;
    }

    public String uiPacks() {
        return uiPacks;
    }

    public void setUiPacks(String paths) {
        uiPacks = paths == null ? "" : paths;
        save();
    }

    public String gamePacks() {
        return gamePacks;
    }

    public void setGamePacks(String paths) {
        gamePacks = paths == null ? "" : paths;
        save();
    }

    public long storageCap() {
        return storageCap;
    }

    /** -1 = 无限制，0 = 不保存，其余是字节。 */
    public void setStorageCap(long bytes) {
        storageCap = bytes < 0 ? -1 : bytes;
        save();
    }

    /** exe/jar 所在目录：以后封成 exe 时，.msc 就在它旁边。 */
    public static Path exeDir() {
        String override = System.getProperty("msc.exe.dir");
        if (override != null && !override.isBlank()) {
            return Path.of(override).toAbsolutePath();
        }
        try {
            Path code = Path.of(GlobalSettings.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(code)) {
                return code.toAbsolutePath().getParent();
            }
        } catch (Exception ignored) {
            // 开发态（classes 目录）落到工作目录
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath();
    }

    /** 游戏侧数据的家：和 exe/jar 同级的 .msc。 */
    public static Path gameRoot() {
        return exeDir().resolve(".msc");
    }

    public Path storagePath(String key) {
        String override = storagePaths.get(key);
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return defaultStoragePath(key);
    }

    public Path defaultStoragePath(String key) {
        return switch (key) {
            case "settings" -> home();
            case "server" -> gameRoot().resolve("server");
            case "saves" -> gameRoot().resolve("saves");
            case "plugins" -> gameRoot().resolve("server").resolve("plugins");
            case "uiPacks" -> home().resolve("resourcepacks");
            case "gamePacks" -> gameRoot().resolve("game-resourcepacks");
            default -> gameRoot();
        };
    }

    public void setStoragePath(String key, Path path) {
        storagePaths.put(key, path.toAbsolutePath().normalize().toString());
        save();
    }

    public void resetStoragePath(String key) {
        storagePaths.remove(key);
        save();
    }

    /** 全部回默认，并把 .msc 与常用子目录建出来。 */
    public void resetStorage() {
        storagePaths.clear();
        storageCap = -1;
        save();
        try {
            Files.createDirectories(gameRoot().resolve("server").resolve("plugins"));
            Files.createDirectories(gameRoot().resolve("saves"));
            Files.createDirectories(gameRoot().resolve("game-resourcepacks"));
        } catch (Exception ignored) {
            // 建不出来时界面仍显示默认路径，开服/选包时会再报错
        }
    }

    /** 离线昵称：1..16 个字符，去首尾空白；不合规就不改。 */
    public boolean setOfflineName(String name) {
        if (name == null) {
            return false;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 16) {
            return false;
        }
        offlineName = trimmed;
        save();
        return true;
    }

    /** 灵敏度 0..2：手改成离谱值就回 1.0，别让世界画面转不动或转飞。 */
    private static double reach(String raw) {
        try {
            double value = Double.parseDouble(raw.trim());
            if (Double.isNaN(value)) {
                return 6.0;
            }
            return Math.max(1.0, Math.min(64.0, value));
        } catch (NumberFormatException | NullPointerException malformed) {
            return 6.0;
        }
    }

    private static double boundedDouble(String raw, double fallback, double min, double max) {
        try {
            double value = Double.parseDouble(raw.trim());
            return Double.isNaN(value) ? fallback : Math.max(min, Math.min(max, value));
        } catch (NumberFormatException | NullPointerException malformed) {
            return fallback;
        }
    }

    private static int integer(String raw, int fallback, int min, int max) {
        try {
            int value = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, value));
        } catch (NumberFormatException | NullPointerException malformed) {
            return fallback;
        }
    }

    private static double sensitivity(String raw) {
        try {
            double value = Double.parseDouble(raw.trim());
            if (Double.isNaN(value)) {
                return 1.0;
            }
            return Math.max(0.0, Math.min(2.0, value));
        } catch (NumberFormatException | NullPointerException malformed) {
            return 1.0;
        }
    }

    /** 键位被人手改成 "abc" 就回默认，不让世界画面拿到一个不存在的键。 */
    private static int readInt(String raw, int fallback) {
        try {
            return raw == null ? fallback : Integer.parseInt(raw.trim());
        } catch (NumberFormatException malformed) {
            return fallback;
        }
    }

    private static long parseLong(String raw, long fallback) {
        try {
            return raw == null ? fallback : Long.parseLong(raw.trim());
        } catch (NumberFormatException malformed) {
            return fallback;
        }
    }

    /** 音量最容易被人手改成 1.5 或 "abc"：跑区间就回默认，不让界面和音频线程拿到 NaN。 */
    private static double percent(String raw, double fallback) {        double parsed;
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
