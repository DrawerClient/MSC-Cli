package dev.msc.ui.screen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.server.ServerInstance;
import dev.msc.server.ServerProfile;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 单人游戏 / 选择世界：显示存档目录，布局按原版收在窗口中间 3/5。 */
public final class WorldSelectScreen extends Screen {
    private static final int ROW_HEIGHT = 40;
    private static final int LIST_TOP = 56;
    private static final DateTimeFormatter DATE = DateTimeFormatter
            .ofPattern("yyyy/MM/dd HH:mm").withZone(ZoneId.systemDefault());

    private record Save(String name, Path path, long modified) {
    }

    private final ServerProfile.Store store;
    private final ServerInstance server;
    private final List<Save> all = new ArrayList<>();
    private final List<Save> visible = new ArrayList<>();
    private final ScrollArea scroll = new ScrollArea();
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
        int panel = worldPanelWidth();
        int left = worldPanelLeft();
        int gap = 2;
        int buttonWidth = (panel - gap * 3) / 4;
        int half = buttonWidth * 2 + gap;
        joinButton = new GuiButton(left, height - 52, half, Lang.t("worldselect.join"),
                this::join);
        createButton = new GuiButton(left + half + gap, height - 52, half,
                Lang.t("worldselect.create"), this::create);
        int row = height - 28;
        editButton = new GuiButton(left, row, buttonWidth, Lang.t("worldselect.edit"), this::edit);
        deleteButton = new GuiButton(left + buttonWidth + gap, row, buttonWidth,
                Lang.t("worldselect.delete"), this::deleteSave);
        rebuildButton = new GuiButton(left + half + gap, row, buttonWidth,
                Lang.t("worldselect.rebuild"), this::rebuild);
        backButton = new GuiButton(left + half + gap + buttonWidth + gap, row, buttonWidth,
                Lang.t("worldselect.back"), () -> window.pop());
        reload();
    }

    @Override
    public void onResume() {
        reload();
    }

    private int worldPanelWidth() {
        return Math.max(300, width * 3 / 5);
    }

    private int worldPanelLeft() {
        return (width - worldPanelWidth()) / 2;
    }

    private void reload() {
        all.clear();
        Path base = server == null ? Path.of("server") : server.layout().serverDir();
        Path world = base.resolve("world");
        if (Files.isDirectory(world)) {
            all.add(new Save(Lang.t("worldselect.defaultSave"), world, modified(world)));
        }
        Path saves = base.resolve("saves");
        if (Files.isDirectory(saves)) {
            try (var stream = Files.list(saves)) {
                for (Path path : stream.filter(Files::isDirectory).toList()) {
                    all.add(new Save(path.getFileName().toString(), path, modified(path)));
                }
            } catch (IOException unreadable) {
                noticeWarn(unreadable.getMessage());
            }
        }
        all.sort(Comparator.comparingLong(Save::modified).reversed());
        filter();
    }

    private static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private void filter() {
        String needle = search == null ? "" : search.value().trim().toLowerCase();
        visible.clear();
        for (Save save : all) {
            if (needle.isEmpty() || save.name().toLowerCase().contains(needle)) {
                visible.add(save);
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

    private ServerProfile profileFor(Save save) {
        if (server == null) {
            return null;
        }
        try {
            List<ServerProfile> profiles = store == null ? List.of() : store.load();
            if (profiles.isEmpty()) {
                return null;
            }
            ServerProfile profile = profiles.get(0);
            profile.setOption("level-name", save.path().getFileName().toString());
            return profile;
        } catch (RuntimeException unreadable) {
            noticeWarn(unreadable.getMessage());
            return null;
        }
    }

    private void join() {
        if (selected < 0 || selected >= visible.size()) {
            return;
        }
        Save save = visible.get(selected);
        ServerProfile profile = profileFor(save);
        if (profile == null) {
            noticeWarn(Lang.t("worldselect.noProfile"));
            return;
        }
        notice(Lang.t("worldselect.starting", save.name()));
        server.start(profile);
        window.push(new FocusRunScreen(server));
    }

    private void create() {
        if (store == null) {
            noticeWarn(Lang.t("menu.configdir.note"));
            return;
        }
        window.push(new CreateWorldScreen(store));
    }

    private void edit() {
        if (store == null || selected < 0 || selected >= visible.size()) {
            return;
        }
        Save save = visible.get(selected);
        ServerProfile profile = profileFor(save);
        if (profile == null) {
            noticeWarn(Lang.t("worldselect.noProfile"));
            return;
        }
        window.push(new EditWorldScreen(store, profile, save.path()));
    }

    private void deleteSave() {
        noticeWarn(Lang.t("worldselect.delete.notWired"));
    }

    private void rebuild() {
        noticeWarn(Lang.t("worldselect.rebuild.notWired"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("worldselect.title"), width / 2, 8, 8, UiColors.WHITE, true);
        search.render(graphics, seconds);

        int left = worldPanelLeft();
        int panel = worldPanelWidth();
        int bottom = height - 64;
        int listHeight = bottom - LIST_TOP;
        scroll.layout(left, LIST_TOP, panel, listHeight, ROW_HEIGHT);
        scroll.setRows(visible.size());
        graphics.fill(left, LIST_TOP - 2, panel, listHeight + 4, UiColors.PANEL);
        graphics.outline(left, LIST_TOP - 2, panel, listHeight + 4, UiColors.EDGE);
        filter();

        if (visible.isEmpty()) {
            graphics.textCentered(Lang.t("worldselect.empty"), width / 2, LIST_TOP + 16, 8,
                    UiColors.DIM, false);
        } else {
            int first = scroll.first();
            int rowY = LIST_TOP + 2;
            for (int index = first; index < visible.size(); index++) {
                if (rowY + ROW_HEIGHT > bottom) {
                    break;
                }
                Save save = visible.get(index);
                boolean chosen = index == selected;
                if (chosen) {
                    graphics.fill(left + 2, rowY, panel - 4, ROW_HEIGHT, 0xFF3A3A3A);
                    graphics.outline(left + 2, rowY, panel - 4, ROW_HEIGHT, 0xFFFFFFFF);
                }
                var icon = dev.msc.ui.UiTextures.texture("textures/gui/unknown_pack.png");
                if (icon.isPresent()) {
                    graphics.sprite(icon.get(), left + 8, rowY + 4, 32, 32);
                } else {
                    graphics.fill(left + 8, rowY + 4, 32, 32, 0xFF6C9A54);
                }
                graphics.outline(left + 8, rowY + 4, 32, 32, 0xFF202020);
                graphics.textShadow(save.name(), left + 46, rowY + 4, UiColors.WHITE);
                graphics.text(Lang.t("worldselect.saveDetail",
                        DATE.format(Instant.ofEpochMilli(save.modified()))), left + 46,
                        rowY + 16, UiColors.DIM);
                graphics.text(save.path().getFileName().toString(), left + 46, rowY + 27,
                        UiColors.DIM);
                rowY += ROW_HEIGHT;
            }
        }
        scroll.render(graphics, mouseX, mouseY);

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
        if (scroll.press(mouseX, mouseY)) {
            return true;
        }
        if (joinButton.click(mouseX, mouseY) || createButton.click(mouseX, mouseY)
                || editButton.click(mouseX, mouseY) || deleteButton.click(mouseX, mouseY)
                || rebuildButton.click(mouseX, mouseY) || backButton.click(mouseX, mouseY)) {
            return true;
        }
        int left = worldPanelLeft();
        int panel = worldPanelWidth();
        if (mouseX >= left && mouseX < left + panel && mouseY >= LIST_TOP + 2
                && mouseY < height - 64) {
            int index = scroll.first() + (mouseY - LIST_TOP - 2) / ROW_HEIGHT;
            if (index >= 0 && index < visible.size()) {
                selected = index;
                return true;
            }
        }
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
        search.charTyped(value);
        return search.focused();
    }
}
