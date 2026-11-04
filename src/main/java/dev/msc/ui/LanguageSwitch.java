package dev.msc.ui;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;

/**
 * 切语言这一件事只写一遍：主界面那个语言按钮和「设置」里的语言行走的是同一条路。
 *
 * 界面拿到结果后要做两件事：把 notice 喊出来，以及（真的换了才）按新语言重排自己 ——
 * 按钮上的字是 init() 时取的，不重排就会留着一屏旧语言。
 */
public final class LanguageSwitch {
    /** @param notice 左下角要喊的那句提示（照旧保持简洁英文）
     *  @param changed 语言真的变了没有；没变就别白重排一次界面 */
    public record Result(String notice, boolean changed) {
    }

    public static Result cycle() {
        GlobalSettings shared = GlobalSettings.shared();
        if (Lang.available().size() < 2) {
            // 只带了一种语言的词条时不假装能切：说清加一门语言要做的事，而不是点了没反应
            return new Result(Lang.t("notice.settings.langonly"), false);
        }
        String wanted = Lang.nextLocale(shared.language());
        boolean changed = shared.setLanguage(wanted);
        return new Result(Lang.t(changed ? "notice.settings.lang" : "notice.settings.langmissing", wanted),
                changed);
    }

    private LanguageSwitch() {
    }
}
