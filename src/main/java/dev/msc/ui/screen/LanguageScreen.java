package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/**
 * 语言选择页：照原版那一页摆 —— 页头「语言...」、中间一整块可滚的语言列表、
 * 列表下面一句「翻译不一定 100% 准确」的灰字、底部「强制使用Unicode字体」与「完成」两枚按钮。
 *
 * 列表里的每一行**只有字、没有按钮贴图**，这是原版的样式：悬停铺一层极淡的白，选中的那一行
 * 套一圈细边。点一行就立刻切过去（原版也是选中即生效，不是选完再按完成），
 * 所以整页的字下一帧就是新语言，只有语言名保持各自的母语写法。
 *
 * 语言从 {@code msc/lang/languages} 清单来；清单里提到、磁盘上没有的那一门在进页面时
 * 往左下角报一句英文（同一页只报一次，改窗口大小不重复喊）。
 */
public final class LanguageScreen extends Screen {
    private static final int LIST_TOP = 32;
    /** 列表下沿离窗口底多远：下面依次是警告行、两枚按钮。 */
    private static final int LIST_BOTTOM_GAP = 58;
    private static final int ROW_HEIGHT = 18;
    /** 列表宽：原版是 310，正好是一行语言名的可读宽度。 */
    private static final int LIST_WIDTH = 310;
    /** 底部两枚按钮：原版是各 150 宽、中间 10 像素缝。 */
    private static final int BUTTON_WIDTH = 150;
    private static final int BUTTON_GAP = 10;
    private static final int BUTTON_BOTTOM_GAP = 16;

    /** 一行语言：代码 + 它自己给的显示名。 */
    private record Entry(String code, String display) {
    }

    private final List<Entry> entries = new ArrayList<>();
    private final List<GuiButton> rows = new ArrayList<>();
    private final ScrollArea scroll = new ScrollArea();
    private GuiButton unicodeButton;
    private GuiButton doneButton;
    private boolean reportedMissing;

    private int listLeft;
    private int listTop;
    private int listWidth;
    private int listBottom;

    @Override
    protected void init() {
        entries.clear();
        for (String code : Lang.available()) {
            entries.add(new Entry(code, Lang.displayName(code)));
        }
        rows.clear();
        for (Entry entry : entries) {
            rows.add(new GuiButton(0, 0, LIST_WIDTH, ROW_HEIGHT, entry.display(),
                    () -> apply(entry.code())).setTextOnly(true));
        }
        unicodeButton = new GuiButton(0, 0, BUTTON_WIDTH, Lang.t("language.unicode", onOff()),
                this::toggleUnicode);
        doneButton = new GuiButton(0, 0, BUTTON_WIDTH, Lang.t("common.done"), () -> window.pop());
        reportMissing();
    }

    /**
     * 切换即生效：原版点一行就换语言，不等「完成」。
     * 换不成（文件刚好被删掉之类）就照实说缺哪个文件，不把界面留在假状态里。
     */
    private void apply(String code) {
        if (code.equals(Lang.locale())) {
            return;
        }
        if (!GlobalSettings.shared().setLanguage(code)) {
            noticeWarn(Lang.t("notice.settings.langmissing", code));
        }
    }

    /** 强制 Unicode 字体：立刻落盘，字形下一帧就换（见 MscFont）。 */
    private void toggleUnicode() {
        GlobalSettings shared = GlobalSettings.shared();
        shared.setForceUnicode(!shared.forceUnicode());
        // 提示是英文的，开关状态也用 on/off，不跟着界面语言变成「开/关」——
        // 那一排字要能被 grep，混进中文就不好搜了。
        notice(Lang.t("notice.lang.unicode", shared.forceUnicode() ? "on" : "off"));
    }

    private static String onOff() {
        return Lang.t(GlobalSettings.shared().forceUnicode() ? "common.on" : "common.off");
    }

    /** 清单里有、磁盘上没有的语言：一句话一个，进这一页时报一次。 */
    private void reportMissing() {
        if (reportedMissing) {
            return;
        }
        reportedMissing = true;
        for (String code : Lang.missing()) {
            noticeWarn(Lang.t("notice.settings.langmissing", code));
        }
    }

    /**
     * 几何只跟窗口尺寸走：绘制、点击、滚轮都先摆一次，命中测试才永远和屏幕上是同一套坐标。
     * 可见行也在这里发坐标，免得点击落在一个还没画过的行上。
     */
    private void layout() {
        listWidth = Math.min(LIST_WIDTH, width - 16);
        listLeft = width / 2 - listWidth / 2;
        listTop = LIST_TOP;
        listBottom = height - LIST_BOTTOM_GAP;
        scroll.layout(listLeft, listTop, listWidth, listBottom - listTop, ROW_HEIGHT);
        scroll.setRows(entries.size());
        int first = scroll.first();
        int visible = scroll.visibleRows();
        for (int index = first; index < rows.size() && index < first + visible; index++) {
            rows.get(index).setBounds(listLeft, listTop + (index - first) * ROW_HEIGHT, listWidth);
        }
        int buttonWidth = Math.min(BUTTON_WIDTH, (width - 24 - BUTTON_GAP) / 2);
        int total = buttonWidth * 2 + BUTTON_GAP;
        int left = width / 2 - total / 2;
        int buttonY = height - BUTTON_BOTTOM_GAP - GuiButton.HEIGHT;
        unicodeButton.setBounds(left, buttonY, buttonWidth);
        doneButton.setBounds(left + buttonWidth + BUTTON_GAP, buttonY, buttonWidth);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        layout();
        renderDirtBackground(graphics);
        // 原版的列表底色是**通栏**的一条暗带：行只有 310 宽、居中，但暗带铺满整屏宽度
        graphics.fill(0, listTop, width, listBottom - listTop, UiColors.PANEL);

        // 行只在列表框里画：滚到框外的那几行不能压到警告行和按钮上
        graphics.scissor(listLeft, listTop, listWidth, listBottom - listTop);
        int first = scroll.first();
        int visible = scroll.visibleRows();
        for (int index = first; index < entries.size() && index < first + visible; index++) {
            GuiButton row = rows.get(index);
            row.setSelected(entries.get(index).code().equals(Lang.locale()));
            row.render(graphics, mouseX, mouseY);
        }
        graphics.endScissor();
        scroll.render(graphics, mouseX, mouseY);

        graphics.textCentered(Lang.t("language.title"), width / 2, 15, 8, UiColors.WHITE, true);
        graphics.textCentered(Lang.t("language.warning"), width / 2, height - 50, 8, UiColors.DIM, false);

        // 标签每帧取一次：点完某一行语言已经换了，这一页的字要跟着换，不能停在 init 时那份
        unicodeButton.setLabel(Lang.t("language.unicode", onOff()));
        doneButton.setLabel(Lang.t("common.done"));
        unicodeButton.render(graphics, mouseX, mouseY);
        doneButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        layout();
        // 滚动条先吃：点拇指那一下不该同时选中它底下的那一行
        if (scroll.press(mouseX, mouseY)) {
            return true;
        }
        if (mouseX >= listLeft && mouseX < listLeft + listWidth
                && mouseY >= listTop && mouseY < listBottom) {
            int index = scroll.first() + (mouseY - listTop) / ROW_HEIGHT;
            if (index >= 0 && index < rows.size()) {
                rows.get(index).click(mouseX, mouseY);
            }
            return true;
        }
        if (unicodeButton.click(mouseX, mouseY)) {
            return true;
        }
        return doneButton.click(mouseX, mouseY);
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        layout();
        scroll.drag(mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        scroll.release();
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        layout();
        if (mouseX < listLeft || mouseX >= listLeft + listWidth
                || mouseY < listTop || mouseY >= listBottom) {
            return false;
        }
        scroll.scroll(amount);
        return true;
    }
}
