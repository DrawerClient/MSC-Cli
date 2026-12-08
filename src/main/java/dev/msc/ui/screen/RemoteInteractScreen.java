package dev.msc.ui.screen;

import dev.msc.bridge.RemoteConnection;
import dev.msc.i18n.Lang;
import dev.msc.protocol.play.PlayWire;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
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
 * 交互面：{@code dev.msc.protocol.play.PlayWire} 那几包交互/容器包的**参数入口**。
 *
 * 这一面刻意把每一个上线的参数都摊成控件 —— 方块 XYZ、面、实体号、容器号、槽、按钮、点击类型、
 * 快捷栏格、手 —— 按下去发的就是带着这些数的真包，返回值原样进浮条（「排没排上」），
 * 服务端认不认要看遥测面的原始日志。理由和别处一样：参数不摆出来，读数就只是「按了一个钮」。
 *
 * 三处刻意不假装的地方：
 * <ul>
 *   <li><b>命中点</b>：{@code use_item_on} 线上写的是该面内的相对点，这一面没有第一人称拾取，
 *       所以发的是<b>面中心</b>（沿面法向偏 0.5），不是准星交点；</li>
 *   <li><b>点槽</b>：{@code container_click} 的改动表是 MSC 自己<b>预测</b>出来的声明 ——
 *       {@link dev.msc.menu.OpenMenu#predict} 按服务端 {@code AbstractContainerMenu.doClick} 的算法
 *       算出「这一改之后每格是什么」，只把<b>打得出哈希</b>的槽写进改动表；快捷移动、合成格、
 *       按钮槽、以及补丁没读尽的格子一律留空表。猜错的代价是多一包 {@code set_slot} 回正，
 *       不是踢线（服务端 {@code RemoteSlot$Synchronized.matches} 不成立才补发），
 *       所以容器读数把「预测几次、被回正几次」原样摆出来；</li>
 *   <li><b>按住消耗</b>：这一面<b>没有</b>「按住几 tick」的输入栏 —— 时长按的是服务端真发的那份
 *       {@code minecraft:consumable} 前缀（线上字节算出的 {@code consumeSeconds × 20} 截断），
 *       前缀读不到才退回普查表 {@link dev.msc.item.ItemUseTable}；表里没有这件就是「按住不结算」，
 *       界面直接这么说，不拿 32 兜底。蓄力类（弓、盾、三叉戟、弩）按多久都不会自己结算，
 *       <b>松手那包才是结算点</b>；而对消耗类提前松手是<b>取消</b>（服务端 {@code releaseUsingItem}
 *       走 cancel 分支），所以读数分「自动结算 N 次 / 提前取消 M 次」两笔报；</li>
 *   <li><b>丢弃</b>：{@code DROP_ITEM} 在服务端有一本「同一 tick 攒到 20 枚就踢线」的账
 *       （{@code build-out/sgpli.txt} 的 385 段），本端先按 100ms 一枚拦着，被拦下的次数进读数，
 *       不静默丢掉；{@code DROP_ALL_ITEMS} 没这本账，所以不限。</li>
 *   <li><b>没连上</b>：所有按钮照旧点亮，按下去得到的是一句「远程客户端未连接」，不是静默无反应。</li>
 * </ul>
 *
 * 正文那一栏读的是 {@link dev.msc.menu.OpenMenu} 的账：{@code open_screen} 开了什么容器、
 * {@code container_set_content} 摆了几格、每格里是什么（{@code minecraft:iron_sword x1 加1 去0}），
 * 没读尽的槽位写清停在第几号组件、剩几字节。
 */
public final class RemoteInteractScreen extends Screen {
    private static final int LOG_ROW = 10;
    /** 一屏容器账最多列几行：再多这一叠就顶到参数区了。 */
    private static final int BODY_LINES = 60;
    private static final int GAP = 2;
    /** 六列刚好摆下「X Y Z 实体 容器 槽」这一排参数，底下的动作钮也用同一副格子。 */
    private static final int COLUMNS = 6;
    /** 栏名画在输入框上方 9 像素处，和遥测面那几行读数的行距一致。 */
    private static final int LABEL_LIFT = 9;
    /** 参数第一行的栏名位置：顶题、位置、容器读数三行占掉上面 40 像素。 */
    private static final int FIELD_LABEL_TOP = 44;
    /** 一栏输入框到下一栏的行距：输入框 20 像素，栏名再占 5 像素。 */
    private static final int FIELD_PITCH = GuiButton.HEIGHT + 5;
    /** 正文框与遥测面对齐：两行参数正好收在 118 之前。 */
    private static final int BODY_TOP = 118;
    /** 底下三排动作钮（7 列 × 3 排 = 21 格，摆 20 枚钮加返回）。 */
    private static final int BUTTON_ROWS = 3;
    /** 钮那一排比参数栏多一格：加到 20 枚还塞得下三排，不必把容器账挤成一两行。 */
    private static final int BUTTON_COLUMNS = 7;
    private static final int BUTTON_PITCH = GuiButton.HEIGHT + GAP;
    private static final int BUTTON_BOTTOM = 26;
    /** 节流：账是泵线程在写，界面每半秒取一份副本。 */
    private static final long READ_INTERVAL_MS = 500;

    private final RemoteConnection connection;
    private final ScrollArea body = new ScrollArea();
    private final List<GuiButton> actions = new ArrayList<>();
    private final List<RowWidget> widgets = new ArrayList<>();

    private GuiTextField xField;
    private GuiTextField yField;
    private GuiTextField zField;
    private GuiTextField entityField;
    private GuiTextField containerField;
    private GuiTextField slotField;
    private GuiTextField buttonField;

    private GuiButton faceButton;
    private GuiButton typeButton;
    private GuiButton handButton;
    private GuiButton hotbarButton;
    private GuiButton backButton;

    /** {@code Direction} 的序号（量到的那张表：down=0 up=1 north=2 south=3 west=4 east=5）。 */
    private int face = 1;
    /** {@code ClickType} 的序号（PICKUP=0 … PICKUP_ALL=6）。 */
    private int clickType;
    /** {@code InteractionHand} 的序号（MAIN_HAND=0 OFF_HAND=1）。 */
    private int hand;
    /** 快捷栏格号（0 起，{@code set_carried_item} 与换手都用它）。 */
    private int hotbar;

    private List<String> bodyLines = List.of();
    private String positionLine = "";
    private String menuLine = "";
    private int bodyBottom;
    private int bodyRows;
    private boolean followTail = true;
    private long lastReadMs;

    public RemoteInteractScreen(RemoteConnection connection) {
        this.connection = connection;
    }

    @Override
    protected void init() {
        xField = numberField("-7", true);
        yField = numberField("64", true);
        zField = numberField("12", true);
        entityField = numberField("61", true);
        containerField = numberField("0", false);
        slotField = numberField("0", false);
        buttonField = numberField("0", false);

        faceButton = cycleButton(() -> Lang.t("interact.face." + face), () -> {
            face = (face + 1) % 6;
            faceButton.setLabel(Lang.t("interact.face." + face));
        }, "interact.tip.face");
        typeButton = cycleButton(() -> Lang.t("interact.type." + clickType), () -> {
            clickType = (clickType + 1) % 7;
            typeButton.setLabel(Lang.t("interact.type." + clickType));
        }, "interact.tip.type");
        handButton = cycleButton(() -> Lang.t("interact.hand." + hand), () -> {
            hand = (hand + 1) % 2;
            handButton.setLabel(Lang.t("interact.hand." + hand));
        }, "interact.tip.hand");
        hotbarButton = cycleButton(() -> Lang.t("interact.hotbar", hotbar), () -> {
            hotbar = (hotbar + 1) % 9;
            hotbarButton.setLabel(Lang.t("interact.hotbar", hotbar));
        }, "interact.tip.hotbar");

        addAction("interact.dig.start", () -> {
            Numbers numbers = new Numbers();
            int x = numbers.read(Lang.t("interact.x"), xField);
            int y = numbers.read(Lang.t("interact.y"), yField);
            int z = numbers.read(Lang.t("interact.z"), zField);
            return numbers.refuse() == null
                    ? connection.dig(PlayWire.ACTION_START_DIG, x, y, z, face) : numbers.refuse();
        }, "interact.tip.dig");
        addAction("interact.dig.abort", () -> {
            Numbers numbers = new Numbers();
            int x = numbers.read(Lang.t("interact.x"), xField);
            int y = numbers.read(Lang.t("interact.y"), yField);
            int z = numbers.read(Lang.t("interact.z"), zField);
            return numbers.refuse() == null
                    ? connection.dig(PlayWire.ACTION_ABORT_DIG, x, y, z, face) : numbers.refuse();
        }, "interact.tip.dig");
        addAction("interact.dig.stop", () -> {
            Numbers numbers = new Numbers();
            int x = numbers.read(Lang.t("interact.x"), xField);
            int y = numbers.read(Lang.t("interact.y"), yField);
            int z = numbers.read(Lang.t("interact.z"), zField);
            return numbers.refuse() == null
                    ? connection.dig(PlayWire.ACTION_STOP_DIG, x, y, z, face) : numbers.refuse();
        }, "interact.tip.dig");
        addAction("interact.place", () -> {
            Numbers numbers = new Numbers();
            int x = numbers.read(Lang.t("interact.x"), xField);
            int y = numbers.read(Lang.t("interact.y"), yField);
            int z = numbers.read(Lang.t("interact.z"), zField);
            return numbers.refuse() == null
                    ? connection.place(x, y, z, face, hand == PlayWire.HAND_OFF) : numbers.refuse();
        }, "interact.tip.place");
        addAction("interact.right", () -> {
            Numbers numbers = new Numbers();
            int entity = numbers.read(Lang.t("interact.entity"), entityField);
            return numbers.refuse() == null
                    ? connection.interactEntity(entity, false) : numbers.refuse();
        }, "interact.tip.right");
        addAction("interact.attack", () -> {
            Numbers numbers = new Numbers();
            int entity = numbers.read(Lang.t("interact.entity"), entityField);
            return numbers.refuse() == null
                    ? connection.interactEntity(entity, true) : numbers.refuse();
        }, "interact.tip.attack");

        addAction("interact.swing.main", () -> connection.swing(false), "interact.tip.swing");
        addAction("interact.swing.off", () -> connection.swing(true), "interact.tip.swing");
        addAction("interact.use", () -> connection.useItem(hand == PlayWire.HAND_OFF), "interact.tip.use");
        addAction("interact.release", connection::releaseUseItem, "interact.tip.release");
        addAction("interact.carried", () -> connection.setCarried(hotbar), "interact.tip.carried");
        addAction("interact.swap", () -> connection.swapOffhand(hotbar), "interact.tip.swap");

        // 按住消耗：时长不摆成输入栏 —— 按几 tick 是服务端组件与普查表说了算，
        // 这里只决定「开始按」和「松手」，读数把第几 tick 报出来。
        addAction("interact.held.use", () -> connection.heldUse(hand == PlayWire.HAND_OFF),
                "interact.tip.heldUse");
        addAction("interact.held.release", connection::releaseHeldUse, "interact.tip.heldRelease");
        addAction("interact.drop.one", connection::dropOne, "interact.tip.dropOne");
        addAction("interact.drop.stack", connection::dropStack, "interact.tip.dropStack");

        addAction("interact.close", () -> {
            Numbers numbers = new Numbers();
            int container = numbers.read(Lang.t("interact.container"), containerField);
            return numbers.refuse() == null ? connection.closeContainer(container) : numbers.refuse();
        }, "interact.tip.close");
        addAction("interact.click", () -> {
            Numbers numbers = new Numbers();
            int container = numbers.read(Lang.t("interact.container"), containerField);
            int slot = numbers.read(Lang.t("interact.slot"), slotField);
            int button = numbers.read(Lang.t("interact.buttonField"), buttonField);
            return numbers.refuse() == null
                    ? connection.clickSlot(container, slot, button, clickType) : numbers.refuse();
        }, "interact.tip.click");
        addAction("interact.button", () -> {
            Numbers numbers = new Numbers();
            int container = numbers.read(Lang.t("interact.container"), containerField);
            int button = numbers.read(Lang.t("interact.buttonField"), buttonField);
            return numbers.refuse() == null
                    ? connection.containerButton(container, button) : numbers.refuse();
        }, "interact.tip.button");
        addAction("interact.refresh", () -> {
            readNow();
            return Lang.t("interact.refreshed", bodyLines.size());
        }, "interact.tip.refresh");
        backButton = new GuiButton(0, 0, GuiButton.HALF_WIDTH, Lang.t("interact.back"), this::goBack)
                .setTooltip(Lang.t("interact.tip.back"));
        widgets.add(backButton);
        readNow();
    }

    /**
     * 数字栏。坐标那几根允许负号（{@link GuiTextField#onlyIntegers()}），容器/槽/按钮那几根
     * 线上是 varint 的非负号，不给打负号。
     */
    private GuiTextField numberField(String initial, boolean allowMinus) {
        GuiTextField field = new GuiTextField(0, 0, 40, initial);
        if (allowMinus) {
            field.onlyIntegers();
        } else {
            field.onlyDigits();
        }
        field.rejectsFullWidth();
        widgets.add(field);
        return field;
    }

    /** 循环钮：标签自带字段名（「面 上」「手 主」），点一下换下一个值 —— 六个面 / 七种点击 / 两只手 / 九格。 */
    private GuiButton cycleButton(Supplier<String> label, Runnable action, String tipKey) {
        GuiButton button = new GuiButton(0, 0, GuiButton.HALF_WIDTH, label.get(), action::run)
                .setTooltip(Lang.t(tipKey));
        widgets.add(button);
        return button;
    }

    private void addAction(String labelKey, Supplier<String> action, String tipKey) {
        GuiButton button = new GuiButton(0, 0, GuiButton.HALF_WIDTH, Lang.t(labelKey),
                () -> notice(action.get())).setTooltip(Lang.t(tipKey));
        actions.add(button);
        widgets.add(button);
    }

    /** 空栏或不是整数：报「未填」，不拿 0 凑一发。 */
    static final class Numbers {
        private final List<String> unfilled = new ArrayList<>();

        /** 读一栏：没填的先把栏名记下，值给 0 —— 调用方拿到 {@link #refuse()} 就不会发包。 */
        int read(String name, GuiTextField field) {
            Integer value = parseInteger(field.value());
            if (value == null) {
                unfilled.add(name);
                return 0;
            }
            return value;
        }

        /** 齐了返回 {@code null}；缺哪几栏就把栏名串成一句实话。 */
        String refuse() {
            return unfilled.isEmpty() ? null : Lang.t("interact.unfilled", String.join(" ", unfilled));
        }
    }

    /** {@code null} = 这一栏没填（空、只有个负号、或压根不是数）。 */
    static Integer parseInteger(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty() || trimmed.equals("-")) {
            return null;
        }
        try {
            return Integer.valueOf(trimmed);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    /** 返回只关这一页；连接与队列都还在泵线程上跑。 */
    private void goBack() {
        window.pop();
    }

    @Override
    public void tick() {
        if (System.currentTimeMillis() - lastReadMs > READ_INTERVAL_MS) {
            readNow();
        }
    }

    private void readNow() {
        lastReadMs = System.currentTimeMillis();
        positionLine = connection.positionLine();
        menuLine = connection.menuLine();
        List<String> rows = new ArrayList<>(connection.containerLines(BODY_LINES));
        // 手持/按住/丢弃三行摆在最前：容器账会一直往下滚，这三行是「按下钮之后有没有动」的凭据
        rows.add(0, connection.dropLine());
        rows.add(0, connection.heldUseLine());
        rows.add(0, connection.heldLine());
        if (!connection.connected()) {
            rows.add(0, Lang.t("interact.disconnected"));
        }
        bodyLines = rows;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("interact.title"), width / 2, 12, 8, UiColors.WHITE, true);
        graphics.textCentered(Lang.t("interact.position", positionLine), width / 2, 24, 8, UiColors.DIM, false);
        graphics.textCentered(Lang.t("interact.menu", menuLine), width / 2, 33, 8, UiColors.HINT, false);

        int col = Math.max(56, (width - 16 - GAP * (COLUMNS - 1)) / COLUMNS);
        int firstLabels = FIELD_LABEL_TOP;
        int secondLabels = firstLabels + LABEL_LIFT + FIELD_PITCH;
        int buttonTop = height - BUTTON_BOTTOM - BUTTON_PITCH * (BUTTON_ROWS - 1);
        layoutFields(graphics, col, firstLabels, secondLabels);
        layoutButtons(Math.max(48, (width - 16 - GAP * (BUTTON_COLUMNS - 1)) / BUTTON_COLUMNS), buttonTop);

        bodyBottom = Math.max(BODY_TOP + LOG_ROW, buttonTop - 4);
        graphics.fill(6, BODY_TOP, width - 12, bodyBottom - BODY_TOP, UiColors.LOG_PANEL);
        graphics.outline(6, BODY_TOP, width - 12, bodyBottom - BODY_TOP, UiColors.EDGE);
        graphics.text(Lang.t("interact.body"), 8, BODY_TOP - LABEL_LIFT, UiColors.DIM);
        renderBody(graphics, 8, BODY_TOP + 2, width - 16, bodyBottom - BODY_TOP - 4, bodyLines, mouseX);

        for (RowWidget widget : widgets) {
            widget.render(graphics, mouseX, mouseY);
        }
        renderNotices(graphics, seconds);
        renderTooltips(graphics, tipAmong(widgets, mouseX, mouseY), seconds);
    }

    /**
     * 两行参数：第一行是六个数字栏（坐标、实体、容器、槽），第二行是按钮号栏 + 四枚循环钮。
     * 栏名跟着格子画 —— 控件本身不知道自己是哪一栏，画错位置就会指错格子，所以名字和位置在同一个循环里发。
     */
    private void layoutFields(GuiGraphics graphics, int col, int firstLabels, int secondLabels) {
        GuiTextField[] fields = {xField, yField, zField, entityField, containerField, slotField};
        String[] names = {Lang.t("interact.x"), Lang.t("interact.y"), Lang.t("interact.z"),
                Lang.t("interact.entity"), Lang.t("interact.container"), Lang.t("interact.slot")};
        int firstRow = firstLabels + LABEL_LIFT;
        for (int index = 0; index < fields.length; index++) {
            int x = 8 + (col + GAP) * index;
            graphics.text(names[index], x, firstLabels, UiColors.DIMMER);
            fields[index].setBounds(x, firstRow, col);
        }
        int secondRow = secondLabels + LABEL_LIFT;
        graphics.text(Lang.t("interact.buttonField"), 8, secondLabels, UiColors.DIMMER);
        buttonField.setBounds(8, secondRow, col);
        faceButton.setBounds(8 + (col + GAP), secondRow, col);
        typeButton.setBounds(8 + (col + GAP) * 2, secondRow, col);
        handButton.setBounds(8 + (col + GAP) * 3, secondRow, col);
        hotbarButton.setBounds(8 + (col + GAP) * 4, secondRow, col * 2 + GAP);
    }

    /** 底下三排：二十枚动作钮按 7 列铺开，返回紧跟在最后一枚后面同一排。 */
    private void layoutButtons(int col, int top) {
        for (int index = 0; index < actions.size(); index++) {
            actions.get(index).setBounds(8 + (col + GAP) * (index % BUTTON_COLUMNS),
                    top + BUTTON_PITCH * (index / BUTTON_COLUMNS), col);
        }
        int lastRow = (actions.size() - 1) / BUTTON_COLUMNS;
        int lastColumn = (actions.size() - 1) % BUTTON_COLUMNS;
        backButton.setBounds(8 + (col + GAP) * (lastColumn + 1), top + BUTTON_PITCH * lastRow, col);
    }

    /** 浮条报到按钮排上方为止：长句子不该把「容器按钮」那一枚咬掉一条边。 */
    @Override
    protected int noticeFloor() {
        return height - BUTTON_BOTTOM - BUTTON_PITCH * (BUTTON_ROWS - 1) - 4;
    }

    private void renderBody(GuiGraphics graphics, int x, int y, int width, int height, List<String> lines,
                            int mouseX) {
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
        body.render(graphics, mouseX, 0);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        WidgetTip underCursor = tipAmong(widgets, mouseX, mouseY);
        if (body.press(mouseX, mouseY)) {
            return true;
        }
        for (RowWidget widget : widgets) {
            if (widget.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        GuiTextField.releaseFocusOutside(mouseX, mouseY);
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        for (RowWidget widget : widgets) {
            if (widget.drag(mouseX, mouseY, button)) {
                return true;
            }
        }
        body.drag(mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        for (RowWidget widget : widgets) {
            widget.release(button);
        }
        body.release();
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        if (mouseY < BODY_TOP || mouseY >= bodyBottom) {
            return false;
        }
        body.scroll(amount);
        followTail = body.first() + body.visibleRows() >= bodyRows;
        return true;
    }

    @Override
    public boolean keyPressed(int key) {
        for (RowWidget widget : widgets) {
            if (widget instanceof GuiTextField field && field.keyPressed(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyChar(char value) {
        for (RowWidget widget : widgets) {
            if (widget instanceof GuiTextField field && field.keyChar(value)) {
                return true;
            }
        }
        return false;
    }
}
