package dev.msc.menu;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.msc.protocol.Json;

/**
 * {@code minecraft:open_screen} 里那枚 varint 菜单类型号对应什么容器，导自原版
 * {@code BuiltInRegistries.MENU}（{@code tools/RegistryDump.java} 的产物， bundled 成
 * {@code /msc/registry/menu.json}，1.21.11 共 25 项）。
 *
 * 为什么要导表：1.21.11 上线写的是**注册表的网络序号**（{@code generic_9x3} 量到是 2），
 * 而这个序号是注册时抢号排出来的，会随版本变；手写一份「箱子=0」那种表在别的版本上会安静地指错容器。
 *
 * 表读不到就留成状态（{@link #failure()}）：界面看到的是「菜单表没导出来」，
 * 而不是把 2 号猜成某个容器。
 */
public final class MenuTypes {
    private static final String RESOURCE = "/msc/registry/menu.json";

    /** 一条容器类型：{@code id} 是 open_screen 里那枚 varint。 */
    public record Entry(int id, String name) {
        /** 去掉命名空间的路径，界面用它当短名。 */
        public String path() {
            int at = name.indexOf(':');
            return at < 0 ? name : name.substring(at + 1);
        }
    }

    private static final MenuTypes TABLE = load();

    private final List<Entry> entries;
    private final Entry[] byId;
    private final Map<String, Entry> byName;
    private final String version;
    private final int protocol;
    private final String failure;

    private MenuTypes(List<Entry> entries, Entry[] byId, Map<String, Entry> byName,
                      String version, int protocol, String failure) {
        this.entries = entries;
        this.byId = byId;
        this.byName = byName;
        this.version = version;
        this.protocol = protocol;
        this.failure = failure;
    }

    private static MenuTypes load() {
        try (InputStream in = MenuTypes.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                return failed("找不到 " + RESOURCE);
            }
            Map<String, Object> root = Json.readObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            if (!(root.get("entries") instanceof List<?> items)) {
                return failed("表里没有 entries 数组");
            }
            List<Entry> rows = new ArrayList<>();
            int maxId = -1;
            for (Object element : items) {
                if (!(element instanceof Map<?, ?> raw)) {
                    return failed("entries 里有一项不是对象");
                }
                Map<String, Object> row = (Map<String, Object>) raw;
                if (!(row.get("id") instanceof Number number) || !(row.get("name") instanceof String located)) {
                    return failed("entries 里有一项缺 id 或 name");
                }
                rows.add(new Entry(number.intValue(), located));
                maxId = Math.max(maxId, number.intValue());
            }
            Entry[] indexed = new Entry[maxId + 1];
            Map<String, Entry> names = new LinkedHashMap<>();
            for (Entry row : rows) {
                if (indexed[row.id()] != null) {
                    return failed("序号 " + row.id() + " 上挂了两条容器类型，表本身不可信");
                }
                indexed[row.id()] = row;
                names.put(row.name(), row);
            }
            return new MenuTypes(List.copyOf(rows), indexed, Map.copyOf(names),
                    root.get("minecraft") instanceof String text ? text : "未知",
                    root.get("protocol") instanceof Number n ? n.intValue() : -1, null);
        } catch (Throwable problem) {
            return failed(problem.getClass().getSimpleName() + ": " + problem.getMessage());
        }
    }

    private static MenuTypes failed(String reason) {
        return new MenuTypes(List.of(), new Entry[0], Map.of(), "未知", -1, reason);
    }

    /** 号 → 类型；不在表里（或表没读出来）返回 null。 */
    public static Entry byId(int id) {
        return id >= 0 && id < TABLE.byId.length ? TABLE.byId[id] : null;
    }

    /** 名字 → 类型，允许省略 {@code minecraft:} 前缀。 */
    public static Entry byName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String key = name.trim().toLowerCase(Locale.ROOT);
        Entry hit = TABLE.byName.get(key);
        return hit != null ? hit : TABLE.byName.get("minecraft:" + key);
    }

    /** 界面用的一行：认得出报名字，认不出报数字，不猜。 */
    public static String describe(int id) {
        Entry entry = byId(id);
        return entry == null ? "菜单类型 #" + id + "（表里没有）" : entry.name();
    }

    public static List<Entry> entries() {
        return TABLE.entries;
    }

    public static boolean loaded() {
        return TABLE.failure == null;
    }

    public static String failure() {
        return TABLE.failure;
    }

    public static String version() {
        return TABLE.version;
    }

    public static int protocol() {
        return TABLE.protocol;
    }
}
