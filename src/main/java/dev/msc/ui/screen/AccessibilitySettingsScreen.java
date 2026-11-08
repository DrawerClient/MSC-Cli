package dev.msc.ui.screen;

import java.util.Locale;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiSlider;

/**
 * 可访问性设置（全局）：容易看晕的东西在这里关掉或调慢。
 *
 * 背景那圈天空盒一直在转，看久了不适的人需要一个能把它调慢、甚至停下的口子；
 * 原版把这类项放在「无障碍」页里，MSC 用「可访问性」这个名字，位置照原版放在客户端设置下面，
 * 不混进「视频设置」。
 * 这一页会一直长：以后加项就是 addPair 一行，栅格、滚动、暗板都由 SettingsPageScreen 给，
 * 排布和「选项」首页一样是两枚一行。
 * 滑条改的是全局设置里的一个数，主界面每帧读它，所以松手即生效，不用重开。
 */
public final class AccessibilitySettingsScreen extends SettingsPageScreen {
    private GuiSlider speedSlider;

    @Override
    protected void build() {
        GlobalSettings shared = GlobalSettings.shared();
        speedSlider = optionSlider(Lang.t("access.speed"),
                GlobalSettings.MIN_PANORAMA_SPEED, GlobalSettings.MAX_PANORAMA_SPEED,
                GlobalSettings.PANORAMA_SPEED_STEP, shared.panoramaSpeed(),
                AccessibilitySettingsScreen::speedText,
                value -> shared.setPanoramaSpeed(value)).setTooltip(Lang.t("access.tip.speed"));
        // 默认值只有这一处认得，按钮不读设置文件：滑到哪儿都回得来
        GuiButton resetButton = option(Lang.t("access.speed.reset"),
                () -> speedSlider.applyValue(GlobalSettings.DEFAULT_PANORAMA_SPEED))
                        .setTooltip(Lang.t("access.tip.reset"));
        addPair(speedSlider, resetButton);
        addHalf(toggle("access.effects.ui", shared.clientEffects(),
                () -> shared.setClientEffects(!shared.clientEffects())));
        addHalf(toggle("access.effects.sound", shared.paperDollSounds(),
                () -> shared.setPaperDollSounds(!shared.paperDollSounds())));
        addHalf(toggle("access.effects.whiteNoise", shared.whiteNoise(),
                () -> shared.setWhiteNoise(!shared.whiteNoise())));
        addHalf(toggle("access.effects.panorama", shared.panorama(),
                () -> shared.setPanorama(!shared.panorama())));
        GuiSlider keep = optionSlider(Lang.t("chat.keep"), 0, 50, 5, shared.chatKeepCount(),
                value -> Integer.toString((int) Math.round(value)),
                value -> shared.setChatKeepCount((int) Math.round(value)));
        keep.setTooltip(Lang.t("chat.tip.keep"));
        addHalf(keep);
        GuiSlider opacity = optionSlider(Lang.t("chat.opacity"), 0, 100, 1, shared.chatOpacity(),
                value -> Integer.toString((int) Math.round(value)),
                value -> shared.setChatOpacity((int) Math.round(value)));
        opacity.setTooltip(Lang.t("chat.tip.opacity"));
        addHalf(opacity);
    }

    private GuiButton toggle(String labelKey, boolean on, Runnable flip) {
        return option(Lang.t(labelKey, Lang.t(on ? "common.on" : "common.off")), () -> {
            flip.run();
            init();
        }).setTooltip(Lang.t(labelKey + ".tip"));
    }

    /** 转速的写法：一位小数，单位跟着语言走（中文「度/秒」，英文 °/s）。 */
    private static String speedText(double value) {
        return Lang.t("access.speed.value", String.format(Locale.ROOT, "%.1f", value));
    }

    @Override
    protected String title() {
        return Lang.t("access.title");
    }
}
