package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 原版客户端启动控制台：日志、启动进度与返回。 */
public final class ClientConsoleScreen extends Screen {
    private final String version;
    private final Process process;
    private final Deque<String> log;
    private final int percent;
    private final String step;
    private GuiButton backButton;

    public ClientConsoleScreen(String version, Process process, Deque<String> log,
                               int percent, String step) {
        this.version = version;
        this.process = process;
        this.log = log;
        this.percent = percent;
        this.step = step;
    }

    @Override
    protected void init() {
        backButton = new GuiButton(width / 2 - 50, height - 28, 100,
                Lang.t("common.back"), () -> window.pop());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        String title = Lang.t("clientconsole.title",
                version == null || version.isBlank() ? Lang.t("clientconsole.none") : version);
        graphics.textCentered(title, width / 2, 6, 8, UiColors.WHITE, true);
        boolean alive = process != null && process.isAlive();
        graphics.textCentered(Lang.t("clientconsole.state",
                alive ? Lang.t("clientconsole.running") : Lang.t("clientconsole.stopped"),
                percent + "/100"), width / 2, 20, 8,
                alive ? UiColors.GREEN : UiColors.WARNING, false);
        if (step != null && !step.isBlank()) {
            graphics.textCentered(graphics.fit(step, width - 24), width / 2, 30, 8,
                    UiColors.HINT, false);
        }
        int top = 42;
        int bottom = height - 36;
        graphics.fill(6, top, width - 12, bottom - top, UiColors.LOG_PANEL);
        graphics.outline(6, top, width - 12, bottom - top, UiColors.EDGE);
        List<String> lines = new ArrayList<>(log == null ? List.of() : log);
        int row = top + 3;
        int first = Math.max(0, lines.size() - Math.max(1, (bottom - top - 6) / 9));
        for (int i = first; i < lines.size(); i++) {
            graphics.text(graphics.fit(lines.get(i), width - 20), 10, row, UiColors.LOG_TEXT);
            row += 9;
        }
        backButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        return backButton.click(mouseX, mouseY);
    }
}
