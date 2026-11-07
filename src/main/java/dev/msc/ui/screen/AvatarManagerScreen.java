package dev.msc.ui.screen;

import dev.msc.i18n.Lang;
import dev.msc.server.ServerInstance;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;

/** 游戏内 Avatar 管理浮窗：和暂停一样压一层高透明黑，先离开焦点。 */
public final class AvatarManagerScreen extends Screen {
    private final Sprite backdrop;
    private final ServerInstance instance;
    private int panelX;
    private int panelY;
    private int panelWidth = 320;
    private int panelHeight = 150;

    public AvatarManagerScreen(Sprite backdrop, ServerInstance instance) {
        this.backdrop = backdrop;
        this.instance = instance;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(360, Math.max(260, width - 80));
        panelHeight = 150;
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        if (backdrop != null) {
            graphics.sprite(backdrop, 0, 0, width, height);
        }
        graphics.fill(0, 0, width, height, 0x77000000);
        graphics.fill(panelX, panelY, panelWidth, panelHeight, 0xCC101010);
        graphics.outline(panelX, panelY, panelWidth, panelHeight, 0xFF3A3A3A);
        UiTextures.texture("textures/gui/news.png").ifPresent(sprite -> graphics.sprite(sprite,
                panelX + 6, panelY + 5, sprite.width(), sprite.height()));
        graphics.textCentered(Lang.t("avatar.manager.title"), panelX + panelWidth / 2,
                panelY + 6, 8, UiColors.GOLD, true);

        if (instance == null || instance.avatarName().isBlank()) {
            graphics.textCentered(Lang.t("avatar.notDeployed"), panelX + panelWidth / 2,
                    panelY + 56, 8, UiColors.DIM, false);
            return;
        }
        int rowY = panelY + 30;
        boolean hover = mouseX >= panelX + 4 && mouseX < panelX + 22
                && mouseY >= rowY + 4 && mouseY < rowY + 22;
        UiTextures.texture("textures/gui/world_selection.png").ifPresent(sprite ->
                graphics.sprite(sprite, panelX + 6, rowY + 4, 16, 16, 0, hover ? 32 : 0,
                        32, 32));
        graphics.textShadow(instance.avatarName(), panelX + 28, rowY + 3, UiColors.WHITE);
        String detail = (instance.avatarAttached() ? Lang.t("avatar.attached")
                : Lang.t("avatar.detached")) + "  HP "
                + (instance.avatarHealth() < 0 ? "?" : instance.avatarHealth());
        graphics.text(detail, panelX + 28, rowY + 15, UiColors.DIM);

        if (instance.avatarAttached()) {
            graphics.text(Lang.t("avatar.hint"), panelX + 8, panelY + panelHeight - 20,
                    UiColors.DIM);
        }
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (instance == null || instance.avatarName().isBlank()) {
            return false;
        }
        int rowY = panelY + 30;
        if (mouseX >= panelX + 4 && mouseX < panelX + 22
                && mouseY >= rowY + 4 && mouseY < rowY + 22) {
            window.push(new AvatarConfigScreen(backdrop, instance));
            return true;
        }
        return false;
    }

    @Override
    public boolean onEscape() {
        window.pop();
        return true;
    }
}
