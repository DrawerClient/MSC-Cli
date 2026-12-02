package dev.msc.block;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一个方块状态 = 线上那枚 varint + （认得出时）方块名与属性。
 *
 * 线上只有数字：{@code minecraft:block_update} 的第二个字段是
 * {@code Block.BLOCK_STATE_REGISTRY} 的 id（{@code ByteBufCodecs.idMapper}，javap 该类确认）。
 * 名字与属性只能从 MSC 这边的表里查（{@link BlockStates}）；查不到就保持
 * {@link #name()} 为 {@code null}，{@link #describe()} 如实报数字 —— 拿猜测的名字填进界面，
 * 比空着更难发现错。
 *
 * 注意「状态」不是「方块」：{@code oak_stairs[facing=east,half=top]} 与
 * {@code oak_stairs[facing=west,half=top]} 是两个 id、同一个方块。属性一项都没解析出来的时候
 * {@link #properties()} 是空表，那表示「没查到属性」，不是「这个方块没有属性」。
 */
public record BlockState(int id, String name, Map<String, String> properties) {
    /**
     * 属性段要**按灌表时的顺序**输出（界面的那一行、以及盘上那三列都靠它），
     * 所以这里不能用 {@code Map.copyOf} —— 它重新散列，同一张表两次写出的行序能不一样。
     */
    public BlockState {
        properties = properties == null ? Map.of()
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }

    /** 表里没有这枚 id：只带数字，名字留空。 */
    public static BlockState unknown(int id) {
        return new BlockState(id, null, Map.of());
    }

    public static BlockState named(int id, String name, Map<String, String> properties) {
        return new BlockState(id, name, properties);
    }

    public boolean known() {
        return name != null && !name.isBlank();
    }

    /** 界面与日志共用的一行：认得出写全名带属性，认不出写「#id（表里没有）」。 */
    public String describe() {
        if (!known()) {
            return "方块状态 #" + id + "（表里没有）";
        }
        if (properties.isEmpty()) {
            return name + " #" + id;
        }
        StringBuilder text = new StringBuilder(name).append(" #").append(id).append('[');
        properties.forEach((key, value) -> {
            if (text.charAt(text.length() - 1) != '[') {
                text.append(',');
            }
            text.append(key).append('=').append(value);
        });
        return text.append(']').toString();
    }

    /** 缓存文件里的一行属性段：{@code k=v,k=v}（顺序按写入时的 {@link LinkedHashMap} 保序）。 */
    public String propertyText() {
        StringBuilder text = new StringBuilder();
        properties.forEach((key, value) -> {
            if (!text.isEmpty()) {
                text.append(',');
            }
            text.append(key).append('=').append(value);
        });
        return text.toString();
    }

    public static Map<String, String> parseProperties(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        for (String pair : text.split(",")) {
            int at = pair.indexOf('=');
            if (at > 0) {
                out.put(pair.substring(0, at).strip(), pair.substring(at + 1).strip());
            }
        }
        return out;
    }
}
