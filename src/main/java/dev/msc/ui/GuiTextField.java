package dev.msc.ui;

import org.lwjgl.glfw.GLFW;

/** 单行输入框：深色内槽 + 焦点描边 + 光标闪烁，和原版 GuiTextField 的观感一致。 */
public final class GuiTextField implements RowWidget {
    private static final int HEIGHT = 20;
    private static final int MAX_LENGTH = 96;
    /** 全局唯一吃键盘的那一栏：点了别处就得由它松手，也容不下两栏同时在闪。 */
    private static GuiTextField focusedField;

    private int x;
    private int y;
    private int width;
    private String text;
    private int cursor;
    private boolean focused;
    private Runnable onSubmit;
    private String tooltip;
    /** 这句说明讲的是不是回不去的操作：气泡字色分黄 / 红两档。 */
    private boolean tooltipDanger;
    /** 只收数字的栏位（端口、视距这些），见 {@link #onlyDigits()}。 */
    private boolean digits;

    public GuiTextField(int x, int y, int width, String initial) {
        this.x = x;
        this.y = y;
        this.width = width;
        this.text = initial;
        this.cursor = initial.length();
    }

    /** 表单要跟着滚动条走：坐标不是建的时候钉死的。绘制与命中都读这一套，不会错位。 */
    @Override
    public void setBounds(int x, int y, int width) {
        this.x = x;
        this.y = y;
        this.width = width;
    }

    /** 挂一行悬浮说明（这一栏到底填什么，指上去才说）。 */
    public GuiTextField setTooltip(String tooltip) {
        this.tooltip = tooltip;
        return this;
    }

    /** 同上，但这一栏填错会带走东西（例如把世界目录指偏）：气泡用 §c 红字。 */
    public GuiTextField setDangerTooltip(String tooltip) {
        this.tooltip = tooltip;
        this.tooltipDanger = true;
        return this;
    }

    /** 只收数字：端口、视距这类栏位不该让人填出一句话来。 */
    public GuiTextField onlyDigits() {
        this.digits = true;
        return this;
    }

    @Override
    public WidgetTip tipAt(int mouseX, int mouseY) {
        return tooltip == null || tooltip.isEmpty() || !contains(mouseX, mouseY)
                ? null
                : new WidgetTip(this, tooltip, mouseX, mouseY, tooltipDanger);
    }

    /** 栅格里的行：RowBlock 只交光标，闪烁自己读单调钟，不让每一层界面再传一遍 seconds。 */
    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY) {
        render(graphics, System.nanoTime() / 1_000_000_000.0);
    }

    public void render(GuiGraphics graphics, double seconds) {
        graphics.fill(x, y, width, HEIGHT, focused ? 0xFFFFFFA0 : 0xFFA0A0A0);
        graphics.fill(x + 1, y + 1, width - 2, HEIGHT - 2, 0xFF000000);
        graphics.scissor(x + 3, y + 2, width - 6, HEIGHT - 4);
        graphics.text(text, x + 4, y + 5, 0xFFE0E0E0);
        if (focused && (long) (seconds * 2.0) % 2 == 0) {
            graphics.fill(x + 4 + graphics.textWidth(text.substring(0, cursor)), y + 4, 1, HEIGHT - 8, 0xFFE0E0E0);
        }
        graphics.endScissor();
    }

    public boolean contains(int mouseX, int mouseY) {
        return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + HEIGHT;
    }

    /** 栅格里的行：RowBlock 交进来的就是这次点击的坐标，指到框上即抢焦点。 */
    @Override
    public boolean click(int mouseX, int mouseY) {
        return mouseClicked(mouseX, mouseY);
    }

    public boolean mouseClicked(int mouseX, int mouseY) {
        boolean hit = contains(mouseX, mouseY);
        setFocused(hit);
        if (hit) {
            cursor = text.length();
        }
        return hit;
    }

    /**
     * 点在任何非输入框的地方 —— 按钮、滑块、滚动条、空白 —— 都要让输入框松手。
     * 焦点记在这一类上而不是各个界面里，所以点击入口调一次就全覆盖，不会有哪页忘了清。
     * 被点中的那一栏随后自己再抢回去。
     */
    public static void releaseFocusOutside(int mouseX, int mouseY) {
        if (focusedField != null && !focusedField.contains(mouseX, mouseY)) {
            focusedField.setFocused(false);
        }
    }

    public void charTyped(char value) {
        if (!focused || value < 0x20 || value == 0x7F || text.length() >= MAX_LENGTH) {
            return;
        }
        if (digits && (value < '0' || value > '9')) {
            return;
        }
        text = text.substring(0, cursor) + value + text.substring(cursor);
        cursor++;
    }

    public boolean keyPressed(int key) {
        if (!focused) {
            return false;
        }
        switch (key) {
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (cursor > 0) {
                    text = text.substring(0, cursor - 1) + text.substring(cursor);
                    cursor--;
                }
                return true;
            }
            case GLFW.GLFW_KEY_DELETE -> {
                text = text.substring(0, cursor) + text.substring(Math.min(cursor + 1, text.length()));
                return true;
            }
            case GLFW.GLFW_KEY_LEFT -> {
                cursor = Math.max(0, cursor - 1);
                return true;
            }
            case GLFW.GLFW_KEY_RIGHT -> {
                cursor = Math.min(text.length(), cursor + 1);
                return true;
            }
            case GLFW.GLFW_KEY_HOME -> {
                cursor = 0;
                return true;
            }
            case GLFW.GLFW_KEY_END -> {
                cursor = text.length();
                return true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                if (onSubmit != null) {
                    onSubmit.run();
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    public String value() {
        return text;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int width() {
        return width;
    }

    public GuiTextField setValue(String value) {
        text = value;
        cursor = value.length();
        return this;
    }

    public void setFocused(boolean focused) {
        // 全局只容一栏吃键盘：抢焦点时把上一栏的描边和闪烁一起收掉，别留两栏同时在闪
        if (focused && focusedField != null && focusedField != this) {
            focusedField.focused = false;
        }
        this.focused = focused;
        if (focused) {
            focusedField = this;
        } else if (focusedField == this) {
            focusedField = null;
        }
    }

    public boolean focused() {
        return focused;
    }

    public void onSubmit(Runnable onSubmit) {
        this.onSubmit = onSubmit;
    }
}
