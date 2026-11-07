package dev.msc.engine;

import java.util.Map;

/**
 * 方块名 → 平涂色的近似表。
 *
 * 第一版不做纹理：颜色够把地形、水、草、木头分开就行。表里没有的方块按名字哈希出一个
 * 稳定的灰调颜色 —— 同一个方块每次颜色一样，不会闪。名字是 {@code minecraft:stone} 这种全名。
 */
public final class BlockColors {
    private static final Map<String, Integer> KNOWN = Map.ofEntries(
            Map.entry("minecraft:air", 0),
            Map.entry("minecraft:stone", 0x7F7F7F),
            Map.entry("minecraft:cobblestone", 0x6E6E6E),
            Map.entry("minecraft:mossy_cobblestone", 0x5E7A4E),
            Map.entry("minecraft:deepslate", 0x4A4A4A),
            Map.entry("minecraft:dirt", 0x8B5A2B),
            Map.entry("minecraft:coarse_dirt", 0x7A4F26),
            Map.entry("minecraft:grass_block", 0x6AA84F),
            Map.entry("minecraft:short_grass", 0x5E9C3E),
            Map.entry("minecraft:tall_grass", 0x5E9C3E),
            Map.entry("minecraft:fern", 0x4F8A35),
            Map.entry("minecraft:sand", 0xE0D6A8),
            Map.entry("minecraft:sandstone", 0xD9CFA0),
            Map.entry("minecraft:gravel", 0x8A8580),
            Map.entry("minecraft:water", 0x2F6FD0),
            Map.entry("minecraft:lava", 0xE06A1A),
            Map.entry("minecraft:bedrock", 0x555555),
            Map.entry("minecraft:snow", 0xF0F5F5),
            Map.entry("minecraft:snow_block", 0xF0F5F5),
            Map.entry("minecraft:ice", 0x9FD8F0),
            Map.entry("minecraft:clay", 0xA0A8B8),
            Map.entry("minecraft:oak_log", 0x6B4F2A),
            Map.entry("minecraft:oak_planks", 0xB08A4A),
            Map.entry("minecraft:oak_leaves", 0x3E7A2E),
            Map.entry("minecraft:birch_log", 0xD8D0C0),
            Map.entry("minecraft:birch_leaves", 0x6FA84A),
            Map.entry("minecraft:spruce_log", 0x4A3520),
            Map.entry("minecraft:spruce_leaves", 0x2E5A2E),
            Map.entry("minecraft:glass", 0xC8E8F0),
            Map.entry("minecraft:coal_ore", 0x6A6A6A),
            Map.entry("minecraft:iron_ore", 0xA89080),
            Map.entry("minecraft:gold_ore", 0xC8B050),
            Map.entry("minecraft:diamond_ore", 0x60C8C8),
            Map.entry("minecraft:redstone_ore", 0xA03030),
            Map.entry("minecraft:torch", 0xFFC040),
            Map.entry("minecraft:ladder", 0x8A6B3A),
            Map.entry("minecraft:chest", 0x9A6B2A),
            Map.entry("minecraft:crafting_table", 0xA07840),
            Map.entry("minecraft:furnace", 0x707070));

    public static int of(String name) {
        Integer known = KNOWN.get(name);
        if (known != null) {
            return known;
        }
        if (name.endsWith("_leaves")) {
            return 0x3E7A2E;
        }
        if (name.endsWith("_log") || name.endsWith("_wood") || name.endsWith("_planks")) {
            return 0x8A6B3A;
        }
        if (name.contains("water")) {
            return 0x2F6FD0;
        }
        if (name.contains("lava")) {
            return 0xE06A1A;
        }
        if (name.contains("glass")) {
            return 0xB8DCE8;
        }
        if (name.contains("stone") || name.contains("cobble") || name.contains("deepslate")
                || name.contains("andesite") || name.contains("diorite") || name.contains("granite")) {
            return 0x7A7A7A;
        }
        if (name.contains("sand")) {
            return 0xD9CFA0;
        }
        if (name.contains("snow") || name.contains("ice")) {
            return 0xE8F2F8;
        }
        int hash = name.hashCode();
        int red = 80 + (hash & 0x3F);
        int green = 80 + ((hash >> 6) & 0x3F);
        int blue = 80 + ((hash >> 12) & 0x3F);
        return (red << 16) | (green << 8) | blue;
    }

    private BlockColors() {
    }
}
