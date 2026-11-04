package dev.msc.ui.screen;

import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.ui.UiColors;

/**
 * 按键绑定（全局）。改键还没接线，所以这一页先把**当前真生效**的键照实列出来，
 * 而不是摆一排点开没反应的假下拉框。
 */
public final class KeysSettingsScreen extends SettingsPageScreen {
    @Override
    protected void build() {
        for (String key : List.of("keys.esc", "keys.tab", "keys.enter", "keys.mouse", "keys.wheel")) {
            addLabel(Lang.t(key), UiColors.TEXT).center();
        }
        notice(Lang.t("notice.keys.hardcoded"));
    }

    @Override
    protected String title() {
        return Lang.t("keys.title");
    }
}
