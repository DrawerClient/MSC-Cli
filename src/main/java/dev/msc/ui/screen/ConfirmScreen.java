package dev.msc.ui.screen;

import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/**
 * 危险动作前的确认页：退出游戏、导表开服走这一页，回不去的删除与重置走 {@link #danger} 那一版。
 * 点 Esc 或「取消」都只是返回，动作必须在这页上明确点一次才发生。
 */
public final class ConfirmScreen extends Screen {
    private final String title;
    private final String body;
    private final String yesLabel;
    private final Runnable onYes;
    /** 红标题 + 「取消在左、继续在右」：删除和重置那一类回不去的操作都长这样，一眼分得清。 */
    private final boolean danger;
    private GuiButton yesButton;
    private GuiButton noButton;

    /**
     * 无法回退的删除 / 重置都用这一版：标题红「警告!」，正文红「此操作不可逆，是否继续?」，
     * 底下并排「取消」「继续」。动作在弹窗关掉之后才执行，浮条接着由发起那一页说结果。
     */
    public static ConfirmScreen danger(Runnable onContinue) {
        return new ConfirmScreen(Lang.t("danger.title"), Lang.t("danger.body"),
                Lang.t("common.continue"), onContinue, true);
    }

    public ConfirmScreen(String title, String body, String yesLabel, Runnable onYes) {
        this(title, body, yesLabel, onYes, false);
    }

    private ConfirmScreen(String title, String body, String yesLabel, Runnable onYes, boolean danger) {
        this.title = title;
        this.body = body;
        this.yesLabel = yesLabel;
        this.onYes = onYes;
        this.danger = danger;
    }

    @Override
    protected void init() {
        // 两颗按钮铺在中间那块板上，宽度跟着板走：和设置页、列表页同一套栅格，换页不跳
        int half = (blockWidth() - 2) / 2;
        int yesX = danger ? blockLeft() + half + 2 : blockLeft();
        int noX = danger ? blockLeft() : blockLeft() + half + 2;
        yesButton = new GuiButton(yesX, height / 2 + 12, half, yesLabel, this::continuePressed);
        noButton = new GuiButton(noX, height / 2 + 12, half, Lang.t("common.cancel"), () -> window.pop());
        notice(Lang.t(danger ? "notice.danger.esc" : "notice.confirm.esc"));
    }

    /** 「继续」先收掉这一页再动手：动作里常有 reload / init，落在已经不在栈顶的页上才不重复刷新。 */
    private void continuePressed() {
        window.pop();
        onYes.run();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        int titleColor = danger ? UiColors.GOLD : UiColors.WHITE;
        int titleWidth = graphics.textWidth(title);
        int titleX = width / 2 - titleWidth / 2;
        graphics.textShadow(title, titleX, 24, titleColor);
        if (danger) {
            // 一像素偏移叠一次，模拟粗体；下方再加黄色下划线
            graphics.text(title, titleX + 1, 24, titleColor);
            graphics.fill(titleX, 35, titleWidth, 1, UiColors.GOLD);
        }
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
