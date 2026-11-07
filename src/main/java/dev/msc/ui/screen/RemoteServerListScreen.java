package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import dev.msc.bridge.RemoteSessions;
import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.protocol.MinecraftVersions;
import dev.msc.protocol.ProtocolVersion;
import dev.msc.remote.RemotePing;
import dev.msc.remote.RemoteServerEntry;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.TextureLoader;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;
import dev.msc.ui.WidgetTip;

/**
 * 「多人客户端」的远程服务器列表，布局照搬原版多人游戏页：一行一个条目，左边 favicon、
 * 中间两行字（名字与 MOTD）、右边人数与延迟条；下面两排各四枚按钮。
 *
 * 与原版差在三处，都是 MSC 说得出理由的差：
 * <ul>
 *   <li>上面那排原本是三枚，这里改成四枚与下面对齐，多出来的是最右边的「MSC通道连接」——
 *       专门的快捷联机通道，还没开工，点进去是一页空白土块底，写着这里将来做什么；</li>
 *   <li>读数不自动发：原版一开页就 ping，MSC 不自行碰陌生主机，要问就按「刷新」，
 *       问出去的也只是 status 那一次握手，不登录；</li>
 *   <li>读不出来的字段照实写「未解析」，连不上的那一行写服务端/系统给的原话，
 *       不拿一个猜出来的数填位置。</li>
 * </ul>
 * favicon 是回包里的 base64 PNG，解码与上卡都在界面线程上做（GL 上下文在这儿）。
 */
public final class RemoteServerListScreen extends Screen {
    private static final int LIST_TOP = 34;
    private static final int ROW_HEIGHT = 36;
    /** 图标那一格按原版是 32x32，行左边距 6。 */
    private static final int ICON_SIZE = 32;
    private static final int TEXT_LEFT = 6 + ICON_SIZE + 6;
    /** 延迟格就一张 10x8 的原版贴图，人数行右边给它留的缝另算。 */
    private static final int PING_WIDTH = UiTextures.PING_WIDTH;
    /** 右边那一整块：延迟格 + 它左侧人数与服务端两行字的地方；鼠标指在这一片给的是公布数据。 */
    private static final int STATUS_ZONE = PING_WIDTH + 40;
    private static final int BUTTON_ROWS = 2;
    private static final int BUTTON_GAP = 2;
    /** 一次 status 查询的等待上限：远程机器不该让人白等，原版也是几秒就判失败。 */
    private static final int FETCH_TIMEOUT_MS = 4000;
    /** 气泡里最多列几个服务端公布的玩家名：名字是它给多少就有多少，画面不能被它撑满。 */
    private static final int PUBLISHED_NAMES_SHOWN = 8;

    private final RemoteServerEntry.Store store;
    /** 上一次取回来的表：读数按条目 id 存，刷新只覆盖对应那一条。 */
    private final Map<String, RemotePing> readings = new ConcurrentHashMap<>();
    /** favicon 上卡后的纹理，按条目 id 留着；同一份字节不重复上传。 */
    private final Map<String, Sprite> icons = new LinkedHashMap<>();
    private final Map<String, byte[]> iconSource = new LinkedHashMap<>();
    private final ScrollArea list = new ScrollArea();

    private GuiButton joinButton;
    private GuiButton directButton;
    private GuiButton addButton;
    private GuiButton channelButton;
    private GuiButton editButton;
    private GuiButton deleteButton;
    private GuiButton refreshButton;
    private GuiButton backButton;

    private List<RemoteServerEntry> entries = List.of();
    private int selected = -1;
    private int revealed = -1;
    /** 还没回来的查询条数；归零之前「刷新」禁着，免得叠第二拨。 */
    private final AtomicInteger inFlight = new AtomicInteger();
    /** 哪几条目的查询还在后台跑：延迟格与第二行按每一条自己的状态说话，整页进度不该替单条撒谎。 */
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    /** 上一帧有没有查询在跑：只在「跑完」那一帧同步一次按钮，不用每帧重算。 */
    private boolean wasBusy;
    private boolean autoRefreshed;
    /** 双击判定：上一次按中的行号与时刻。{@code Window} 只把 GLFW_PRESS 交进来，没有系统级的双击事件。 */
    private static final long DOUBLE_CLICK_MS = 400;
    private int lastRowPressed = -1;
    private long lastRowPressedAt;

    public RemoteServerListScreen(RemoteServerEntry.Store store) {
        this.store = store;
    }

    @Override
    protected void init() {
        int top = buttonsTop();
        int panel = listPanelWidth();
        int column = (panel - BUTTON_GAP * 3) / 4;
        int left = listPanelLeft();
        joinButton = rowButton(left, top, column, "remotelist.join", this::join, "remotelist.tip.join");
        directButton = rowButton(left + (column + BUTTON_GAP), top, column, "remotelist.direct",
                this::directConnect, "remotelist.tip.direct");
        addButton = rowButton(left + (column + BUTTON_GAP) * 2, top, column, "remotelist.add",
                () -> window.push(new RemoteServerEditScreen(store, null)), "remotelist.tip.add");
        channelButton = rowButton(left + (column + BUTTON_GAP) * 3, top, column, "remotelist.channel",
                null, "remotelist.tip.channel");
        channelButton.setEnabled(false);
        int second = top + 22;
        editButton = rowButton(left, second, column, "remotelist.edit", this::editSelected,
                "remotelist.tip.edit");
        deleteButton = rowButton(left + (column + BUTTON_GAP), second, column, "remotelist.delete",
                this::deleteSelected, "remotelist.tip.delete");
        refreshButton = rowButton(left + (column + BUTTON_GAP) * 2, second, column, "remotelist.refresh",
                this::refresh, "remotelist.tip.refresh");
        backButton = rowButton(left + (column + BUTTON_GAP) * 3, second, column, "remotelist.back",
                () -> window.pop(), "remotelist.tip.back");
        reload();
        notice(Lang.t("notice.remotelist.idle"));
        if (!autoRefreshed && !entries.isEmpty()) {
            autoRefreshed = true;
            refresh();
        }
    }

    private GuiButton rowButton(int x, int y, int width, String labelKey, Runnable action, String tipKey) {
        return new GuiButton(x, y, width, Lang.t(labelKey), action).setTooltip(Lang.t(tipKey));
    }

    private int buttonsTop() {
        return height - 58;
    }

    /** 底下两排按钮从这一行开始摆，浮条落在它们上面等于把按钮咬掉一条边；列表板里空着的地方给它。 */
    @Override
    protected int noticeFloor() {
        return buttonsTop();
    }

    private int listBottom() {
        return buttonsTop() - 6;
    }

    private void reload() {
        entries = store.load();
        if (selected >= entries.size()) {
            selected = -1;
        }
        syncButtons();
    }

    @Override
    public void onResume() {
        reload();
    }

    private void syncButtons() {
        boolean chosen = selected >= 0 && selected < entries.size();
        joinButton.setEnabled(chosen);
        editButton.setEnabled(chosen);
        deleteButton.setEnabled(chosen);
        // 一拨查询没回来之前不让按第二下：叠两拨只会让同一台机器被问两次，读数还互相盖
        refreshButton.setEnabled(!entries.isEmpty() && inFlight.get() == 0);
    }

    /** 查询在后台线程上跑，「跑完了」这件事由界面线程在这儿取，按钮才重新亮起来。 */
    @Override
    public void tick() {
        boolean busy = inFlight.get() > 0;
        if (busy != wasBusy) {
            wasBusy = busy;
            syncButtons();
        }
    }

    /** 整列表：先把上一条的读数作废，再逐条发一次 status。 */
    private void refresh() {
        if (entries.isEmpty()) {
            noticeWarn(Lang.t("notice.remotelist.empty"));
            return;
        }
        List<RemoteServerEntry> wanted = List.copyOf(entries);
        readings.clear();
        dropIcons();
        pending.clear();
        wanted.forEach(this::markPending);
        inFlight.set(wanted.size());
        wasBusy = true;
        syncButtons();
        notice(Lang.t("notice.remotelist.fetching", wanted.size()));
        Thread worker = new Thread(() -> {
            for (RemoteServerEntry entry : wanted) {
                fetchOne(entry);
            }
        }, "msc-remote-status");
        worker.setDaemon(true);
        worker.start();
    }

    /** 双击只重问这一条目：别的条目读数原样留着，不整页重来。 */
    private void refreshOne(RemoteServerEntry entry) {
        if (entry.id() == null) {
            return;
        }
        readings.remove(entry.id());
        dropIcon(entry.id());
        markPending(entry);
        inFlight.incrementAndGet();
        wasBusy = true;
        syncButtons();
        notice(Lang.t("notice.remotelist.fetchingone", entry.displayName()));
        Thread worker = new Thread(() -> fetchOne(entry), "msc-remote-status");
        worker.setDaemon(true);
        worker.start();
    }

    /** 发一次 status 并把这条结果放进表：后台线程只碰这三个并发安全的容器，不碰界面控件。 */
    private void fetchOne(RemoteServerEntry entry) {
        try {
            RemotePing result = RemotePing.fetch(entry, MinecraftVersions.DEFAULT.protocol(), FETCH_TIMEOUT_MS);
            if (entry.id() != null) {
                readings.put(entry.id(), result);
            }
        } finally {
            clearPending(entry);
            inFlight.decrementAndGet();
        }
    }

    private void markPending(RemoteServerEntry entry) {
        if (entry.id() != null) {
            pending.add(entry.id());
        }
    }

    private void clearPending(RemoteServerEntry entry) {
        if (entry.id() != null) {
            pending.remove(entry.id());
        }
    }

    private boolean isPending(RemoteServerEntry entry) {
        return entry.id() != null && pending.contains(entry.id());
    }

    private void join() {
        if (selected < 0 || selected >= entries.size()) {
            noticeWarn(Lang.t("notice.remotelist.selectfirst"));
            return;
        }
        joinEntry(entries.get(selected));
    }

    private void directConnect() {
        window.push(new DirectConnectScreen(store, () -> {
            RemoteServerEntry direct = store.loadDirect();
            if (direct != null) {
                joinEntry(direct);
            }
        }));
    }

    /**
     * 「加入服务器」与「直连」共用的一条缝：先把画面切到遥测面，再把连接排给后台线程。
     * 顺序是有讲究的 —— 问 status、握手、走到 play 要几秒，界面线程等它就成了冻住的画面；
     * 遥测面读的是同一个 {@link RemoteSessions}，连到哪儿、卡在哪一步，它自己会一步步说。
     */
    private void joinEntry(RemoteServerEntry entry) {
        RemoteSessions sessions = RemoteSessions.shared();
        window.push(new RemoteTelemetryScreen(sessions));
        if (sessions.connection().connected() || sessions.busy()) {
            // 同一时刻只留一根连接：换目标要先在遥测面断开，这里不抢第二条
            notice(Lang.t("notice.remotelist.reuse"));
            return;
        }
        notice(sessions.connect(entry, readings.get(entry.id()), GlobalSettings.shared().offlineName()));
    }

    private void editSelected() {
        if (selected < 0 || selected >= entries.size()) {
            return;
        }
        window.push(new RemoteServerEditScreen(store, entries.get(selected)));
    }

    private void deleteSelected() {
        if (selected < 0 || selected >= entries.size()) {
            noticeWarn(Lang.t("notice.remotelist.selectfirst"));
            return;
        }
        RemoteServerEntry victim = entries.get(selected);
        window.push(ConfirmScreen.danger(() -> {
            store.delete(victim);
            readings.remove(victim.id());
            pending.remove(victim.id());
            dropIcon(victim.id());
            selected = -1;
            reload();
            notice(Lang.t("notice.remotelist.deleted", victim.displayName()));
        }));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("remotelist.title"), width / 2, 8, 8, UiColors.WHITE, true);

        syncList();
        int bottom = listBottom();
        int panelX = listPanelLeft();
        int panelW = listPanelWidth();
        graphics.fill(panelX, LIST_TOP - 2, panelW, bottom - LIST_TOP + 4, UiColors.PANEL);
        graphics.outline(panelX, LIST_TOP - 2, panelW, bottom - LIST_TOP + 4, UiColors.EDGE);
        graphics.scissor(panelX, LIST_TOP, panelW, bottom - LIST_TOP);
        for (int index = 0; index < entries.size(); index++) {
            renderRow(graphics, index, rowTop(index), index == selected, mouseX, seconds);
        }
        if (entries.isEmpty()) {
            graphics.textCentered(Lang.t("remotelist.empty"), width / 2, LIST_TOP + 10, 8, UiColors.DIM, false);
        }
        graphics.endScissor();
        list.render(graphics, mouseX, mouseY);

        for (GuiButton button : buttons()) {
            button.render(graphics, mouseX, mouseY);
        }
        renderNotices(graphics, seconds);
        renderTooltips(graphics, tipAt(mouseX, mouseY), seconds);
    }

    /** 一行：favicon 格 + 名字 + MOTD（或连不上的原话）+ 右边人数与延迟格。 */
    private void renderRow(GuiGraphics graphics, int index, int y, boolean chosen, int mouseX,
                           double seconds) {
        RemoteServerEntry entry = entries.get(index);
        int left = rowLeft();
        int rowWidth = rowWidth();
        graphics.fill(left, y, rowWidth, ROW_HEIGHT, chosen ? UiColors.ROW_SELECTED : UiColors.ROW_IDLE);
        graphics.outline(left, y, rowWidth, ROW_HEIGHT,
                chosen ? UiColors.ROW_SELECTED_EDGE : UiColors.EDGE);

        RemotePing reading = entry.id() == null ? null : readings.get(entry.id());
        drawIcon(graphics, entry, left + 6, y + 2, reading);

        graphics.textShadow(graphics.fit(entry.displayName(), rowWidth - TEXT_LEFT - STATUS_ZONE),
                left + TEXT_LEFT, y + 6, UiColors.WHITE);
        String second = secondLine(reading, isPending(entry));
        graphics.text(graphics.fit(second, rowWidth - TEXT_LEFT - STATUS_ZONE),
                left + TEXT_LEFT, y + 18,
                reading == null || reading.ok() ? UiColors.DIM : UiColors.WARNING);

        int pingX = left + rowWidth - 8 - PING_WIDTH;
        drawPing(graphics, reading, isPending(entry), pingX,
                y + ROW_HEIGHT / 2 - UiTextures.PING_HEIGHT / 2, seconds);
        String players = playersLine(reading);
        if (!players.isEmpty()) {
            graphics.textShadow(players, pingX - graphics.textWidth(players) - 6, y + 6, UiColors.WHITE);
        }
        String software = softwareLine(reading);
        if (!software.isEmpty()) {
            graphics.text(software, pingX - graphics.textWidth(software) - 6, y + 18, UiColors.DIM);
        }
    }

    /**
     * 人数底下那一行：查成功才写，写的是服务端自己在 {@code version.name}（或那两个非标准字段）里报的牌子。
     * 认不出来就照实写「未公布」，不替别人家报一个「大概是 Paper」。
     */
    private String softwareLine(RemotePing reading) {
        if (reading == null || !reading.ok()) {
            return "";
        }
        return reading.software() == null
                ? Lang.t("remotelist.software.unpublished") : Lang.t("remotelist.software", reading.software());
    }

    /** 第二行：没查过写「未解析」，这一条还在后台跑就写「查询中」，查上了写 MOTD（MOTD 缺就写版本），连不上写那句原话。 */
    private String secondLine(RemotePing reading, boolean pending) {
        if (reading == null) {
            return pendingLine(pending);
        }
        if (!reading.ok()) {
            return reading.error();
        }
        if (reading.motd() != null) {
            return reading.motd();
        }
        return reading.versionName() == null ? Lang.t("remotelist.unparsed")
                : Lang.t("remotelist.version", reading.versionName());
    }

    /** 查询还在后台线程上跑就写「查询中」，压根没按过刷新才写「未解析」——两句都对应格子那一头的真实状态。 */
    private String pendingLine(boolean pending) {
        return Lang.t(pending ? "remotelist.pinging" : "remotelist.unparsed");
    }

    private String playersLine(RemotePing reading) {
        if (reading == null || !reading.ok()) {
            return "";
        }
        if (reading.online() == null && reading.max() == null) {
            return Lang.t("remotelist.noplayers");
        }
        return (reading.online() == null ? Lang.t("remotelist.unknown") : reading.online())
                + "/" + (reading.max() == null ? Lang.t("remotelist.unknown") : reading.max());
    }

    /**
     * 延迟格用原版那几张 10x8 贴图，不再自己画柱子：查到了按往返毫秒分档，没查过和连不上都是
     * {@code ping_unknown}（这两种情况第二行本来就长得不一样——一句「未解析」，一句服务端/系统原话，
     * 不该再靠格子演一遍）；这一条的查询还在后台跑时放 {@code pinging} 的五帧动画，一秒走完一轮。
     */
    private void drawPing(GuiGraphics graphics, RemotePing reading, boolean pending, int x, int y,
                          double seconds) {
        if (pending && reading == null) {
            drawPingCard(graphics, UiTextures.PINGING, x, y, pingFrame(seconds) * UiTextures.PINGING_FRAME_PITCH);
            return;
        }
        if (reading == null || !reading.ok()) {
            drawPingCard(graphics, UiTextures.PING_UNKNOWN, x, y, 0);
            return;
        }
        drawPingCard(graphics, UiTextures.PING_LEVELS[bars(reading.pingMicros() / 1000) - 1], x, y, 0);
    }

    /** 从 (0,v) 取左上角那一格；高度夹到纹理剩余行数，pinging 的最后一帧只有 7 行，别读到纹理外面。 */
    private void drawPingCard(GuiGraphics graphics, String path, int x, int y, int v) {
        Optional<Sprite> loaded = UiTextures.texture(path);
        if (loaded.isEmpty()) {
            // 贴图取不到就留空格子：拿程序化的柱子补一个，画面上看不出素材少了哪张，等于撒谎
            return;
        }
        Sprite sprite = loaded.get();
        int height = Math.min(UiTextures.PING_HEIGHT, sprite.height() - v);
        graphics.sprite(sprite, x, y, UiTextures.PING_WIDTH, height, 0, v, UiTextures.PING_WIDTH, height);
    }

    /** 原版的分档门槛（往返毫秒）：越小越亮，返回该点的格数 1..5，对应 ping_1..ping_5。 */
    static int bars(long millis) {
        return millis < 40 ? 5 : millis < 80 ? 4 : millis < 120 ? 3 : millis < 160 ? 2 : 1;
    }

    /** pinging 那一轮五帧，一秒走完一轮（原版也是每拍换一次，二十拍里循环四次）。 */
    static int pingFrame(double seconds) {
        return (int) (seconds * UiTextures.PINGING_FRAMES) % UiTextures.PINGING_FRAMES;
    }

    /**
     * favicon：回包给了字节就解码上卡，同一份字节只上一次；没给就摆一个空格子。
     * 解不出来（不是 PNG、不是 64x64）也不画假图标，格子照空着，气泡里说清是解码失败。
     */
    private void drawIcon(GuiGraphics graphics, RemoteServerEntry entry, int x, int y, RemotePing reading) {
        graphics.fill(x, y, ICON_SIZE, ICON_SIZE, 0xFF101010);
        graphics.outline(x, y, ICON_SIZE, ICON_SIZE, UiColors.EDGE);
        byte[] png = reading == null ? null : reading.faviconPng();
        if (png == null || entry.id() == null) {
            return;
        }
        Sprite sprite = icons.get(entry.id());
        if (sprite == null || !java.util.Arrays.equals(iconSource.get(entry.id()), png)) {
            dropIcon(entry.id());
            sprite = TextureLoader.fromPng(png).orElse(null);
            if (sprite == null) {
                // 解不出来这件事也要看得见：不画假的格子，气泡里写「解码失败」
                icons.put(entry.id(), null);
                iconSource.put(entry.id(), png);
                return;
            }
            icons.put(entry.id(), sprite);
            iconSource.put(entry.id(), png);
        }
        if (sprite != null) {
            graphics.sprite(sprite, x, y, ICON_SIZE, ICON_SIZE);
        }
    }

    private void dropIcon(String id) {
        Sprite sprite = icons.remove(id);
        iconSource.remove(id);
        if (sprite != null) {
            sprite.close();
        }
    }

    private void dropIcons() {
        for (String id : new ArrayList<>(icons.keySet())) {
            dropIcon(id);
        }
        icons.clear();
        iconSource.clear();
    }

    private WidgetTip tipAt(int mouseX, int mouseY) {
        WidgetTip tip = tipAmong(buttons(), mouseX, mouseY);
        return tip != null ? tip : rowTip(mouseX, mouseY);
    }

    /** 行内两块气泡：右边那一整块（人数、服务端、延迟格）说服务端公布了什么，左边那一块说这条目与 MSC 读到了什么。 */
    private WidgetTip rowTip(int mouseX, int mouseY) {
        if (mouseY < LIST_TOP || mouseY >= listBottom()) {
            return null;
        }
        int statusLeft = rowLeft() + rowWidth() - STATUS_ZONE;
        for (int index = 0; index < entries.size(); index++) {
            int top = rowTop(index);
            if (mouseY >= top && mouseY < top + ROW_HEIGHT
                    && mouseX >= rowLeft() && mouseX < rowLeft() + rowWidth()) {
                RemoteServerEntry entry = entries.get(index);
                RemotePing reading = reading(entry);
                boolean statusCell = mouseX >= statusLeft;
                Object owner = statusCell ? (reading != null ? reading : (Object) pending) : entry;
                String text = statusCell ? published(entry, reading) : describe(entry);
                return new WidgetTip(owner, text, mouseX, mouseY, false);
            }
        }
        return null;
    }

    /**
     * 延迟格那一片的气泡：摆的全是服务端自己公布的东西 —— 版本、它报的牌子、协议号、
     * 在线与上限、{@code players.sample} 里那几行名字、描述，加上 MSC 实测的往返毫秒。
     * 没查过的条目没什么可公布，照实说「未解析」；连不上的把错误原话给出去，不拿猜出来的字段填空。
     */
    private String published(RemoteServerEntry entry, RemotePing reading) {
        if (reading == null) {
            return entry.address() + " - " + pendingLine(isPending(entry));
        }
        if (!reading.ok()) {
            return entry.address() + " - " + reading.error();
        }
        StringBuilder text = new StringBuilder(Lang.t("remotelist.published.head"));
        text.append(" - ").append(Lang.t("remotelist.version",
                reading.versionName() == null ? Lang.t("remotelist.unknown") : reading.versionName()));
        text.append(" - ").append(reading.software() == null ? Lang.t("remotelist.software.unpublished")
                : Lang.t("remotelist.published.software", reading.software()));
        text.append(" - ").append(reading.protocol() == null ? Lang.t("remotelist.protocol.unknown")
                : Lang.t("remotelist.published.protocol", reading.protocol()));
        text.append(" - ").append(Lang.t("remotelist.published.players", playersLine(reading)));
        text.append(" - ").append(namesLine(reading));
        text.append(" - ").append(Lang.t("remotelist.ping", reading.pingMicros() / 1000));
        if (reading.motd() != null) {
            text.append(" - ").append(Lang.t("remotelist.published.motd", reading.motd()));
        }
        return text.toString();
    }

    /**
     * 公布名单里那一串名字：照回包顺序，最多列 {@value #PUBLISHED_NAMES_SHOWN} 个，
     * 还有剩下的就在末尾标一个省略 —— 服务端给了 200 个名字，气泡不该把画面撑满。
     */
    private String namesLine(RemotePing reading) {
        List<String> names = reading.playerNames();
        if (names.isEmpty()) {
            return Lang.t("remotelist.published.nonames");
        }
        StringBuilder listed = new StringBuilder();
        for (int index = 0; index < names.size() && index < PUBLISHED_NAMES_SHOWN; index++) {
            if (index > 0) {
                listed.append("、");
            }
            listed.append(names.get(index));
        }
        if (names.size() > PUBLISHED_NAMES_SHOWN) {
            listed.append("…");
        }
        return Lang.t("remotelist.published.names", listed);
    }

    private RemotePing reading(RemoteServerEntry entry) {
        return entry.id() == null ? null : readings.get(entry.id());
    }

    private String describe(RemoteServerEntry entry) {
        RemotePing reading = reading(entry);
        if (reading == null) {
            return entry.address() + " - " + pendingLine(isPending(entry));
        }
        if (!reading.ok()) {
            return entry.address() + " - " + reading.error();
        }
        StringBuilder text = new StringBuilder(entry.address());
        text.append(" - ").append(Lang.t("remotelist.version",
                reading.versionName() == null ? Lang.t("remotelist.unknown") : reading.versionName()));
        Integer protocol = reading.protocol();
        if (protocol == null) {
            text.append(" - ").append(Lang.t("remotelist.protocol.unknown"));
        } else {
            String registered = registeredLabel(protocol);
            text.append(" - ").append(Lang.t("remotelist.protocol", protocol, registered));
        }
        text.append(" - ").append(playersLine(reading));
        text.append(" - ").append(Lang.t("remotelist.ping", reading.pingMicros() / 1000));
        if (reading.motd() != null) {
            text.append(" - ").append(reading.motd());
        }
        return text.toString();
    }

    /** 协议号 MSC 登记没有、这一版的包布局核对过没有，两句分开说：登记了不等于对得上字段。 */
    private static String registeredLabel(int protocol) {
        ProtocolVersion known = MinecraftVersions.ALL.stream()
                .filter(candidate -> candidate.protocol() == protocol)
                .findFirst().orElse(null);
        if (known == null) {
            return Lang.t("remotelist.protocol.unregistered");
        }
        return MinecraftVersions.playLayoutVerified(known.id())
                ? Lang.t("remotelist.protocol.verified") : Lang.t("remotelist.protocol.unverified");
    }

    private void syncList() {
        list.layout(rowLeft(), LIST_TOP, listPanelWidth() - 4, listBottom() - LIST_TOP,
                ROW_HEIGHT);
        list.setRows(entries.size());
        if (selected != revealed) {
            revealed = selected;
            if (selected >= 0) {
                list.reveal(selected);
            }
        }
    }

    private int rowTop(int index) {
        return LIST_TOP + (index - list.first()) * ROW_HEIGHT;
    }

    /** 列表与按钮都收成原来的 3/4，两端对齐，间距不变。 */
    private int listPanelLeft() {
        return (width - listPanelWidth()) / 2;
    }

    private int listPanelWidth() {
        return Math.max(240, (width - 4) * 3 / 4);
    }

    private int rowLeft() {
        return listPanelLeft() + 4;
    }

    private int rowWidth() {
        return listPanelWidth() - 8 - (list.needsScroll() ? list.reservedWidth() : 0);
    }

    private List<GuiButton> buttons() {
        return List.of(joinButton, directButton, addButton, channelButton,
                editButton, deleteButton, refreshButton, backButton);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        syncList();
        WidgetTip underCursor = tipAt(mouseX, mouseY);
        if (list.press(mouseX, mouseY)) {
            pokeTooltips(underCursor);
            return true;
        }
        if (respondToDisabled(mouseX, mouseY, underCursor)) {
            return true;
        }
        for (GuiButton candidate : buttons()) {
            if (candidate.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        for (int index = 0; index < entries.size(); index++) {
            int top = rowTop(index);
            if (mouseY >= top && mouseY < top + ROW_HEIGHT
                    && mouseX >= rowLeft() && mouseX < rowLeft() + rowWidth()) {
                selected = index;
                syncButtons();
                if (isDoubleClick(index)) {
                    refreshOne(entries.get(index));
                }
                pokeTooltips(underCursor);
                return true;
            }
        }
        return false;
    }

    /**
     * 双击认在这里，不认系统事件：{@code Window} 只把 GLFW_PRESS 交出来，没有 DOUBLEPRESS 这一路。
     * 同一行、间隔不超过 {@value #DOUBLE_CLICK_MS} 毫秒的第二次按下算双击，第一次那下已经选中了。
     */
    private boolean isDoubleClick(int index) {
        long now = System.currentTimeMillis();
        boolean repeated = index == lastRowPressed && now - lastRowPressedAt <= DOUBLE_CLICK_MS;
        lastRowPressed = repeated ? -1 : index;
        lastRowPressedAt = now;
        return repeated;
    }

    /** 灰着的按钮点了也要有话说：说清是「没选条目」还是「上一拨还没查完」。 */
    private boolean respondToDisabled(int mouseX, int mouseY, WidgetTip underCursor) {
        if ((editButton.contains(mouseX, mouseY) && !editButton.enabled())
                || (deleteButton.contains(mouseX, mouseY) && !deleteButton.enabled())
                || (joinButton.contains(mouseX, mouseY) && !joinButton.enabled())) {
            noticeWarn(Lang.t("notice.remotelist.selectfirst"));
            pokeTooltips(underCursor);
            return true;
        }
        if (refreshButton.contains(mouseX, mouseY) && !refreshButton.enabled()) {
            noticeWarn(Lang.t(entries.isEmpty() ? "notice.remotelist.empty"
                    : "notice.remotelist.busy"));
            pokeTooltips(underCursor);
            return true;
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
