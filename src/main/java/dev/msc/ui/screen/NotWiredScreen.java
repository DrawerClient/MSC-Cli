package dev.msc.ui.screen;

import dev.msc.i18n.Lang;
import dev.msc.ui.UiColors;

/**
 * 图上有、MSC 还没接的入口：进去把「这里将来做什么」说清，比摆一个点了没反应的按钮好。
 *
 * 参数存的是词条 key 不是取好的文字 —— 换语言后重排（init 会重跑 build）才拿得到新语言的的字。
 */
public final class NotWiredScreen extends SettingsPageScreen {
    private final String titleKey;
    private final String noteKey;
    private final String remarkKey;

    public NotWiredScreen(String titleKey, String noteKey, String remarkKey) {
        this.titleKey = titleKey;
        this.noteKey = noteKey;
        this.remarkKey = remarkKey;
    }

    @Override
    protected void build() {
        addLabel(Lang.t(noteKey), UiColors.HINT).center();
        notice(Lang.t(remarkKey));
    }

    @Override
    protected String title() {
        return Lang.t(titleKey);
    }
}
