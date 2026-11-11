package dev.msc.item;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 物品 ID 到客户端贴图/名称/堆叠上限的最小注册表。 */
public final class ItemRegistry {
    public record Definition(String id, String texture, String displayName, int maxStack) {
    }

    private static final Map<String, Definition> CUSTOM = new LinkedHashMap<>();
    public static final List<String> CREATIVE_ITEMS = List.of(
            "minecraft:diamond", "minecraft:apple", "minecraft:stick",
            "minecraft:iron_ingot", "minecraft:redstone", "minecraft:bow",
            "minecraft:book", "minecraft:coal", "minecraft:wheat",
            "minecraft:iron_pickaxe", "minecraft:iron_sword", "minecraft:oak_boat",
            "minecraft:brick", "minecraft:arrow", "minecraft:bread",
            "minecraft:bucket", "minecraft:water_bucket", "minecraft:lava_bucket",
            "minecraft:flint", "minecraft:feather", "minecraft:string",
            "minecraft:gunpowder", "minecraft:wheat_seeds", "minecraft:bone",
            "minecraft:rotten_flesh", "minecraft:leather", "minecraft:paper",
            "minecraft:sugar", "minecraft:egg", "minecraft:snowball",
            "minecraft:clay_ball", "minecraft:quartz", "minecraft:glowstone_dust",
            "minecraft:blaze_powder", "minecraft:ender_pearl", "minecraft:slime_ball",
            "minecraft:magma_cream", "minecraft:ghast_tear", "minecraft:spider_eye",
            "minecraft:fermented_spider_eye", "minecraft:golden_apple",
            "minecraft:golden_carrot", "minecraft:carrot", "minecraft:potato",
            "minecraft:beetroot");

    static {
        define("minecraft:iron_pickaxe", 1);
        define("minecraft:iron_sword", 1);
        define("minecraft:bow", 1);
        define("minecraft:arrow", 64);
    }

    private ItemRegistry() {
    }

    private static void define(String id, int maxStack) {
        CUSTOM.put(id, new Definition(id, texturePath(id), displayName(id), maxStack));
    }

    public static Definition definition(String id) {
        if (id == null || id.isBlank()) {
            return new Definition("", "", "", 64);
        }
        return CUSTOM.computeIfAbsent(id,
                key -> new Definition(key, texturePath(key), displayName(key), 64));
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
