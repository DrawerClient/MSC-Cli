package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;

/**
 * 全局设置首页（主界面按钮上叫「选项...」）：入口列表，八项两两并列四行，项名一律照原版带省略号
 * —— 每一项都还要再进一页，不带省略号就会让人以为点完就生效了。
 *
 * 和「服务端设置」是两件事，界面也分开：那一面改的是某台服务端自己的 server.properties，
 * 这一面改的是客户端进程。「可访问性」不在原版这一页上，挪进了「客户端设置...」。
 *
 * 每一项干什么原先写在页头一行灰字里，现在贴在对应入口上，指上去才浮出来。
 */
public final class SettingsScreen extends SettingsPageScreen {
    @Override
    protected void build() {
        addPair(option(Lang.t("settings.resourcePacks"), () -> window.push(new ResourcePacksScreen(false)))
                        .setTooltip(Lang.t("settings.tip.resourcePacks")),
                option(Lang.t("settings.storage"), () -> window.push(new StorageScreen()))
                        .setTooltip(Lang.t("settings.tip.storage")));
        addPair(option(Lang.t("settings.skin"),
                        () -> window.push(new NotWiredScreen("skin.title", "skin.note", "notice.notwired.skin")))
                        .setTooltip(Lang.t("skin.note")),
                option(Lang.t("settings.sound"), () -> window.push(new MenuMusicSettingsScreen()))
                        .setTooltip(Lang.t("settings.tip.sound")));
        addPair(option(Lang.t("settings.video"), () -> window.push(new VideoSettingsScreen()))
                        .setTooltip(Lang.t("settings.tip.video")),
                option(Lang.t("settings.controls"), () -> window.push(new ControlsScreen()))
                        .setTooltip(Lang.t("settings.tip.controls")));
        // 语言按钮上的字看不出当前是哪一种，所以把读数挂在它的 tips 上：这一页唯一看不出状态的项就是它
        addPair(option(Lang.t("settings.language"), () -> window.push(new LanguageScreen()))
                        .setTooltip(Lang.t("settings.language.now",
                                Lang.displayName(GlobalSettings.shared().language()))),
                option(Lang.t("settings.chat"),
                        () -> window.push(new NotWiredScreen("chat.title", "chat.note", "notice.notwired.chat")))
                        .setTooltip(Lang.t("chat.note")));
        addPair(option(Lang.t("settings.client"), () -> window.push(new ClientSettingsScreen()))
                        .setTooltip(Lang.t("settings.tip.client")),
                option(Lang.t("settings.security"), () -> window.push(new SecuritySettingsScreen()))
                        .setTooltip(Lang.t("settings.tip.security")));
        notice(Lang.t("notice.settings.file", GlobalSettings.shared().file()));
    }

    @Override
    protected String title() {
        return Lang.t("settings.title");
    }
}
