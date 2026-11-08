package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiSlider;

/** 聊天设置：保留行数与背景不透明度。 */
public final class ChatSettingsScreen extends SettingsPageScreen {
    @Override
    protected void build() {
        GlobalSettings shared = GlobalSettings.shared();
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

    @Override
    protected String title() {
        return Lang.t("chat.title");
    }
}
