package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import dev.msc.i18n.Lang;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;

/**
 * 游戏内物品栏：生存 176x166、创造 195x136；优先读 msc/assets 里 1.18 的原版贴图。
 * 先做展示与交互骨架：标签页、槽位悬停/选中、E/Esc 关闭；物品内容等物品系统接上再填。
 */
public final class InventoryScreen extends Screen {
    private static final int SLOT = 18;
    private static final int TAB_WIDTH = 28;
    private static final int TAB_HEIGHT = 32;

    private static final String[] TAB_ITEMS = {
            "textures/item/brick.png", "textures/block/oak_sapling.png",
            "textures/item/redstone.png", "textures/item/minecart.png",
            "textures/item/apple.png", "textures/item/iron_pickaxe.png",
            "textures/item/iron_sword.png"};

    private static final String[] ITEM_POOL = {
            "textures/item/diamond.png", "textures/item/apple.png", "textures/item/stick.png",
            "textures/item/iron_ingot.png", "textures/item/redstone.png", "textures/item/bow.png",
            "textures/item/book.png", "textures/item/coal.png", "textures/item/wheat.png"};

    private final int gameMode;
    private final Sprite backdrop;
    private final List<Slot> slots = new ArrayList<>();
    private int offhandIndex;
    private int left;
    private int top;
    private int panelWidth;
    private int panelHeight;
    private int selectedTab;
    private Slot selectedSlot;

    private record Slot(int x, int y, int index) {
    }

    public InventoryScreen(int gameMode) {
        this(gameMode, null);
    }

    public InventoryScreen(int gameMode, Sprite backdrop) {
        this.gameMode = gameMode;
        this.backdrop = backdrop;
    }

    private boolean creative() {
        return gameMode == 1;
    }

    /** 创造页第 6 个书签是玩家物品栏，布局和前面的 9x5 物品页不同。 */
    private boolean playerTab() {
        return creative() && selectedTab == 5;
    }

    @Override
    protected void init() {
        window.setCursorCaptured(false);
        slots.clear();
        panelWidth = creative() ? 195 : 176;
        panelHeight = creative() ? 136 : 166;
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        if (playerTab()) {
            // tab_inventory.png：上面是护甲/预览，下面 9x3 主背包 + 9 格快捷栏
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 9; column++) {
                    slots.add(new Slot(left + 8 + column * SLOT, top + 55 + row * SLOT,
                            row * 9 + column));
                }
            }
            for (int column = 0; column < 9; column++) {
                slots.add(new Slot(left + 8 + column * SLOT, top + 112, 27 + column));
            }
            offhandIndex = 36;
            slots.add(new Slot(left + 8 + 9 * SLOT + 4, top + 112, offhandIndex));
        } else if (creative()) {
            for (int row = 0; row < 5; row++) {
                for (int column = 0; column < 9; column++) {
                    slots.add(new Slot(left + 9 + column * SLOT, top + 18 + row * SLOT,
                            row * 9 + column));
                }
            }
            for (int column = 0; column < 9; column++) {
                slots.add(new Slot(left + 9 + column * SLOT, top + 112, 45 + column));
            }
            offhandIndex = 54;
            slots.add(new Slot(left + 9 + 9 * SLOT + 4, top + 112, offhandIndex));
        } else {
            for (int index = 0; index < 4; index++) {
                slots.add(new Slot(left + 8, top + 8 + index * SLOT, index));
            }
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 9; column++) {
                    slots.add(new Slot(left + 8 + column * SLOT, top + 84 + row * SLOT,
                            4 + row * 9 + column));
                }
            }
            for (int column = 0; column < 9; column++) {
                slots.add(new Slot(left + 8 + column * SLOT, top + 142, 31 + column));
            }
            offhandIndex = 40;
            slots.add(new Slot(left + 8 + 9 * SLOT + 4, top + 142, offhandIndex));
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        if (backdrop != null) {
            graphics.sprite(backdrop, 0, 0, width, height);
            graphics.fill(0, 0, width, height, 0x66000000);
        } else {
            graphics.fill(0, 0, width, height, 0x99000000);
        }
        String panelPath = creative()
                ? (selectedTab == 6 ? "textures/gui/container/creative_inventory/tab_item_search.png"
                        : selectedTab == 5 ? "textures/gui/container/creative_inventory/tab_inventory.png"
                                : "textures/gui/container/creative_inventory/tab_items.png")
                : "textures/gui/container/inventory.png";
        if (creative()) {
            // 主面板压在标签下沿之上：先画标签，再画面板
            drawTabs(graphics, mouseX, mouseY);
        }
        UiTextures.texture(panelPath).ifPresent(sprite -> graphics.sprite(sprite,
                left, top, panelWidth, panelHeight, 0, 0, panelWidth, panelHeight));
        String title = creative() ? Lang.t("inventory.creative") : Lang.t("inventory.title");
        graphics.textCentered(title, left + panelWidth / 2, top + 6, 8, 0xFF404040, false);
        drawItems(graphics);
        drawHover(graphics, mouseX, mouseY);
    }

    private void drawTabs(GuiGraphics graphics, int mouseX, int mouseY) {
        var tabs = UiTextures.texture("textures/gui/container/creative_inventory/tabs.png");
        for (int index = 0; index < 7; index++) {
            int x = left + index * TAB_WIDTH - (index == 6 ? 1 : 0);
            int y = top - TAB_HEIGHT + 5;
            if (tabs.isPresent()) {
                int column = Math.min(index, 5);
                // 原版 tabs.png：每格 28x32，第一行未选中、第二行选中；最后搜索页也套同一张
                graphics.sprite(tabs.get(), x, y, TAB_WIDTH, TAB_HEIGHT,
                        column * TAB_WIDTH, index == selectedTab ? TAB_HEIGHT : 0,
                        TAB_WIDTH, TAB_HEIGHT);
            } else {
                graphics.fill(x, y, TAB_WIDTH, TAB_HEIGHT,
                        index == selectedTab ? 0xFFC6C6C6 : 0xFF8B8B8B);
                graphics.outline(x, y, TAB_WIDTH, TAB_HEIGHT, 0xFF373737);
            }
            if (mouseX >= x && mouseX < x + TAB_WIDTH && mouseY >= y
                    && mouseY < y + TAB_HEIGHT) {
                graphics.fill(x, y, TAB_WIDTH, TAB_HEIGHT, 0x33FFFFFF);
            }
            UiTextures.texture(TAB_ITEMS[index]).ifPresent(icon -> graphics.sprite(icon,
                    x + 6, y + 8, 16, 16));
        }
    }

    private void drawItems(GuiGraphics graphics) {
        for (Slot slot : slots) {
            int index = slot.index();
            String item = index == offhandIndex ? null
                    : creative() && !playerTab()
                            ? ITEM_POOL[(index + selectedTab * 2) % ITEM_POOL.length]
                            : creative()
                                    ? ITEM_POOL[index % ITEM_POOL.length]
                                    : index >= 4
                                            ? ITEM_POOL[(index - 4) % ITEM_POOL.length]
                                            : null;
            if (item == null) {
                continue;
            }
            UiTextures.texture(item).ifPresent(sprite -> graphics.sprite(sprite,
                    slot.x(), slot.y(), 16, 16));
        }
        if (selectedSlot != null) {
            graphics.outline(selectedSlot.x() - 1, selectedSlot.y() - 1, SLOT, SLOT, 0xFFFFFFFF);
        }
    }

    private void drawHover(GuiGraphics graphics, int mouseX, int mouseY) {
        for (Slot slot : slots) {
            if (mouseX >= slot.x() && mouseX < slot.x() + SLOT
                    && mouseY >= slot.y() && mouseY < slot.y() + SLOT) {
                graphics.fill(slot.x(), slot.y(), SLOT, SLOT, 0x66FFFFFF);
                return;
            }
        }
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (creative()) {
            for (int index = 0; index < 7; index++) {
                int x = left + index * TAB_WIDTH - (index == 6 ? 1 : 0);
                int y = top - TAB_HEIGHT + 5;
                if (mouseX >= x && mouseX < x + TAB_WIDTH && mouseY >= y
                        && mouseY < y + TAB_HEIGHT) {
                    selectedTab = index;
                    selectedSlot = null;
                    init();
                    return true;
                }
            }
        }
        for (Slot slot : slots) {
            if (mouseX >= slot.x() && mouseX < slot.x() + SLOT
                    && mouseY >= slot.y() && mouseY < slot.y() + SLOT) {
                selectedSlot = slot;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key) {
        if (key == GLFW.GLFW_KEY_E || key == GLFW.GLFW_KEY_ESCAPE) {
            window.pop();
            return true;
        }
        return false;
    }

    @Override
    public boolean onEscape() {
        window.pop();
        return true;
    }
}
