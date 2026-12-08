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
 * 「这件物品右键按住会怎样」的普查表 —— 原版服务端 jar 里 {@code Item.getUseDuration} 的实测结果。
 *
 * 为什么必须有这张表：1.21.11 的<b>手持用时长完全数据驱动</b>（{@code build-out/use-itemduration.txt} 的字节码），
 * {@code getUseDuration(stack, entity)} 只有三条来路 —— 带 {@code minecraft:consumable} 就用
 * {@code consumeSeconds × 20} 且<b>截断</b>；带 {@code blocks_attacks}/{@code kinetic_weapon} 用 72000；
 * 其余一律 0。也就是说「按住 32 tick 就结算」这句话只对苹果成立，对干海带是 16、对蜂蜜瓶是 40、
 * 对刷子是 200、对弓箭是「按到松手为止」。写死一个数 = 一半道具按错。
 *
 * 表是 {@code ProtocolProbe#itemUseCensus} 在活服务端进程里反射 {@code BuiltInRegistries.ITEM}
 * 逐件量出来的（1504 件里「右键按住有用」的 78 件，{@code build-out/shape-probe17.log}），
 * 产物随包打在这里；表头带 {@code protocol}，界面把它摆出来，协议对不上时看到的是数而不是悄悄用错的表。
 *
 * <b>表里没有 = 量出来按住不结算</b>（普查把 {@code duration==0 且无 consumable 且无 food 且动画 none}
 * 的那 1430 件跳掉了），所以这里不给兜底值；表本身没读成时 {@link #loaded()} 为 false，
 * 界面显示「没有普查表」而不是「这件没用」。
 */
public final class ItemUseTable {

    /** {@code duration_ticks} 里 72000 那一档的意思：按住不自动结算，松手（{@code release_use_item}）才结算。 */
    public static final int HOLD_UNTIL_RELEASE = 72000;

    /** 一件物品按住的全部已知信息。没量到的字段留空串／-1，不用零值冒充。 */
    public record Entry(int id, String name, int maxStack, int durationTicks, String animation,
                        boolean useOnRelease, Consumable consumable, Food food, String failure) {

        /** 服务端量到的「松手才结算」：这类物品按多久都不会自己完成，{@code release_use_item} 才是结算点。 */
        public boolean settlesOnRelease() {
            return useOnRelease;
        }

        /** 「蓄力类」—— 按到松手为止，不是按满就结算。 */
        public boolean holdsUntilRelease() {
            return durationTicks >= HOLD_UNTIL_RELEASE || useOnRelease;
        }

        /** 按住会不会自己结算（消耗品、蓄力类之外的有限时长）。 */
        public boolean settlesOnHold() {
            return durationTicks > 0 && durationTicks < HOLD_UNTIL_RELEASE && !useOnRelease;
        }

        /** 带不带已量的消耗品前缀。 */
        public boolean hasConsumable() {
            return consumable != null;
        }
    }

    /** 普查时读到的 {@code minecraft:consumable} 前缀（效果列表只到类名，宽度还没量）。 */
    public record Consumable(float seconds, int ticks, boolean particles, String sound, int soundId,
                             String effectClasses, String wireHex) {
    }

    /** 普查时读到的 {@code minecraft:food}。 */
    public record Food(int nutrition, float saturation, boolean canAlwaysEat) {
    }

    private static final String RESOURCE = "/msc/registry/item_use.json";

    private final Map<Integer, Entry> byId;
    private final Map<String, Entry> byName;
    private final List<Entry> entries;
    private final String version;
    private final int protocol;
    private final int itemsCensus;
    private final String failure;

    private ItemUseTable(List<Entry> entries, Map<Integer, Entry> byId, Map<String, Entry> byName,
                         String version, int protocol, int itemsCensus, String failure) {
        this.entries = entries;
        this.byId = byId;
        this.byName = byName;
        this.version = version;
        this.protocol = protocol;
        this.itemsCensus = itemsCensus;
        this.failure = failure;
    }

    private static final ItemUseTable TABLE = load();

    @SuppressWarnings("unchecked")
    private static ItemUseTable load() {
        try (InputStream in = ItemUseTable.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                return failed("找不到 " + RESOURCE);
            }
            Map<String, Object> root = Json.readObject(
                    new String(in.readAllBytes(), StandardCharsets.UTF_8));
            Object list = root.get("entries");
            if (!(list instanceof List<?> rows)) {
                return failed("表里没有 entries 数组");
            }
            List<Entry> parsed = new ArrayList<>();
            Map<Integer, Entry> ids = new LinkedHashMap<>();
            Map<String, Entry> names = new LinkedHashMap<>();
            for (Object element : rows) {
                if (!(element instanceof Map<?, ?> raw)) {
                    return failed("entries 里有一项不是对象");
                }
                Map<String, Object> row = (Map<String, Object>) raw;
                if (!(row.get("id") instanceof Number number) || !(row.get("name") instanceof String located)) {
                    return failed("entries 里有一项缺 id 或 name");
                }
                int id = number.intValue();
                if (ids.containsKey(id)) {
                    return failed("序号 " + id + " 上挂了两条物品，表本身不可信");
                }
                Entry entry = new Entry(id, located,
                        row.get("max_stack") instanceof Number n ? n.intValue() : 0,
                        row.get("duration_ticks") instanceof Number n ? n.intValue() : UNKNOWN_DURATION,
                        row.get("animation") instanceof String text ? text : "",
                        Boolean.TRUE.equals(row.get("use_on_release")),
                        readConsumable(row), readFood(row),
                        // 普查里 duration=-1 是「调 getUseDuration 就抛」（goat_horn），那是一条状态，不是一个数
                        row.get("duration_ticks") instanceof Number n && n.intValue() < 0
                                ? "getUseDuration 抛异常（普查日志里的 failure）" : null);
                parsed.add(entry);
                ids.put(id, entry);
                names.put(located, entry);
            }
            return new ItemUseTable(List.copyOf(parsed), Map.copyOf(ids), Map.copyOf(names),
                    root.get("version") instanceof String text ? text : "未知",
                    root.get("protocol") instanceof Number n ? n.intValue() : -1,
                    root.get("items") instanceof Number n ? n.intValue() : -1,
                    null);
        } catch (Throwable failure) {
            return failed(failure.getClass().getSimpleName() + ": " + failure.getMessage());
        }
    }

    private static Consumable readConsumable(Map<String, Object> row) {
        if (!(row.get("consume_ticks") instanceof Number ticks)) {
            return null;
        }
        return new Consumable(row.get("consume_seconds") instanceof Number seconds ? seconds.floatValue() : -1f,
                ticks.intValue(),
                Boolean.TRUE.equals(row.get("consume_particles")),
                row.get("sound") instanceof String text ? text : "",
                row.get("sound_id") instanceof Number id ? id.intValue() : -1,
                row.get("effects") instanceof String text ? text : "",
                row.get("consumable_hex") instanceof String text ? text : "");
    }

    private static Food readFood(Map<String, Object> row) {
        Object value = row.get("food");
        if (!(value instanceof List<?> parts) || parts.size() < 2) {
            return null;
        }
        return new Food(parts.get(0) instanceof Number n ? n.intValue() : 0,
                parts.get(1) instanceof Number n ? n.floatValue() : 0f,
                parts.size() > 2 && Boolean.TRUE.equals(parts.get(2)));
    }

    private static ItemUseTable failed(String reason) {
        return new ItemUseTable(List.of(), Map.of(), Map.of(), "未知", -1, -1, reason);
    }

    /** {@link #holdTicks(int)} 的「问不出」返回值 —— 表没读成时用，界面必须把它显示成状态。 */
    public static final int UNKNOWN_DURATION = -1;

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

    /** 普查跑过多少件物品（表头 {@code items}，1.21.11 是 1504）；没读成就 -1。 */
    public static int censusSize() {
        return TABLE.itemsCensus;
    }

    public static int size() {
        return TABLE.entries.size();
    }

    /** 整张表，按网络序号升序 —— 界面「按住有用」那一页就是它。 */
    public static List<Entry> entries() {
        return TABLE.entries;
    }

    /** 按网络序号取普查行；表里没这件 = 量过「按住不结算」，返回 null。 */
    public static Entry byId(int id) {
        return TABLE.byId.get(id);
    }

    /** 按名字取，允许省略 {@code minecraft:} 前缀。 */
    public static Entry byName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String key = name.trim().toLowerCase(Locale.ROOT);
        Entry hit = TABLE.byName.get(key);
        return hit != null ? hit : TABLE.byName.get("minecraft:" + key);
    }

    /**
     * 按住多少 tick 服务端会<b>自己</b>结算。
     *
     * 数出来的，不是猜的：{@code LivingEntity.updateUsingItem} 每 tick 把 {@code useItemRemaining} 减一，
     * 减到 0 时<b>只有</b> {@code ItemStack.useOnRelease()} 为 false 才调 {@code completeUsingItem()}
     * （{@code build-out/use-living.txt}）—— 所以：
     * <ul>
     *   <li>{@code >0 且 <72000 且不松手结算}：按满服务端就自己结算（苹果 32、干海带 16、蜂蜜瓶 40、刷子与收纳袋 200），
     *       MSC <b>不发松手包也会吃到</b>，松手包只是提前结束；</li>
     *   <li>{@link #HOLD_UNTIL_RELEASE} 或量到 {@code useOnRelease}：蓄力类，<b>松手那包才是结算点</b>；</li>
     *   <li>{@code 0}：这件按住不结算（普查里动画 none 且无消耗品的那 1430 件，表里没行的也归这一档）；</li>
     *   <li>{@link #UNKNOWN_DURATION}：表没读成，或这件量到过（{@code getUseDuration} 抛异常的 goat_horn）。</li>
     * </ul>
     */
    public static int holdTicks(int itemId) {
        if (!loaded()) {
            return UNKNOWN_DURATION;
        }
        Entry entry = TABLE.byId.get(itemId);
        if (entry == null) {
            return 0;
        }
        if (entry.failure() != null) {
            return UNKNOWN_DURATION;
        }
        return entry.settlesOnRelease() ? HOLD_UNTIL_RELEASE : entry.durationTicks();
    }

    /** 界面/日志用的一行：按住几 tick、什么动画、带不带消耗品。 */
    public static String describe(int itemId) {
        Entry entry = TABLE.byId.get(itemId);
        if (entry == null) {
            return loaded() ? "按住不结算" : "没有普查表：" + failure();
        }
        if (entry.failure() != null) {
            return entry.failure();
        }
        StringBuilder text = new StringBuilder();
        text.append(entry.settlesOnRelease() ? "松手才结算（按住 " + entry.durationTicks() + " tick 上限）"
                : entry.holdsUntilRelease() ? "按住 " + HOLD_UNTIL_RELEASE + " tick（松手结算）"
                        : "按住 " + entry.durationTicks() + " tick").append(" / 动画 ").append(entry.animation());
        if (entry.hasConsumable()) {
            text.append(" / 消耗 ").append(entry.consumable().seconds()).append('s');
            if (!entry.consumable().effectClasses().isEmpty()) {
                text.append("（带效果：").append(entry.consumable().effectClasses()).append('）');
            }
        }
        if (entry.food() != null) {
            text.append(" / 食物 ").append(entry.food().nutrition())
                    .append(" 饱食 + ").append(String.format(Locale.ROOT, "%.1f", entry.food().saturation()));
        }
        return text.toString();
    }

    /** 界面写「按住表 78 条 / 普查 1504 件 / 协议 774」这类读数用的一行。 */
    public static String summary() {
        return loaded() ? size() + " 条 / 普查 " + censusSize() + " 件 / 协议 " + protocol()
                : "未读入：" + failure();
    }
}
