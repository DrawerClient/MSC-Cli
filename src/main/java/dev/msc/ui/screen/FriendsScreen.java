package dev.msc.ui.screen;

import dev.msc.auth.Account;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 好友列表：登录后入口；目前只显示当前会话，好友系统随多人客户端再接。 */
public final class FriendsScreen extends Screen {
    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("friends.title"), width / 2, 12, 8, UiColors.WHITE, true);
        graphics.fill(width / 2 - 160, 40, 320, 180, UiColors.PANEL);
        graphics.outline(width / 2 - 160, 40, 320, 180, UiColors.EDGE);
        String name = Account.current() == null ? Lang.t("friends.none") : Account.current().name();
        graphics.textCentered(Lang.t("friends.self", name), width / 2, 58, 8, UiColors.WHITE,
                true);
        graphics.textCentered(Lang.t("friends.empty"), width / 2, 86, 8, UiColors.DIM, false);
        GuiButton done = new GuiButton(width / 2 - 100, height - 50, 200,
                Lang.t("common.done"), () -> window.pop());
        done.render(graphics, mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (mouseX >= width / 2 - 100 && mouseX < width / 2 + 100 && mouseY >= height - 50
                && mouseY < height - 30) {
            window.pop();
            return true;
        }
        return false;
    }
}
