package dev.msc.ui.screen;

import dev.msc.i18n.Lang;
import dev.msc.remote.RemoteServerEntry;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/**
 * 直接连接：和「添加服务器」同一套表单，但没有名称栏，底部按钮是「加入」。
 * 只维护一个固定槽位 {@code direct.properties}，改地址就是覆盖当前直接连接。
 */
public final class DirectConnectScreen extends Screen {
    private static final int FORM_WIDTH = 176;
    private static final int ROW_PITCH = 31;
    private static final int TOP_SHIFT = 10;

    private final RemoteServerEntry.Store store;
    private final RemoteServerEntry existing;
    private final Runnable afterJoin;
    private GuiTextField address;
    private GuiTextField port;
    private GuiButton joinButton;
    private GuiButton cancelButton;

    public DirectConnectScreen(RemoteServerEntry.Store store, Runnable afterJoin) {
        this.store = store;
        this.existing = store.loadDirect();
        this.afterJoin = afterJoin;
    }

    @Override
    protected void init() {
        int left = width / 2 - FORM_WIDTH / 2;
        int top = (height - (2 * ROW_PITCH + GuiButton.HEIGHT)) / 2 - TOP_SHIFT;
        address = new GuiTextField(left, top, FORM_WIDTH,
                existing == null ? "" : existing.host())
                .rejectsFullWidth().setTooltip(Lang.t("direct.tip.address"));
        port = new GuiTextField(left, top + ROW_PITCH, FORM_WIDTH,
                Integer.toString(existing == null ? RemoteServerEntry.DEFAULT_PORT : existing.port()))
                .onlyDigits().setTooltip(Lang.t("direct.tip.port"));
        int half = (FORM_WIDTH - 2) / 2;
        joinButton = new GuiButton(left, top + ROW_PITCH * 2, half, Lang.t("direct.join"),
                this::join);
        cancelButton = new GuiButton(left + half + 2, top + ROW_PITCH * 2, half,
                Lang.t("common.cancel"), () -> window.pop());
    }

    private void join() {
        String host = address.value().trim();
        if (host.isBlank()) {
            noticeWarn(Lang.t("direct.nohost"));
            return;
        }
        int portNumber;
        try {
            portNumber = Integer.parseInt(port.value().trim());
        } catch (NumberFormatException malformed) {
            noticeWarn(Lang.t("direct.badport"));
            return;
        }
        RemoteServerEntry entry = new RemoteServerEntry(Lang.t("direct.title"), host, portNumber);
        entry.setId("direct");
        store.save(entry);
        window.pop();
        if (afterJoin != null) {
            afterJoin.run();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("direct.title"), width / 2, 16, 8, UiColors.WHITE, true);
        int left = width / 2 - FORM_WIDTH / 2;
        graphics.textShadow(Lang.t("direct.address"), left, address.y() - 11, UiColors.WHITE);
        graphics.textShadow(Lang.t("direct.port"), left, port.y() - 11, UiColors.WHITE);
        address.render(graphics, mouseX, mouseY);
        port.render(graphics, mouseX, mouseY);
        joinButton.render(graphics, mouseX, mouseY);
        cancelButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (address.mouseClicked(mouseX, mouseY) || port.mouseClicked(mouseX, mouseY)) {
            return true;
        }
        return joinButton.click(mouseX, mouseY) || cancelButton.click(mouseX, mouseY);
    }

    @Override
    public boolean keyPressed(int key) {
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER
                || key == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER) {
            join();
            return true;
        }
        return address.keyPressed(key) || port.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        address.charTyped(value);
        port.charTyped(value);
        return true;
    }
}
