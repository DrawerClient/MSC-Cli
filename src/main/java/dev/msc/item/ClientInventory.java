package dev.msc.item;

/** 客户端当前会话的背包，供物品栏界面和快捷栏共用。 */
public final class ClientInventory {
    private static final PlayerInventory INVENTORY = new PlayerInventory();

    static {
        INVENTORY.fillStarter();
    }

    private ClientInventory() {
    }

    public static PlayerInventory shared() {
        return INVENTORY;
    }
}
