package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import dev.msc.i18n.Lang;
import dev.msc.server.FocusGateway;
import dev.msc.server.FocusTarget;
import dev.msc.server.ServerInstance;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiSlider;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.RowWidget;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;
import dev.msc.ui.WidgetTip;
import dev.msc.util.Times;

/**
 * 「焦点服务端」运行台。两面共用一套状态头，下面换内容：
 * <ul>
 *   <li><b>服务端控制台</b> —— 真实日志环 + 命令转发 + 读数，就是原来那一面。</li>
 *   <li><b>焦点视角</b> —— 焦点客户端自己那一面：现在接的是谁、状态、服务端记的位置、
 *       走动/转视角那一叠控件，以及它收到的原始日志行（连服过程、心跳计数、服务端回给的聊天）。
 *       世界渲染还没开工，所以这里不画假的第一人称画面；文本框在这一面是**以焦点玩家的身份**发东西：
 *       {@code /} 开头走命令，其余走聊天。</li>
 * </ul>
 * 右上角那个图标按钮切两面（图标是用户给的那张 24x24）。
 *
 * 走动那一叠的步距与转角是界面上可调的两枚滑条，不是写死在代码里的常数：
 * 点了才发一个包，服务端纠回新坐标后下一包跟着新坐标走（见 {@code LocalPlayerGateway}）。
 *
 * 进度条只在「有一段活儿正在跑」时存在：准备、起服、停服都有终点，值得给条子；
 * 就绪或停了之后挂着一条 100% 的条子只是装饰，撤掉，把那一行让给最后一次动作的耗时。
 * 运行时长在服务端停下那一刻定格（ServerInstance 里冻的），下次起服从 0 走。
 */
public final class FocusRunScreen extends Screen {
    private static final int LOG_ROW = 10;
    /** 图标按钮按贴图原尺寸画，20 逻辑像素会把 24x24 压糊。 */
    private static final int ICON_SIZE = 26;
    private static final int BODY_TOP = 94;
    private static final int BODY_BOTTOM_OFFSET = 82;
    /** 走动那一叠里行与行、按钮与滑条之间的缝。 */
    private static final int STRIP_GAP = 2;
    /** 滑条至少留这么宽：再窄「步距: 1.00 格」这行字就摆不下了。 */
    private static final int SLIDER_MIN_WIDTH = 96;

    private final ServerInstance instance;
    private GuiTextField command;
    private GuiButton viewButton;
    private GuiButton pluginsButton;
    private GuiButton refreshButton;
    private GuiButton stopButton;
    private GuiButton backButton;
    /** 焦点视角下面那一叠：一行走动、一行转视角，各带一枚滑条。 */
    private final List<GuiButton> walkButtons = new ArrayList<>();
    private final List<GuiButton> lookButtons = new ArrayList<>();
    private GuiSlider stepSlider;
    private GuiSlider turnSlider;
    /** 一次走多少格、一次转多少度 —— 只有界面调得动，代码里不留隐藏的常数。 */
    private double stepBlocks = 1.0;
    private double turnDegrees = 15.0;
    /** 那一叠的外沿，鼠标命中与日志排版都照它。 */
    private int stripTop;

    private List<String> logLines = List.of();
    private String facts = "";
    private String tickState = "";
    private long lastReadMs;
    /** false = 服务端控制台，true = 焦点视角。 */
    private boolean focusView;
    /** 日志框的滚动区：两面对外共用一个槽，只有几何不一样。 */
    private final ScrollArea log = new ScrollArea();
    /** 日志默认跟着尾巴走；人往上翻就停住，翻回底端重新跟，否则旧行永远读不完。 */
    private boolean followTail = true;
    /** 上一次渲染时日志框的实际上下沿与行数：滚动/拖拽命中测试要照着画面来。 */
    private int logTop;
    private int logBottom;
    private int logRows;

    public FocusRunScreen(ServerInstance instance) {
        this.instance = instance;
    }

    @Override
    protected void init() {
        command = new GuiTextField(width / 2 - 150, height - 74, 300, "");
        command.onSubmit(this::sendCommand);
        viewButton = new GuiButton(width - 4 - ICON_SIZE, 4, ICON_SIZE, ICON_SIZE,
                Lang.t("run.view.focus"), this::toggleView)
                        .setIcon(UiTextures.FOCUS_VIEW)
                        .setTooltip(Lang.t("run.tip.view"));
        pluginsButton = new GuiButton(width / 2 - GuiButton.FULL_WIDTH / 2, height - 50,
                GuiButton.HALF_WIDTH, Lang.t("run.plugins"), () -> window.push(new PluginScreen(instance)))
                        .setTooltip(Lang.t("run.tip.plugins"));
        refreshButton = new GuiButton(width / 2 + 2, height - 50, GuiButton.HALF_WIDTH,
                Lang.t("run.refresh"), this::readNow).setTooltip(Lang.t("run.tip.refresh"));
        stopButton = new GuiButton(width / 2 - GuiButton.FULL_WIDTH / 2, height - 26,
                GuiButton.HALF_WIDTH, Lang.t("run.stop"), this::stop).setDangerTooltip(Lang.t("run.tip.stop"));
        backButton = new GuiButton(width / 2 + 2, height - 26, GuiButton.HALF_WIDTH,
                Lang.t("run.back"), () -> window.pop()).setTooltip(Lang.t("run.tip.back"));
        buildFocusStrip();
        readNow();
        // 版面核对用的入口：离屏出图不需要人先点一下图标才看得到焦点视角那一面
        focusView = Boolean.getBoolean("msc.ui.focus.view");
        if (!focusView) {
            notice(Lang.t("notice.run.est"));
        }
    }

    private void toggleView() {
        focusView = !focusView;
        notice(Lang.t(focusView ? "notice.run.view.focus" : "notice.run.view.console"));
    }

    /**
     * 文本框的一条话发出去。控制台面转给服务端控制台；焦点台面以焦点玩家的身份发：
     * 开头是 {@code /} 当命令发（线上不带斜杠，服务端自己补），其余当聊天发。
     * 返回的那句是「排没排上」，服务端认不认要回来看日志 —— 命令没权限就是会被分发器藏掉。
     */
    private void sendCommand() {
        String line = command.value().trim();
        if (line.isEmpty()) {
            notice(Lang.t("notice.run.empty"));
            return;
        }
        FocusGateway gateway = instance.focusGateway();
        String result = !focusView ? instance.console(line)
                : line.startsWith("/") ? gateway.sendCommand(line.substring(1)) : gateway.sendChat(line);
        notice(result);
        command.setValue("");
    }

    private void stop() {
        notice(instance.stop());
    }

    private void readNow() {
        lastReadMs = System.currentTimeMillis();
        facts = instance.describeRunning();
        tickState = instance.tickThreadState();
        logLines = instance.tail(200);
    }

    /** 读数每半秒重取一次：反射问服务端要状态这事不能放进每帧。 */
    @Override
    public void tick() {
        if (System.currentTimeMillis() - lastReadMs > 500) {
            readNow();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        ServerInstance.Status status = instance.status();

        graphics.textCentered(Lang.t("run.title", status.profileName()), width / 2, 12, 8, UiColors.WHITE, true);
        String port = status.port() > 0 ? Lang.t("run.port", status.port()) : Lang.t("run.noprofile");
        // 时长走 Times.human；停服后读数定格，不再跟着墙钟涨
        graphics.textCentered(Lang.t(status.phase().key()) + "  -  " + port + "  -  "
                + Lang.t("run.uptime", Times.human(status.elapsedMs())), width / 2, 26, 8, UiColors.HINT, false);

        if (status.showProgress()) {
            graphics.progressBar(width / 2 - 150, 38, 260, 10, status.progress());
            // 内嵌模式下服务端不汇报百分比，只有起服中这一段是估计值，标清楚免得被当成读数
            graphics.text(Lang.t(status.progressEstimated() ? "progress.estimated"
                            : status.progress() >= 1.0 ? "progress.full" : "progress.none"),
                    width / 2 + 114, 39, UiColors.DIM);
        } else {
            // 条子撤掉后那一行不空着：换成最后一次动作，它带着真实耗时
            graphics.textCentered(Lang.t("run.lastaction", status.lastAction()),
                    width / 2, 40, 8, UiColors.DIM, false);
        }
        graphics.text(graphics.fit(status.headline(), width - 16), 8, 52, UiColors.TEXT);

        // 按钮上写的是「点过去是哪一面」，图标底下那行写的是「现在在哪一面」
        viewButton.setLabel(Lang.t(focusView ? "run.view.console" : "run.view.focus"));
        String caption = Lang.t(focusView ? "run.view.focus" : "run.view.console");
        graphics.text(caption, width - 4 - graphics.textWidth(caption), ICON_SIZE + 10, UiColors.DIM);

        if (focusView) {
            renderFocusView(graphics, mouseX, mouseY, seconds);
        } else {
            renderConsole(graphics, status, mouseX, mouseY, seconds);
        }

        for (GuiButton button : buttons()) {
            button.render(graphics, mouseX, mouseY);
        }
        renderNotices(graphics, seconds);
        // tips 画在最上面：左边那条空白既是气泡的位置，也是左下角 log 的地盘，谁后画谁读得清
        renderTooltips(graphics, tipAmong(tippables(), mouseX, mouseY), seconds);
    }

    private void renderConsole(GuiGraphics graphics, ServerInstance.Status status, int mouseX, int mouseY,
                               double seconds) {
        // 长行（栈、路径、堆读数）截断显示，完整内容始终在 stdout
        graphics.text(graphics.fit(Lang.t("run.focusclient", instance.focusGatewayName())
                + "  |  " + Lang.t("run.tickthread", tickState)
                + "  |  " + Lang.t("run.exitpatch",
                Lang.t(status.exitPatchArmed() ? "run.enabled" : "run.disabled")), width - 16),
                8, 62, UiColors.DIM);
        graphics.text(graphics.fit(Lang.t("run.layout", status.layout()), width - 16), 8, 72, UiColors.DIMMER);
        graphics.text(graphics.fit(Lang.t("run.reading", facts), width - 16), 8, 82, UiColors.DIMMER);

        int bottom = height - BODY_BOTTOM_OFFSET;
        renderLogFrame(graphics, 6, BODY_TOP, width - 12, bottom - BODY_TOP);
        renderLogLines(graphics, 8, BODY_TOP + 2, width - 16, bottom - BODY_TOP - 4, logLines, mouseX, mouseY);

        graphics.text(Lang.t("run.command"), command.x(), command.y() - 11, UiColors.DIM);
        command.render(graphics, seconds);
    }

    /**
     * 焦点视角：焦点客户端的状态 + 服务端记的位置 + 走动/转视角那一叠 + 它自己收到的原始日志行。
     * 世界渲染还没开工，所以这一面摆的是协议层确实看得见的东西，不画假的第一人称画面。
     * 位置那行读的是服务端对象上的数（不是客户端自己报的），节流在网关里做，每帧画也不贵。
     */
    private void renderFocusView(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        int bottom = height - BODY_BOTTOM_OFFSET;
        int stripHeight = GuiButton.HEIGHT * 2 + STRIP_GAP;
        // 窗口压得极低时那一叠宁可盖掉日志也不去挤输入框：按钮点不到比少看几行更糟。
        // 下限照输入框上面那行提示走 —— 逻辑高度 240（自动档缩放 3）时这里最紧。
        stripTop = Math.max(BODY_TOP + 20, Math.min(bottom - 4, command.y() - 14) - stripHeight);
        layoutStrip();
        renderLogFrame(graphics, 6, BODY_TOP - 28, width - 12, bottom - BODY_TOP + 28);

        FocusGateway gateway = instance.focusGateway();
        graphics.textCentered(Lang.t("run.focus.title"), width / 2, BODY_TOP - 18, 8, UiColors.WHITE, true);
        graphics.textCentered(graphics.fit(Lang.t("run.focus.state", gateway.describe()), width - 24),
                width / 2, BODY_TOP - 8, 8, UiColors.HINT, false);
        FocusTarget target = instance.focusTarget();
        graphics.textCentered(graphics.fit(Lang.t("run.focus.target",
                        target == null ? Lang.t("run.focus.notarget") : target.describe()), width - 24),
                width / 2, BODY_TOP + 2, 8, UiColors.LOG_TEXT, false);
        graphics.textCentered(graphics.fit(Lang.t("run.focus.position", gateway.serverPosition()), width - 24),
                width / 2, BODY_TOP + 12, 8, UiColors.DIM, false);

        int top = BODY_TOP + 24;
        renderLogLines(graphics, 8, top, width - 16, Math.max(0, stripTop - top - 4), gateway.recentLog(),
                mouseX, mouseY);

        for (RowWidget widget : stripWidgets()) {
            widget.render(graphics, mouseX, mouseY);
        }

        // 提示那一行只在真放得下的时候画：挤的时候它会被按钮压住，那还不如不写
        if (command.y() - 11 >= stripTop + stripHeight + 2) {
            graphics.text(Lang.t("run.focus.input"), command.x(), command.y() - 11, UiColors.DIM);
        }
        command.render(graphics, seconds);
    }

    /**
     * 那一叠控件本身在 {@link #init} 里建一次（切面、改窗口大小都不该重新造），
     * 位置每次渲染按画面算 —— 和日志框一样，画在哪儿和点哪儿永远是同一套坐标。
     */
    private void buildFocusStrip() {
        walkButtons.clear();
        walkButtons.add(stripButton("run.focus.forward", "run.focus.tip.forward",
                () -> instance.focusGateway().moveForward(stepBlocks)));
        walkButtons.add(stripButton("run.focus.back", "run.focus.tip.back",
                () -> instance.focusGateway().moveForward(-stepBlocks)));
        walkButtons.add(stripButton("run.focus.left", "run.focus.tip.left",
                () -> instance.focusGateway().strafe(-stepBlocks)));
        walkButtons.add(stripButton("run.focus.right", "run.focus.tip.right",
                () -> instance.focusGateway().strafe(stepBlocks)));
        walkButtons.add(stripButton("run.focus.up", "run.focus.tip.up",
                () -> instance.focusGateway().rise(stepBlocks)));
        walkButtons.add(stripButton("run.focus.down", "run.focus.tip.down",
                () -> instance.focusGateway().rise(-stepBlocks)));
        lookButtons.clear();
        // 原版 yaw 增大就是向右转，pitch 增大是往下压 —— 别把这两处符号写反
        lookButtons.add(stripButton("run.focus.yawleft", "run.focus.tip.yawleft",
                () -> instance.focusGateway().turn(-turnDegrees, 0)));
        lookButtons.add(stripButton("run.focus.yawright", "run.focus.tip.yawright",
                () -> instance.focusGateway().turn(turnDegrees, 0)));
        lookButtons.add(stripButton("run.focus.pitchup", "run.focus.tip.pitchup",
                () -> instance.focusGateway().turn(0, -turnDegrees)));
        lookButtons.add(stripButton("run.focus.pitchdown", "run.focus.tip.pitchdown",
                () -> instance.focusGateway().turn(0, turnDegrees)));
        lookButtons.add(stripButton("run.focus.flybtn", "run.focus.tip.fly",
                () -> instance.focusGateway().startFlying()));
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

    private static void renderLogFrame(GuiGraphics graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, width, height, UiColors.LOG_PANEL);
        graphics.outline(x, y, width, height, UiColors.EDGE);
    }

    /**
     * 日志正文：从滚动区的第一行起排，槽画在框内右边缘。
     * 文字宽度跟着让开槽位，长行才不会钻进槽底下；超出框底的那行不画（剪刀也已经裁掉了）。
     */
    private void renderLogLines(GuiGraphics graphics, int x, int y, int width, int height, List<String> lines,
                                int mouseX, int mouseY) {
        logTop = y;
        logBottom = y + height;
        log.layout(x, y, width, height, LOG_ROW);
        log.setRows(lines.size());
        logRows = lines.size();
        if (followTail && !lines.isEmpty()) {
            log.reveal(lines.size() - 1);
        }
        followTail = log.first() + log.visibleRows() >= lines.size();
        graphics.scissor(x, y, width, height);
        int limit = width - 6 - (log.needsScroll() ? log.reservedWidth() : 0);
        int rowY = y + 1;
        for (int index = log.first(); index < lines.size() && rowY + LOG_ROW <= y + height; index++) {
            graphics.text(graphics.fit(lines.get(index), limit), x + 2, rowY, UiColors.LOG_TEXT);
            rowY += LOG_ROW;
        }
        graphics.endScissor();
        log.render(graphics, mouseX, mouseY);
    }

    private List<GuiButton> buttons() {
        return List.of(viewButton, pluginsButton, refreshButton, stopButton, backButton);
    }

    /** 两面的文本框都能打字：发的身份不一样（控制台 = 服务端命令，焦点视角 = 玩家命令/聊天）。 */
    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        WidgetTip underCursor = tipAmong(tippables(), mouseX, mouseY);
        // 滚动条先吃：点拇指那一下不该同时把焦点抢到输入框上
        if (log.press(mouseX, mouseY)) {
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
        command.mouseClicked(mouseX, mouseY);
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        for (RowWidget widget : stripWidgets()) {
            if (widget.drag(mouseX, mouseY, button)) {
                // 滑条捏住了就该一路跟着手指走，这时候顺手滚日志会把人甩开
                return true;
            }
        }
        log.drag(mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        for (RowWidget widget : stripWidgets()) {
            widget.release(button);
        }
        log.release();
        return false;
    }

    /** 走动那一叠只在焦点视角那一面存在（控制台面没有它，坐标也没摆过）。 */
    private List<RowWidget> stripWidgets() {
        return focusView ? stripWidgetsOf() : List.of();
    }

    private List<RowWidget> stripWidgetsOf() {
        List<RowWidget> widgets = new ArrayList<>();
        widgets.addAll(walkButtons);
        widgets.addAll(lookButtons);
        widgets.add(stepSlider);
        widgets.add(turnSlider);
        return widgets;
    }

    /** 气泡与命中的候选：常驻那五枚按钮 + 焦点视角那一叠。 */
    private List<RowWidget> tippables() {
        List<RowWidget> widgets = new ArrayList<>(buttons());
        widgets.addAll(stripWidgets());
        return widgets;
    }

    /** 滚轮滚日志；滚到底端就重新跟上尾巴。 */
    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        if (mouseY < logTop || mouseY >= logBottom) {
            return false;
        }
        log.scroll(amount);
        followTail = log.first() + log.visibleRows() >= logRows;
        return true;
    }

    @Override
    public boolean keyPressed(int key) {
        return command.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        command.charTyped(value);
        return command.focused();
    }
}
