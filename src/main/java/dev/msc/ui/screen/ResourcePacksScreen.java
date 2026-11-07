package dev.msc.ui.screen;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.TextureLoader;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;

/**
 * 资源包选择：左边「可用的资源包」，右边「已选的资源包」。
 *
 * 版式照原版：标题白色粗体下划线；正常条目没有底色、悬停蓝；结构不认的条目始终红。
 * 条目左侧是 32x32 的包图标，光标压上去才浮出 world_selection 里的三角按钮
 * （右列表画镜像的左箭头）；点它把包移到另一侧列表**顶端**。条目高度按原版放到 42。
 */
public final class ResourcePacksScreen extends Screen {
    private static final String TRIANGLE = "textures/gui/world_selection.png";
    private static final String MOVE_LIGHT = "textures/gui/selection_light.png";
    private static final String MOVE_HOVER = "textures/gui/selection_hover.png";
    private static final int HEADER = 20;
    private static final int ROW = 42;
    private static final int ICON = 36;
    /** 新贴图是 32x24 两张按钮：左半朝右、右半朝左；按 16:24 的比例保持原来的高度。 */
    private static final int MOVE_WIDTH = 20;
    private static final int MOVE_HEIGHT = 30;
    private static final int TOOL = 20;

    private static final class Pack {
        private final String name;
        private final String description;
        private final Path path;
        private final boolean valid;
        private final boolean zip;
        private Sprite icon;
        private boolean iconTried;

        private Pack(String name, String description, Path path, boolean valid, boolean zip) {
            this.name = name;
            this.description = description;
            this.path = path;
            this.valid = valid;
            this.zip = zip;
        }
    }

    private final boolean game;
    private final List<Pack> available = new ArrayList<>();
    private final List<Pack> selected = new ArrayList<>();
    private GuiButton openButton;
    private GuiButton doneButton;
    private int leftFirst;
    private int rightFirst;
    private Pack rightSelected;
    private int leftX;
    private int rightX;
    private int panelWidth;
    private int top;
    private int bottom;

    public ResourcePacksScreen(boolean game) {
        this.game = game;
    }

    @Override
    protected void init() {
        available.clear();
        selected.clear();
        loadPacks();
        rightSelected = selected.isEmpty() ? null : selected.get(0);
        openButton = new GuiButton(0, 0, 100, Lang.t("pack.openFolder"), this::openFolder);
        doneButton = new GuiButton(0, 0, 100, Lang.t("common.done"), () -> {
            saveSelection();
            window.pop();
        });
        layout();
    }

    private Path folder() {
        return GlobalSettings.shared().storagePath(game ? "gamePacks" : "uiPacks");
    }

    private void loadPacks() {
        Path directory = folder();
        try {
            Files.createDirectories(directory);
        } catch (IOException ignored) {
            return;
        }
        String saved = game ? GlobalSettings.shared().gamePacks() : GlobalSettings.shared().uiPacks();
        List<Pack> packs = new ArrayList<>();
        try (var stream = Files.list(directory)) {
            for (Path path : stream.filter(p -> Files.isDirectory(p)
                            || p.getFileName().toString().toLowerCase().endsWith(".zip"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString())).toList()) {
                boolean zip = !Files.isDirectory(path);
                boolean valid = zip ? zipValid(path)
                        : Files.isDirectory(path.resolve("assets"))
                                || Files.isRegularFile(path.resolve("pack.mcmeta"));
                packs.add(new Pack(path.getFileName().toString(), description(path, zip), path,
                        valid, zip));
            }
        } catch (IOException unreadable) {
            System.err.println("[MSC] 资源包目录不可读: " + unreadable);
        }
        for (Pack pack : packs) {
            if (!saved.isEmpty() && contains(saved, pack.path)) {
                selected.add(pack);
            } else {
                available.add(pack);
            }
        }
    }

    private static boolean contains(String saved, Path directory) {
        for (String part : saved.split(";")) {
            if (part.isBlank()) {
                continue;
            }
            try {
                if (Path.of(part).equals(directory)) {
                    return true;
                }
            } catch (RuntimeException malformed) {
                // 手改设置文件写坏了就跳过这一项
            }
        }
        return false;
    }

    private static boolean zipValid(Path zip) {
        try (java.util.zip.ZipFile file = new java.util.zip.ZipFile(zip.toFile())) {
            if (file.getEntry("pack.mcmeta") != null) {
                return true;
            }
            return file.stream().anyMatch(entry -> !entry.isDirectory()
                    && entry.getName().startsWith("assets/"));
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static String description(Path pack, boolean zip) {
        try {
            String text = null;
            if (zip) {
                try (java.util.zip.ZipFile file = new java.util.zip.ZipFile(pack.toFile())) {
                    var entry = file.getEntry("pack.mcmeta");
                    if (entry != null) {
                        try (var in = file.getInputStream(entry)) {
                            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        }
                    }
                }
            } else {
                Path meta = pack.resolve("pack.mcmeta");
                if (Files.isRegularFile(meta)) {
                    text = Files.readString(meta, StandardCharsets.UTF_8);
                }
            }
            if (text != null) {
                java.util.regex.Matcher matcher = java.util.regex.Pattern
                        .compile("\"description\"\\s*:\\s*\"([^\"]*)\"").matcher(text);
                if (matcher.find()) {
                    return matcher.group(1);
                }
            }
        } catch (IOException ignored) {
            // 读不动就退回默认说明
        }
        return Lang.t("pack.defaultDescription");
    }

    private void saveSelection() {
        StringBuilder paths = new StringBuilder();
        for (Pack pack : selected) {
            if (paths.length() > 0) {
                paths.append(';');
            }
            paths.append(pack.path);
        }
        if (game) {
            GlobalSettings.shared().setGamePacks(paths.toString());
        } else {
            GlobalSettings.shared().setUiPacks(paths.toString());
            UiTextures.invalidate();
        }
    }

    private void openFolder() {
        try {
            Files.createDirectories(folder());
            Desktop.getDesktop().open(folder().toFile());
        } catch (Throwable cannotOpen) {
            noticeWarn(Lang.t("pack.openFailed", cannotOpen.getMessage()));
        }
    }

    /** 拖进左框 → 导入到可用列表；拖进右框 → 导入并直接选中。落在框外不接。 */
    @Override
    public boolean filesDropped(List<String> paths, int mouseX, int mouseY) {
        layout();
        boolean left = mouseX >= leftX && mouseX < leftX + panelWidth
                && mouseY >= top && mouseY < bottom;
        boolean right = mouseX >= rightX && mouseX < rightX + panelWidth
                && mouseY >= top && mouseY < bottom;
        if (!left && !right) {
            return false;
        }
        // 先把手头的选择落盘，init 重新扫描时不会丢
        saveSelection();
        for (String value : paths) {
            importPack(Path.of(value));
        }
        init();
        if (right) {
            for (String value : paths) {
                String name = Path.of(value).getFileName().toString();
                for (Pack pack : List.copyOf(available)) {
                    if (pack.name.equals(name)) {
                        available.remove(pack);
                        selected.add(0, pack);
                        rightSelected = pack;
                    }
                }
            }
            saveSelection();
        }
        notice(Lang.t("pack.imported", paths.size()));
        return true;
    }

    private void importPack(Path source) {
        Path target = folder().resolve(source.getFileName());
        if (Files.exists(target)) {
            noticeWarn(Lang.t("pack.exists", source.getFileName()));
            return;
        }
        try {
            if (Files.isDirectory(source)) {
                try (var walk = Files.walk(source)) {
                    for (Path path : walk.toList()) {
                        Path destination = target.resolve(source.relativize(path).toString());
                        if (Files.isDirectory(path)) {
                            Files.createDirectories(destination);
                        } else {
                            Files.createDirectories(destination.getParent());
                            Files.copy(path, destination);
                        }
                    }
                }
            } else {
                Files.copy(source, target);
            }
        } catch (IOException failure) {
            noticeWarn(Lang.t("pack.importFailed", failure.getMessage()));
        }
    }

    private void layout() {
        int margin = 24;
        int gap = 12;
        panelWidth = Math.max(120, (width - margin * 2 - gap) / 2);
        leftX = margin;
        rightX = leftX + panelWidth + gap;
        top = 44;
        bottom = height - 56;
        int buttonWidth = Math.min(200, (width - 60) / 2);
        int total = buttonWidth * 2 + 12;
        int buttonLeft = width / 2 - total / 2;
        openButton.setBounds(buttonLeft, height - 50, buttonWidth);
        doneButton.setBounds(buttonLeft + buttonWidth + 12, height - 50, buttonWidth);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        layout();
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t(game ? "pack.game.title" : "pack.title"), width / 2, 16, 8,
                UiColors.WHITE, true);
        renderTools(graphics, mouseX, mouseY);
        renderList(graphics, available, leftX, Lang.t("pack.available"), mouseX, mouseY, false,
                leftFirst);
        renderList(graphics, selected, rightX, Lang.t("pack.selected"), mouseX, mouseY, true,
                rightFirst);
        openButton.render(graphics, mouseX, mouseY);
        doneButton.render(graphics, mouseX, mouseY);
        graphics.textCentered(Lang.t(game ? "pack.hint.game" : "pack.hint.ui"), width / 2,
                height - 22, 8, UiColors.DIM, false);
        renderNotices(graphics, seconds);
    }

    private void renderList(GuiGraphics graphics, List<Pack> packs, int x, String header,
                            int mouseX, int mouseY, boolean chosen, int first) {
        graphics.fill(x, top, panelWidth, bottom - top, UiColors.PANEL);
        graphics.outline(x, top, panelWidth, bottom - top, UiColors.EDGE);
        // 原版标题：白色、粗体、下划线
        graphics.textCentered("§l§n" + header, x + panelWidth / 2, top + 4, 8, UiColors.WHITE, false);
        int visible = Math.max(1, (bottom - top - HEADER - 2) / ROW);
        boolean scrollable = packs.size() > visible;
        // 右端留一点空位：条数满时这个位置正好长滚动条
        int rowWidth = panelWidth - 14;
        int rowY = top + HEADER + 2;
        for (int index = first; index < packs.size() && index < first + visible; index++) {
            Pack pack = packs.get(index);
            int iconX = x + 6;
            int iconY = rowY + 3;
            int arrowX = iconX + (ICON - MOVE_WIDTH) / 2;
            int arrowY = iconY + (ICON - MOVE_HEIGHT) / 2;
            boolean overArrow = mouseX >= arrowX && mouseX < arrowX + MOVE_WIDTH
                    && mouseY >= arrowY && mouseY < arrowY + MOVE_HEIGHT;
            boolean overRow = mouseX >= x + 2 && mouseX < x + rowWidth
                    && mouseY >= rowY && mouseY < rowY + ROW - 2;
            if (!pack.valid) {
                graphics.fill(x + 2, rowY + 1, rowWidth - 2, ICON + 4, 0xFF7A1A1A);
            } else if (overRow) {
                graphics.fill(x + 2, rowY + 1, rowWidth - 2, ICON + 4, UiColors.ROW_SELECTED);
            }
            drawIcon(graphics, pack, iconX, iconY);
            if (overRow) {
                UiTextures.texture(overArrow ? MOVE_HOVER : MOVE_LIGHT).ifPresent(sprite ->
                        graphics.sprite(sprite, arrowX, arrowY, MOVE_WIDTH, MOVE_HEIGHT,
                                chosen ? 16 : 0, 0, 16, 24));
            }
            graphics.textShadow(graphics.fit(pack.name, rowWidth - ICON - 16), iconX + ICON + 10,
                    rowY + 7, pack.valid ? UiColors.WHITE : 0xFFFF8080);
            graphics.text(graphics.fit(pack.description, rowWidth - ICON - 16), iconX + ICON + 10,
                    rowY + 21, UiColors.DIM);
            if (chosen && pack == rightSelected) {
                graphics.outline(x + 2, rowY + 1, rowWidth - 2, ICON + 4, UiColors.ROW_SELECTED_EDGE);
                drawOrderButtons(graphics, x + rowWidth - 18, rowY, index, mouseX, mouseY);
            }
            rowY += ROW;
        }
        if (packs.isEmpty()) {
            graphics.textCentered(Lang.t("common.empty"), x + panelWidth / 2, top + HEADER + 8, 8,
                    UiColors.DIM, false);
        }
        if (scrollable) {
            int trackX = x + panelWidth - 8;
            int trackY = top + HEADER;
            int trackHeight = bottom - trackY - 4;
            graphics.fill(trackX, trackY, 6, trackHeight, 0xFF101010);
            graphics.outline(trackX, trackY, 6, trackHeight, UiColors.EDGE);
            int thumbHeight = Math.max(18, trackHeight * visible / packs.size());
            int spread = packs.size() - visible;
            int thumbY = trackY + (spread <= 0 ? 0
                    : (int) Math.round((double) first / spread * (trackHeight - thumbHeight)));
            graphics.fill(trackX + 1, thumbY, 4, thumbHeight, 0xFF8C8C8C);
        }
    }

    private static void drawIcon(GuiGraphics graphics, Pack pack, int x, int y) {
        if (!pack.iconTried) {
            pack.iconTried = true;
            try {
                byte[] png = null;
                if (pack.zip) {
                    try (java.util.zip.ZipFile file = new java.util.zip.ZipFile(pack.path.toFile())) {
                        var entry = file.getEntry("pack.png");
                        if (entry != null) {
                            try (var in = file.getInputStream(entry)) {
                                png = in.readAllBytes();
                            }
                        }
                    }
                } else {
                    Path icon = pack.path.resolve("pack.png");
                    if (Files.isRegularFile(icon)) {
                        png = Files.readAllBytes(icon);
                    }
                }
                if (png != null) {
                    pack.icon = TextureLoader.fromPng(png).orElse(null);
                }
            } catch (IOException ignored) {
                pack.icon = null;
            }
        }
        if (pack.icon != null) {
            graphics.sprite(pack.icon, x, y, ICON, ICON);
            return;
        }
        String fallback = pack.valid ? "textures/gui/unknown_pack.png"
                : "textures/gui/pack_broken.png";
        if (UiTextures.texture(fallback).isPresent()) {
            graphics.sprite(UiTextures.texture(fallback).get(), x, y, ICON, ICON);
            return;
        }
        graphics.fill(x, y, ICON, ICON, pack.valid ? 0xFF3A6A3A : 0xFF6A2020);
        graphics.outline(x, y, ICON, ICON, UiColors.EDGE);
    }

    /** 已选条目的上/下移按钮：只有选中的那一行才画，且只在按钮范围里才用 hover 帧。 */
    private void drawOrderButtons(GuiGraphics graphics, int x, int rowY, int index,
                                  int mouseX, int mouseY) {
        int upY = rowY + 4;
        int downY = rowY + 23;
        drawOrderArrow(graphics, x, upY, index > 0, -90, mouseX, mouseY);
        drawOrderArrow(graphics, x, downY, index < selected.size() - 1, 90, mouseX, mouseY);
    }

    private void drawOrderArrow(GuiGraphics graphics, int x, int y, boolean enabled,
                                float angle, int mouseX, int mouseY) {
        if (!enabled) {
            return;
        }
        boolean hover = mouseX >= x && mouseX < x + 14 && mouseY >= y && mouseY < y + 14;
        UiTextures.texture(TRIANGLE).ifPresent(sprite -> graphics.spriteRotated(sprite,
                x + 7, y + 7, 14, angle, 0, hover ? 32 : 0, 32, 32));
    }

    private void moveSelected(int delta) {
        int index = selected.indexOf(rightSelected);
        int target = index + delta;
        if (index < 0 || target < 0 || target >= selected.size()) {
            return;
        }
        Collections.swap(selected, index, target);
    }

    private void renderTools(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = toolsLeft();
        int y = toolsTop();
        drawTool(graphics, x, y, "textures/gui/checkmark.png", 12, 11, mouseX, mouseY);
        boolean highlighted = (System.nanoTime() / 1_200_000_000L) % 2 == 0;
        drawTool(graphics, x + TOOL + 4, y,
                highlighted ? "textures/gui/video_link_highlighted.png" : "textures/gui/video_link.png",
                14, 14, mouseX, mouseY);
    }

    private int toolsLeft() {
        return width - 8 - (TOOL * 2 + 4);
    }

    private int toolsTop() {
        return 8;
    }

    private void drawTool(GuiGraphics graphics, int x, int y, String icon, int iconWidth,
                          int iconHeight, int mouseX, int mouseY) {
        boolean hover = mouseX >= x && mouseX < x + TOOL && mouseY >= y && mouseY < y + TOOL;
        UiTextures.texture(hover ? UiTextures.BUTTON_HOVER : UiTextures.BUTTON_LIGHT)
                .ifPresent(face -> graphics.sliced(face, x, y, TOOL, TOOL, 2));
        UiTextures.texture(icon).ifPresent(sprite -> graphics.sprite(sprite,
                x + (TOOL - iconWidth) / 2, y + (TOOL - iconHeight) / 2, iconWidth, iconHeight));
    }

    private void applyNow() {
        saveSelection();
        if (!game) {
            UiTextures.invalidate();
        }
        notice(Lang.t("pack.applied"));
    }

    private void reloadList() {
        saveSelection();
        init();
        notice(Lang.t("pack.reloaded"));
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        layout();
        int toolsX = toolsLeft();
        if (mouseX >= toolsX && mouseX < toolsX + TOOL
                && mouseY >= toolsTop() && mouseY < toolsTop() + TOOL) {
            applyNow();
            return true;
        }
        if (mouseX >= toolsX + TOOL + 4 && mouseX < toolsX + TOOL * 2 + 4
                && mouseY >= toolsTop() && mouseY < toolsTop() + TOOL) {
            reloadList();
            return true;
        }
        if (openButton.click(mouseX, mouseY) || doneButton.click(mouseX, mouseY)) {
            return true;
        }
        Pack fromLeft = iconAt(available, leftX, leftFirst, mouseX, mouseY);
        if (fromLeft != null) {
            move(fromLeft, available, selected);
            clampScroll();
            return true;
        }
        Pack fromRight = iconAt(selected, rightX, rightFirst, mouseX, mouseY);
        if (fromRight != null) {
            move(fromRight, selected, available);
            clampScroll();
            return true;
        }
        // 已选列表：点行选中；选中行右端是上/下移按钮
        if (mouseX >= rightX && mouseX < rightX + panelWidth
                && mouseY >= top + HEADER + 2 && mouseY < bottom) {
            int index = rightFirst + (mouseY - (top + HEADER + 2)) / ROW;
            if (index >= 0 && index < selected.size()) {
                Pack pack = selected.get(index);
                int controlX = rightX + (panelWidth - 14) - 18;
                int rowY = top + HEADER + 2 + (index - rightFirst) * ROW;
                if (pack == rightSelected && mouseX >= controlX && mouseX < controlX + 14) {
                    if (mouseY >= rowY + 4 && mouseY < rowY + 18) {
                        moveSelected(-1);
                        return true;
                    }
                    if (mouseY >= rowY + 23 && mouseY < rowY + 37) {
                        moveSelected(1);
                        return true;
                    }
                }
                rightSelected = pack;
                return true;
            }
        }
        return false;
    }

    /** 只认三角按钮那一块（比图标大一圈）；范围等于绘制出来的 40x40。 */
    private Pack iconAt(List<Pack> packs, int x, int first, int mouseX, int mouseY) {
        int rowY = top + HEADER + 2;
        for (int index = first; index < packs.size()
                && index < first + visibleRows(); index++) {
            Pack pack = packs.get(index);
            int iconX = x + 6;
            int iconY = rowY + 3;
            int arrowX = iconX + (ICON - MOVE_WIDTH) / 2;
            int arrowY = iconY + (ICON - MOVE_HEIGHT) / 2;
            if (mouseX >= arrowX && mouseX < arrowX + MOVE_WIDTH
                    && mouseY >= arrowY && mouseY < arrowY + MOVE_HEIGHT) {
                return pack;
            }
            rowY += ROW;
        }
        return null;
    }

    private int visibleRows() {
        return Math.max(1, (bottom - top - HEADER - 2) / ROW);
    }

    private void clampScroll() {
        leftFirst = Math.max(0, Math.min(Math.max(0, available.size() - visibleRows()), leftFirst));
        rightFirst = Math.max(0, Math.min(Math.max(0, selected.size() - visibleRows()), rightFirst));
    }

    private void move(Pack pack, List<Pack> from, List<Pack> to) {
        if (!pack.valid) {
            noticeWarn(Lang.t("pack.invalid", pack.name));
            return;
        }
        from.remove(pack);
        to.add(0, pack);
        notice(Lang.t(to == selected ? "pack.added" : "pack.removed", pack.name));
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        layout();
        int step = (int) Math.signum(amount);
        if (step == 0) {
            return false;
        }
        if (mouseX >= leftX && mouseX < leftX + panelWidth && mouseY >= top && mouseY < bottom) {
            leftFirst -= step;
            clampScroll();
            return true;
        }
        if (mouseX >= rightX && mouseX < rightX + panelWidth && mouseY >= top && mouseY < bottom) {
            rightFirst -= step;
            clampScroll();
            return true;
        }
        return false;
    }
}
