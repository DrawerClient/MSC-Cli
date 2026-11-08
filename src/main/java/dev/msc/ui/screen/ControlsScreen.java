package dev.msc.ui.screen;

import java.util.List;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiSlider;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.KeyBindingRow;
import dev.msc.ui.KeyNames;
import dev.msc.ui.RowWidget;
import dev.msc.ui.UiColors;
import dev.msc.ui.WidgetTip;

/**
 * 「按键控制」页：照原版那一页的骨架 —— 顶部是鼠标反转 / 灵敏度 / 触屏 / 自动跳跃，
 * 中间「移动」一节逐个列动作与键位，右边一枚重置；底部整宽「重置按键」与钉底的「完成」。
 *
 * 点键位按钮后进入「按下按键...」，下一次按下任意键就落盘（Esc 取消）。
 * 键位存在 ~/.msc/settings.properties 的 key.<动作> 里，世界画面读同一份。
 */
public final class ControlsScreen extends SettingsPageScreen {
    private static final List<String> ACTIONS =
            List.of("forward", "back", "left", "right", "sneak", "sprint", "jump", "fly");
    private static final List<String> INTERACT_ACTIONS =
            List.of("attack", "break", "place", "use");
    private static final List<String> DEBUG_ACTIONS = List.of("debugInfo", "avatarManager");
    private static final List<String> GUI_ACTIONS =
            List.of("hotbar1", "hotbar2", "hotbar3", "hotbar4", "hotbar5", "hotbar6",
                    "hotbar7", "hotbar8", "hotbar9", "hotbarCycle", "inventory",
                    "chat", "command");

    private final GlobalSettings settings = GlobalSettings.shared();
    private String listening;
    private GuiButton invertButton;
    private GuiButton touchButton;
    private GuiButton autoJumpButton;
    private GuiSlider sensitivity;

    @Override
    protected void build() {
        invertButton = option("-", () -> settings.setInvertMouse(!settings.invertMouse()));
        autoJumpButton = option("-", () -> settings.setAutoJump(!settings.autoJump()));
        addPair(invertButton, autoJumpButton);

        // 灵敏度用整行：半宽里「鼠标灵敏度: 100%」会被滑条拇指压住
        sensitivity = addFullSlider(Lang.t("controls.sensitivity"), 0, 2, 0.01,
                settings.mouseSensitivity(), value -> Math.round(value * 100) + "%",
                settings::setMouseSensitivity);

        touchButton = option("-", () -> settings.setTouchscreen(!settings.touchscreen()));
        addHalf(touchButton);

        addLabel(Lang.t("controls.interact"), UiColors.HINT);
        rows.full(new ReachRow());
        for (String action : INTERACT_ACTIONS) {
            boolean waiting = action.equals(listening);
            Runnable resetKey = () -> {
                settings.resetKey(action);
                init();
            };
            rows.full(new KeyBindingRow(Lang.t("controls." + action),
                    waiting ? Lang.t("controls.listening") : KeyNames.of(settings.key(action)),
                    Lang.t("controls.reset"), () -> listen(action), () -> confirmReset(resetKey)));
        }

        addLabel(Lang.t("controls.move"), UiColors.HINT);
        for (String action : ACTIONS) {
            boolean waiting = action.equals(listening);
            Runnable resetKey = () -> {
                settings.resetKey(action);
                init();
            };
            rows.full(new KeyBindingRow(Lang.t("controls." + action),
                    waiting ? Lang.t("controls.listening") : KeyNames.of(settings.key(action)),
                    Lang.t("controls.reset"), () -> listen(action), () -> confirmReset(resetKey)));
        }
        addLabel(Lang.t("controls.gui"), UiColors.HINT);
        for (String action : GUI_ACTIONS) {
            boolean waiting = action.equals(listening);
            Runnable resetKey = () -> {
                settings.resetKey(action);
                init();
            };
            rows.full(new KeyBindingRow(Lang.t("controls." + action),
                    waiting ? Lang.t("controls.listening") : KeyNames.of(settings.key(action)),
                    Lang.t("controls.reset"), () -> listen(action), () -> confirmReset(resetKey)));
        }
        addLabel(Lang.t("controls.debug"), UiColors.HINT);
        for (String action : DEBUG_ACTIONS) {            boolean waiting = action.equals(listening);
            Runnable resetKey = () -> {
                settings.resetKey(action);
                init();
            };
            rows.full(new KeyBindingRow(Lang.t("controls." + action),
                    waiting ? Lang.t("controls.listening") : KeyNames.of(settings.key(action)),
                    Lang.t("controls.reset"), () -> listen(action), () -> confirmReset(resetKey)));
        }
        rows.full(new ToggleRow());
        Runnable resetAll = () -> {
            settings.resetKeys();
            init();
        };
        addButton(Lang.t("controls.resetall"), () -> confirmReset(resetAll));
    }

    /** 重置掉的键位回不来：自定的那一下先过一次「警告!」才抹回默认值。 */
    /** 交互距离一行：白字标题在左，输入框收半，重置按钮贴右。 */
    private final class ReachRow implements RowWidget {
        private final GuiTextField field = new GuiTextField(0, 0, 80,
                String.format(java.util.Locale.ROOT, "%.1f", settings.reach()));
        private final GuiButton reset = new GuiButton(0, 0, 44, Lang.t("controls.reset"),
                () -> {
                    settings.setReach(6.0);
                    field.setValue(String.format(java.util.Locale.ROOT, "%.1f", settings.reach()));
                    notice(Lang.t("controls.reach.saved", settings.reach()));
                });
        private int x;
        private int y;

        ReachRow() {
            field.onSubmit(() -> applyReach(field));
        }

        @Override
        public void setBounds(int x, int y, int width) {
            this.x = x;
            this.y = y;
            int fieldWidth = 96;
            field.setBounds(x + width - fieldWidth - 46 - 6, y, fieldWidth);
            reset.setBounds(x + width - 46, y, 46);
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY) {
            graphics.text(Lang.t("controls.reach"), x, y + 6, UiColors.WHITE);
            field.render(graphics, mouseX, mouseY);
            reset.render(graphics, mouseX, mouseY);
        }

        @Override
        public boolean click(int mouseX, int mouseY) {
            return field.mouseClicked(mouseX, mouseY) || reset.click(mouseX, mouseY);
        }

        @Override
        public boolean keyPressed(int key) {
            return field.keyPressed(key);
        }

        @Override
        public boolean keyChar(char value) {
            return field.keyChar(value);
        }

        @Override
        public WidgetTip tipAt(int mouseX, int mouseY) {
            WidgetTip tip = field.tipAt(mouseX, mouseY);
            return tip != null ? tip : reset.tipAt(mouseX, mouseY);
        }
    }

    /** 调试栏目里的「坐标始终显示」：键位按钮的位置换成开关，后面没有重置。 */
    private final class ToggleRow implements RowWidget {
        private final GuiButton toggle = new GuiButton(0, 0, 96, "-", () -> {
            settings.setCoordinateAlwaysVisible(!settings.coordinateAlwaysVisible());
            sync();
        });
        private int x;
        private int y;

        @Override
        public void setBounds(int x, int y, int width) {
            this.x = x;
            this.y = y;
            toggle.setBounds(x + width - 96 - 46 - 6, y, 96);
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY) {
            graphics.textShadow(Lang.t("controls.coordinateAlways"), x + 2, y + 6, UiColors.WHITE);
            toggle.setLabel(Lang.t(settings.coordinateAlwaysVisible() ? "common.on" : "common.off"));
            toggle.render(graphics, mouseX, mouseY);
        }

        @Override
        public boolean click(int mouseX, int mouseY) {
            return toggle.click(mouseX, mouseY);
        }

        @Override
        public WidgetTip tipAt(int mouseX, int mouseY) {
            return toggle.tipAt(mouseX, mouseY);
        }
    }

    private void confirmReset(Runnable action) {
        window.push(ConfirmScreen.danger(action));
    }

    private void listen(String action) {
        listening = action;
        init();
    }

    @Override
    protected void sync() {
        invertButton.setLabel(Lang.t("controls.invert", onOff(settings.invertMouse())));
        touchButton.setLabel(Lang.t("controls.touch", onOff(settings.touchscreen())));
        autoJumpButton.setLabel(Lang.t("controls.autojump", onOff(settings.autoJump())));
    }

    private static String onOff(boolean value) {
        return Lang.t(value ? "common.on" : "common.off");
    }

    /** 交互距离输入框：只认 double，夹到 1..64；回车生效。 */
    private void applyReach(GuiTextField field) {
        try {
            double value = Double.parseDouble(field.value().trim());
            settings.setReach(value);
            field.setValue(String.format(java.util.Locale.ROOT, "%.1f", settings.reach()));
            notice(Lang.t("controls.reach.saved", settings.reach()));
        } catch (NumberFormatException malformed) {
            noticeWarn(Lang.t("controls.reach.invalid"));
        }
    }

    @Override
    public boolean mouseButton(int button, int action) {
        if (listening == null) {
            return false;
        }
        if (action == org.lwjgl.glfw.GLFW.GLFW_PRESS) {
            settings.setKey(listening, 1000 + button);
            listening = null;
            init();
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key) {
        if (listening == null) {
            return super.keyPressed(key);
        }
        settings.setKey(listening, key);
        listening = null;
        init();
        return true;
    }

    /** 改键途中按 Esc 只取消这次捕获，不退出这一页。 */
    @Override
    public boolean onEscape() {
        if (listening != null) {
            listening = null;
            init();
            return true;
        }
        return false;
    }

    @Override
    protected String title() {
        return Lang.t("controls.title");
    }
}
