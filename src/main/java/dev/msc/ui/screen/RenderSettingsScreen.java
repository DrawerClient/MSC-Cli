package dev.msc.ui.screen;

import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;

/** MSC 专属渲染设置：目前开放物品模型挂载，其余入口先占位。 */
public final class RenderSettingsScreen extends SettingsPageScreen {
    @Override
    protected void build() {
        addPair(disabled("render.light"), disabled("render.entity"));
        addPair(disabled("render.block"),
                option(Lang.t("render.itemMount"), () -> window.push(new ItemMountScreen())));
        addPair(disabled("render.particle"), disabled("render.shadow"));
    }

    private GuiButton disabled(String key) {
        GuiButton button = option(Lang.t(key), null);
        button.setEnabled(false);
        return button;
    }

    @Override
    protected String title() {
        return Lang.t("render.title");
    }
}
