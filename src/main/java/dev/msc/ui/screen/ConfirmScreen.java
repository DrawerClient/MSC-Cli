package dev.msc.ui.screen;

import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/**
 * 危险动作前的确认页（现在只有「退出游戏」走它）。
 * 点 Esc 或「取消」都只是返回，动作必须在这页上明确点一次才发生。
 */
public final class ConfirmScreen extends Screen {
    private final String title;
    private final String body;
    private final String yesLabel;
    private final Runnable onYes;
    private GuiButton yesButton;
    private GuiButton noButton;

    public ConfirmScreen(String title, String body, String yesLabel, Runnable onYes) {
        this.title = title;
        this.body = body;
        this.yesLabel = yesLabel;
        this.onYes = onYes;
    }

    @Override
    protected void init() {
        // 两颗按钮铺在中间那块板上，宽度跟着板走：和设置页、列表页同一套栅格，换页不跳
        int half = (blockWidth() - 2) / 2;
        yesButton = new GuiButton(blockLeft(), height / 2 + 12, half, yesLabel, onYes);
        noButton = new GuiButton(blockLeft() + half + 2, height / 2 + 12, half,
                Lang.t("common.cancel"), () -> window.pop());
        notice(Lang.t("notice.confirm.esc"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(title, width / 2, 24, 8, UiColors.WHITE, true);
        graphics.fill(panelLeft(), height / 2 - 20, panelWidth(), 58, UiColors.PANEL);
        graphics.outline(panelLeft(), height / 2 - 20, panelWidth(), 58, UiColors.EDGE);
        // 确认页的字是拦人的警告，走 §c 红，不再是那片蓝
        graphics.textCentered(graphics.fit(body, panelWidth() - 8), width / 2, height / 2 - 14, 8,
                UiColors.WARNING, false);
        for (GuiButton button : List.of(yesButton, noButton)) {
            button.render(graphics, mouseX, mouseY);
        }
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        for (GuiButton candidate : List.of(yesButton, noButton)) {
            if (candidate.click(mouseX, mouseY)) {
                return true;
            }
        }
        return false;
    }
}
