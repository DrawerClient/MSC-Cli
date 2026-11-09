package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import dev.msc.i18n.Lang;
import dev.msc.server.ServerProfile;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.RowBlock;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;
import dev.msc.ui.WidgetTip;

/**
 * 新建 / 编辑一个焦点服务端条目，对应原版单人游戏里的「创建新世界 / 编辑世界」。
 *
 * 每一项都是真实写进 .properties 的参数，界面不做"看着能填其实没接线"的摆设：
 * EULA 必须由这里勾，不勾就不保存，MSC 不代用户同意。
 *
 * Paper 自己的配置项（游戏模式、种子，以及以后加的那些）不摊在这一页上 ——
 * 它们归「服务端设置」那一面，这一页只管条目身份与开关。
 *
 * 表单比窗口高时（GUI 缩放调到 3 倍就会）整块跟着右边那根槽滚，底下钉着两行：
 * 「同意 EULA」一整行、「保存 / 取消」一整行。EULA 不进滚动区是刻意的 ——
 * 它是保存的前置条件，缩到最小的窗口里也得一眼看见、一指就点得到。
 */
public final class ServerEditScreen extends Screen {
    /** 一行 = 标题 + 输入框，输入框 20 高、上面留 11 给标题。按钮行也按这一档排。 */
    private static final int ROW_PITCH = 31;
    /** 「保存 / 取消」那一行距窗口下沿。 */
    private static final int SAVE_BOTTOM = 26;
    /** 「保存 / 取消」与「同意 EULA」两行之间的缝。 */
    private static final int FOOTER_GAP = 4;
    /** 表单块的上沿（标题字占掉上面那一截）。 */
    private static final int ROWS_TOP = 30;

    private final ServerProfile.Store store;
    private final ServerProfile profile;
    private final boolean fresh;
    private final List<Row> rows = new ArrayList<>();
    private final ScrollArea form = new ScrollArea();
    private GuiButton paperButton;
    private GuiButton autoJoinButton;
    private GuiButton onlineModeButton;
    private GuiButton secureProfileButton;
    private GuiButton opButton;
    private GuiButton isolateButton;
    private GuiButton eulaButton;
    private GuiButton saveButton;
    private GuiButton cancelButton;
    /** 表单里一共几行（字段行 + 按钮行），钉底那两行不算进去。 */
    private int formRows;

    /** 一行 = 标题 + 输入框。 */
    private record Row(String label, GuiTextField field) {
    }

    public ServerEditScreen(ServerProfile.Store store, ServerProfile existing) {
        this(store, existing, existing == null);
    }

    /**
     * @param draft  要改的条目（新建时是列表页按全局默认值填好的一份草稿，还没落盘）
     * @param fresh  true 就走「新建」：标题换一副，保存时清掉 id，让存储重新分配
     */
    public ServerEditScreen(ServerProfile.Store store, ServerProfile draft, boolean fresh) {
        this.store = store;
        this.profile = draft != null ? draft : new ServerProfile();
        this.fresh = fresh;
    }

    @Override
    protected void init() {
        rows.clear();
        addRow(Lang.t("edit.name"), profile.name(), Lang.t("edit.tip.name"));
        addRow(Lang.t("edit.version"), profile.version(), Lang.t("edit.tip.version"));
        addRow(Lang.t("edit.port"), Integer.toString(profile.port()), Lang.t("edit.tip.port"));
        addRow(Lang.t("edit.heap"), Integer.toString(profile.heapMb()), Lang.t("edit.tip.heap"));
        addRow(Lang.t("edit.player"), profile.focusPlayer(), Lang.t("edit.tip.player"));

        paperButton = new GuiButton(0, 0, GuiButton.FULL_WIDTH, Lang.t("edit.paper"),
                () -> window.push(new PaperSettingsScreen(profile)))
                        .setTooltip(Lang.t("edit.tip.paper"));
        autoJoinButton = new GuiButton(0, 0, GuiButton.HALF_WIDTH, "—",
                () -> profile.setAutoJoinFocusPlayer(!profile.autoJoinFocusPlayer()))
                        .setTooltip(Lang.t("edit.tip.autojoin"));
        onlineModeButton = new GuiButton(0, 0, GuiButton.HALF_WIDTH, "—",
                () -> profile.setOnlineMode(!profile.onlineMode()))
                        .setTooltip(Lang.t("edit.tip.online"));
        secureProfileButton = new GuiButton(0, 0, GuiButton.HALF_WIDTH, "—",
                () -> profile.setEnforceSecureProfile(!profile.enforceSecureProfile()))
                        .setTooltip(Lang.t("edit.tip.secure"));
        opButton = new GuiButton(0, 0, GuiButton.HALF_WIDTH, "—",
                () -> profile.setFocusPlayerOp(!profile.focusPlayerOp()))
                        .setTooltip(Lang.t("edit.tip.op"));
        isolateButton = new GuiButton(0, 0, GuiButton.FULL_WIDTH, "—",
                () -> profile.setIsolated(!profile.isolated()))
                        .setTooltip(Lang.t("edit.tip.isolate"));
        // EULA 走整宽按钮，字色直接报状态：红=还没接受（保存按不动），绿=已接受
        eulaButton = new GuiButton(0, 0, GuiButton.FULL_WIDTH, "—",
                () -> profile.setEulaAccepted(!profile.eulaAccepted()))
                        .setTooltip(Lang.t("edit.tip.eula"));
        saveButton = new GuiButton(0, 0, GuiButton.HALF_WIDTH, Lang.t("edit.save"), this::save)
                .setTooltip(Lang.t("edit.tip.save"));
        cancelButton = new GuiButton(0, 0, GuiButton.HALF_WIDTH, Lang.t("common.cancel"), () -> window.pop())
                .setDangerTooltip(Lang.t("edit.tip.cancel"));
        // 字段行 + 服务端设置那一行 + 两行开关（EULA 已经挪到滚动区外面）
        formRows = rows.size() + 4;
        form.setRows(formRows);
        notice(Lang.t("notice.edit.dir", store.directory()));
        layoutForm();
    }

    private void addRow(String label, String value, String tooltip) {
        int left = width / 2 - GuiButton.FULL_WIDTH / 2;
        rows.add(new Row(label, new GuiTextField(left, 0, GuiButton.FULL_WIDTH, value).setTooltip(tooltip)));
    }

    /**
     * 几何只跟窗口尺寸走。绘制、点击、拖拽、滚轮四条路都先摆一次，
     * 命中测试才永远用着和屏幕上同一套坐标；滑出框外的行一律不归位、不画也不点。
     */
    private void layoutForm() {
        int eulaTop = height - SAVE_BOTTOM - GuiButton.HEIGHT - FOOTER_GAP;
        int budget = Math.max(ROW_PITCH, eulaTop - 10 - ROWS_TOP);
        int boxHeight = Math.min(budget, formRows * ROW_PITCH);
        form.layout(blockLeft(), ROWS_TOP, blockWidth(), boxHeight, ROW_PITCH);
        form.setRows(formRows);
        int usable = blockWidth() - (form.needsScroll() ? form.reservedWidth() : 0);
        int fieldWidth = Math.min(GuiButton.FULL_WIDTH, usable);
        int left = blockLeft() + (usable - fieldWidth) / 2;
        int half = Math.max(1, (fieldWidth - RowBlock.OPTION_GAP) / 2);
        for (int index = 0; index < rows.size(); index++) {
            // 滑出框外的行也照样归位：画与点仍只认 visible 那几行，但输入框掉不掉焦点读的是坐标，
            // 留着上一次的陈位置会把别处的一下点击误当成点在自己身上
            rows.get(index).field().setBounds(left, rowTop(index) + 11, fieldWidth);
        }
        if (visible(rows.size())) {
            paperButton.setBounds(left, rowTop(rows.size()), fieldWidth);
        }
        int switches = rows.size() + 1;
        if (visible(switches)) {
            autoJoinButton.setBounds(left, rowTop(switches), half);
            onlineModeButton.setBounds(left + fieldWidth - half, rowTop(switches), half);
        }
        if (visible(switches + 1)) {
            secureProfileButton.setBounds(left, rowTop(switches + 1), half);
            opButton.setBounds(left + fieldWidth - half, rowTop(switches + 1), half);
        }
        if (visible(switches + 2)) {
            isolateButton.setBounds(left, rowTop(switches + 2), fieldWidth);
        }
        eulaButton.setBounds(left, eulaTop, fieldWidth);
        saveButton.setBounds(left, height - SAVE_BOTTOM, half);
        cancelButton.setBounds(left + fieldWidth - half, height - SAVE_BOTTOM, half);
    }

    private int rowTop(int index) {
        return ROWS_TOP + (index - form.first()) * ROW_PITCH;
    }

    /** 滑出框外的行没被归位，坐标是陈的，既不该画也不该点。 */
    private boolean visible(int index) {
        return index >= form.first() && index < form.first() + form.visibleRows();
    }

    private static String yes(boolean value) {
        return Lang.t(value ? "common.yes" : "common.no");
    }

    private void save() {
        String name = rows.get(0).field().value().trim();
        String version = rows.get(1).field().value().trim();
        int port = parse(rows.get(2).field().value(), -1);
        int heap = parse(rows.get(3).field().value(), -1);
        String focusPlayer = rows.get(4).field().value().trim();
        if (!profile.eulaAccepted()) {
            notice(Lang.t("notice.edit.eula"));
            return;
        }
        if (name.isEmpty()) {
            notice(Lang.t("notice.edit.name"));
            return;
        }
        if (port < 1 || port > 65535) {
            notice(Lang.t("notice.edit.port"));
            return;
        }
        if (heap < 256 || heap > 8192) {
            notice(Lang.t("notice.edit.heap"));
            return;
        }
        profile.setName(name);
        profile.setVersion(version);
        profile.setPort(port);
        profile.setHeapMb(heap);
        profile.setFocusPlayer(focusPlayer.isEmpty() ? "MSC" : focusPlayer);
        if (fresh) {
            profile.setId(null);
        }
        store.save(profile);
        System.out.println("[MSC] saved " + name + " -> " + store.directory());
        window.pop();
    }

    private static int parse(String raw, int fallback) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException malformed) {
            return fallback;
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        layoutForm();
        syncLabels();
        renderDirtBackground(graphics);
        renderSettingsHeader(graphics, Lang.t(fresh ? "edit.title.new" : "edit.title.edit"));
        renderPanel(graphics, ROWS_TOP - 4, height - 6);
        graphics.scissor(blockLeft(), ROWS_TOP, blockWidth(), form.height());
        for (int index = 0; index < rows.size(); index++) {
            if (!visible(index)) {
                continue;
            }
            Row row = rows.get(index);
            graphics.textShadow(row.label(), row.field().x(), row.field().y() - 11, UiColors.TEXT);
            row.field().render(graphics, seconds);
        }
        for (GuiButton button : scrollButtons()) {
            button.render(graphics, mouseX, mouseY);
        }
        graphics.endScissor();
        form.render(graphics, mouseX, mouseY);
        eulaButton.render(graphics, mouseX, mouseY);
        saveButton.render(graphics, mouseX, mouseY);
        cancelButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
        // tips 画在最上面：左边那条空白既是气泡的位置，也是左下角 log 的地盘，谁后画谁读得清
        renderTooltips(graphics, tipAt(mouseX, mouseY), seconds);
    }

    /** 开关的文案跟着状态走，别让人点完看不出改没改；先摆字再画，同一帧就能看到新状态。 */
    private void syncLabels() {
        autoJoinButton.setLabel(Lang.t("edit.autojoin", yes(profile.autoJoinFocusPlayer())));
        onlineModeButton.setLabel(Lang.t("edit.online", yes(profile.onlineMode())));
        secureProfileButton.setLabel(Lang.t("edit.secure", yes(profile.enforceSecureProfile())));
        opButton.setLabel(Lang.t("edit.op", yes(profile.focusPlayerOp())));
        isolateButton.setLabel(Lang.t("edit.isolate", yes(profile.isolated())));
        boolean accepted = profile.eulaAccepted();
        eulaButton.setLabel(Lang.t("edit.eula", yes(accepted)));
        eulaButton.setLabelColor(accepted ? UiColors.GREEN : UiColors.WARNING);
        // 未接受 EULA 时保存按不动：贴图走 button_dark，字也压成灰，不用读提示也知道这一下点不下去
        saveButton.setEnabled(accepted);
    }

    /** 暗板下沿：跟着实际排出来的表单高度走，别在底下空出一段。 */
    private int formBottom() {
        return ROWS_TOP + form.height();
    }

    private WidgetTip tipAt(int mouseX, int mouseY) {
        WidgetTip tip = tipAmong(clickButtons(), mouseX, mouseY);
        if (tip != null) {
            return tip;
        }
        for (int index = 0; index < rows.size(); index++) {
            if (!visible(index)) {
                continue;
            }
            tip = rows.get(index).field().tipAt(mouseX, mouseY);
            if (tip != null) {
                return tip;
            }
        }
        return null;
    }

    /**
     * 现在看得见、画得出也点得着的滚动区按钮：滑出框外的那几行没被归位，
     * 坐标还是上一次滚动时的，画出来会重影、点下去会点错。
     */
    private List<GuiButton> scrollButtons() {
        List<GuiButton> live = new ArrayList<>();
        if (visible(rows.size())) {
            live.add(paperButton);
        }
        int switches = rows.size() + 1;
        if (visible(switches)) {
            live.add(autoJoinButton);
            live.add(onlineModeButton);
        }
        if (visible(switches + 1)) {
            live.add(secureProfileButton);
            live.add(opButton);
        }
        if (visible(switches + 2)) {
            live.add(isolateButton);
        }
        return live;
    }

    /** 命中测试与 tips 用的全集：滚动区里看得见的那些，加上钉底那三枚。 */
    private List<GuiButton> clickButtons() {
        List<GuiButton> live = scrollButtons();
        live.add(eulaButton);
        live.add(saveButton);
        live.add(cancelButton);
        return live;
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        layoutForm();
        WidgetTip underCursor = tipAt(mouseX, mouseY);
        if (form.press(mouseX, mouseY)) {
            pokeTooltips(underCursor);
            return true;
        }
        for (GuiButton candidate : clickButtons()) {
            if (candidate.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        for (int index = 0; index < rows.size(); index++) {
            if (visible(index) && rows.get(index).field().mouseClicked(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        layoutForm();
        WidgetTip underCursor = tipAt(mouseX, mouseY);
        form.drag(mouseY);
        pokeTooltips(underCursor);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        form.release();
        return false;
    }

    /** 滚轮只在表单块里生效：底下钉着的那两行归点击管。 */
    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        layoutForm();
        if (!form.needsScroll() || mouseY < ROWS_TOP || mouseY >= formBottom()) {
            return false;
        }
        form.scroll(amount);
        return true;
    }

    @Override
    public boolean keyChar(char value) {
        for (Row row : rows) {
            row.field().charTyped(value);
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key) {
        if (key == GLFW.GLFW_KEY_TAB) {
            focusNext();
            return true;
        }
        for (Row row : rows) {
            if (row.field().keyPressed(key)) {
                return true;
            }
        }
        return false;
    }

    private void focusNext() {
        int next = 0;
        for (int index = 0; index < rows.size(); index++) {
            if (rows.get(index).field().focused()) {
                next = index + 1;
            }
        }
        for (int index = 0; index < rows.size(); index++) {
            rows.get(index).field().setFocused(index == next % rows.size());
        }
        form.reveal(indexOfFocusedField());
    }

    /** 键盘切焦点时把那一行拉回视野，不然按两次 Tab 焦点就落到看不见的框上。 */
    private int indexOfFocusedField() {
        for (int index = 0; index < rows.size(); index++) {
            if (rows.get(index).field().focused()) {
                return index;
            }
        }
        return 0;
    }
}
