package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.server.ServerInstance;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;

/**
 * 游戏内暂停菜单：底图用打开那一刻抓的游戏画面，再压一层高透明黑。
 * 按钮贴图读 assets 的 widgets.png：同一张 200x20，y=46 暗、66 亮、86 选中亮。
 */
public final class PauseScreen extends Screen {
    private static final int BUTTON_WIDTH = 200;
    private static final int BUTTON_HEIGHT = 20;
    private static final int STATE_DARK = 46;
    private static final int STATE_LIGHT = 66;
    private static final int STATE_SELECTED = 86;

    private record Button(int x, int y, int width, String label, Runnable action, boolean enabled) {
    }

    private final Sprite backdrop;
    private final ServerInstance instance;
    private final List<Button> buttons = new ArrayList<>();
    private int titleX;
    private int titleY;

    public PauseScreen(Sprite backdrop, ServerInstance instance) {
        this.backdrop = backdrop;
        this.instance = instance;
    }

    @Override
    protected void init() {
        buttons.clear();
        titleX = width / 2;
        titleY = height / 4;
        int y = titleY + 24;
        int small = (BUTTON_WIDTH - 4) / 2;
        buttons.add(full(y, "pause.resume", () -> window.pop()));
        y += BUTTON_HEIGHT + 4;
        buttons.add(half(y, 0, small, "pause.progress", null));
        buttons.add(half(y, small + 4, small, "pause.stats", null));
        y += BUTTON_HEIGHT + 4;
        buttons.add(half(y, 0, small, "pause.feedback", null));
        buttons.add(half(y, small + 4, small, "pause.bugs", null));
        y += BUTTON_HEIGHT + 4;
        buttons.add(half(y, 0, small, "pause.options", () -> window.push(new SettingsScreen())));
        buttons.add(half(y, small + 4, small, "pause.lan", null));
        y += BUTTON_HEIGHT + 4;
        buttons.add(full(y, "pause.quit", () -> {
            window.popToRoot();
            if (instance != null) {
                window.push(new FocusRunScreen(instance));
            }
        }));
    }

    private Button full(int y, String label, Runnable action) {
        return new Button((width - BUTTON_WIDTH) / 2, y, BUTTON_WIDTH, label, action,
                action != null);
    }

    private Button half(int y, int offset, int buttonWidth, String label, Runnable action) {
        int x = (this.width - BUTTON_WIDTH) / 2 + offset;
        return new Button(x, y, buttonWidth, label, action, action != null);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        if (backdrop != null) {
            graphics.sprite(backdrop, 0, 0, width, height);
        }
        graphics.fill(0, 0, width, height, 0x66000000);
        graphics.textCentered(Lang.t("pause.title"), titleX, titleY, 8, UiColors.WHITE, true);
        var texture = UiTextures.texture("textures/gui/widgets.png");
        for (Button button : buttons) {
            boolean hover = button.enabled && mouseX >= button.x()
                    && mouseX < button.x() + button.width()
                    && mouseY >= button.y() && mouseY < button.y() + BUTTON_HEIGHT;
            if (texture.isPresent()) {
                int state = !button.enabled() ? STATE_DARK
                        : hover ? STATE_SELECTED : STATE_LIGHT;
                drawButton(graphics, texture.get(), button.x(), button.y(), button.width(), state);
            } else {
                graphics.fill(button.x(), button.y(), button.width(), BUTTON_HEIGHT,
                        button.enabled() ? 0xFF6B6B6B : 0xFF3A3A3A);
                graphics.outline(button.x(), button.y(), button.width(), BUTTON_HEIGHT,
                        0xFF000000);
            }
            graphics.textCentered(Lang.t(button.label()), button.x() + button.width() / 2,
                    button.y() + 6, 8, button.enabled() ? UiColors.WHITE : 0xFF7A7A7A, true);
        }
    }

    /**
     * 短按钮不能把整张 200 宽横向压扁：左右各取 4px 原边，中间只抽 1px 拉长，
     * 描边还保持原来的像素宽度。
     */
    private static void drawButton(GuiGraphics graphics, Sprite sprite, int x, int y,
                                   int width, int state) {
        if (width >= BUTTON_WIDTH) {
            graphics.sprite(sprite, x, y, width, BUTTON_HEIGHT, 0, state, BUTTON_WIDTH,
                    BUTTON_HEIGHT);
            return;
        }
        // 只从源图中裁出需要的长度，不缩放：左右 4px 原边各画一次，中间直接截取
        int cap = 4;
        int middle = Math.max(1, width - cap * 2);
        graphics.sprite(sprite, x, y, cap, BUTTON_HEIGHT, 0, state, cap, BUTTON_HEIGHT);
        graphics.sprite(sprite, x + cap, y, middle, BUTTON_HEIGHT, cap, state, middle,
                BUTTON_HEIGHT);
        graphics.sprite(sprite, x + cap + middle, y, cap, BUTTON_HEIGHT,
                BUTTON_WIDTH - cap, state, cap, BUTTON_HEIGHT);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (button != 0) {
            return false;
        }
        for (Button candidate : buttons) {
            if (mouseX >= candidate.x() && mouseX < candidate.x() + candidate.width()
                    && mouseY >= candidate.y() && mouseY < candidate.y() + BUTTON_HEIGHT) {
                if (candidate.enabled()) {
                    candidate.action().run();
                } else {
                    notice(Lang.t("pause.notWired"));
                }
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onEscape() {
        window.pop();
        return true;
    }
}
