package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import dev.msc.auth.DrawerAccountStore;
import dev.msc.auth.SkinFetcher;
import dev.msc.bridge.RemoteConnection;
import dev.msc.protocol.MinecraftVersions;
import dev.msc.remote.RemotePing;
import dev.msc.remote.RemoteServerEntry;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.TextureLoader;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;

/** 房间管理：左列玩家与搜索，右侧详情和权限/封禁操作。 */
public final class RoomManagementScreen extends Screen {
    private record Player(String name, String uuid, String source, Sprite skin) {
    }

    private final RemoteConnection connection;
    private final boolean roomHost;
    private volatile List<Player> players = List.of();
    private final java.util.Map<String, byte[]> headBytes = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Sprite> headSprites = new java.util.concurrent.ConcurrentHashMap<>();
    private final ScrollArea scroll = new ScrollArea();
    private GuiTextField search;
    private GuiButton backButton;
    private GuiButton opButton;
    private GuiButton deopButton;
    private GuiButton friendButton;
    private GuiButton kickButton;
    private GuiButton banButton;
    private GuiButton ipBanButton;
    private GuiButton drawerBanButton;
    private int selected = -1;
    private int left;
    private int top;
    private int widthLeft;
    private int listHeight;

    public RoomManagementScreen(RemoteConnection connection, boolean roomHost) {
        this.connection = connection;
        this.roomHost = roomHost;
    }

    @Override
    protected void init() {
        search = new GuiTextField(8, 24, 245, "");
        backButton = new GuiButton(width - 8 - 80, height - 26, 80, Lang.t("common.back"),
                () -> window.pop());
        opButton = action("room.op", () -> command("op"));
        deopButton = action("room.deop", () -> command("deop"));
        friendButton = action("room.friend", () -> notice(Lang.t("room.pending")));
        kickButton = action("room.kick", () -> command("kick"));
        banButton = action("room.ban", () -> command("ban"));
        ipBanButton = action("room.ipban", () -> command("ban-ip"));
        drawerBanButton = action("room.drawerban", () -> notice(Lang.t("room.pending")));
        if (!roomHost) {
            for (GuiButton button : rightButtons()) {
                button.setEnabled(false);
            }
        }
        reload();
    }

    private GuiButton action(String key, Runnable action) {
        return new GuiButton(0, 0, 72, Lang.t(key), action);
    }

    private void reload() {
        if (connection == null) {
            players = List.of();
            return;
        }
        var drawer = DrawerAccountStore.current();
        String selfName = drawer != null ? drawer.displayName() : Lang.t("room.localPlayer");
        String selfUuid = drawer != null ? drawer.uuid() : "offline";
        Sprite skin = null;
        try {
            var assets = SkinFetcher.avatarAssets();
            if (assets != null) {
                skin = TextureLoader.fromPng(assets.skin()).orElse(null);
            }
            if (skin == null) {
                skin = UiTextures.texture("textures/entity/steve.png").orElse(null);
            }
        } catch (Exception ignored) {
            // 没有皮肤时只画空头
        }
        Sprite head = skin;
        List<Player> local = new ArrayList<>();
        local.add(new Player(selfName, selfUuid, connection.targetLine(), head));
        players = List.copyOf(local);
        fetchHeads(local);

        RemoteServerEntry entry = connection.entry();
        if (entry == null) {
            return;
        }
        Thread worker = new Thread(() -> {
            String before = connection.roomPayload();
            connection.requestRoomList();
            String payload = before;
            for (int i = 0; i < 12; i++) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                payload = connection.roomPayload();
                if (!payload.equals(before) && payload.contains("\"players\"")) {
                    break;
                }
            }
            if (payload.equals(before) || !payload.contains("\"players\"")) {
                return;
            }
            try {
                var root = com.google.gson.JsonParser.parseString(payload).getAsJsonObject();
                var array = root.getAsJsonArray("players");
                if (array == null) {
                    return;
                }
                List<Player> merged = new ArrayList<>();
                for (var element : array) {
                    var object = element.getAsJsonObject();
                    String name = object.get("name").getAsString();
                    String uuid = object.has("uuid") ? object.get("uuid").getAsString() : "unknown";
                    String source = object.has("address") ? object.get("address").getAsString()
                            : Lang.t("room.sampleSource");
                    merged.add(new Player(name, uuid, source,
                            name.equalsIgnoreCase(selfName) ? head : null));
                }
                if (!merged.isEmpty()) {
                    players = List.copyOf(merged);
                fetchHeads(merged);
                }
            } catch (Exception ignored) {
                // 插件未安装或回包不是玩家表，保留本机玩家
            }
        }, "MSC 房间玩家列表");
        worker.setDaemon(true);
        worker.start();
    }

    private void fetchHeads(List<Player> list) {
        for (Player player : list) {
            String uuid = player.uuid();
            if (uuid == null || uuid.isBlank() || "unknown".equals(uuid)
                    || player.skin() != null || headBytes.containsKey(uuid)
                    || headSprites.containsKey(uuid)) {
                continue;
            }
            Thread worker = new Thread(() -> {
                byte[] png = dev.msc.auth.DrawerApiClient.skinBytes(uuid);
                if (png != null) {
                    headBytes.put(uuid, png);
                }
            }, "MSC 玩家头像 " + uuid);
            worker.setDaemon(true);
            worker.start();
        }
    }

    private Sprite headFor(Player player) {
        if (player.skin() != null) {
            return player.skin();
        }
        Sprite cached = headSprites.get(player.uuid());
        if (cached != null) {
            return cached;
        }
        byte[] png = headBytes.remove(player.uuid());
        if (png == null) {
            return null;
        }
        Sprite loaded = TextureLoader.fromPng(png).orElse(null);
        if (loaded != null) {
            headSprites.put(player.uuid(), loaded);
        }
        return loaded;
    }

    private void command(String command) {
        if (connection == null || !connection.connected()) {
            noticeWarn(Lang.t("room.notConnected"));
            return;
        }
        if (selected < 0 || selected >= filtered().size()) {
            noticeWarn(Lang.t("room.selectFirst"));
            return;
        }
        Player player = filtered().get(selected);
        String result = connection.sendCommand(command + " " + player.name());
        notice(result);
    }

    private List<Player> filtered() {
        String query = search == null ? "" : search.value().trim().toLowerCase();
        if (query.isEmpty()) {
            return players;
        }
        return players.stream().filter(player -> player.name().toLowerCase().contains(query)
                || player.uuid().toLowerCase().contains(query)
                || player.source().toLowerCase().contains(query)).toList();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("room.title"), width / 2, 8, 8, UiColors.WHITE, true);
        left = 8;
        top = 24;
        widthLeft = Math.max(180, (width - 24) * 3 / 5);
        listHeight = height - 58;
        search.setBounds(left, top, widthLeft);
        search.render(graphics, seconds);
        scroll.layout(left, top + 20, widthLeft, listHeight - 20, 18);
        List<Player> visible = filtered();
        scroll.setRows(visible.size());
        graphics.fill(left, top + 20, widthLeft, listHeight - 20, 0xC8000000);
        graphics.outline(left, top, widthLeft, listHeight, UiColors.EDGE);
        int first = scroll.first();
        for (int i = 0; i < scroll.visibleRows() && first + i < visible.size(); i++) {
            int row = first + i;
            int y = top + 20 + i * 18;
            Player player = visible.get(row);
            if (row == selected) {
                graphics.fill(left + 1, y, widthLeft - 12, 17, UiColors.ROW_SELECTED);
            }
            Sprite head = headFor(player);
            if (head != null) {
                graphics.sprite(head, left + 3, y + 3, 12, 12, 8, 8, 8, 8);
            }
            graphics.text(graphics.fit(player.name() + "  " + player.uuid(),
                    widthLeft - 24), left + 19, y + 5,
                    row == selected ? UiColors.WHITE : UiColors.TEXT);
        }
        scroll.render(graphics, mouseX, mouseY);

        int right = left + widthLeft + 8;
        int rightWidth = width - right - 8;
        graphics.fill(right, top, rightWidth, listHeight, 0xC8000000);
        graphics.outline(right, top, rightWidth, listHeight, UiColors.EDGE);
        List<Player> shown = filtered();
        if (selected >= 0 && selected < shown.size()) {
            Player player = shown.get(selected);
            graphics.text(graphics.fit(player.name(), rightWidth - 8), right + 4, top + 6,
                    UiColors.WHITE);
            graphics.text(graphics.fit(player.uuid(), rightWidth - 8), right + 4, top + 18,
                    UiColors.DIM);
            graphics.text(graphics.fit(player.source(), rightWidth - 8), right + 4, top + 30,
                    UiColors.DIM);
            int bx = right + 4;
            int by = top + 48;
            layoutButton(opButton, bx, by);
            layoutButton(deopButton, bx + 76, by);
            layoutButton(friendButton, bx, by + 24);
            layoutButton(kickButton, bx + 76, by + 24);
            layoutButton(banButton, bx, by + 48);
            layoutButton(ipBanButton, bx + 76, by + 48);
            layoutButton(drawerBanButton, bx, by + 72);
            for (GuiButton button : rightButtons()) {
                button.render(graphics, mouseX, mouseY);
            }
            if (!roomHost) {
                graphics.text(Lang.t("room.hostOnly"), right + 4, top + 146,
                        UiColors.WARNING);
            }
        } else {
            graphics.textCentered(Lang.t("room.selectHint"), right + rightWidth / 2,
                    top + listHeight / 2 - 4, 8, UiColors.DIM, false);
        }
        backButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    private void layoutButton(GuiButton button, int x, int y) {
        button.setBounds(x, y, 72);
    }

    private List<GuiButton> rightButtons() {
        return List.of(opButton, deopButton, friendButton, kickButton, banButton, ipBanButton,
                drawerBanButton);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (search.click(mouseX, mouseY)) {
            return true;
        }
        if (scroll.press(mouseX, mouseY)) {
            return true;
        }
        if (mouseX >= left && mouseX < left + widthLeft && mouseY >= top + 20
                && mouseY < top + listHeight) {
            int row = scroll.first() + (mouseY - top - 20) / 18;
            if (row >= 0 && row < filtered().size()) {
                selected = row;
                return true;
            }
        }
        for (GuiButton candidate : rightButtons()) {
            if (candidate.click(mouseX, mouseY)) {
                return true;
            }
        }
        return backButton.click(mouseX, mouseY);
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
        return search.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        if (search.focused()) {
            search.charTyped(value);
            return true;
        }
        return false;
    }
}
