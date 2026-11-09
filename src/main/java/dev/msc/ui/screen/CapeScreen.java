package dev.msc.ui.screen;

import java.awt.FileDialog;
import java.awt.Frame;
import java.nio.file.Files;
import java.nio.file.Path;

import dev.msc.auth.SkinFetcher;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.TextureLoader;
import dev.msc.ui.UiColors;

/** 客户端披风：选择 PNG、预览并装配到主界面纸娃娃。 */
public final class CapeScreen extends Screen {
    private Path chosenPath;
    private Sprite preview;
    private GuiButton chooseButton;
    private GuiButton equipButton;
    private GuiButton clearButton;
    private GuiButton backButton;

    @Override
    protected void init() {
        chooseButton = new GuiButton(width / 2 - 120, height - 62, 116,
                Lang.t("cape.choose"), this::choose);
        equipButton = new GuiButton(width / 2 + 4, height - 62, 116,
                Lang.t("cape.equip"), this::equip);
        clearButton = new GuiButton(width / 2 - 120, height - 36, 116,
                Lang.t("cape.clear"), this::clear);
        backButton = new GuiButton(width / 2 + 4, height - 36, 116,
                Lang.t("common.back"), () -> window.pop());
        byte[] current = SkinFetcher.clientCape();
        if (current != null) {
            try {
                preview = TextureLoader.fromPng(current).orElse(null);
            } catch (Exception ignored) {
                preview = null;
            }
        }
    }

    private void choose() {
        FileDialog dialog = new FileDialog((Frame) null, Lang.t("cape.choose"), FileDialog.LOAD);
        dialog.setFile("*.png");
        dialog.setVisible(true);
        String file = dialog.getFile();
        String dir = dialog.getDirectory();
        if (file == null || dir == null) {
            return;
        }
        try {
            chosenPath = new java.io.File(dir, file).toPath();
            preview = TextureLoader.fromPng(Files.readAllBytes(chosenPath)).orElse(null);
        } catch (Exception failure) {
            noticeWarn(Lang.t("cape.failed", failure.getMessage()));
        }
    }

    private void equip() {
        if (chosenPath == null) {
            noticeWarn(Lang.t("cape.none"));
            return;
        }
        try {
            SkinFetcher.setCape(Files.readAllBytes(chosenPath));
            notice(Lang.t("cape.equipped"));
        } catch (Exception failure) {
            noticeWarn(Lang.t("cape.failed", failure.getMessage()));
        }
    }

    private void clear() {
        SkinFetcher.clearCape();
        chosenPath = null;
        preview = null;
        notice(Lang.t("cape.cleared"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("cape.title"), width / 2, 10, 8, UiColors.WHITE, true);
        graphics.fill(8, 30, width - 16, height - 104, 0xC8000000);
        graphics.outline(8, 30, width - 16, height - 104, UiColors.EDGE);
        if (preview != null) {
            int maxW = width - 40;
            int maxH = height - 140;
            int drawW = Math.min(maxW, maxH * 2);
            int drawH = drawW / 2;
            graphics.sprite(preview, width / 2 - drawW / 2, 34 + (maxH - drawH) / 2,
                    drawW, drawH, 0, 0, preview.width(), preview.height());
        } else {
            graphics.textCentered(Lang.t("cape.empty"), width / 2, height / 2 - 20, 8,
                    UiColors.HINT, false);
        }
        chooseButton.render(graphics, mouseX, mouseY);
        equipButton.render(graphics, mouseX, mouseY);
        clearButton.render(graphics, mouseX, mouseY);
        backButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        return chooseButton.click(mouseX, mouseY) || equipButton.click(mouseX, mouseY)
                || clearButton.click(mouseX, mouseY) || backButton.click(mouseX, mouseY);
    }
}
