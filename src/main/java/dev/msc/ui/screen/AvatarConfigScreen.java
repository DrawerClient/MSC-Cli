package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.server.ServerInstance;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.UiColors;

/** Avatar 配置：和 Avatar 管理同一个黑框，左上角三角返回。 */
public final class AvatarConfigScreen extends Screen {
    private final Sprite backdrop;
    private final ServerInstance instance;
    private int panelX;
    private int panelY;
    private int panelWidth = 320;
    private int panelHeight = 150;

    public AvatarConfigScreen(Sprite backdrop, ServerInstance instance) {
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

        boolean backHover = mouseX >= panelX + 4 && mouseX < panelX + 22
                && mouseY >= panelY + 4 && mouseY < panelY + 22;
        graphics.textCentered("<", panelX + 13, panelY + 7, 8,
                backHover ? UiColors.GOLD : UiColors.WHITE, true);
        String name = instance == null ? "" : instance.avatarName();
        graphics.textCentered(Lang.t("avatar.config.title") + "- " + name,
                panelX + panelWidth / 2, panelY + 6, 8, UiColors.GOLD, true);

        int rowY = panelY + 40;
        drawRow(graphics, mouseX, mouseY, rowY, Lang.t("avatar.syncNow"), "", () -> {
        });
        rowY += 24;
        drawRow(graphics, mouseX, mouseY, rowY, Lang.t("avatar.keepSync"),
                Lang.t(GlobalSettings.shared().avatarKeepSynced() ? "common.on" : "common.off"),
                () -> {
                });
    }

    private void drawRow(GuiGraphics graphics, int mouseX, int mouseY, int y,
                         String label, String value, Runnable unused) {
        boolean hover = mouseY >= y && mouseY < y + 16;
        graphics.textShadow(label, panelX + 10, y + 4,
                hover ? UiColors.GOLD : UiColors.WHITE);
        if (!value.isBlank()) {
            graphics.text(value, panelX + panelWidth - 10 - graphics.textWidth(value), y + 4,
                    hover ? UiColors.GOLD : UiColors.DIM);
        }
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (mouseX >= panelX + 4 && mouseX < panelX + 22
                && mouseY >= panelY + 4 && mouseY < panelY + 22) {
            window.pop();
            return true;
        }
        int first = panelY + 40;
        if (mouseY >= first && mouseY < first + 16) {
            if (instance != null) {
                instance.syncAvatarNow();
                notice(Lang.t("avatar.syncSent"));
            }
            return true;
        }
        int second = first + 24;
        if (mouseY >= second && mouseY < second + 16) {
            GlobalSettings settings = GlobalSettings.shared();
            settings.setAvatarKeepSynced(!settings.avatarKeepSynced());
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
