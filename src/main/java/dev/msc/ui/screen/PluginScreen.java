package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.server.PluginControl;
import dev.msc.server.PluginJar;
import dev.msc.server.ServerInstance;
import dev.msc.server.ServerLayout;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;
import dev.msc.ui.WidgetTip;

/**
 * 插件页：磁盘上有什么 + 服务端里跑着什么，两张表并成一张显示。
 *
 * 分开是因为这两件事本来就可能不一致：jar 刚丢进去还没载入、服务端里有一个磁盘上没有的
 * （Paper 自带的 spark/bStats 就是这种）、依赖没满足导致装载失败。界面上把差异原样摆出来，
 * 不折成一句「插件正常」。
 */
public final class PluginScreen extends Screen {
    private static final int LIST_TOP = 48;
    private static final int ROW_HEIGHT = 18;
    private static final int BOTTOM_ROWS = 3;
    private static final int INFO_BLOCK = 30;

    /** 一行 = 磁盘条目（可空）+ 服务端实例（可空）。 */
    private record Row(PluginJar jar, PluginControl.LivePlugin live) {

        String name() {
            return jar != null ? jar.displayName() : live.name();
        }

        String version() {
            if (jar != null && jar.version() != null) {
                return jar.version();
            }
            return live != null && live.version() != null ? live.version() : "?";
        }

        /** 状态词只在两表都有对应时才敢说「运行中」，否则一律写成观察到的事实。 */
        String state() {
            if (jar != null && jar.problem() != null) {
                return Lang.t("plugin.state.badjar");
            }
            if (live == null) {
                return Lang.t("plugin.state.ondisk");
            }
            if (!live.enabled()) {
                return Lang.t("plugin.state.disabled");
            }
            return Lang.t("plugin.state.running");
        }

        boolean onDisk() {
            return jar != null;
        }

        boolean loaded() {
            return live != null;
        }

        boolean running() {
            return live != null && live.enabled();
        }

        /** 详情第二行：主类、依赖、命令数、描述符问题，能报的都报出来。 */
        String detailLine() {
            if (jar != null && jar.problem() != null) {
                return jar.problem();
            }
            if (jar != null) {
                StringBuilder text = new StringBuilder(Lang.t("plugin.main",
                        jar.main() == null ? Lang.t("plugin.entrypoint") : jar.main()));
                if (!jar.depend().isEmpty()) {
                    text.append(' ').append(Lang.t("plugin.depend", String.join(",", jar.depend())));
                }
                if (!jar.softDepend().isEmpty()) {
                    text.append(' ').append(Lang.t("plugin.softdepend", String.join(",", jar.softDepend())));
                }
                if (jar.commands() > 0) {
                    text.append(' ').append(Lang.t("plugin.commands", jar.commands()));
                }
                if (jar.permissions() > 0) {
                    text.append(' ').append(Lang.t("plugin.permissions", jar.permissions()));
                }
                if (jar.apiVersion() != null) {
                    text.append(' ').append(Lang.t("plugin.api", jar.apiVersion()));
                }
                return text.toString();
            }
            return Lang.t("plugin.serveronly", live.note() == null ? "" : live.note());
        }

        /** 详情第三行：文件到底在哪儿，读不到就直说读不到。 */
        String fileLine() {
            if (jar != null) {
                return jar.file() + "  (" + ServerLayout.humanSize(jar.sizeBytes()) + ")";
            }
            return live.file() == null ? Lang.t("plugin.nofile") : live.file().toString();
        }
    }

    private final ServerInstance instance;
    private final List<Row> rows = new ArrayList<>();
    /** 上一次磁盘扫描的结果：每秒轮询只重读加载器，不再逐个 jar 解析 plugin.yml。 */
    private List<PluginJar> disk = List.of();
    /** 加载器连上没有、最近一次读数原话、服务端里真实装载的个数 —— 页头那一行就报这三样。 */
    private boolean loaderConnected;
    private String loaderNote = "";
    private int liveCount;
    private long lastPollMs;
    /** 上次看到的已完成动作数：变了就说明刚才那一下跑完了，立刻回读加载器。 */
    private int seenActions;
    private GuiButton loadButton;
    private GuiButton enableButton;
    private GuiButton disableButton;
    private GuiButton restartButton;
    private GuiButton refreshButton;
    private GuiButton doneButton;
    private int selected = -1;
    /** 上一次已经拉进视野的行：只在换选中时 reveal，手滚动才不会被每帧拽回去。 */
    private int revealed = -1;
    /** 插件行可能几十条，列表块右侧给滚动条留一条，槽跟着内容框整个高度。 */
    private final ScrollArea list = new ScrollArea();

    public PluginScreen(ServerInstance instance) {
        this.instance = instance;
    }

    @Override
    protected void init() {
        int left = width / 2 - GuiButton.FULL_WIDTH / 2;
        int rowTop = height - 26 - (BOTTOM_ROWS - 1) * 22;
        loadButton = new GuiButton(left, rowTop, GuiButton.HALF_WIDTH, Lang.t("plugin.load"),
                this::loadSelected).setTooltip(Lang.t("plugin.tip.load"));
        enableButton = new GuiButton(left + GuiButton.FULL_WIDTH - GuiButton.HALF_WIDTH, rowTop,
                GuiButton.HALF_WIDTH, Lang.t("plugin.enable"), () -> actSelected("enable"))
                        .setTooltip(Lang.t("plugin.tip.enable"));
        disableButton = new GuiButton(left, rowTop + 22, GuiButton.HALF_WIDTH, Lang.t("plugin.disable"),
                () -> actSelected("disable")).setDangerTooltip(Lang.t("plugin.tip.disable"));
        restartButton = new GuiButton(left + GuiButton.FULL_WIDTH - GuiButton.HALF_WIDTH, rowTop + 22,
                GuiButton.HALF_WIDTH, Lang.t("plugin.restart"), () -> actSelected("restart"))
                        .setTooltip(Lang.t("plugin.tip.restart"));
        refreshButton = new GuiButton(left, rowTop + 44, GuiButton.HALF_WIDTH, Lang.t("plugin.refresh"),
                this::reload).setTooltip(Lang.t("plugin.tip.refresh"));
        doneButton = new GuiButton(left + GuiButton.FULL_WIDTH - GuiButton.HALF_WIDTH, rowTop + 44,
                GuiButton.HALF_WIDTH, Lang.t("common.done"), () -> window.pop())
                        .setTooltip(Lang.t("plugin.tip.done"));
        seenActions = instance.finishedActions();
        reload();
    }

    private void reload() {
        disk = instance.diskPlugins();
        merge(instance.runtimePlugins(), true);
    }

    /**
     * 把磁盘表与加载器表合成一张：加载器那份是唯一真相，磁盘那份只负责标出「在盘上但没装载」。
     * announce=false 用于每秒轮询 —— 读数会变，但没必要每秒往左下角喊一句。
     */
    private void merge(PluginControl.View view, boolean announce) {
        loaderConnected = view.connected();
        loaderNote = view.note();
        liveCount = view.plugins().size();
        String keep = selectedName();
        rows.clear();
        List<PluginControl.LivePlugin> loaded = view.plugins();
        for (PluginJar jar : disk) {
            PluginControl.LivePlugin match = loaded.stream()
                    .filter(live -> matches(jar, live))
                    .findFirst()
                    .orElse(null);
            rows.add(new Row(jar, match));
        }
        for (PluginControl.LivePlugin live : loaded) {
            boolean covered = rows.stream().anyMatch(row -> matches(row.jar(), live)
                    || (row.live() != null && row.live().name().equalsIgnoreCase(live.name())));
            if (!covered) {
                rows.add(new Row(null, live));
            }
        }
        restoreSelection(keep);
        syncButtons();
        if (announce) {
            long running = rows.stream().filter(Row::running).count();
            notice(rows.isEmpty() ? Lang.t("notice.plugin.empty", instance.layout().pluginsDir())
                    : Lang.t("notice.plugin.rows", rows.size(), running, loaded.size()));
        }
    }

    /** 换行动作会重排列表：按名字找回原来选中的那一行，找不到才退回第一行。 */
    private String selectedName() {
        return selected >= 0 && selected < rows.size() ? rows.get(selected).name() : null;
    }

    private void restoreSelection(String keep) {
        selected = -1;
        if (keep != null) {
            for (int index = 0; index < rows.size(); index++) {
                if (rows.get(index).name().equalsIgnoreCase(keep)) {
                    selected = index;
                    break;
                }
            }
        }
        if (selected < 0 && !rows.isEmpty()) {
            // 一进来就选中第一行：详情区（主类、命令数、jar 路径）否则是空的，看着像没读出来
            selected = 0;
        }
        if (selected >= rows.size()) {
            selected = rows.size() - 1;
        }
    }

    /**
     * 每秒回读一次加载器：服务端里被外部命令（/reload、别的插件）改了状态，这一页跟得上；
     * 排队动作一完成也立刻回读，不靠「人工点刷新」。
     */
    @Override
    public void tick() {
        long now = System.currentTimeMillis();
        int finished = instance.finishedActions();
        if (finished != seenActions) {
            seenActions = finished;
            String result = instance.lastActionResult();
            if (!result.isBlank()) {
                notice(result);
            }
            lastPollMs = now;
            merge(instance.runtimePlugins(), false);
            return;
        }
        if (now - lastPollMs < 1000) {
            return;
        }
        lastPollMs = now;
        merge(instance.runtimePlugins(), false);
    }

    private static boolean matches(PluginJar jar, PluginControl.LivePlugin live) {
        if (jar == null || live == null) {
            return false;
        }
        if (jar.name() != null && jar.name().equalsIgnoreCase(live.name())) {
            return true;
        }
        // 名字对不上时退而认文件：改名打包的插件很常见，文件名总归是真的
        return live.file() != null && live.file().getFileName().equals(jar.file().getFileName());
    }

    private void syncButtons() {
        Row row = selected >= 0 && selected < rows.size() ? rows.get(selected) : null;
        boolean running = server() != null;
        String first = row == null ? Lang.t("plugin.why.norow")
                : !running ? Lang.t("plugin.why.noserver") : null;
        // 载入只能在运行中的服务端里做：没开服时按钮就该是灰的，而不是点下去回一句失败。
        // 灰了还得说清为什么灰 —— 不然看着像界面坏了，而不是像这一步本来就不该做。
        boolean canLoad = row != null && row.onDisk() && !row.loaded() && running;
        loadButton.setEnabled(canLoad);
        loadButton.setTooltip(gated(Lang.t("plugin.tip.load"), canLoad,
                first != null ? first : Lang.t("plugin.why.alreadyloaded")));
        boolean canEnable = row != null && row.loaded();
        enableButton.setEnabled(canEnable);
        enableButton.setTooltip(gated(Lang.t("plugin.tip.enable"), canEnable,
                first != null ? first : Lang.t("plugin.why.notloaded")));
        boolean canToggle = row != null && row.loaded() && row.live().enabled();
        String toggleWhy = first != null ? first : Lang.t("plugin.why.notrunning");
        disableButton.setEnabled(canToggle);
        disableButton.setDangerTooltip(gated(Lang.t("plugin.tip.disable"), canToggle, toggleWhy));
        restartButton.setEnabled(canToggle);
        restartButton.setTooltip(gated(Lang.t("plugin.tip.restart"), canToggle, toggleWhy));
    }

    /** 按不动的按钮，气泡里带上原因；能按的原样。 */
    private static String gated(String tip, boolean enabled, String reason) {
        return enabled ? tip : tip + " - " + reason;
    }

    private void loadSelected() {
        Row row = current();
        if (row == null) {
            return;
        }
        notice(instance.act(Lang.t("plugin.act.load", row.name()),
                () -> PluginControl.load(loader(), server(), row.jar().file(), row.jar().name())));
    }

    private void actSelected(String verb) {
        Row row = current();
        if (row == null) {
            return;
        }
        String name = row.name();
        notice(switch (verb) {
            case "enable" -> instance.act(Lang.t("plugin.act.enable", name),
                    () -> PluginControl.enable(loader(), server(), name));
            case "disable" -> instance.act(Lang.t("plugin.act.disable", name),
                    () -> PluginControl.disable(loader(), server(), name));
            default -> instance.act(Lang.t("plugin.act.restart", name),
                    () -> PluginControl.restart(loader(), server(), name));
        });
    }

    private ClassLoader loader() {
        return instance.serverLoader();
    }

    private Object server() {
        return instance.nmsServer();
    }

    private Row current() {
        if (selected < 0 || selected >= rows.size()) {
            noticeWarn(Lang.t("notice.plugin.noselect"));
            return null;
        }
        return rows.get(selected);
    }

    private int listBottom() {
        return height - 26 - (BOTTOM_ROWS - 1) * 22 - INFO_BLOCK - 3;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("plugin.title"), width / 2, 12, 8, UiColors.WHITE, true);
        graphics.textCentered(instance.layout().pluginsDir().toString(), width / 2, 24, 8, UiColors.DIM, false);
        String loaderLine;
        int loaderColor;
        if (loaderConnected) {
            loaderLine = Lang.t("plugin.loader.connected", liveCount);
            loaderColor = UiColors.GREEN;
        } else if (instance.phase() == ServerInstance.Phase.READY) {
            loaderLine = Lang.t("plugin.loader.failed", loaderNote);
            loaderColor = UiColors.WARNING;
        } else {
            loaderLine = Lang.t("plugin.loader.offline");
            loaderColor = UiColors.PLUGIN_BLUE;
        }
        graphics.textCentered(graphics.fit(loaderLine, width - 8), width / 2, 34, 8, loaderColor, false);

        syncList();
        int bottom = listBottom();
        graphics.fill(2, LIST_TOP - 2, width - 4, bottom - LIST_TOP + 4, UiColors.PANEL);
        graphics.outline(2, LIST_TOP - 2, width - 4, bottom - LIST_TOP + 4, UiColors.EDGE);
        graphics.scissor(2, LIST_TOP, width - 4, bottom - LIST_TOP);
        for (int index = 0; index < rows.size(); index++) {
            int rowY = rowTop(index);
            if (rowY + ROW_HEIGHT < LIST_TOP || rowY > bottom) {
                continue;
            }
            Row row = rows.get(index);
            boolean chosen = index == selected;
            graphics.fill(rowLeft(), rowY, rowWidth(), ROW_HEIGHT,
                    chosen ? UiColors.ROW_SELECTED : UiColors.ROW_IDLE);
            graphics.outline(rowLeft(), rowY, rowWidth(), ROW_HEIGHT,
                    chosen ? UiColors.ROW_SELECTED_EDGE : UiColors.EDGE);
            graphics.textShadow(graphics.fit(row.name(), rowWidth() / 2), rowLeft() + 6, rowY + 5, UiColors.WHITE);
            String state = row.state();
            graphics.text(state, rowLeft() + rowWidth() - graphics.textWidth(state) - 6, rowY + 5,
                    row.running() ? 0xFF7FE07F : 0xFFE0B060);
            String tag = row.version();
            graphics.text(tag, rowLeft() + 6 + graphics.textWidth(graphics.fit(row.name(), rowWidth() / 2)) + 8,
                    rowY + 5, UiColors.DIM);
        }
        if (rows.isEmpty()) {
            graphics.textCentered(Lang.t("common.empty"), width / 2, LIST_TOP + 8, 8, UiColors.DIM, false);
        }
        graphics.endScissor();
        list.render(graphics, mouseX, mouseY);

        int infoY = bottom + 3;
        Row row = selected >= 0 && selected < rows.size() ? rows.get(selected) : null;
        if (row != null) {
            graphics.textCentered(row.name() + " " + row.version(), width / 2, infoY, 8, UiColors.WHITE, true);
            graphics.textCentered(row.detailLine(), width / 2, infoY + 10, 8, UiColors.DIM, false);
            graphics.textCentered(row.fileLine(), width / 2, infoY + 20, 8, UiColors.PLUGIN_BLUE, false);
        }
        for (GuiButton button : buttons()) {
            button.render(graphics, mouseX, mouseY);
        }
        renderNotices(graphics, seconds);
        // tips 画在最上面：左边那条空白既是气泡的位置，也是左下角 log 的地盘，谁后画谁读得清
        renderTooltips(graphics, tipAt(mouseX, mouseY), seconds);
    }

    /** 按钮优先，其次是被光标指着的那一行。 */
    private WidgetTip tipAt(int mouseX, int mouseY) {
        WidgetTip tip = tipAmong(buttons(), mouseX, mouseY);
        return tip != null ? tip : rowTip(mouseX, mouseY);
    }

    /** 行名在列表里会被截断，气泡给全名与详情（主类、依赖、描述符读不出的原因）。 */
    private WidgetTip rowTip(int mouseX, int mouseY) {
        int bottom = listBottom();
        if (mouseY < LIST_TOP || mouseY >= bottom) {
            return null;
        }
        for (int index = 0; index < rows.size(); index++) {
            int top = rowTop(index);
            if (top + ROW_HEIGHT < LIST_TOP || top > bottom) {
                continue;
            }
            if (mouseY >= top && mouseY < top + ROW_HEIGHT
                    && mouseX >= rowLeft() && mouseX < rowLeft() + rowWidth()) {
                Row row = rows.get(index);
                return new WidgetTip(row, row.name() + " " + row.version() + " - " + row.detailLine(),
                        mouseX, mouseY, false);
            }
        }
        return null;
    }

    /** 几何只跟窗口尺寸走；render 与点击两条路都要先摆好，命中测试才对得上画面。 */
    private void syncList() {
        list.layout(4, LIST_TOP, width - 8, listBottom() - LIST_TOP, ROW_HEIGHT);
        list.setRows(rows.size());
        if (selected != revealed) {
            revealed = selected;
            if (selected >= 0) {
                list.reveal(selected);
            }
        }
    }

    private int rowLeft() {
        return 4;
    }

    private int rowWidth() {
        return width - 8 - (list.needsScroll() ? list.reservedWidth() : 0);
    }

    private int rowTop(int index) {
        return LIST_TOP + (index - list.first()) * ROW_HEIGHT;
    }

    private List<GuiButton> buttons() {
        return List.of(loadButton, enableButton, disableButton, restartButton, refreshButton, doneButton);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        syncList();
        WidgetTip underCursor = tipAt(mouseX, mouseY);
        if (list.press(mouseX, mouseY)) {
            pokeTooltips(underCursor);
            return true;
        }
        for (GuiButton candidate : buttons()) {
            if (candidate.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        int bottom = listBottom();
        for (int index = 0; index < rows.size(); index++) {
            int rowY = rowTop(index);
            if (rowY + ROW_HEIGHT < LIST_TOP || rowY > bottom) {
                continue;
            }
            if (mouseY >= rowY && mouseY < rowY + ROW_HEIGHT
                    && mouseX >= rowLeft() && mouseX < rowLeft() + rowWidth()) {
                selected = index;
                syncButtons();
                pokeTooltips(underCursor);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        syncList();
        WidgetTip underCursor = tipAt(mouseX, mouseY);
        list.drag(mouseY);
        pokeTooltips(underCursor);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        list.release();
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        syncList();
        if (mouseY < LIST_TOP || mouseY >= listBottom()) {
            return false;
        }
        list.scroll(amount);
        return true;
    }
}
