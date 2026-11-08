package dev.msc.ui.screen;

import java.util.function.DoubleConsumer;

import dev.msc.config.GlobalSettings;
import dev.msc.config.SoundVolume;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiSlider;
import dev.msc.ui.RowBlock;
import dev.msc.ui.RowLabel;
import dev.msc.ui.RowWidget;
import dev.msc.ui.Screen;
import dev.msc.ui.WidgetTip;

/**
 * 设置类页面的公共骨架：泥土底 + 页头 + 中间一块暗板 + 板里按栅格排的行 + 钉底的「完成」。
 *
 * 三点是这几页一起定的（改一处就全页一起变，免得换页时按钮一宽一窄地跳）：
 * <ul>
 *   <li>栅格照原版 Options 那页：选项按钮两枚并列一行，滑条与「完成」单枚居中，
 *       后者是前者的 125% 宽；主音量那种整行铺满、「声音/语音」那种只占左半格也在这套栅格里
 *       （见 {@link RowBlock}）；</li>
 *   <li>块宽跟着中间那块板走，永远关于窗口中线对称；</li>
 *   <li>行数超出板子能显示的高度时长出右槽，可以滚 —— 「完成」留在板外，滚到哪儿都能退出去。</li>
 * </ul>
 */
public abstract class SettingsPageScreen extends Screen {
    /** 页头只有标题一行，控件块从这往下排（原来副标题占掉的那一行还回来了）。 */
    private static final int ROWS_TOP = 34;
    /** 「完成」距窗口下沿。 */
    private static final int DONE_BOTTOM = 26;
    /** 板子与「完成」之间留的空。 */
    private static final int DONE_GAP = 8;
    /** 音量滑条：0..1 的比例，5% 一格（和原版一致，拖起来不至于滑出小数尾巴）。 */
    private static final double VOLUME_MIN = 0.0;
    private static final double VOLUME_MAX = 1.0;
    private static final double VOLUME_STEP = 0.05;

    protected final RowBlock rows = new RowBlock();
    private GuiButton doneButton;
    private RowWidget pendingHalf;
    private int panelTop;
    private int panelBottom;
    /** 建这一页时用的语言：从语言选择页回来要按新语言重建，否则按钮停在旧语言上。 */
    private String builtLocale = "";

    /** 子类在这里建控件（rows.add）并把提示 notice() 掉。每次重排都会重新走一遍。 */
    protected abstract void build();

    protected abstract String title();

    /** 每帧同步控件上的文字（开关状态、读回来的数值）。 */
    protected void sync() {
    }

    @Override
    protected void init() {
        rows.clear();
        pendingHalf = null;
        doneButton = new GuiButton(0, 0, RowBlock.WIDE_WIDTH, Lang.t("common.done"), () -> window.pop());
        build();
        if (pendingHalf != null) {
            rows.half(pendingHalf);
            pendingHalf = null;
        }
        layoutRows();
        builtLocale = Lang.locale();
    }

    /** 语言选择页改完语言回来：这一页的项名是 build() 时取的，不重排就留着一屏旧字。 */
    @Override
    public void onResume() {
        if (!Lang.locale().equals(builtLocale)) {
            init();
        }
    }

    /** 并列一行的两枚选项按钮：建的时候给个占位宽，真正的坐标由 layoutRows 发下来。 */
    protected void addPair(String leftLabel, Runnable leftAction, String rightLabel, Runnable rightAction) {
        rows.pair(option(leftLabel, leftAction), option(rightLabel, rightAction));
    }

    /** 并列一行的两枚，控件自己建（要留字段每帧改字的场合用这个）。 */
    protected void addPair(RowWidget left, RowWidget right) {
        rows.pair(left, right);
    }

    /** 单枚占左半格，右边空着（原版音乐页最后那条「声音/语音」）。 */
    protected void addHalf(RowWidget widget) {
        // 连续两个半长控件自动拼成一行：先左后右，避免每枚都单独占左半边
        if (pendingHalf == null) {
            pendingHalf = widget;
        } else {
            rows.pair(pendingHalf, widget);
            pendingHalf = null;
        }
    }

    /** 一枚按选项宽度居中的按钮（原版「显示字幕」那一格）。 */
    protected GuiButton addButtonCentered(String label, Runnable action) {
        GuiButton button = option(label, action);
        rows.centered(button);
        return button;
    }

    /** 一枚选项按钮（居中、与「完成」同宽）。 */
    protected GuiButton addButton(String label, Runnable action) {
        GuiButton button = new GuiButton(0, 0, RowBlock.WIDE_WIDTH, label, action);
        rows.wide(button);
        return button;
    }

    /** 并列栅格里的一枚按钮，宽按选项按钮给。 */
    protected GuiButton option(String label, Runnable action) {
        return new GuiButton(0, 0, RowBlock.OPTION_WIDTH, label, action);
    }

    /** 一行说明字（按键清单、事实）：铺满块宽并居中，不参与滚动以外的栅格。 */
    protected RowLabel addLabel(String text, int color) {
        RowLabel label = new RowLabel(text, color);
        rows.full(label);
        return label;
    }

    /** 数值滑条行：与「完成」同宽，槽横到底、字贴在槽上。 */
    protected GuiSlider addSlider(String label, double min, double max, double step, double initial,
                                  GuiSlider.Format format, DoubleConsumer onChange) {
        GuiSlider slider = slider(label, min, max, step, initial, format, onChange);
        rows.wide(slider);
        return slider;
    }

    /** 铺满两列那一格的主音量滑条：原版「主音量」就是比下面的类目宽一档。 */
    protected GuiSlider addFullSlider(String label, double min, double max, double step, double initial,
                                      GuiSlider.Format format, DoubleConsumer onChange) {
        GuiSlider slider = slider(label, min, max, step, initial, format, onChange);
        rows.full(slider);
        return slider;
    }

    /** 并列一格里的一枚滑条（建出来自己 pair 或 half 进去）。 */
    protected GuiSlider optionSlider(String label, double min, double max, double step, double initial,
                                     GuiSlider.Format format, DoubleConsumer onChange) {
        return slider(label, min, max, step, initial, format, onChange);
    }

    /**
     * 一枚类目音量滑条，读的就是全局设置里的那个数，松手即落盘。
     * 不入行：主音量铺满、类目并列、声音/语音占左半格，摆法由调用处定。
     */
    protected GuiSlider volumeSlider(String label, SoundVolume kind) {
        GlobalSettings shared = GlobalSettings.shared();
        return slider(label, VOLUME_MIN, VOLUME_MAX, VOLUME_STEP, shared.volume(kind),
                SettingsPageScreen::volumeText, value -> shared.setVolume(kind, value));
    }

    /** 铺满两列的一档音量（主音量那一条）。 */
    protected GuiSlider addFullVolume(String label, SoundVolume kind) {
        GuiSlider volume = volumeSlider(label, kind);
        rows.full(volume);
        return volume;
    }

    /** 音量统一显示成整数百分数：滑条落 5% 一格，屏幕上就不会出现 87.5% 这种数。 */
    public static String volumeText(double value) {
        return Lang.t("common.percent", Math.round(value * 100));
    }

    private static GuiSlider slider(String label, double min, double max, double step, double initial,
                                    GuiSlider.Format format, DoubleConsumer onChange) {
        return new GuiSlider(label, min, max, step, initial, format, onChange);
    }

    /**
     * 几何只跟窗口尺寸走。绘制、点击、拖拽、滚轮四条路都先摆一次，
     * 命中测试才永远用着和屏幕上同一套坐标。
     */
    private void layoutRows() {
        int budget = Math.max(RowBlock.PITCH, height - DONE_BOTTOM - DONE_GAP - ROWS_TOP);
        int boxHeight = Math.min(budget, rows.contentHeight());
        panelTop = ROWS_TOP - 4;
        panelBottom = panelTop + boxHeight + 8;
        rows.layout(blockLeft(), ROWS_TOP, blockWidth(), boxHeight);
        int doneWidth = Math.min(RowBlock.WIDE_WIDTH, blockWidth());
        doneButton.setBounds(blockLeft() + (blockWidth() - doneWidth) / 2, height - DONE_BOTTOM, doneWidth);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        layoutRows();
        renderDirtBackground(graphics);
        renderSettingsHeader(graphics, title());
        renderPanel(graphics, panelTop, panelBottom);
        sync();
        rows.render(graphics, mouseX, mouseY);
        doneButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
        // tips 画在最上面：左边那条空白既是气泡的位置，也是左下角 log 的地盘，谁后画谁读得清
        renderTooltips(graphics, tipAt(mouseX, mouseY), seconds);
    }

    /** 光标指着的那枚控件：板子里的行优先，其次是钉底的「完成」。 */
    private WidgetTip tipAt(int mouseX, int mouseY) {
        WidgetTip tip = rows.tipAt(mouseX, mouseY);
        return tip != null ? tip : doneButton.tipAt(mouseX, mouseY);
    }

    @Override
    public boolean keyPressed(int key) {
        return rows.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        return rows.keyChar(value);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        layoutRows();
        WidgetTip underCursor = tipAt(mouseX, mouseY);
        boolean used = rows.click(mouseX, mouseY, button) || doneButton.click(mouseX, mouseY);
        if (used) {
            pokeTooltips(underCursor);
        }
        return used;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        layoutRows();
        WidgetTip underCursor = tipAt(mouseX, mouseY);
        boolean used = rows.drag(mouseX, mouseY, button);
        if (used) {
            pokeTooltips(underCursor);
        }
        return used;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        rows.release(button);
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        layoutRows();
        return rows.wheel(mouseY, amount);
    }
}
