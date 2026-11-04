package dev.msc.ui.screen;

import dev.msc.config.SoundVolume;
import dev.msc.i18n.Lang;
import dev.msc.sound.Sounds;

/**
 * 从「选项 - 音乐和声音...」进来的那一页：只摆现在真出声的三条。
 *
 * 摆法照图 —— 全局主音量整行铺满，下面两枚并列（主界面背景音乐 | 按键音量）。
 * 三条都是 {@link SoundVolume} 里的同一个值，和「客户端设置 - 音乐设置」那套全类目互为子集，
 * 不会各存一份。
 *
 * 实际响度是主音量乘类目音量：主音量拉到 0 时下面两条再多也不响，
 * 这是音频线程每段现读设置的结果，滑完下一段就变，不用重开程序。
 */
public final class MenuMusicSettingsScreen extends SettingsPageScreen {
    @Override
    protected void build() {
        addFullVolume(Lang.t("music.master"), SoundVolume.MASTER)
                .setTooltip(Lang.t("music.tip.master"));
        addPair(volumeSlider(Lang.t("music.menu"), SoundVolume.MUSIC)
                        .setTooltip(Lang.t("music.tip.menu")),
                volumeSlider(Lang.t("music.ui"), SoundVolume.UI)
                        .setTooltip(Lang.t("music.tip.ui")));
        notice(Sounds.shared().describe());
        for (String problem : Sounds.shared().problems()) {
            notice(problem);
        }
    }

    /** 页名跟着入口走：这一页是「选项」上的「音乐和声音」。 */
    @Override
    protected String title() {
        return Lang.t("settings.sound.title");
    }
}
