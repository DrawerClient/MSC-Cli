package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.config.SoundVolume;
import dev.msc.i18n.Lang;
import dev.msc.sound.Sounds;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiSlider;

/**
 * 全套类目音量（从「客户端设置 - 音乐设置...」进来）：类目和摆法都照原版那一页 ——
 * 主音量整行铺满，往下两枚并列一行，「声音/语音」只占左半格，「显示字幕」单枚居中。
 *
 * 滑条读写的是 {@link GlobalSettings} 里那份按类目存的音量，所以从「选项 - 音乐和声音」
 * 进来看到的数一定和这里一样，改哪边都一样（主音量乘类目音量才是实际响度）。
 *
 * 现在真出声的只有三类：主音量、音乐（主界面背景）、按键音量。其余类目先把值存住，
 * 等游戏内音频接上就直接生效 —— 这一条写在各自滑条的 tips 上，不装作全都响了。
 */
public final class SoundSettingsScreen extends SettingsPageScreen {
    private GuiButton subtitlesButton;

    @Override
    protected void build() {
        String waiting = Lang.t("sound.tip.waiting");
        addFullVolume(Lang.t("sound.master"), SoundVolume.MASTER).setTooltip(Lang.t("sound.tip.master"));
        addPair(volumeSlider(Lang.t("sound.music"), SoundVolume.MUSIC)
                        .setTooltip(Lang.t("sound.tip.music")),
                waitingSlider(Lang.t("sound.jukebox"), SoundVolume.JUKEBOX, waiting));
        addPair(waitingSlider(Lang.t("sound.weather"), SoundVolume.WEATHER, waiting),
                waitingSlider(Lang.t("sound.block"), SoundVolume.BLOCK, waiting));
        addPair(waitingSlider(Lang.t("sound.hostile"), SoundVolume.HOSTILE, waiting),
                waitingSlider(Lang.t("sound.peaceful"), SoundVolume.PEACEFUL, waiting));
        addPair(waitingSlider(Lang.t("sound.player"), SoundVolume.PLAYER, waiting),
                waitingSlider(Lang.t("sound.ambient"), SoundVolume.AMBIENT, waiting));
        addHalf(waitingSlider(Lang.t("sound.voice"), SoundVolume.VOICE, waiting));
        GlobalSettings shared = GlobalSettings.shared();
        addSlider(Lang.t("sound.whiteNoiseVolume"), 0, 200, 1, shared.whiteNoiseVolume(),
                value -> Integer.toString((int) Math.round(value)),
                value -> shared.setWhiteNoiseVolume((int) Math.round(value)))
                .setTooltip(Lang.t("sound.tip.whiteNoiseVolume"));
        subtitlesButton = addButtonCentered("-", () -> shared.setSubtitles(!shared.subtitles()))
                .setTooltip(Lang.t("sound.tip.subtitles"));
        notice(Sounds.shared().describe());
    }

    /** 还没接线的类目：值照样存，tips 上照实说它现在不响。 */
    private GuiSlider waitingSlider(String label, SoundVolume kind, String tooltip) {
        return volumeSlider(label, kind).setTooltip(tooltip);
    }

    @Override
    protected void sync() {
        subtitlesButton.setLabel(Lang.t("sound.subtitles",
                Lang.t(GlobalSettings.shared().subtitles() ? "common.on" : "common.off")));
    }

    /** 页名跟着入口走：这一页是「客户端设置」上的「音乐设置」。 */
    @Override
    protected String title() {
        return Lang.t("client.music.title");
    }
}
