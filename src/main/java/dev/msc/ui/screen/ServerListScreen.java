package dev.msc.ui.screen;

import java.nio.file.Path;
import java.util.List;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.protocol.MinecraftVersions;
import dev.msc.protocol.PacketTableStore;
import dev.msc.protocol.ProtocolVersion;
import dev.msc.server.PacketTableOracle;
import dev.msc.server.ServerInstance;
import dev.msc.server.ServerLayout;
import dev.msc.server.ServerProfile;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;
import dev.msc.ui.WidgetTip;

/**
 * 「焦点服务端」列表：照搬原版多人游戏服务器列表的骨架 —— 顶部标题、中间可点选的行、
 * 下方选中项的详情、底部操作按钮。
 *
 * 差别在动作上：这里的「编辑」和「新建」走的是原版**单人游戏**那套「编辑世界 / 创建世界」，
 * 因为条目描述的是本机要起的服务端，不是一个远端地址；「加入服务端」则是真的把内嵌 Paper 起起来，
 * 并把焦点玩家交给 {@link ServerInstance} 的接入缝。
 *
 * 条目里那些开关是 Paper 的配置（在线验证、强制签名、游戏模式），归这一面管；
 * 程序自己的偏好（语言、画面、新建条目时的默认值）在「设置」里，两边不共用一个值。
 */
public final class ServerListScreen extends Screen {
    private static final int LIST_TOP = 34;
    private static final int ROW_HEIGHT = 22;
    private static final int BOTTOM_ROWS = 5;
    /** 详情四行占的高度：行距 10、字高 8，最后一行下面还留 2。 */
    private static final int INFO_BLOCK = 40;

    private final ServerProfile.Store store;
    private final ServerInstance server;
    private final ServerLayout sharedLayout = ServerLayout.discover();
    private GuiButton joinButton;
    private GuiButton stopButton;
    private GuiButton createButton;
    private GuiButton editButton;
    private GuiButton deleteButton;
    private GuiButton pluginsButton;
    private GuiButton runButton;
    private GuiButton exportButton;
    private GuiButton doneButton;
    private List<ServerProfile> profiles;
    private int selected = -1;
    /** 上一次已经拉进视野的行；只在选中变化时 reveal，手滚动才不会被每帧拽回去。 */
    private int revealed = -1;
    /** 列表块的可滚区：条目一多就露出右边缘的槽，槽跟着内容框整个高度。 */
    private final ScrollArea list = new ScrollArea();
    /** 导表在后台线程上跑（开服 + 抄表 + 停服），跑完那句话先放在这儿，由界面线程取走。 */
    private volatile String exportOutcome;
    /** 只在界面线程上改写：worker 不许把它清零，否则点了第二下会插进第一次的等待里。 */
    private boolean exportRunning;

    public ServerListScreen(ServerProfile.Store store, ServerInstance server) {
        this.store = store;
        this.server = server;
    }

    /** 布局只能在 show() 之后建：构造时 width/height 还没从窗口拿到的。 */
    @Override
    protected void init() {
        int left = width / 2 - GuiButton.FULL_WIDTH / 2;
        int right = left + GuiButton.FULL_WIDTH - GuiButton.HALF_WIDTH;
        int rowTop = buttonsTop();
        joinButton = new GuiButton(left, rowTop, GuiButton.HALF_WIDTH, Lang.t("serverlist.join"), this::join)
                .setTooltip(Lang.t("serverlist.tip.join"));
        stopButton = new GuiButton(right, rowTop, GuiButton.HALF_WIDTH, Lang.t("serverlist.stop"),
                () -> notice(server.stop())).setDangerTooltip(Lang.t("serverlist.tip.stop"));
        createButton = new GuiButton(left, rowTop + 22, GuiButton.HALF_WIDTH, Lang.t("serverlist.new"),
                this::createNew);
        editButton = new GuiButton(right, rowTop + 22, GuiButton.HALF_WIDTH, Lang.t("serverlist.edit"),
                this::openEditor).setTooltip(Lang.t("serverlist.tip.edit"));
        deleteButton = new GuiButton(left, rowTop + 44, GuiButton.HALF_WIDTH, Lang.t("serverlist.delete"),
                this::deleteSelected).setDangerTooltip(Lang.t("serverlist.tip.delete"));
        pluginsButton = new GuiButton(right, rowTop + 44, GuiButton.HALF_WIDTH, Lang.t("serverlist.plugins"),
                () -> window.push(new PluginScreen(server)));
        runButton = new GuiButton(left, rowTop + 66, GuiButton.HALF_WIDTH, Lang.t("serverlist.run"),
                () -> window.push(new FocusRunScreen(server))).setTooltip(Lang.t("serverlist.tip.run"));
        // 导表这一枚铺满一行：它要启动一次服务器，是这一页里最重的一下，不该和「返回」挤在同一行看起来一样轻
        exportButton = new GuiButton(left, rowTop + 88, GuiButton.FULL_WIDTH, Lang.t("serverlist.export"),
                this::exportTable).setTooltip(Lang.t("serverlist.tip.export"));
        doneButton = new GuiButton(right, rowTop + 66, GuiButton.HALF_WIDTH, Lang.t("common.done"),
                () -> window.pop()).setTooltip(Lang.t("serverlist.tip.done"));
        reload();
    }

    /** 底部按钮块离窗口下沿留 6 像素，最后一行才不会像被裁掉。 */
    private int buttonsTop() {
        return height - 26 - (BOTTOM_ROWS - 1) * 22;
    }

    /** 列表底板要在「详情四行」之上收住：选中条目时详情正好贴着按钮上沿，不能压上去。 */
    private int listBottom() {
        return buttonsTop() - INFO_BLOCK - 3;
    }

    private void reload() {
        profiles = store.load();
        if (selected >= profiles.size()) {
            selected = profiles.size() - 1;
        }
        if (profiles.isEmpty()) {
            notice(Lang.t("notice.serverlist.empty"));
        }
        syncButtons();
    }

    /** 从编辑界面返回时重新读盘，列表才和磁盘上的真相一致。 */
    @Override
    public void onResume() {
        reload();
    }

    private void syncButtons() {
        boolean chosen = selected >= 0 && selected < profiles.size();
        joinButton.setEnabled(chosen);
        editButton.setEnabled(chosen);
        deleteButton.setEnabled(chosen);
        ServerInstance.Phase phase = server.phase();
        stopButton.setEnabled(phase == ServerInstance.Phase.PREPARING
                || phase == ServerInstance.Phase.STARTING
                || phase == ServerInstance.Phase.READY);
        // 一次只让导一张表：worker 还在开服、抄表、停服的时候再点一次只会撞上「正忙」
        exportButton.setEnabled(chosen && !exportRunning);
    }

    /** 后台线程导完的那句话在这儿取走：线程只管写字串，界面上的浮条归界面线程画。 */
    @Override
    public void tick() {
        syncButtons();
        String outcome = exportOutcome;
        if (outcome != null) {
            exportOutcome = null;
            exportRunning = false;
            syncButtons();
            notice(outcome);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("serverlist.title"), width / 2, 16, 8, UiColors.WHITE, true);

        syncList();
        int bottom = listBottom();
        // 列表底板：没有条目时也要看得出这是一块可滚的列表，不是一片空黑
        graphics.fill(2, LIST_TOP - 2, width - 4, bottom - LIST_TOP + 4, UiColors.PANEL);
        graphics.outline(2, LIST_TOP - 2, width - 4, bottom - LIST_TOP + 4, UiColors.EDGE);
        graphics.scissor(2, LIST_TOP, width - 4, bottom - LIST_TOP);
        for (int index = 0; index < profiles.size(); index++) {
            int rowY = rowTop(index);
            ServerProfile profile = profiles.get(index);
            boolean chosen = index == selected;
            graphics.fill(rowLeft(), rowY, rowWidth(), ROW_HEIGHT,
                    chosen ? UiColors.ROW_SELECTED : UiColors.ROW_IDLE);
            graphics.outline(rowLeft(), rowY, rowWidth(), ROW_HEIGHT,
                    chosen ? UiColors.ROW_SELECTED_EDGE : UiColors.EDGE);
            // 名字长了要截断，不然会爬到右边的版本行底下
            graphics.textShadow(graphics.fit(profile.name(), rowWidth() - 12), rowLeft() + 6, rowY + 7,
                    UiColors.WHITE);
            String tag = Lang.t("serverlist.rowtag", profile.version(), profile.port());
            graphics.text(tag, rowLeft() + rowWidth() - graphics.textWidth(tag) - 6, rowY + 7, UiColors.DIM);
        }
        if (profiles.isEmpty()) {
            graphics.textCentered(Lang.t("common.empty"), width / 2, LIST_TOP + 8, 8, UiColors.DIM, false);
        }
        graphics.endScissor();
        list.render(graphics, mouseX, mouseY);

        // 详情四行：只在选中时占位，提示一律走左下角的 log 浮条
        int infoY = bottom + 3;
        ServerInstance.Status status = server.status();
        if (selected >= 0 && selected < profiles.size()) {
            ServerProfile profile = profiles.get(selected);
            graphics.textCentered(profile.name(), width / 2, infoY, 8, UiColors.WHITE, true);
            graphics.textCentered(Lang.t("serverlist.address", profile.port()),
                    width / 2, infoY + 10, 8, UiColors.DIM, false);
            graphics.textCentered(summaryLine(profile), width / 2, infoY + 20, 8, UiColors.HINT, false);
            graphics.textCentered(Lang.t(profile.eulaAccepted() ? "serverlist.eula.ok" : "serverlist.eula.bad",
                            profile.focusPlayer()), width / 2, infoY + 30, 8,
                    profile.eulaAccepted() ? UiColors.DIM : UiColors.WARNING, false);
        } else {
            graphics.textCentered(Lang.t("serverlist.state", Lang.t(status.phase().key()), status.headline()),
                    width / 2, infoY + 10, 8, UiColors.DIM, false);
        }

        // 导表在后台跑的时候，按钮上那句话就是唯一的进行信号（这一面没有日志框）
        exportButton.setLabel(Lang.t(exportRunning ? "serverlist.export.running" : "serverlist.export"));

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

    /** 行名在列表里会被截断，全句（地址 + 版本 + 堆 + 开关）在气泡里给全。 */
    private WidgetTip rowTip(int mouseX, int mouseY) {
        if (profiles == null || mouseY < LIST_TOP || mouseY >= listBottom()) {
            return null;
        }
        for (int index = 0; index < profiles.size(); index++) {
            int top = rowTop(index);
            if (mouseY >= top && mouseY < top + ROW_HEIGHT
                    && mouseX >= rowLeft() && mouseX < rowLeft() + rowWidth()) {
                ServerProfile profile = profiles.get(index);
                return new WidgetTip(profile,
                        Lang.t("serverlist.address", profile.port()) + " - " + summaryLine(profile),
                        mouseX, mouseY, false);
            }
        }
        return null;
    }

    /**
     * 滚动区的几何只跟窗口尺寸走。render 和点击两条路都得先摆好它，
     * 否则命中测试用的还是上一次的高度，点拇指就会错位。
     */
    private void syncList() {
        list.layout(rowLeft(), LIST_TOP, width - rowLeft() - 4, listBottom() - LIST_TOP, ROW_HEIGHT);
        list.setRows(profiles == null ? 0 : profiles.size());
        // 只在选中行真的换了时才把它拉回视野：不然手滚动一下就被每帧的 reveal 拽回去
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

    /** 有条目要滚时，右边让出槽宽；不滚时行照原来的整块宽度铺。 */
    private int rowWidth() {
        return width - 8 - (list.needsScroll() ? list.reservedWidth() : 0);
    }

    private int rowTop(int index) {
        return LIST_TOP + (index - list.first()) * ROW_HEIGHT;
    }

    /** 详情那一条：版本 / 端口 / 堆 / 游戏模式 / 焦点玩家 / 在线验证，全用界面上的说法。 */
    private static String summaryLine(ServerProfile profile) {
        return Lang.t("serverlist.summary", profile.version(), profile.port(), profile.heapMb(),
                profile.gameMode(),
                Lang.t(profile.autoJoinFocusPlayer() ? "serverlist.autojoin" : "serverlist.noautojoin",
                        profile.focusPlayer()),
                Lang.t(profile.onlineMode() ? "serverlist.online" : "serverlist.offline"));
    }

    private List<GuiButton> buttons() {
        return List.of(joinButton, stopButton, createButton, editButton, deleteButton,
                pluginsButton, runButton, exportButton, doneButton);
    }

    private void openEditor() {
        if (selected >= 0 && selected < profiles.size()) {
            window.push(new ServerEditScreen(store, profiles.get(selected)));
        }
    }

    /** 新建条目从全局设置的默认值起步 —— 在线验证这类开关不用一条条重按一遍。 */
    private void createNew() {
        GlobalSettings shared = GlobalSettings.shared();
        ServerProfile draft = new ServerProfile();
        draft.setOnlineMode(shared.defaultOnlineMode());
        draft.setEnforceSecureProfile(shared.defaultEnforceSecureProfile());
        window.push(new ServerEditScreen(store, draft, true));
    }

    private void deleteSelected() {
        if (selected < 0 || selected >= profiles.size()) {
            return;
        }
        ServerProfile victim = profiles.get(selected);
        // 删的是磁盘上这一条目的配置，点下去回不来：先过一次「警告!」
        window.push(ConfirmScreen.danger(() -> {
            store.delete(victim);
            selected = -1;
            reload();
            notice(Lang.t("notice.serverlist.deleted", victim.name()));
        }));
    }

    /** 「加入」这个名字是原版留下的习惯：在本机它等于「开服 + 让焦点玩家进去」。 */
    private void join() {
        if (selected < 0 || selected >= profiles.size()) {
            return;
        }
        ServerProfile profile = profiles.get(selected);
        notice(Lang.t(profile.eulaAccepted() ? "notice.serverlist.starting" : "notice.serverlist.eula",
                profile.name(), profile.port()));
        server.useLayout(profile.isolated() ? isolatedLayout(profile) : sharedLayout);
        // 起不起得由 ServerInstance 说；没勾 EULA 它自己会拒绝，界面不重复设一道假规则
        server.start(profile);
        window.push(new FocusRunScreen(server));
    }

    /**
     * 「导表」这一下点的是什么，按盘上的真相分三条路走，每条都说原话：
     * <ul>
     *   <li>服务端正在跑 —— 包号当场从它身上读，不用为导表再起一次；</li>
     *   <li>服务端没跑，但 {@code downloads/} 里已有这一版的制品、{@code eula.txt} 也已经是 true
     *       —— 先问一句，用户点了确认才开服、抄表、停服；</li>
     *   <li>缺哪一条就不起，把那一条照实写进浮条。MSC 不为了导表去下载制品，
     *       也不替用户把 eula.txt 写成 true。</li>
     * </ul>
     */
    private void exportTable() {
        if (selected < 0 || selected >= profiles.size()) {
            noticeWarn(Lang.t("notice.serverlist.selectfirst"));
            return;
        }
        ServerProfile profile = profiles.get(selected);
        if (server.phase() == ServerInstance.Phase.READY) {
            startExport(profile, true);
            return;
        }
        String blocker = PacketTableOracle.autoBootBlocker(server.layout(), profile);
        if (blocker != null) {
            noticeWarn(blocker);
            return;
        }
        window.push(new ConfirmScreen(Lang.t("confirm.export.title"),
                Lang.t("confirm.export.body", profile.name(), profile.version()),
                Lang.t("confirm.export.yes"), () -> startExport(profile, false)));
    }

    /** 开服抄表全程阻塞（几十秒），所以活儿交给后台线程，界面只负责把结果那句话取回来。 */
    private ServerLayout isolatedLayout(ServerProfile profile) {
        Path root = Path.of("").toAbsolutePath().resolve("servers")
                .resolve(profile.name().replaceAll("[^A-Za-z0-9._-]", "_"));
        Path bundle = server.layout().bundleForVersion(profile.version());
        return new ServerLayout(root, bundle, "隔离服务端目录 " + root);
    }

    private void startExport(ServerProfile profile, boolean alreadyRunning) {
        exportRunning = true;
        syncButtons();
        notice(Lang.t(alreadyRunning ? "notice.serverlist.live" : "notice.serverlist.exporting",
                profile.version()));
        Thread worker = new Thread(() -> exportOutcome = alreadyRunning
                ? readFromRunningServer(profile)
                : PacketTableOracle.export(server, profile, server::log), "msc-packet-table-export");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 服务端在跑时的导表：直接问它自己，顺带把盘上那份更新 —— 和焦点客户端连服时取表是同一条路，
     * 差别只是这里没连着玩家，纯为把缓存喂上。
     */
    private String readFromRunningServer(ServerProfile profile) {
        ProtocolVersion version;
        try {
            version = MinecraftVersions.byId(profile.version());
        } catch (IllegalArgumentException unregistered) {
            server.log("[导表] " + unregistered.getMessage());
            return unregistered.getMessage() + " —— 不作包号推测";
        }
        ClassLoader loader = server.serverLoader();
        if (loader == null) {
            server.log("[导表] 服务端已就绪，但无法取得其 loader，本次不导出");
            return "未导出：服务端已就绪，但无法取得其 loader - 不作包号推测";
        }
        return "已导表 " + PacketTableStore
                .tablesFor(version.protocol(), version.id(), loader, server::log)
                .source();
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        syncList();
        WidgetTip underCursor = tipAt(mouseX, mouseY);
        // 滚动条先吃：点拇指那一下不该同时把底下的行选走
        if (list.press(mouseX, mouseY)) {
            pokeTooltips(underCursor);
            return true;
        }
        // 禁用的「加入服务端」也要有回应：点了要说清它现在为什么不能点，而不是当没发生
        if (joinButton.contains(mouseX, mouseY) && !joinButton.enabled()) {
            noticeWarn(Lang.t("notice.serverlist.selectfirst"));
            pokeTooltips(underCursor);
            return true;
        }
        if (exportButton.contains(mouseX, mouseY) && !exportButton.enabled()) {
            noticeWarn(Lang.t(exportRunning ? "notice.serverlist.exporting.busy"
                    : "notice.serverlist.selectfirst"));
            pokeTooltips(underCursor);
            return true;
        }
        for (GuiButton candidate : buttons()) {
            if (candidate.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        for (int index = 0; index < profiles.size(); index++) {
            int rowY = rowTop(index);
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

    /** 滚轮只在列表块里生效：底下按钮那一片归点击管。 */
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
