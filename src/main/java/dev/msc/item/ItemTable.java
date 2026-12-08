package dev.msc.item;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.msc.protocol.Json;

/**
 * 创造模式物品栏的物品总表，来自原版服务端 jar：{@code Bootstrap.bootStrap()} 跑完以后，
 * 反射 {@code BuiltInRegistries.ITEM} 把 id / 名字 / 堆叠上限 / 实现类逐项倒出来
 * （导出器在 {@code tools/RegistryDump.java}，产物是 {@code /msc/registry/item.json}）。
 *
 * 为什么必须导表而不是手写：上线要写的是**注册序号**（{@code item_stack} 里那个 varint），
 * 1.21.11 实测 1505 条，手写清单既给不出序号也保证不了顺序；
 * 而且这份表是随版本变的，所以表头带 {@code protocol}，界面把它摆出来 ——
 * 连的服务器不是这个协议号时，看到的是对不上的数，而不是一套悄悄用错的表。
 *
 * 表读不到就留成状态（{@link #failure()}），不返回半张表、也不回退到硬编码清单。
 */
public final class ItemTable {

    /** 一条物品：{@code id} 是网络序号，{@code itemClass} 是 jar 里实现类的简单名。 */
    public record Entry(int id, String name, int maxStack, String itemClass, boolean blockItem) {

        /** 去掉命名空间的路径部分，贴图与显示名都从它推。 */
        public String path() {
            int at = name.indexOf(':');
            return at < 0 ? name : name.substring(at + 1);
        }
    }

    private static final String RESOURCE = "/msc/registry/item.json";

    private final List<Entry> entries;
    private final Map<String, Entry> byName;
    private final Entry[] byId;
    private final String version;
    private final int protocol;
    private final String failure;

    private ItemTable(List<Entry> entries, Map<String, Entry> byName, Entry[] byId,
                      String version, int protocol, String failure) {
        this.entries = entries;
        this.byName = byName;
        this.byId = byId;
        this.version = version;
        this.protocol = protocol;
        this.failure = failure;
    }

    private static final ItemTable TABLE = load();

    @SuppressWarnings("unchecked")
    private static ItemTable load() {
        try (InputStream in = ItemTable.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                return failed("找不到 " + RESOURCE);
            }
            Map<String, Object> root = Json.readObject(
                    new String(in.readAllBytes(), StandardCharsets.UTF_8));
            List<Entry> rows = new ArrayList<>();
            Object list = root.get("entries");
            if (!(list instanceof List<?> items)) {
                return failed("表里没有 entries 数组");
            }
            for (Object element : items) {
                if (!(element instanceof Map<?, ?> raw)) {
                    return failed("entries 里有一项不是对象");
                }
                Map<String, Object> row = (Map<String, Object>) raw;
                Object id = row.get("id");
                Object name = row.get("name");
                if (!(id instanceof Number number) || !(name instanceof String located)) {
                    return failed("entries 里有一项缺 id 或 name");
                }
                rows.add(new Entry(number.intValue(), located,
                        row.get("maxStack") instanceof Number n ? n.intValue() : 64,
                        row.get("itemClass") instanceof String cls ? cls : "",
                        Boolean.TRUE.equals(row.get("blockItem"))));
            }
            int maxId = -1;
            for (Entry row : rows) {
                maxId = Math.max(maxId, row.id());
            }
            Entry[] indexed = new Entry[maxId + 1];
            Map<String, Entry> names = new LinkedHashMap<>();
            for (Entry row : rows) {
                if (indexed[row.id()] != null) {
                    return failed("序号 " + row.id() + " 上挂了两条物品，表本身不可信");
                }
                indexed[row.id()] = row;
                names.put(row.name(), row);
            }
            String gameVersion = root.get("minecraft") instanceof String text ? text : "未知";
            int protocolNumber = root.get("protocol") instanceof Number n ? n.intValue() : -1;
            return new ItemTable(List.copyOf(rows), Map.copyOf(names), indexed,
                    gameVersion, protocolNumber, null);
        } catch (Throwable failure) {
            return failed(failure.getClass().getSimpleName() + ": " + failure.getMessage());
        }
    }

    private static ItemTable failed(String reason) {
        return new ItemTable(List.of(), Map.of(), new Entry[0], "未知", -1, reason);
    }

    /** 整张表，按网络序号升序 —— 创造模式物品栏「全部」那一页就是这个顺序。 */
    public static List<Entry> entries() {
        return TABLE.entries;
    }

    public static int size() {
        return TABLE.entries.size();
    }

    /** 表是否读成了。读不成时界面宁可显示「没有表」，也不摆一份猜出来的清单。 */
    public static boolean loaded() {
        return TABLE.failure == null;
    }

    /** 读不成的原因，原样给界面；读成了就是 null。 */
    public static String failure() {
        return TABLE.failure;
    }

    /** 这张表是从哪个原版版本导的（表头 {@code minecraft}）。 */
    public static String version() {
        return TABLE.version;
    }

    /** 这张表对应的协议号；表头没写就是 -1。 */
    public static int protocol() {
        return TABLE.protocol;
    }

    /** 按网络序号取，越界或空洞返回 null。 */
    public static Entry byId(int id) {
        return id >= 0 && id < TABLE.byId.length ? TABLE.byId[id] : null;
    }

    /** 按名字取，允许省略 {@code minecraft:} 前缀；不在表里返回 null。 */
    public static Entry byName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String key = name.trim().toLowerCase(Locale.ROOT);
        Entry hit = TABLE.byName.get(key);
        return hit != null ? hit : TABLE.byName.get("minecraft:" + key);
    }

    /**
     * 输入框那头的匹配：纯数字先当网络序号，其余先撞完整名字，再按前缀、最后按包含。
     * 命中的顺序就是这个顺序，条数封顶 {@code limit}，界面不会拿到一万行。
     */
    public static List<Entry> match(String query, int limit) {
        String key = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty() || limit <= 0) {
            return List.of();
        }
        List<Entry> direct = new ArrayList<>();
        if (key.chars().allMatch(character -> character >= '0' && character <= '9')
                && key.length() <= 9) {
            Entry byId = byId(Integer.parseInt(key));
            if (byId != null) {
                direct.add(byId);
            }
        }
        if (direct.isEmpty()) {
            Entry named = byName(key);
            if (named != null) {
                direct.add(named);
            }
        }
        if (!direct.isEmpty()) {
            return direct;
        }
        String bare = key.startsWith("minecraft:") ? key.substring("minecraft:".length()) : key;
        List<Entry> prefix = new ArrayList<>();
        List<Entry> inside = new ArrayList<>();
        for (Entry entry : TABLE.entries) {
            String path = entry.path();
            if (path.startsWith(bare) || entry.name().startsWith(key)) {
                prefix.add(entry);
            } else if (path.contains(bare)) {
                inside.add(entry);
            }
            if (prefix.size() >= limit) {
                break;
            }
        }
        if (!prefix.isEmpty()) {
            return prefix.subList(0, Math.min(prefix.size(), limit));
        }
        return inside.subList(0, Math.min(inside.size(), limit));
    }

    /** 界面写「表 1505 条 / 774」这类读数用的一行。 */
    public static String summary() {
        return loaded() ? size() + " 条 / 协议 " + protocol() : "未读入：" + failure();
    }
}
