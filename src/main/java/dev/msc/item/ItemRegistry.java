package dev.msc.item;

/** 物品 id 到客户端贴图/名称/堆叠上限的查表入口。数据全在 {@link ItemTable}，这里只做取名换算。 */
public final class ItemRegistry {
    public record Definition(String id, String texture, String displayName, int maxStack) {
    }

    private ItemRegistry() {
    }

    /**
     * 堆叠上限取自原版表；表里没有这个 id（例如服务器装了 mod 加的道具）就按 64 摆着，
     * 但界面 tooltips 里的 id 会显出原样，不冒充注册表里有它。
     */
    public static Definition definition(String id) {
        if (id == null || id.isBlank()) {
            return new Definition("", "", "", 64);
        }
        ItemTable.Entry entry = ItemTable.byName(id);
        return new Definition(id, texturePath(id), displayName(id), entry == null ? 64 : entry.maxStack());
    }

    public static String texturePath(String id) {
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        return "textures/item/" + path + ".png";
    }

    public static String displayName(String id) {
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        String[] words = path.split("_");
        StringBuilder out = new StringBuilder();
        for (String word : words) {
            if (word.isEmpty()) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }
}
