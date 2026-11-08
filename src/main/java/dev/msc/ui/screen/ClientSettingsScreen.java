package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;

/**
 * 客户端设置（原来「资源包」那一格）：只管这个客户端自己的偏好，和服务端条目、Paper 配置无关。
 *
 * 图 1 上没有「可访问性」这一行，但它确实是客户端侧的设置，所以放在这一面 ——
 * 和「音乐设置」并列一行，将来界面、材质包这些也往这里加。
 *
 * 这里的「音乐设置」开出去是 {@link SoundSettingsScreen} 那套全类目音量：
 * 页名跟着入口走，内容归内容，别按类名找页面。
 */
public final class ClientSettingsScreen extends SettingsPageScreen {
    private GuiButton tooltipButton;

    @Override
    protected void build() {
        addButton(Lang.t("client.onlineLogin"), () -> window.push(new LoginOptionsScreen()));
        addButton(Lang.t("client.resourcePacks"), () -> window.push(new ResourcePacksScreen(true)));
        addPair(option(Lang.t("client.music"), () -> window.push(new SoundSettingsScreen()))
                        .setTooltip(Lang.t("client.tip.music")),
                option(Lang.t("client.accessibility"), () -> window.push(new AccessibilitySettingsScreen()))
                        .setTooltip(Lang.t("client.tip.accessibility")));
        tooltipButton = option("-", () -> {
            GlobalSettings shared = GlobalSettings.shared();
            shared.setTooltips(!shared.tooltips());
        });
        addPair(option(Lang.t("client.controls"), () -> window.push(new ControlsScreen()))
                        .setTooltip(Lang.t("client.tip.controls")),
                tooltipButton.setTooltip(Lang.t("client.tip.tooltips")));
        addHalf(option(Lang.t("client.video"), () -> window.push(new ClientVideoSettingsScreen()))
                .setTooltip(Lang.t("client.tip.video")));
        addHalf(option(Lang.t("settings.clientEffects"),
                () -> window.push(new AccessibilitySettingsScreen()))
                .setTooltip(Lang.t("settings.tip.clientEffects")));
    }

    @Override
    protected void sync() {
        tooltipButton.setLabel(Lang.t("client.tooltips", Lang.t(GlobalSettings.shared().tooltips()
                ? "common.on" : "common.off")));
    }

    @Override
    protected String title() {
        return Lang.t("client.title");
    }
}
