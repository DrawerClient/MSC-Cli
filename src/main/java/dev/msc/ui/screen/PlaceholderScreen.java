package dev.msc.ui.screen;

import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 还没接线的入口占位：说清这个位置将来要做什么，也免得点了没反应像是坏了。 */
public final class PlaceholderScreen extends Screen {
    private static final int BAR_WIDTH = 182;
    /** 条高就是贴图原高：底槽和填充各是一条 182x5，拉高会把渐变摊开。 */
    private static final int BAR_HEIGHT = 5;

    private final String title;
    private final String note;
    private GuiButton doneButton;

    public PlaceholderScreen(String title, String note) {
        this.title = title;
        this.note = note;
    }

    @Override
    protected void init() {
        doneButton = new GuiButton(width / 2 - GuiButton.FULL_WIDTH / 2, height / 2 + 40,
                GuiButton.FULL_WIDTH, Lang.t("common.done"), () -> window.pop());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(title, width / 2, 16, 8, UiColors.WHITE, true);
        graphics.textCentered(graphics.fit(note, width - 16), width / 2, height / 2 - 24, 8, UiColors.HINT, false);
        // 这条未接真实耗时，先按样式预览走一圈，接上之后把 fraction 换成真值
        double fraction = (seconds % 6.0) / 6.0;
        int barX = width / 2 - BAR_WIDTH / 2;
        int barY = height / 2;
        graphics.progressBar(barX, barY, BAR_WIDTH, BAR_HEIGHT, fraction);
        graphics.textCentered(Lang.t("common.percent", Math.round(fraction * 100)),
                width / 2, barY + BAR_HEIGHT + 4, 8, UiColors.WHITE, true);
        doneButton.render(graphics, mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        return doneButton.click(mouseX, mouseY);
    }
}
