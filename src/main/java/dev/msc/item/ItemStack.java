package dev.msc.item;

/** 一个物品栈：只保留客户端渲染与背包交互需要的最少字段。 */
public record ItemStack(String id, int count) {
    public static final ItemStack EMPTY = new ItemStack("", 0);
    public static final int DEFAULT_MAX = 64;

    public ItemStack {
        if (id == null) id = "";
        if (count <= 0 || id.isBlank()) {
            id = "";
            count = 0;
        }
        count = Math.min(count, maxStack(id));
    }

    public boolean isEmpty() {
        return count <= 0 || id.isBlank();
    }

    public int maxStack() {
        return maxStack(id);
    }

    public ItemStack withCount(int value) {
        return value <= 0 ? EMPTY : new ItemStack(id, value);
    }

    public ItemStack grow(int amount) {
        return withCount(count + amount);
    }

    public ItemStack split(int amount) {
        int taken = Math.max(0, Math.min(amount, count));
        return taken == 0 ? EMPTY : new ItemStack(id, taken);
    }

    public boolean sameItem(ItemStack other) {
        return other != null && !isEmpty() && id.equals(other.id);
    }

    public static int maxStack(String id) {
        return ItemRegistry.definition(id).maxStack();
    }
}
