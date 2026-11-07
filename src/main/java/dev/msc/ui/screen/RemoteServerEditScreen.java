package dev.msc.ui.screen;

import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.remote.RemoteServerEntry;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.RowWidget;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;
import dev.msc.ui.WidgetTip;

/**
 * 加一条或改一条远程条目，照原版「编辑服务器信息」那一页的字与规矩：
 * 服务器名称、服务器地址、端口三行，底下「完成 / 取消」并排。
 *
 * 三处刻意的设计，都是冲着「有人分不清半角和全角」这件事来的：
 * <ul>
 *   <li>地址栏与端口栏**坚决不吃全角标点**（U+FF01..U+FF5E、U+FFE0..U+FFE5、全角空格）：
 *       一个 {@code ：} 在屏幕上和 {@code :} 几乎一样，服务端却读不出，宁可当场丢掉并数下来喊一句；</li>
 *   <li>端口栏只吃数字；**地址里一旦写了半角冒号就收起端口栏**，换成绿色的「端口已录入」
 *       （§a），冒号删掉又长回来 —— 端口写在地址里还是写在端口栏里，两条路都认，但同一时刻只有一条摆着，
 *       免得两处各写一个端口，谁赢没人说得清；</li>
 *   <li>「完成」默认是暗的无效态，三项都填得出来才变正常；暗着的时候指上去就说差哪一项。</li>
 * </ul>
 * 端口栏在场时预填 {@value RemoteServerEntry#DEFAULT_PORT}：那是原版也给的那个数，
 * 而地址栏始终空着预填 —— 拿 {@code ":25565"} 当默认地址摆出来，
 * 看着像已经填好了，其实一个字都没写。名称栏新建时预填 {@code Minecraft Server}（重名加序号），
 * 这一栏只是列表上的叫法，不发给服务端，填了也不会有第二个人看见。
 */
public final class RemoteServerEditScreen extends Screen {
    /** 行距：输入框 20 高 + 上面 11 给标题，和焦点条目那一页同一档。 */
    private static final int ROW_PITCH = 31;
    /** 表单比原版 200 再收窄一点，不铺满屏幕。 */
    private static final int FORM_WIDTH = 176;
    private static final int TOP_SHIFT = 10;

    private final RemoteServerEntry.Store store;
    private final RemoteServerEntry entry;
    private GuiTextField name;
    private GuiTextField address;
    private GuiTextField port;
    private GuiButton saveButton;
    private GuiButton cancelButton;
    /** 差哪一项（语言 key），null = 三项都填得出来。每帧由 tick 重算，按钮的暗/亮和气泡都读它。 */
    private String missing;
    /** 全角字符被丢掉的累计数，只对增量说话：不数一下就喊，喊个不停更烦人。 */
    private int wideDrops;

    public RemoteServerEditScreen(RemoteServerEntry.Store store, RemoteServerEntry entry) {
        this.store = store;
        this.entry = entry == null ? new RemoteServerEntry() : entry;
    }

    @Override
    protected void init() {
        int left = width / 2 - FORM_WIDTH / 2;
        int top = (height - (3 * ROW_PITCH + GuiButton.HEIGHT)) / 2 - TOP_SHIFT;
        name = new GuiTextField(left, top, FORM_WIDTH, suggestedName())
                .setTooltip(Lang.t("remoteedit.tip.name"));
        address = new GuiTextField(left, top + ROW_PITCH, FORM_WIDTH, entry.host())
                .rejectsFullWidth().setTooltip(Lang.t("remoteedit.tip.address"));
        port = new GuiTextField(left, top + ROW_PITCH * 2, FORM_WIDTH,
                entry.host().isBlank() ? Integer.toString(RemoteServerEntry.DEFAULT_PORT)
                        : Integer.toString(entry.port()))
                .onlyDigits().setTooltip(Lang.t("remoteedit.tip.port"));
        int half = (FORM_WIDTH - 2) / 2;
        saveButton = new GuiButton(left, top + ROW_PITCH * 3, half, Lang.t("common.done"), this::save);
        cancelButton = new GuiButton(left + half + 2, top + ROW_PITCH * 3, half, Lang.t("common.cancel"),
                () -> window.pop()).setTooltip(Lang.t("remotelist.tip.cancel"));
        notice(Lang.t(entry.id() == null ? "notice.remotelist.new" : "notice.remotelist.edit"));
        syncGate();
    }

    /**
     * 名称那一栏的初值：改已有条目就沿用它自己的名字；新建时预填默认名，
     * 默认名已经被占了就依次试 {@code (1)}、{@code (2)}，取第一个没被占的。
     */
    private String suggestedName() {
        if (entry.id() != null || !entry.name().isBlank()) {
            return entry.name();
        }
        List<String> taken = store.load().stream()
                .map(RemoteServerEntry::name)
                .filter(existing -> !existing.isBlank())
                .toList();
        return RemoteServerEntry.uniqueDisplayName(Lang.t("remoteedit.default.name"), taken);
    }

    /** 输入每改一下都重新判一次：按钮的暗/亮、气泡里那句话、端口栏收不收，全从这一处出。 */
    @Override
    public void tick() {
        syncGate();
        reportWideDrops();
    }

    private void syncGate() {
        missing = missingField(name.value(), address.value(), port.value());
        saveButton.setEnabled(missing == null);
        saveButton.setTooltip(Lang.t(missing == null ? "remoteedit.tip.save" : missing));
    }

    /** 端口栏该不该摆着：地址里写了冒号，端口就归地址管，这一栏收起换成一行字。 */
    private boolean portFieldShown() {
        return !address.value().contains(":");
    }

    /**
     * 「完成」按下去还差哪一项，一次说清（返回语言 key，null 表示齐了）。
     *
     * 拆法只有一条：地址里带冒号就整串交给 {@link RemoteServerEntry#parseAddress}；
     * 不带冒号就把端口栏那一串接在地址后面再交给它。两条路合成一条，判据就不会各说各话。
     */
    static String missingField(String nameText, String addressText, String portText) {
        if (nameText.trim().isEmpty()) {
            return "remoteedit.need.name";
        }
        if (addressText.trim().isEmpty()) {
            return "remoteedit.need.address";
        }
        return switch (combined(addressText, portText).problem()) {
            case NONE -> null;
            case NO_HOST -> "remoteedit.need.address";
            case SPACES -> "remoteedit.need.spaces";
            case BAD_PORT -> "remoteedit.need.port";
        };
    }

    static RemoteServerEntry.Address combined(String addressText, String portText) {
        String written = addressText.trim();
        if (written.indexOf(':') >= 0) {
            return RemoteServerEntry.parseAddress(written);
        }
        return RemoteServerEntry.parseAddress(written + ":" + portText.trim());
    }

    /** 丢了全角字符要喊一句，但只在数目真的涨了时喊：每帧重喊会把浮条刷成一堵墙。 */
    private void reportWideDrops() {
        int now = address.fullWidthDrops();
        if (now != wideDrops) {
            wideDrops = now;
            noticeWarn(Lang.t("notice.remoteedit.widechars"));
        }
    }

    private void save() {
        RemoteServerEntry.Address parsed = combined(address.value(), port.value());
        entry.setName(name.value().trim());
        entry.setHost(parsed.host());
        entry.setPort(parsed.port());
        try {
            store.save(entry);
        } catch (IllegalStateException unwritable) {
            noticeWarn(unwritable.getMessage());
            return;
        }
        notice(Lang.t("notice.remotelist.saved", entry.displayName()));
        window.pop();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t(entry.id() == null ? "remoteedit.title.add" : "remoteedit.title.edit"),
                width / 2, 16, 8, UiColors.WHITE, true);
        graphics.text(Lang.t("remoteedit.name"), name.x(), name.y() - 11, UiColors.DIM);
        graphics.text(Lang.t("remoteedit.address"), address.x(), address.y() - 11, UiColors.DIM);
        graphics.text(Lang.t("remoteedit.port"), port.x(), port.y() - 11, UiColors.DIM);
        name.render(graphics, seconds);
        address.render(graphics, seconds);
        if (portFieldShown()) {
            port.render(graphics, seconds);
        } else {
            // 端口写进地址里了：这一栏收起，原地给一行字，让人看得见它为什么不见了
            String note = combined(address.value(), port.value()).ok()
                    ? "§a" + Lang.t("remoteedit.port.embedded")
                    : "§c" + Lang.t("remoteedit.port.unread");
            graphics.text(note, port.x(), port.y() + 6, UiColors.TEXT);
        }
        for (GuiButton button : buttons()) {
            button.render(graphics, mouseX, mouseY);
        }
        renderNotices(graphics, seconds);
        renderTooltips(graphics, tipAmong(widgets(), mouseX, mouseY), seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        WidgetTip underCursor = tipAmong(widgets(), mouseX, mouseY);
        // 暗着的「完成」也点了有话说：不这么接，GuiButton 会把这一下吃掉而什么都不说
        if (saveButton.contains(mouseX, mouseY) && !saveButton.enabled()) {
            noticeWarn(Lang.t("notice.remoteedit.incomplete"));
            pokeTooltips(underCursor);
            return true;
        }
        for (GuiButton candidate : buttons()) {
            if (candidate.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                return true;
            }
        }
        // 点到别处就退出输入框焦点（和设置页那一条规矩一样）
        name.mouseClicked(mouseX, mouseY);
        address.mouseClicked(mouseX, mouseY);
        if (portFieldShown()) {
            port.mouseClicked(mouseX, mouseY);
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key) {
        return name.keyPressed(key) || address.keyPressed(key) || (portFieldShown() && port.keyPressed(key));
    }

    @Override
    public boolean keyChar(char value) {
        name.charTyped(value);
        address.charTyped(value);
        if (portFieldShown()) {
            port.charTyped(value);
        }
        syncGate();
        reportWideDrops();
        return name.focused() || address.focused() || (portFieldShown() && port.focused());
    }

    private List<GuiButton> buttons() {
        return List.of(saveButton, cancelButton);
    }

    /** 气泡的命中顺序：三栏在前，按钮在后（端口栏收起时它不在 widgets 里，指上去不该冒出它的气泡）。 */
    private List<? extends RowWidget> widgets() {
        return portFieldShown()
                ? List.of(name, address, port, saveButton, cancelButton)
                : List.of(name, address, saveButton, cancelButton);
    }
}
