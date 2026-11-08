package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.UiColors;

/**
 * 服务端的全局设置（全局 ≠ 某台服务端）：这里只管**新建条目时的默认值**，
 * 外加一句必须让人看见的规则 —— EULA 由谁勾。
 *
 * 已有条目不被默认值改动：每台服务端的在线验证 / 强制签名聊天存在自己的条目里。
 * 运行目录、-javaagent 这些读数不在这一页重复摆：运行台那一面每帧都在报，
 * 所以这一页连服务端实例都不需要拿。
 */
public final class SecuritySettingsScreen extends SettingsPageScreen {
    private GuiButton onlineButton;
    private GuiButton secureButton;
    private GuiButton focusIdentityButton;

    @Override
    protected void build() {
        GlobalSettings shared = GlobalSettings.shared();
        onlineButton = option("-", () -> shared.setDefaultOnlineMode(!shared.defaultOnlineMode()))
                .setTooltip(Lang.t("security.tip.online"));
        secureButton = option("-",
                () -> shared.setDefaultEnforceSecureProfile(!shared.defaultEnforceSecureProfile()))
                .setTooltip(Lang.t("security.tip.secure"));
        addPair(onlineButton, secureButton);
        focusIdentityButton = option("-", () -> {
            shared.setFocusIdentity((shared.focusIdentity() + 1) % 4);
            sync();
        }).setTooltip(Lang.t("security.tip.focusIdentity"));
        addHalf(focusIdentityButton);
        // 「不代勾」是这一页最要紧的一句，用 §c 标出来：它是拦程序自己的规则，不是补充说明
        addLabel(Lang.t("security.eula.never"), UiColors.WARNING).center();
        notice(Lang.t("notice.security.defaults"));
    }

    @Override
    protected void sync() {
        GlobalSettings shared = GlobalSettings.shared();
        onlineButton.setLabel(Lang.t("security.online",
                Lang.t(shared.defaultOnlineMode() ? "common.on" : "common.off")));
        secureButton.setLabel(Lang.t("security.secure",
                Lang.t(shared.defaultEnforceSecureProfile() ? "common.on" : "common.off")));
        focusIdentityButton.setLabel(Lang.t("security.focusIdentity",
                Lang.t("security.focusIdentity." + shared.focusIdentity())));
    }

    @Override
    protected String title() {
        return Lang.t("security.title");
    }
}
