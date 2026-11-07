package dev.msc.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 方块名 → 贴图槽位（0 保留给空气/占位）→ 上/侧/下三张原版路径。
 *
 * 这里不做完整的 blockstates/model 解析，而是按原版贴图命名规律找：
 * 绝大多数方块就是 {@code block/<名字>}，草方块、原木、砂岩、菌丝这些特殊方块单独拆面。
 * 找不到贴图时渲染器退回颜色，不会把方块画丢。
 */
public final class BlockTextures {
    public record Faces(String top, String side, String bottom) {
    }

    private static final int LIMIT = 127;
    private static final List<String> NAMES = new ArrayList<>();
    private static final List<Faces> FACES = new ArrayList<>();
    private static final Map<String, Integer> IDS = new HashMap<>();

    static {
        NAMES.add(""); // 0 = 空气/未知
        FACES.add(null);
    }

    public static synchronized int id(String name) {
        Integer existing = IDS.get(name);
        if (existing != null) {
            return existing;
        }
        if (NAMES.size() > LIMIT) {
            return 0;
        }
        int id = NAMES.size();
        NAMES.add(name);
        FACES.add(resolve(name));
        IDS.put(name, id);
        return id;
    }

    public static synchronized Faces faces(int id) {
        return id <= 0 || id >= FACES.size() ? null : FACES.get(id);
    }

    public static synchronized String name(int id) {
        return id <= 0 || id >= NAMES.size() ? "" : NAMES.get(id);
    }

    /** 十字草/花/作物这类非立方体：渲染器用两张交叉面片画，不再套整块立方体。 */
    public static synchronized boolean cross(int id) {
        String name = name(id);
        if (name.contains("grass_block") || name.contains("grass_path")) {
            return false;
        }
        return name.contains("flower") || name.contains("sapling") || name.contains("grass")
                || name.contains("fern") || name.contains("torch") || name.contains("crop")
                || name.contains("wheat") || name.contains("carrots") || name.contains("potatoes")
                || name.contains("beetroots") || name.contains("kelp") || name.contains("seagrass")
                || name.contains("dead_bush") || name.contains("sugar_cane");
    }

    public static synchronized List<String> names() {
        return List.copyOf(NAMES);
    }

    private static Faces resolve(String fullName) {
        String name = fullName;
        int colon = name.indexOf(':');
        if (colon >= 0) {
            name = name.substring(colon + 1);
        }
        String all = "block/" + name;
        if (name.equals("grass_block")) {
            return new Faces("block/grass_block_top", "block/grass_block_side", "block/dirt");
        }
        if (name.equals("mycelium") || name.equals("podzol")) {
            return new Faces("block/" + name + "_top", "block/" + name + "_side", "block/dirt");
        }
        if (name.equals("farmland")) {
            return new Faces("block/farmland", "block/dirt", "block/dirt");
        }
        if (name.equals("sandstone")) {
            return new Faces("block/sandstone_top", "block/sandstone", "block/sandstone_bottom");
        }
        if (name.endsWith("_log") || name.endsWith("_wood") || name.endsWith("_stem")
                || name.endsWith("_hyphae")) {
            return new Faces("block/" + name + "_top", all, "block/" + name + "_top");
        }
        if (name.equals("water")) {
            return new Faces("block/water_still", "block/water_still", "block/water_still");
        }
        if (name.equals("lava")) {
            return new Faces("block/lava_still", "block/lava_still", "block/lava_still");
        }
        return new Faces(all, all, all);
    }

    private BlockTextures() {
    }
}
