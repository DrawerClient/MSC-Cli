package dev.msc.ui.screen;

import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.net.URI;

import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 原版风格的打开外部链接确认页：打开 / 复制 / 取消。 */
public final class LinkConfirmScreen extends Screen {
    private final String url;
    private GuiButton openButton;
    private GuiButton copyButton;
    private GuiButton cancelButton;

    public LinkConfirmScreen(String url) {
        this.url = url;
    }

    @Override
    protected void init() {
        int gap = 4;
        int bw = Math.min(150, (width - 24 - gap * 2) / 3);
        int total = bw * 3 + gap * 2;
        int left = width / 2 - total / 2;
        int y = height / 2 + 28;
        openButton = new GuiButton(left, y, bw, Lang.t("link.open"), this::open);
        copyButton = new GuiButton(left + bw + gap, y, bw, Lang.t("link.copy"), this::copy);
        cancelButton = new GuiButton(left + (bw + gap) * 2, y, bw, Lang.t("common.cancel"),
                () -> window.pop());
    }

    private void open() {
        try {
            Desktop.getDesktop().browse(URI.create(url));
        } catch (Throwable ignored) {
            // 打不开浏览器就只关闭确认页；链接仍可复制
        }
        window.pop();
    }

    private void copy() {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(url), null);
        } catch (Throwable ignored) {
            // 剪贴板不可用时保持页面
        }
        window.pop();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("link.confirm"), width / 2, height / 2 - 68, 8,
                UiColors.WHITE, true);
        graphics.textCentered(graphics.fit(url, width - 40), width / 2, height / 2 - 48, 8,
                UiColors.WHITE, true);
        openButton.render(graphics, mouseX, mouseY);
        copyButton.render(graphics, mouseX, mouseY);
        cancelButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        for (GuiButton candidate : new GuiButton[]{openButton, copyButton, cancelButton}) {
            if (candidate.click(mouseX, mouseY)) {
                return true;
            }
        }
        return false;
    }
}
