package dev.msc.ui.screen;

import java.awt.FileDialog;
import java.awt.Frame;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import dev.msc.auth.Account;
import dev.msc.auth.SkinFetcher;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.PaperDollRenderer;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.TextureLoader;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;

/** 客户端披风：左侧披风列表，右侧穿戴披风的纸娃娃预览。 */
public final class CapeScreen extends Screen {
    private record Cape(String label, Path path, byte[] data) {
    }

    private static final Path CAPE_DIR = Path.of(System.getProperty("msc.home",
            System.getProperty("user.home") + "/.msc"), "capes");

    private final List<Cape> capes = new ArrayList<>();
    private final ScrollArea scroll = new ScrollArea();
    private int selected = -1;
    private Sprite capeSprite;
    private Sprite skinSprite;
    private GuiButton chooseButton;
    private GuiButton equipButton;
    private GuiButton clearButton;
    private GuiButton backButton;
    private int listLeft;
    private int listTop;
    private int listWidth;
    private int listHeight;
    private float previewYaw = 25f;
    private boolean draggingPreview;
    private int lastMouseX;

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
        scan();
        loadSkin();
    }

    private void scan() {
        capes.clear();
        byte[] active = SkinFetcher.clientCape();
        if (active != null) {
            capes.add(new Cape(Lang.t("cape.current"), null, active));
        }
        try {
            Files.createDirectories(CAPE_DIR);
            try (var stream = Files.list(CAPE_DIR)) {
                for (Path path : stream.filter(p -> p.toString().endsWith(".png")).sorted().toList()) {
                    try {
                        capes.add(new Cape(path.getFileName().toString().replace(".png", ""),
                                path, Files.readAllBytes(path)));
                    } catch (Exception ignored) {
                        // 跳过坏图
                    }
                }
            }
        } catch (Exception ignored) {
            // 列表为空
        }
        selected = capes.isEmpty() ? -1 : 0;
        loadSelected();
    }

    private void loadSkin() {
        try {
            byte[] skin = SkinFetcher.avatarAssets() == null ? null
                    : SkinFetcher.avatarAssets().skin();
            if (skin == null && Account.current() != null) {
                var cached = SkinFetcher.loadCached(Account.current().uuid());
                skin = cached == null ? null : cached.skin();
            }
            if (skin != null) {
                skinSprite = TextureLoader.fromPng(skin).orElse(null);
            }
            if (skinSprite == null) {
                skinSprite = UiTextures.texture("textures/entity/steve.png").orElse(null);
            }
        } catch (Exception ignored) {
            skinSprite = UiTextures.texture("textures/entity/steve.png").orElse(null);
        }
    }

    private void loadSelected() {
        capeSprite = null;
        if (selected < 0 || selected >= capes.size()) {
            return;
        }
        try {
            capeSprite = TextureLoader.fromPng(capes.get(selected).data()).orElse(null);
        } catch (Exception ignored) {
            capeSprite = null;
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
            byte[] data = Files.readAllBytes(new java.io.File(dir, file).toPath());
            Files.createDirectories(CAPE_DIR);
            String safe = file.replaceAll("[^A-Za-z0-9._-]", "_");
            if (!safe.toLowerCase().endsWith(".png")) safe += ".png";
            Path target = CAPE_DIR.resolve(System.currentTimeMillis() + "_" + safe);
            Files.write(target, data);
            scan();
            selected = capes.size() - 1;
            loadSelected();
        } catch (Exception failure) {
            noticeWarn(Lang.t("cape.failed", failure.getMessage()));
        }
    }

    private void equip() {
        if (selected < 0 || selected >= capes.size()) {
            noticeWarn(Lang.t("cape.none"));
            return;
        }
        String error = dev.msc.auth.DrawerAccountStore.equipCape(capes.get(selected).data());
        if (error.isEmpty()) {
            notice(Lang.t("cape.equipped"));
        } else {
            noticeWarn(error);
        }
    }

    private void clear() {
        SkinFetcher.clearCape();
        scan();
        notice(Lang.t("cape.cleared"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("cape.title"), width / 2, 8, 8, UiColors.WHITE, true);

        int leftWidth = Math.max(180, (width - 24) * 2 / 3);
        listLeft = 8;
        listTop = 24;
        listWidth = leftWidth;
        listHeight = height - 112;
        scroll.layout(listLeft, listTop, listWidth, listHeight, 16);
        scroll.setRows(capes.size());
        graphics.fill(listLeft, listTop, listWidth, listHeight, 0xC8000000);
        graphics.outline(listLeft - 1, listTop - 1, listWidth + 2, listHeight + 2, UiColors.EDGE);
        int first = scroll.first();
        for (int i = 0; i < scroll.visibleRows() && first + i < capes.size(); i++) {
            int row = first + i;
            int y = listTop + i * 16;
            if (row == selected) {
                graphics.fill(listLeft + 2, y, listWidth - 14, 15, UiColors.ROW_SELECTED);
            }
            graphics.text(graphics.fit(capes.get(row).label(), listWidth - 20), listLeft + 6,
                    y + 4, row == selected ? UiColors.WHITE : UiColors.TEXT);
        }
        scroll.render(graphics, mouseX, mouseY);

        int rightLeft = listLeft + listWidth + 8;
        int rightWidth = width - rightLeft - 8;
        graphics.fill(rightLeft, listTop, rightWidth, listHeight, 0xC8000000);
        graphics.outline(rightLeft - 1, listTop - 1, rightWidth + 2, listHeight + 2, UiColors.EDGE);
        if (skinSprite != null) {
            int previewHeight = listHeight - 8;
            int lift = Math.round(previewHeight * 0.75f) - Math.round(previewHeight * 0.23f);
            PaperDollRenderer.render(rightLeft + 2, listTop + 4 - lift, rightWidth - 4,
                    previewHeight, skinSprite, capeSprite, false, previewYaw, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f,
                    0f, 2.5f, false, 0f, false, 1, 1f, null, 0f,
                    0f, 0f, 0f, 0f, width, height);
        }

        chooseButton.render(graphics, mouseX, mouseY);
        equipButton.render(graphics, mouseX, mouseY);
        clearButton.render(graphics, mouseX, mouseY);
        backButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (scroll.press(mouseX, mouseY)) {
            return true;
        }
        int rightLeft = listLeft + listWidth + 8;
        if (mouseX >= rightLeft && mouseX < width - 8
                && mouseY >= listTop && mouseY < listTop + listHeight) {
            draggingPreview = true;
            lastMouseX = mouseX;
            return true;
        }
        if (mouseX >= listLeft && mouseX < listLeft + listWidth
                && mouseY >= listTop && mouseY < listTop + listHeight) {
            int row = scroll.first() + (mouseY - listTop) / 16;
            if (row >= 0 && row < capes.size()) {
                selected = row;
                loadSelected();
                return true;
            }
        }
        return chooseButton.click(mouseX, mouseY) || equipButton.click(mouseX, mouseY)
                || clearButton.click(mouseX, mouseY) || backButton.click(mouseX, mouseY);
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        scroll.drag(mouseY);
        if (draggingPreview) {
            previewYaw += (mouseX - lastMouseX) * 0.8f;
            lastMouseX = mouseX;
        }
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        scroll.release();
        draggingPreview = false;
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        scroll.scroll(amount);
        return true;
    }
}
