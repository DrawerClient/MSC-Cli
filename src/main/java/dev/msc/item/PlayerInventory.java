package dev.msc.item;

/** 玩家背包槽位：0..8 快捷栏，9..35 主背包，36..39 护甲，40 副手。 */
public final class PlayerInventory {
    public static final int SIZE = 41;
    public static final int HOTBAR_START = 0;
    public static final int HOTBAR_END = 8;
    public static final int MAIN_START = 9;
    public static final int MAIN_END = 35;
    public static final int ARMOR_START = 36;
    public static final int ARMOR_END = 39;
    public static final int OFFHAND = 40;

    private final ItemStack[] slots = new ItemStack[SIZE];
    private int selected;

    public PlayerInventory() {
        for (int i = 0; i < SIZE; i++) {
            slots[i] = ItemStack.EMPTY;
        }
    }

    public ItemStack get(int index) {
        return index >= 0 && index < SIZE ? slots[index] : ItemStack.EMPTY;
    }

    public void set(int index, ItemStack stack) {
        if (index < 0 || index >= SIZE) {
            return;
        }
        slots[index] = stack == null ? ItemStack.EMPTY : stack;
    }

    public int selected() {
        return selected;
    }

    public void select(int index) {
        if (index >= HOTBAR_START && index <= HOTBAR_END) {
            selected = index;
        }
    }

    /**
     * 往第一个空槽放一件，只占快捷栏与主背包（0..35）—— 护甲与副手留给玩家自己摆。
     * 摆不下返回 -1，调用方自己决定怎么报话。
     */
    public int addFirstFree(ItemStack stack) {
        for (int index = HOTBAR_START; index <= MAIN_END; index++) {
            if (slots[index].isEmpty()) {
                slots[index] = stack;
                return index;
            }
        }
        return -1;
    }

    public void fillStarter() {
        set(0, new ItemStack("minecraft:iron_sword", 1));
        set(1, new ItemStack("minecraft:iron_pickaxe", 1));
        set(2, new ItemStack("minecraft:diamond", 12));
        set(3, new ItemStack("minecraft:apple", 16));
        set(9, new ItemStack("minecraft:stick", 32));
        set(10, new ItemStack("minecraft:coal", 24));
        set(11, new ItemStack("minecraft:bread", 8));
        set(36, new ItemStack("minecraft:leather", 1));
    }
}
