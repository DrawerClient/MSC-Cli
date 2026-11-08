package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 皮肤选择：三张内置皮肤轮播；自定义皮肤模型以后再接。 */
public final class SkinScreen extends Screen {
    private static final String[] ICONS = {
            "textures/gui/skin_customization.png",
            "textures/gui/skin.png",
            "textures/gui/skin_capes.png"
    };

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("skin.title"), width / 2, 12, 8, UiColors.WHITE, true);
        String icon = ICONS[GlobalSettings.shared().skinIndex()];
        var sprite = dev.msc.ui.UiTextures.texture(icon);
        if (sprite.isPresent()) {
            graphics.sprite(sprite.get(), width / 2 - 32, 40, 64, 64);
        }
        int y = 124;
        for (int index = 0; index < ICONS.length; index++) {
            int x = width / 2 - 150 + index * 102;
            final int chosen = index;
            GuiButton button = new GuiButton(x, y, 96, Lang.t("skin.option." + index), () -> {
                activate(chosen);
            });
            button.render(graphics, mouseX, mouseY);
        }
        GuiButton done = new GuiButton(width / 2 - 100, height - 50, 200, Lang.t("common.done"),
                () -> window.pop());
        done.render(graphics, mouseX, mouseY);
    }

    private void activate(int index) {
        if (index == 0) {
            try {
                java.awt.Desktop.getDesktop().browse(java.net.URI.create(
                        "https://www.minecraft.net/msaprofile/mygames/editskin"));
            } catch (Throwable unavailable) {
                noticeWarn(Lang.t("skin.page.failed"));
            }
            return;
        }
        if (index == 1) {
            window.push(new NetworkSkinScreen());
            return;
        }
        GlobalSettings.shared().setSkinIndex(index);
        init();
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        int y = 124;
        for (int index = 0; index < ICONS.length; index++) {
            int x = width / 2 - 150 + index * 102;
            if (mouseX >= x && mouseX < x + 96 && mouseY >= y && mouseY < y + 20) {
                activate(index);
                return true;
            }
        }
        if (mouseX >= width / 2 - 100 && mouseX < width / 2 + 100 && mouseY >= height - 50
                && mouseY < height - 30) {
            window.pop();
            return true;
        }
        return false;
    }
}
