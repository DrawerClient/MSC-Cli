package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.server.ServerInstance;
import dev.msc.server.ServerProfile;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 单人游戏 / 选择世界：原版那一页的骨架，世界条目来自本机焦点服务端配置。 */
public final class WorldSelectScreen extends Screen {
    private static final int ROW_HEIGHT = 36;
    private static final int LIST_TOP = 56;

    private final ServerProfile.Store store;
    private final ServerInstance server;
    private final List<ServerProfile> all = new ArrayList<>();
    private final List<ServerProfile> visible = new ArrayList<>();
    private GuiTextField search;
    private GuiButton joinButton;
    private GuiButton createButton;
    private GuiButton editButton;
    private GuiButton deleteButton;
    private GuiButton rebuildButton;
    private GuiButton backButton;
    private int selected = -1;

    public WorldSelectScreen(ServerProfile.Store store, ServerInstance server) {
        this.store = store;
        this.server = server;
    }

    @Override
    protected void init() {
        search = new GuiTextField(width / 2 - 100, 28, 200, "");
        search.setValue("");
        int half = (width - 16 - 2) / 2;
        int left = 8;
        joinButton = new GuiButton(left, height - 52, half, Lang.t("worldselect.join"),
                this::join);
        createButton = new GuiButton(left + half + 2, height - 52, half,
                Lang.t("worldselect.create"), this::create);
        int quarter = (width - 16 - 6) / 4;
        int row = height - 28;
        editButton = new GuiButton(left, row, quarter, Lang.t("worldselect.edit"), this::edit);
        deleteButton = new GuiButton(left + quarter + 2, row, quarter,
                Lang.t("worldselect.delete"), this::delete);
        rebuildButton = new GuiButton(left + (quarter + 2) * 2, row, quarter,
                Lang.t("worldselect.rebuild"), this::rebuild);
        backButton = new GuiButton(left + (quarter + 2) * 3, row, quarter,
                Lang.t("worldselect.back"), () -> window.pop());
        reload();
    }

    @Override
    public void onResume() {
        reload();
    }

    private void reload() {
        all.clear();
        if (store != null) {
            try {
                all.addAll(store.load());
            } catch (RuntimeException unreadable) {
                noticeWarn(unreadable.getMessage());
            }
        }
        filter();
    }

    private void filter() {
        String needle = search == null ? "" : search.value().trim().toLowerCase();
        visible.clear();
        for (ServerProfile profile : all) {
            if (needle.isEmpty() || profile.name().toLowerCase().contains(needle)) {
                visible.add(profile);
            }
        }
        if (selected >= visible.size()) {
            selected = visible.isEmpty() ? -1 : visible.size() - 1;
        }
        if (selected < 0 && !visible.isEmpty()) {
            selected = 0;
        }
        boolean chosen = selected >= 0 && selected < visible.size();
        joinButton.setEnabled(chosen);
        editButton.setEnabled(chosen);
        deleteButton.setEnabled(chosen);
        rebuildButton.setEnabled(chosen);
    }

    private void join() {
        if (selected < 0 || selected >= visible.size()) {
            return;
        }
        ServerProfile profile = visible.get(selected);
        notice(Lang.t("worldselect.starting", profile.name()));
        server.start(profile);
        window.push(new FocusRunScreen(server));
    }

    private void create() {
        if (store == null) {
            noticeWarn(Lang.t("menu.configdir.note"));
            return;
        }
        window.push(new ServerEditScreen(store, null));
    }

    private void edit() {
        if (store == null || selected < 0 || selected >= visible.size()) {
            return;
        }
        window.push(new ServerEditScreen(store, visible.get(selected)));
    }

    private void delete() {
        if (store == null || selected < 0 || selected >= visible.size()) {
            return;
        }
        ServerProfile victim = visible.get(selected);
        window.push(ConfirmScreen.danger(() -> {
            store.delete(victim);
            selected = -1;
            reload();
            notice(Lang.t("worldselect.deleted", victim.name()));
        }));
    }

    private void rebuild() {
        noticeWarn(Lang.t("worldselect.rebuild.notWired"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("worldselect.title"), width / 2, 8, 8, UiColors.WHITE, true);
        search.render(graphics, seconds);

        int panelBottom = height - 64;
        graphics.fill(8, LIST_TOP - 2, width - 16, panelBottom - LIST_TOP + 4, UiColors.PANEL);
        graphics.outline(8, LIST_TOP - 2, width - 16, panelBottom - LIST_TOP + 4, UiColors.EDGE);
        filter();

        if (visible.isEmpty()) {
            graphics.textCentered(Lang.t("worldselect.empty"), width / 2, LIST_TOP + 16, 8,
                    UiColors.DIM, false);
        } else {
            int rowY = LIST_TOP + 2;
            for (int index = 0; index < visible.size(); index++) {
                if (rowY + ROW_HEIGHT > panelBottom) {
                    break;
                }
                ServerProfile profile = visible.get(index);
                boolean chosen = index == selected;
                if (chosen) {
                    graphics.fill(10, rowY, width - 20, ROW_HEIGHT - 2, 0xFF3A3A3A);
                    graphics.outline(10, rowY, width - 20, ROW_HEIGHT - 2, 0xFFFFFFFF);
                }
                // 32x32 世界缩略图占位；以后接真正存档截图
                graphics.fill(16, rowY + 2, 32, 32, 0xFF6C9A54);
                graphics.outline(16, rowY + 2, 32, 32, 0xFF202020);
                graphics.textShadow(profile.name(), 54, rowY + 2, UiColors.WHITE);
                graphics.text(Lang.t("worldselect.detail", profile.version(),
                        profile.gameMode(), profile.port()), 54, rowY + 14, UiColors.DIM);
                graphics.text("ID " + profile.id(), 54, rowY + 24, UiColors.DIM);
                rowY += ROW_HEIGHT;
            }
        }

        joinButton.render(graphics, mouseX, mouseY);
        createButton.render(graphics, mouseX, mouseY);
        editButton.render(graphics, mouseX, mouseY);
        deleteButton.render(graphics, mouseX, mouseY);
        rebuildButton.render(graphics, mouseX, mouseY);
        backButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (search.mouseClicked(mouseX, mouseY)) {
            return true;
        }
        if (joinButton.click(mouseX, mouseY) || createButton.click(mouseX, mouseY)
                || editButton.click(mouseX, mouseY) || deleteButton.click(mouseX, mouseY)
                || rebuildButton.click(mouseX, mouseY) || backButton.click(mouseX, mouseY)) {
            return true;
        }
        if (mouseX >= 10 && mouseX < width - 10 && mouseY >= LIST_TOP + 2) {
            int index = (mouseY - LIST_TOP - 2) / ROW_HEIGHT;
            if (index >= 0 && index < visible.size()) {
                selected = index;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key) {
        return search.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        search.charTyped(value);
        return search.focused();
    }
}
