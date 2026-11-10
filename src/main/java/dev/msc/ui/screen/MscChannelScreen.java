package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import dev.msc.auth.DrawerAccountStore;
import dev.msc.auth.DrawerApiClient;
import dev.msc.bridge.RemoteSessions;
import dev.msc.i18n.Lang;
import dev.msc.remote.RemoteServerEntry;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** MSC 通道：用 Drawer 账号创建/发现临时房间，并直接连接房主。 */
public final class MscChannelScreen extends Screen {
    private final ScrollArea scroll = new ScrollArea();
    private volatile List<DrawerApiClient.Room> rooms = List.of();
    private volatile String status = "";
    private GuiTextField codeField;
    private GuiTextField createName;
    private GuiTextField createAddress;
    private GuiButton joinButton;
    private GuiButton refreshButton;
    private GuiButton createButton;
    private GuiButton backButton;
    private GuiButton loginButton;
    private int selected = -1;
    private int listLeft;
    private int listTop;
    private int listWidth;
    private int listHeight;

    @Override
    protected void init() {
        int margin = 8;
        int action = 80;
        int gap = 4;
        int row1 = 128;
        int row2 = 152;
        int refreshX = width - margin - action;
        int joinX = refreshX - gap - action;
        codeField = new GuiTextField(72, row1, Math.max(60, joinX - gap - 72), "");
        joinButton = new GuiButton(joinX, row1, action, Lang.t("channel.join"), this::join);
        refreshButton = new GuiButton(refreshX, row1, action, Lang.t("channel.refresh"),
                this::refresh);
        int createX = width - margin - action;
        int nameX = 72;
        int nameW = 88;
        int addressX = nameX + nameW + gap;
        createName = new GuiTextField(nameX, row2, nameW, "");
        createAddress = new GuiTextField(addressX, row2,
                Math.max(60, createX - gap - addressX), "");
        createButton = new GuiButton(createX, row2, action, Lang.t("channel.create"),
                this::create);
        backButton = new GuiButton(width - 8 - 80, height - 28, 80, Lang.t("common.back"),
                () -> window.pop());
        loginButton = new GuiButton(width / 2 - 70, height / 2 - 10, 140,
                Lang.t("channel.login"), () -> window.push(new LoginOptionsScreen()));
        if (DrawerAccountStore.current() != null) {
            refresh();
        }
    }

    private void refresh() {
        Thread worker = new Thread(() -> {
            try {
                rooms = DrawerApiClient.rooms();
                status = "";
            } catch (Exception failure) {
                status = Lang.t("channel.offline", failure.getMessage());
            }
        }, "MSC 通道房间列表");
        worker.setDaemon(true);
        worker.start();
    }

    private void join() {
        String code = codeField.value().trim().toUpperCase();
        if (code.isEmpty()) {
            status = Lang.t("channel.needCode");
            return;
        }
        try {
            DrawerApiClient.Room room = DrawerApiClient.room(code);
            if (room == null) {
                status = Lang.t("channel.notFound");
                return;
            }
            int colon = room.address().lastIndexOf(':');
            if (colon < 0) {
                status = Lang.t("channel.badAddress");
                return;
            }
            String host = room.address().substring(0, colon);
            int port = Integer.parseInt(room.address().substring(colon + 1));
            var drawer = DrawerAccountStore.current();
            RemoteServerEntry entry = new RemoteServerEntry(room.name(), host, port);
            RemoteSessions sessions = RemoteSessions.shared();
            boolean isHost = drawer != null && drawer.uuid().equals(room.hostId());
            if (drawer != null) {
                String joinError = DrawerApiClient.joinRoom(DrawerAccountStore.token(), code);
                if (!joinError.isEmpty()) {
                    status = Lang.t("channel.failed", joinError);
                    return;
                }
            }
            sessions.connection().setRoomCode(code);
            window.push(new RemoteTelemetryScreen(sessions, isHost));
            status = sessions.connect(entry, null,
                    drawer == null ? "MSC" : drawer.displayName());
        } catch (Exception failure) {
            status = Lang.t("channel.failed", failure.getMessage());
        }
    }

    private void create() {
        var drawer = DrawerAccountStore.current();
        if (drawer == null) {
            status = Lang.t("channel.needLogin");
            return;
        }
        String code = DrawerApiClient.createRoom(DrawerAccountStore.token(),
                createName.value().trim(), createAddress.value().trim(), "", 120);
        if (code.length() == 6) {
            codeField.setValue(code);
            status = Lang.t("channel.created", code);
            refresh();
        } else {
            status = code;
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("channel.title"), width / 2, 8, 8, UiColors.WHITE, true);
        if (DrawerAccountStore.current() == null) {
            graphics.textCentered(Lang.t("channel.loginHint"), width / 2, height / 2 - 40,
                    8, UiColors.HINT, false);
            loginButton.render(graphics, mouseX, mouseY);
            backButton.render(graphics, mouseX, mouseY);
            return;
        }
        graphics.text(Lang.t("channel.account", DrawerAccountStore.current().displayName()),
                8, 20, UiColors.GREEN);

        listLeft = 8;
        listTop = 30;
        listWidth = width - 16;
        listHeight = 90;
        scroll.layout(listLeft, listTop, listWidth, listHeight, 14);
        scroll.setRows(rooms.size());
        graphics.fill(listLeft, listTop, listWidth, listHeight, 0xC8000000);
        graphics.outline(listLeft, listTop, listWidth, listHeight, UiColors.EDGE);
        int first = scroll.first();
        for (int i = 0; i < scroll.visibleRows() && first + i < rooms.size(); i++) {
            int row = first + i;
            int y = listTop + i * 14;
            if (row == selected) {
                graphics.fill(listLeft + 1, y, listWidth - 12, 13, UiColors.ROW_SELECTED);
            }
            var room = rooms.get(row);
            String text = room.code() + "  " + room.name() + "  " + room.address();
            graphics.text(graphics.fit(text, listWidth - 16), listLeft + 5, y + 3,
                    row == selected ? UiColors.WHITE : UiColors.TEXT);
        }
        scroll.render(graphics, mouseX, mouseY);

        graphics.text(Lang.t("channel.code"), 8, 133, UiColors.TEXT);
        codeField.render(graphics, seconds);
        joinButton.render(graphics, mouseX, mouseY);
        refreshButton.render(graphics, mouseX, mouseY);
        graphics.text(Lang.t("channel.createName"), 8, 157, UiColors.TEXT);
        createName.render(graphics, seconds);
        createAddress.render(graphics, seconds);
        createButton.render(graphics, mouseX, mouseY);
        if (!status.isEmpty()) {
            graphics.textCentered(graphics.fit(status, width - 16), width / 2, 180, 8,
                    UiColors.HINT, false);
        }
        graphics.textCentered(Lang.t("channel.createHint"), width / 2, 192, 8,
                UiColors.DIM, false);
        backButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (DrawerAccountStore.current() == null) {
            return loginButton.click(mouseX, mouseY) || backButton.click(mouseX, mouseY);
        }
        if (scroll.press(mouseX, mouseY)) {
            return true;
        }
        if (mouseX >= listLeft && mouseX < listLeft + listWidth
                && mouseY >= listTop && mouseY < listTop + listHeight) {
            int row = scroll.first() + (mouseY - listTop) / 14;
            if (row >= 0 && row < rooms.size()) {
                selected = row;
                codeField.setValue(rooms.get(row).code());
                return true;
            }
        }
        if (codeField.click(mouseX, mouseY) || createName.click(mouseX, mouseY)
                || createAddress.click(mouseX, mouseY)) {
            return true;
        }
        return joinButton.click(mouseX, mouseY) || refreshButton.click(mouseX, mouseY)
                || createButton.click(mouseX, mouseY) || backButton.click(mouseX, mouseY);
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        scroll.drag(mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        scroll.release();
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        scroll.scroll(amount);
        return true;
    }

    @Override
    public boolean keyPressed(int key) {
        return codeField.keyPressed(key) || createName.keyPressed(key)
                || createAddress.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        if (codeField.focused()) {
            codeField.charTyped(value);
            return true;
        }
        if (createName.focused()) {
            createName.charTyped(value);
            return true;
        }
        if (createAddress.focused()) {
            createAddress.charTyped(value);
            return true;
        }
        return false;
    }
}
