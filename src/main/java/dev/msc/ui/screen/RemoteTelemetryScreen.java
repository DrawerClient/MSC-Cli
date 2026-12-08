package dev.msc.ui.screen;

import dev.msc.bridge.RemoteConnection;
import dev.msc.bridge.RemoteSessions;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiSlider;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.RowWidget;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;
import dev.msc.ui.WidgetTip;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 远程遥测面：连上**别人开的**服务端之后，MSC 看得见的那几样东西。
 *
 * 排布照 {@link FocusRunScreen} 的焦点视角那一面（顶上几行读数、中间日志框、走动/转视角一叠、
 * 输入框、底下两行按钮），控件层整个复用；措辞与走动那一叠的标签也直接取 {@code run.focus.*}
 * 那些词条 —— 同一件事在原版语境里就该是同一个词。
 *
 * 和焦点那一面有三处实打实的差别，这一页不装：
 * <ul>
 *   <li>没有服务端对象那一侧的读数（堆、tick 线程、MSCFocus 版本），远程机器上 MSC 只有 socket；</li>
 *   <li>没有临时提权与接管：那是焦点服务端那一半的特权，远程服务端给不给权限由它说了算；</li>
 *   <li>不画远程世界：远程区块解析属 M4，明确没排期，所以这一页摆的是包计数与位置读数，
 *       不是假的第一人称画面。</li>
 * </ul>
 *
 * 读数每 {@value #READ_INTERVAL_MS} 毫秒刷一次；界面线程只做「取一份副本」和「往队列里放活儿」，
 * 收发都在 {@link RemoteConnection} 自己的泵线程上。
 */
public final class RemoteTelemetryScreen extends Screen {
    private static final int LOG_ROW = 10;
    private static final int BODY_TOP = 118;
    private static final int BODY_BOTTOM_OFFSET = 94;
    private static final int STRIP_GAP = 2;
    private static final int SLIDER_MIN_WIDTH = 96;
    /** 包计数一次摆几行：再多这一叠就没法在逻辑高度 240 里摆下走动那一叠。 */
    private static final int PACKET_COUNT_LINES = 6;
    /** 节流：泵线程一直在写，界面每半秒取一份副本就够读，不必逐帧拷。 */
    private static final long READ_INTERVAL_MS = 500;

    private final RemoteSessions sessions;
    private final RemoteConnection connection;
    private final boolean roomHost;

    private GuiTextField input;
    private GuiButton probeButton;
    private GuiButton refreshButton;
    private GuiButton viewButton;
    private GuiButton disconnectButton;
    private GuiButton backButton;
    private GuiButton roomButton;
    private GuiButton playButton;
    private GuiButton terrainButton;
    private GuiButton interactButton;
    private final List<GuiButton> walkButtons = new ArrayList<>();
    private final List<GuiButton> lookButtons = new ArrayList<>();
    private GuiSlider stepSlider;
    private GuiSlider turnSlider;
    private double stepBlocks = 1.0;
    private double turnDegrees = 15.0;
    private int stripTop;

    /** false = 原始日志，true = 包计数 —— 同一帧只画一面，两块地盘是同一个框。 */
    private boolean countsView;
    private final ScrollArea body = new ScrollArea();
    private boolean followTail = true;
    private int bodyTop;
    private int bodyBottom;
    private int bodyRows;
    private List<String> logLines = List.of();
    private List<String> countLines = List.of();
    private String stateLine = "";
    private String targetLine = "";
    private String identityLine = "";
    private String encryptionLine = "";
    private String keyLine = "";
    private String positionLine = "";
    private String latencyLine = "";
    private String sessionLine = "";
    private String entityLine = "";
    private String blockLine = "";
    private long lastReadMs;

    public RemoteTelemetryScreen(RemoteSessions sessions) {
        this(sessions, false);
    }

    public RemoteTelemetryScreen(RemoteSessions sessions, boolean roomHost) {
        this.sessions = sessions;
        this.connection = sessions.connection();
        this.roomHost = roomHost;
    }

    @Override
    protected void init() {
        input = new GuiTextField(width / 2 - 150, height - 86, 300, "");
        input.onSubmit(this::sendText);
        int gap = 2;
        // 五列一排：逻辑宽度最窄 427 的机器上也要摆得下，钮宽跟着窗口走而不是钉死 HALF_WIDTH
        int buttonWidth = Math.max(70, (width - 16 - gap * 4) / 5);
        int rowWidth = buttonWidth * 5 + gap * 4;
        int actionLeft = (width - rowWidth) / 2;
        int topRow = height - 50;
        int bottomRow = height - 26;
        probeButton = new GuiButton(actionLeft, topRow, buttonWidth,
                Lang.t("remotetelemetry.probe"), this::probeLatency)
                .setTooltip(Lang.t("remotetelemetry.tip.probe"));
        refreshButton = new GuiButton(actionLeft + buttonWidth + gap, topRow, buttonWidth,
                Lang.t("remotetelemetry.refresh"), this::readNow)
                .setTooltip(Lang.t("remotetelemetry.tip.refresh"));
        viewButton = new GuiButton(actionLeft + (buttonWidth + gap) * 2, topRow, buttonWidth,
                Lang.t(countsView ? "remotetelemetry.view.counts" : "remotetelemetry.view.log"),
                this::toggleView).setTooltip(Lang.t("remotetelemetry.tip.view"));
        disconnectButton = new GuiButton(actionLeft + (buttonWidth + gap) * 3, topRow,
                buttonWidth, Lang.t("remotetelemetry.disconnect"), this::disconnect)
                .setDangerTooltip(Lang.t("remotetelemetry.tip.disconnect"));
        backButton = new GuiButton(actionLeft, bottomRow, buttonWidth,
                Lang.t("remotetelemetry.back"), this::goBack)
                .setTooltip(Lang.t("remotetelemetry.tip.back"));
        roomButton = new GuiButton(actionLeft + buttonWidth + gap, bottomRow, buttonWidth,
                Lang.t("remotetelemetry.room"), this::openRoomManagement)
                .setTooltip(Lang.t("remotetelemetry.tip.room"));
        playButton = new GuiButton(actionLeft + (buttonWidth + gap) * 2, bottomRow,
                buttonWidth, Lang.t("remotetelemetry.play"), this::launchGame)
                .setTooltip(Lang.t("remotetelemetry.tip.play"));
        terrainButton = new GuiButton(actionLeft + (buttonWidth + gap) * 3, bottomRow,
                buttonWidth, Lang.t("remotetelemetry.terrain"), this::openTerrain)
                .setTooltip(Lang.t("remotetelemetry.tip.terrain"));
        interactButton = new GuiButton(actionLeft + (buttonWidth + gap) * 4, bottomRow,
                buttonWidth, Lang.t("remotetelemetry.interact"), this::openInteract)
                .setTooltip(Lang.t("remotetelemetry.tip.interact"));
        buildStrip();
        readNow();
        notice(Lang.t("notice.remotetelemetry.idle"));
    }

    private void launchGame() {
        if (!connection.connected() || connection.entry() == null) {
            noticeWarn(Lang.t("remotetelemetry.play.notConnected"));
            return;
        }
        var result = dev.msc.client.RemoteGameLauncher.launch(connection.entry().address());
        if (result.ok()) {
            notice(Lang.t("remotetelemetry.play.started", result.version(),
                    connection.entry().address()));
        } else {
            noticeWarn(Lang.t("remotetelemetry.play.failed", result.error()));
        }
    }

    private void openTerrain() {
        window.push(new RemoteTerrainScreen(connection));
    }

    private void openRoomManagement() {
        window.push(new RoomManagementScreen(connection, roomHost));
    }

    /** 交互面：挥、挖、放、攻击、换手、容器点槽 —— 参数全在那一页上摆着。 */
    private void openInteract() {
        window.push(new RemoteInteractScreen(connection));
    }

    private void toggleView() {
        countsView = !countsView;
        viewButton.setLabel(Lang.t(countsView ? "remotetelemetry.view.counts" : "remotetelemetry.view.log"));
        followTail = true;
    }

    private void probeLatency() {
        notice(connection.pingLatency());
        readNow();
    }

    private void disconnect() {
        notice(connection.disconnect());
        readNow();
    }

    /** 返回只关这一页；连接还在跑 —— 那句话得写在气泡里，别让「返回」被当成「断开」。 */
    private void goBack() {
        if (connection.connected() || sessions.busy()) {
            notice(Lang.t("notice.remotetelemetry.leftopen"));
        }
        window.pop();
    }

    /**
     * 输入框里的一条话：开头是 {@code /} 当命令发，其余当聊天发。
     * 返回的那句只说「排没排上」，服务端认不认要回来看日志 —— 强制签名的服务端会把聊天拒掉。
     */
    private void sendText() {
        String line = input.value().trim();
        if (line.isEmpty()) {
            notice(Lang.t("notice.remotetelemetry.empty"));
            return;
        }
        notice(line.startsWith("/") ? connection.sendCommand(line.substring(1)) : connection.sendChat(line));
        input.setValue("");
    }

    @Override
    public void tick() {
        if (System.currentTimeMillis() - lastReadMs > READ_INTERVAL_MS) {
            readNow();
        }
    }

    private void readNow() {
        lastReadMs = System.currentTimeMillis();
        logLines = connection.recentLog();
        countLines = connection.packetCountLines(PACKET_COUNT_LINES);
        stateLine = connection.describe();
        targetLine = connection.targetLine();
        identityLine = connection.identityLine();
        encryptionLine = connection.encryptionLine();
        keyLine = connection.chatKeyLine();
        positionLine = connection.positionLine();
        latencyLine = connection.latencyLine();
        sessionLine = connection.sessionLine();
        entityLine = connection.entityLine();
        blockLine = connection.blockLine();
        boolean up = connection.connected() || sessions.busy();
        probeButton.setEnabled(up);
        disconnectButton.setEnabled(connection.connected());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);

        graphics.textCentered(Lang.t("remotetelemetry.title"), width / 2, 12, 8, UiColors.WHITE, true);
        graphics.textCentered(Lang.t("remotetelemetry.state", stateLine), width / 2, 24, 8, UiColors.HINT, false);
        graphics.textCentered(Lang.t("remotetelemetry.target", targetLine), width / 2, 33, 8, UiColors.LOG_TEXT,
                false);
        graphics.textCentered(Lang.t("remotetelemetry.identity", identityLine), width / 2, 42, 8, UiColors.DIM,
                false);
        // 加密那一行按语义上色：装上 AES 才是绿，其余（未加密、公钥读不出、会话服务器不认）都是进不了在线服的红
        graphics.textCentered(Lang.t("remotetelemetry.encryption", encryptionLine), width / 2, 51, 8,
                encryptionLine.startsWith("AES") ? UiColors.GREEN : UiColors.WARNING, false);
        // 档案钥匙按语义上色：公告过才算绿（能签名字进强制签名的服），取不到/没公告都是黄
        graphics.textCentered(Lang.t("remotetelemetry.chatkey", keyLine), width / 2, 60, 8,
                connection.chatKeyAnnounced() ? UiColors.GREEN : UiColors.WARNING, false);
        graphics.textCentered(Lang.t("remotetelemetry.position", positionLine), width / 2, 69, 8, UiColors.DIM,
                false);
        graphics.textCentered(Lang.t("remotetelemetry.latency", latencyLine), width / 2, 78, 8, UiColors.DIM,
                false);
        graphics.textCentered(Lang.t("remotetelemetry.session", sessionLine), width / 2, 87, 8, UiColors.DIMMER,
                false);
        graphics.textCentered(Lang.t("remotetelemetry.entity", entityLine), width / 2, 96, 8, UiColors.DIMMER,
                false);
        graphics.textCentered(Lang.t("remotetelemetry.block", blockLine), width / 2, 105, 8, UiColors.DIMMER,
                false);

        int bottom = height - BODY_BOTTOM_OFFSET;
        int stripHeight = GuiButton.HEIGHT * 2 + STRIP_GAP;
        stripTop = Math.max(BODY_TOP + 20, Math.min(bottom - 4, input.y() - 14) - stripHeight);
        layoutStrip();
        graphics.fill(6, BODY_TOP, width - 12, bottom - BODY_TOP, UiColors.LOG_PANEL);
        graphics.outline(6, BODY_TOP, width - 12, bottom - BODY_TOP, UiColors.EDGE);

        List<String> shown = countsView ? countLines : logLines;
        int top = BODY_TOP + 2;
        int height_ = bottom - BODY_TOP - 4;
        if (countsView) {
            graphics.text(Lang.t("remotetelemetry.packets", PACKET_COUNT_LINES), 8, BODY_TOP - 10, UiColors.DIM);
        }
        renderBody(graphics, 8, top, width - 16, height_, shown, mouseX, mouseY);

        for (RowWidget widget : stripWidgets()) {
            widget.render(graphics, mouseX, mouseY);
        }
        if (input.y() - 11 >= stripTop + stripHeight + 2) {
            graphics.text(Lang.t("remotetelemetry.input"), input.x(), input.y() - 11, UiColors.DIM);
        }
        input.render(graphics, seconds);

        for (GuiButton button : buttons()) {
            button.render(graphics, mouseX, mouseY);
        }
        renderNotices(graphics, seconds);
        renderTooltips(graphics, tipAmong(tippables(), mouseX, mouseY), seconds);
    }

    /** 底下两排按钮从 {@code height - 50} 起：浮条报到这里为止，不然长句子会把「延迟探测」咬掉一条边。 */
    @Override
    protected int noticeFloor() {
        return height - 50;
    }

    private void buildStrip() {
        walkButtons.clear();
        walkButtons.add(stripButton("run.focus.forward", "run.focus.tip.forward",
                () -> connection.moveForward(stepBlocks)));
        walkButtons.add(stripButton("run.focus.back", "run.focus.tip.back",
                () -> connection.moveForward(-stepBlocks)));
        walkButtons.add(stripButton("run.focus.left", "run.focus.tip.left",
                () -> connection.strafe(-stepBlocks)));
        walkButtons.add(stripButton("run.focus.right", "run.focus.tip.right",
                () -> connection.strafe(stepBlocks)));
        walkButtons.add(stripButton("run.focus.up", "run.focus.tip.up",
                () -> connection.rise(stepBlocks)));
        walkButtons.add(stripButton("run.focus.down", "run.focus.tip.down",
                () -> connection.rise(-stepBlocks)));
        lookButtons.clear();
        lookButtons.add(stripButton("run.focus.yawleft", "run.focus.tip.yawleft",
                () -> connection.turn(-turnDegrees, 0)));
        lookButtons.add(stripButton("run.focus.yawright", "run.focus.tip.yawright",
                () -> connection.turn(turnDegrees, 0)));
        lookButtons.add(stripButton("run.focus.pitchup", "run.focus.tip.pitchup",
                () -> connection.turn(0, -turnDegrees)));
        lookButtons.add(stripButton("run.focus.pitchdown", "run.focus.tip.pitchdown",
                () -> connection.turn(0, turnDegrees)));
        // 起飞这一枚不能照抄焦点那面的气泡：远程服务端没有「临时提权」，能不能飞是它自己给的
        lookButtons.add(stripButton("run.focus.flybtn", "remotetelemetry.tip.fly",
                () -> connection.startFlying()));
        stepSlider = new GuiSlider(Lang.t("run.focus.step"), 0.25, 8, 0.25, stepBlocks,
                value -> String.format("%.2f 格", value), value -> stepBlocks = value)
                        .setTooltip(Lang.t("run.focus.tip.step"));
        turnSlider = new GuiSlider(Lang.t("run.focus.turn"), 1, 90, 1, turnDegrees,
                value -> String.format("%.0f 度", value), value -> turnDegrees = value)
                        .setTooltip(Lang.t("run.focus.tip.turn"));
    }

    private GuiButton stripButton(String labelKey, String tooltipKey, Supplier<String> action) {
        return new GuiButton(0, 0, GuiButton.HALF_WIDTH, Lang.t(labelKey), () -> notice(action.get()))
                .setTooltip(Lang.t(tooltipKey));
    }

    private void layoutStrip() {
        int inner = width - 16;
        int sliderWidth = Math.max(SLIDER_MIN_WIDTH, Math.min(150, inner / 4));
        int buttonWidth = Math.max(40, (inner - sliderWidth - STRIP_GAP * 6) / 6);
        int x = 8;
        for (GuiButton button : walkButtons) {
            button.setBounds(x, stripTop, buttonWidth);
            x += buttonWidth + STRIP_GAP;
        }
        stepSlider.setBounds(x, stripTop, Math.max(sliderWidth, width - 8 - x));
        int secondRow = stripTop + GuiButton.HEIGHT + STRIP_GAP;
        x = 8;
        for (GuiButton button : lookButtons) {
            button.setBounds(x, secondRow, buttonWidth);
            x += buttonWidth + STRIP_GAP;
        }
        turnSlider.setBounds(x, secondRow, Math.max(sliderWidth, width - 8 - x));
    }

    /** 正文：原始日志与包计数共用一个滚动槽，跟着尾巴走；往上翻就停住。 */
    private void renderBody(GuiGraphics graphics, int x, int y, int width, int height, List<String> lines,
                            int mouseX, int mouseY) {
        bodyTop = y;
        bodyBottom = y + height;
        body.layout(x, y, width, height, LOG_ROW);
        body.setRows(lines.size());
        bodyRows = lines.size();
        if (followTail && !lines.isEmpty()) {
            body.reveal(lines.size() - 1);
        }
        followTail = body.first() + body.visibleRows() >= lines.size();
        graphics.scissor(x, y, width, height);
        int limit = width - 6 - (body.needsScroll() ? body.reservedWidth() : 0);
        int rowY = y + 1;
        for (int index = body.first(); index < lines.size() && rowY + LOG_ROW <= y + height; index++) {
            graphics.text(graphics.fit(lines.get(index), limit), x + 2, rowY, UiColors.LOG_TEXT);
            rowY += LOG_ROW;
        }
        graphics.endScissor();
        body.render(graphics, mouseX, mouseY);
    }

    private List<GuiButton> buttons() {
        return List.of(probeButton, refreshButton, viewButton, disconnectButton, backButton,
                roomButton, playButton, terrainButton, interactButton);
    }

    private List<RowWidget> stripWidgets() {
        List<RowWidget> widgets = new ArrayList<>();
        widgets.addAll(walkButtons);
        widgets.addAll(lookButtons);
        widgets.add(stepSlider);
        widgets.add(turnSlider);
        return widgets;
    }

    private List<RowWidget> tippables() {
        List<RowWidget> widgets = new ArrayList<>(buttons());
        widgets.addAll(stripWidgets());
        return widgets;
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        WidgetTip underCursor = tipAmong(tippables(), mouseX, mouseY);
        if (body.press(mouseX, mouseY)) {
            return true;
        }
        for (GuiButton candidate : buttons()) {
            if (candidate.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        for (RowWidget candidate : stripWidgets()) {
            if (candidate.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        input.mouseClicked(mouseX, mouseY);
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        for (RowWidget widget : stripWidgets()) {
            if (widget.drag(mouseX, mouseY, button)) {
                return true;
            }
        }
        body.drag(mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        for (RowWidget widget : stripWidgets()) {
            widget.release(button);
        }
        body.release();
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        if (mouseY < bodyTop || mouseY >= bodyBottom) {
            return false;
        }
        body.scroll(amount);
        followTail = body.first() + body.visibleRows() >= bodyRows;
        return true;
    }

    @Override
    public boolean keyPressed(int key) {
        return input.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        input.charTyped(value);
        return input.focused();
    }
}
