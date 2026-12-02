package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import dev.msc.i18n.Lang;
import dev.msc.item.ClientInventory;
import dev.msc.item.ItemRegistry;
import dev.msc.item.ItemStack;
import dev.msc.item.PlayerInventory;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;

/** 玩家物品栏 / 创造模式物品页，带真实 ItemStack 和鼠标物品交互。 */
public final class InventoryScreen extends Screen {
    private static final int SLOT = 18;
    private static final int TAB_WIDTH = 28;
    private static final int TAB_HEIGHT = 32;

    private static final String[] TAB_ITEMS = {
            "textures/item/brick.png", "textures/block/oak_sapling.png",
            "textures/item/redstone.png", "textures/item/minecart.png",
            "textures/item/apple.png", "textures/item/iron_pickaxe.png",
            "textures/item/iron_sword.png"};

    private final int gameMode;
    private final Sprite backdrop;
    private final PlayerInventory inventory = ClientInventory.shared();
    private final List<Slot> slots = new ArrayList<>();
    private ItemStack cursor = ItemStack.EMPTY;
    private Slot hovered;
    private int offhandIndex;
    private int left;
    private int top;
    private int panelWidth;
    private int panelHeight;
    private int selectedTab;
    private int mouseX;
    private int mouseY;

    private record Slot(int x, int y, int index, String paletteId) {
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

    private boolean playerTab() {
        return creative() && selectedTab == 5;
    }

    private boolean paletteTab() {
        return creative() && selectedTab != 5;
    }

    @Override
    protected void init() {
        window.setCursorCaptured(false);
        slots.clear();
        panelWidth = creative() ? 195 : 176;
        panelHeight = creative() ? 136 : 166;
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        if (paletteTab()) {
            for (int row = 0; row < 5; row++) {
                for (int column = 0; column < 9; column++) {
                    int paletteIndex = row * 9 + column;
                    String id = palette(paletteIndex);
                    slots.add(new Slot(left + 9 + column * SLOT, top + 18 + row * SLOT,
                            -1, id));
                }
            }
            for (int column = 0; column < 9; column++) {
                slots.add(new Slot(left + 9 + column * SLOT, top + 112, column, null));
            }
            offhandIndex = PlayerInventory.OFFHAND;
            slots.add(new Slot(left + 9 + 9 * SLOT + 4, top + 112, offhandIndex, null));
            return;
        }
        if (creative()) {
            for (int index = 0; index < 4; index++) {
                slots.add(new Slot(left + 8, top + 8 + index * SLOT,
                        PlayerInventory.ARMOR_START + index, null));
            }
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 9; column++) {
                    slots.add(new Slot(left + 8 + column * SLOT, top + 55 + row * SLOT,
                            PlayerInventory.MAIN_START + row * 9 + column, null));
                }
            }
            for (int column = 0; column < 9; column++) {
                slots.add(new Slot(left + 8 + column * SLOT, top + 112, column, null));
            }
            offhandIndex = PlayerInventory.OFFHAND;
            slots.add(new Slot(left + 8 + 9 * SLOT + 4, top + 112, offhandIndex, null));
            return;
        }
        for (int index = 0; index < 4; index++) {
            slots.add(new Slot(left + 8, top + 8 + index * SLOT,
                    PlayerInventory.ARMOR_START + index, null));
        }
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 9; column++) {
                slots.add(new Slot(left + 8 + column * SLOT, top + 84 + row * SLOT,
                        PlayerInventory.MAIN_START + row * 9 + column, null));
            }
        }
        for (int column = 0; column < 9; column++) {
            slots.add(new Slot(left + 8 + column * SLOT, top + 142, column, null));
        }
        offhandIndex = PlayerInventory.OFFHAND;
        slots.add(new Slot(left + 8 + 9 * SLOT + 4, top + 142, offhandIndex, null));
    }

    private String palette(int index) {
        List<String> items = ItemRegistry.CREATIVE_ITEMS;
        return items.get((index + selectedTab * 11) % items.size());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        this.mouseX = mouseX;
        this.mouseY = mouseY;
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
            drawTabs(graphics, mouseX, mouseY);
        }
        UiTextures.texture(panelPath).ifPresent(sprite -> graphics.sprite(sprite,
                left, top, panelWidth, panelHeight, 0, 0, panelWidth, panelHeight));
        String title = creative() ? Lang.t("inventory.creative") : Lang.t("inventory.title");
        graphics.textCentered(title, left + panelWidth / 2, top + 6, 8, 0xFF404040, false);

        hovered = null;
        for (Slot slot : slots) {
            ItemStack stack = stackAt(slot);
            if (!stack.isEmpty()) {
                drawItem(graphics, slot, stack);
            }
            if (mouseX >= slot.x() && mouseX < slot.x() + SLOT
                    && mouseY >= slot.y() && mouseY < slot.y() + SLOT) {
                hovered = slot;
                graphics.fill(slot.x(), slot.y(), SLOT, SLOT, 0x66FFFFFF);
                drawTooltip(graphics, stack);
            }
        }
        if (!paletteTab()) {
            graphics.outline(left + 8 + inventory.selected() * SLOT - 1, slotYForHotbar() - 1,
                    SLOT, SLOT, 0xFFFFFFFF);
        }
        if (!cursor.isEmpty()) {
            drawStack(graphics, cursor, mouseX - 8, mouseY - 8);
            graphics.textShadow(Integer.toString(cursor.count()), mouseX + 7, mouseY + 4,
                    0xFFFFFFFF);
        }
    }

    private int slotYForHotbar() {
        return creative() ? top + 112 : top + 142;
    }

    private ItemStack stackAt(Slot slot) {
        if (slot.paletteId() != null) {
            return new ItemStack(slot.paletteId(), ItemStack.maxStack(slot.paletteId()));
        }
        return inventory.get(slot.index());
    }

    private void drawItem(GuiGraphics graphics, Slot slot, ItemStack stack) {
        drawStack(graphics, stack, slot.x(), slot.y());
    }

    private void drawStack(GuiGraphics graphics, ItemStack stack, int x, int y) {
        String texture = ItemRegistry.definition(stack.id()).texture();
        UiTextures.texture(texture).ifPresent(sprite -> graphics.sprite(sprite, x, y, 16, 16));
        if (stack.count() > 1) {
            graphics.textShadow(Integer.toString(stack.count()), x + 17
                    - graphics.textWidth(Integer.toString(stack.count())), y + 9, 0xFFFFFFFF);
        }
    }

    private void drawTooltip(GuiGraphics graphics, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        String text = ItemRegistry.definition(stack.id()).displayName();
        int w = graphics.textWidth(text) + 8;
        int x = Math.min(mouseX + 10, width - w - 2);
        int y = Math.max(2, mouseY - 14);
        graphics.fill(x, y, w, 14, 0xE0000000);
        graphics.outline(x, y, w, 14, UiColors.EDGE);
        graphics.text(text, x + 4, y + 3, UiColors.WHITE);
    }

    private void drawTabs(GuiGraphics graphics, int mouseX, int mouseY) {
        var tabs = UiTextures.texture("textures/gui/container/creative_inventory/tabs.png");
        for (int index = 0; index < 7; index++) {
            int x = left + index * TAB_WIDTH - (index == 6 ? 1 : 0);
            int y = top - TAB_HEIGHT + 5;
            if (tabs.isPresent()) {
                int column = Math.min(index, 5);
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

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (creative()) {
            for (int index = 0; index < 7; index++) {
                int x = left + index * TAB_WIDTH - (index == 6 ? 1 : 0);
                int y = top - TAB_HEIGHT + 5;
                if (mouseX >= x && mouseX < x + TAB_WIDTH && mouseY >= y
                        && mouseY < y + TAB_HEIGHT) {
                    selectedTab = index;
                    init();
                    return true;
                }
            }
        }
        for (Slot slot : slots) {
            if (mouseX >= slot.x() && mouseX < slot.x() + SLOT
                    && mouseY >= slot.y() && mouseY < slot.y() + SLOT) {
                clickSlot(slot, button);
                return true;
            }
        }
        return false;
    }

    private void clickSlot(Slot slot, int button) {
        if (slot.paletteId() != null) {
            cursor = new ItemStack(slot.paletteId(), ItemStack.maxStack(slot.paletteId()));
            return;
        }
        int index = slot.index();
        if (index < 0 || index >= PlayerInventory.SIZE) {
            return;
        }
        ItemStack current = inventory.get(index);
        if ((window.keyDown(GLFW.GLFW_KEY_LEFT_SHIFT)
                || window.keyDown(GLFW.GLFW_KEY_RIGHT_SHIFT)) && !current.isEmpty()) {
            quickMove(index);
            return;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (cursor.isEmpty() && !current.isEmpty()) {
                int half = (current.count() + 1) / 2;
                cursor = current.split(half);
                inventory.set(index, current.withCount(current.count() - cursor.count()));
            } else if (!cursor.isEmpty()) {
                if (current.isEmpty()) {
                    inventory.set(index, cursor.split(1));
                    cursor = cursor.withCount(cursor.count() - 1);
                } else if (current.sameItem(cursor) && current.count() < current.maxStack()) {
                    inventory.set(index, current.grow(1));
                    cursor = cursor.withCount(cursor.count() - 1);
                }
            }
            return;
        }
        if (cursor.isEmpty()) {
            cursor = current;
            inventory.set(index, ItemStack.EMPTY);
        } else if (current.isEmpty()) {
            inventory.set(index, cursor);
            cursor = ItemStack.EMPTY;
        } else if (current.sameItem(cursor)) {
            int move = Math.min(cursor.count(), current.maxStack() - current.count());
            inventory.set(index, current.grow(move));
            cursor = cursor.withCount(cursor.count() - move);
        } else {
            inventory.set(index, cursor);
            cursor = current;
        }
    }

    private void quickMove(int from) {
        ItemStack stack = inventory.get(from);
        if (stack.isEmpty()) {
            return;
        }
        boolean fromHotbar = from <= PlayerInventory.HOTBAR_END;
        int start = fromHotbar ? PlayerInventory.MAIN_START : PlayerInventory.HOTBAR_START;
        int end = fromHotbar ? PlayerInventory.MAIN_END : PlayerInventory.HOTBAR_END;
        for (int i = start; i <= end; i++) {
            ItemStack target = inventory.get(i);
            if (target.sameItem(stack) && target.count() < target.maxStack()) {
                int move = Math.min(stack.count(), target.maxStack() - target.count());
                inventory.set(i, target.grow(move));
                stack = stack.withCount(stack.count() - move);
                inventory.set(from, stack);
                if (stack.isEmpty()) return;
            }
        }
        for (int i = start; i <= end; i++) {
            if (inventory.get(i).isEmpty()) {
                inventory.set(i, stack);
                inventory.set(from, ItemStack.EMPTY);
                return;
            }
        }
    }

    @Override
    public boolean keyPressed(int key) {
        if (key == GLFW.GLFW_KEY_E || key == GLFW.GLFW_KEY_ESCAPE) {
            returnCursor();
            window.pop();
            return true;
        }
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9 && hovered != null
                && hovered.index() >= 0) {
            int hotbar = key - GLFW.GLFW_KEY_1;
            ItemStack slotStack = inventory.get(hovered.index());
            inventory.set(hovered.index(), inventory.get(hotbar));
            inventory.set(hotbar, slotStack);
            return true;
        }
        return false;
    }

    private void returnCursor() {
        if (cursor.isEmpty()) {
            return;
        }
        for (int i = 0; i < PlayerInventory.SIZE; i++) {
            if (inventory.get(i).isEmpty()) {
                inventory.set(i, cursor);
                cursor = ItemStack.EMPTY;
                return;
            }
        }
        cursor = ItemStack.EMPTY;
    }

    @Override
    public boolean onEscape() {
        returnCursor();
        window.pop();
        return true;
    }
}
