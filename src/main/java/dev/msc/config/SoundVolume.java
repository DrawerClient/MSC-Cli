package dev.msc.config;

/**
 * 音量类目：一项一个 0..1 的比例，落盘成 `settings.properties` 里的一行。
 *
 * 名字照原版「音乐和声音」那一页的类目（主音量 / 音乐 / 唱片机-音符盒 / 天气 / 方块 /
 * 敌对生物 / 友好生物 / 玩家 / 环境 / 声音-语音），再加 MSC 自己要用的 `UI`（按键音量）。
 * 顺序就是界面上从上往下、从左往右排的次序，加一类目只用在这里加一行。
 */
public enum SoundVolume {
    MASTER("master", 1.0),
    MUSIC("music", 1.0),
    JUKEBOX("jukebox", 1.0),
    WEATHER("weather", 1.0),
    BLOCK("block", 1.0),
    HOSTILE("hostile", 1.0),
    PEACEFUL("peaceful", 1.0),
    PLAYER("player", 1.0),
    AMBIENT("ambient", 1.0),
    VOICE("voice", 1.0),
    /** 按钮与界面的音 —— 原版这一类叫「唱片机/音符盒」，MSC 里是按键声。 */
    UI("ui", 1.0);

    /** 落盘用的键名后缀：`volume.master`、`volume.ui` …… 开文件一眼能对上类目。 */
    public final String key;
    public final double defaultValue;

    SoundVolume(String key, double defaultValue) {
        this.key = key;
        this.defaultValue = defaultValue;
    }

    public String fileKey() {
        return "volume." + key;
    }
}
