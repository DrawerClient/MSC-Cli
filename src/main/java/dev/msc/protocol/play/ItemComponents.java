package dev.msc.protocol.play;

import dev.msc.hash.HashOps;
import dev.msc.hash.NbtHashes;
import dev.msc.protocol.nbt.NetworkNbt;
import dev.msc.protocol.packet.PacketBuffer;

/**
 * {@code minecraft:set_slot} / {@code container_set_content} 里那串组件补丁：**每项的类型号在 MSC 这儿怎么读尽**。
 *
 * 补丁本身的形状是量出来的（{@code build-out/shape-probe.log}，服务端 {@code ItemStack.STREAM_CODEC} 写的字节）：
 * <pre>
 *   varint count；count&lt;=0 就是空栈，后面**没有** item id
 *   varint itemId
 *   varint toAdd
 *   varint toRemove   ← 两个计数**连着读**，值都在它们后面
 *   toAdd 次 (varint typeId + 该类型的 streamCodec 写的值)
 *   toRemove 次 (varint typeId)
 * </pre>
 * 铁剑 x1 带 3 点耐久 = {@code 01 a307 01 00 03 03}：count=1、id=931、加 1 项、去 0 项、
 * 项号 #3（{@code minecraft:damage}）、值 {@code 03}。去掉默认的 max_damage = {@code 03 a307 00 01 02}
 * （加 0 项 → 计数 {@code 00} 紧跟 {@code 01} 再跟被删的项号 {@code 02}）。
 *
 * 麻烦在最后一行：**值不带头长度**（这不是 delimited 那版 codec，1.21.11 的 {@code set_slot} 走的是
 * 不带长度前缀的那条），所以 MSC 要么知道每型的宽度，要么知道它的形状自己能收尾。这张表就是为此而存在，
 * 内容只有**服务端自己的编码器量过**的项：
 * <ul>
 *   <li>{@link Shape#NBT} —— 整段正好是一个网络 NBT 标签，{@link NetworkNbt} 读尽即收尾（{@code item_name}
 *       六个样本 37/42/43/44/45/48 字节，宽度会变但能读尽）；</li>
 *   <li>{@link Shape#VARINT} —— 整段就是一个 varint（{@code damage}/{@code max_damage}/{@code rarity}…，
 *       {@code max_damage} 在 19 与 200 之间会占 1 或 2 字节，所以按形状读而不是按宽度读）；</li>
 *   <li>{@link Shape#UTF} —— varint 字节数 + UTF-8（{@code item_model} 六个样本 16/20/21/27 字节，
 *       头两字节 {@code 0f} 正好跟着 15 字节）；</li>
 *   <li>{@link Shape#BOOL} —— 一字节 0/1（{@code enchantment_glint_override} 量到 {@code 00}，
 *       与 varint 同形，但值类是 {@code Boolean} 所以按 bool 收）；</li>
 *   <li>{@link Shape#NOTHING} —— 零宽，「有这一项」本身就是意思（{@code glider} 量到 0 字节）；</li>
 *   <li>{@link Shape#FOOD} —— 营养/饱和/随时可吃三样，苹果量到 {@code 04 4019999a 00}；</li>
 *   <li>{@link Shape#CONSUMABLE} —— <b>只读得尽前缀</b>：秒数、动画、音效号、粒子位、效果数五样一定读得到
 *       （14 个互不相同的样本前 9 字节全对得上），后面的效果列表是多态的、还没量宽度，
 *       所以 {@link PlayWire#readItemStack} 读完前缀后要看 {@link Consumable#complete()} 再决定停不停。</li>
 * </ul>
 *
 * **没在表里的类型号一律不停不下读**：{@link PlayWire#readItemStack} 撞上就带着「停在第几项、还剩几字节」返回。
 * 尤其是那几个看着像 varint 其实是集合的 —— {@code lore}(#11)、{@code enchantments}(#13)、
 * {@code container}(#73)、{@code bundle_contents}(#48)：普查时它们的样本全是「空集合」，
 * 编出来只剩一个 {@code 00} 计数，宽度证据不足，所以**不进表**，等带真内容的样本量过再收。
 * 依据：{@code build-out/registry/data_component_wire.json}（104 项，58 项有默认值样本）。
 */
public enum ItemComponents {
    MAX_STACK_SIZE(1, "minecraft:max_stack_size", Shape.VARINT, Hash.INT),
    MAX_DAMAGE(2, "minecraft:max_damage", Shape.VARINT, Hash.INT),
    DAMAGE(3, "minecraft:damage", Shape.VARINT, Hash.INT),
    /**
     * 活服务端量过（{@code ProtocolProbe} 2026-12-08）：铁剑 {@code +UNBREAKABLE} 的线上补丁是
     * {@code 01 a307 01 00 04} —— 类型号后面<b>一个字节都没有</b>，与 {@code glider} 同形；
     * 服务端生成器给它的哈希 {@code 0xc574b4c8} 就是 {@link dev.msc.hash.HashOps#EMPTY_MAP}。
     */
    UNBREAKABLE(4, "minecraft:unbreakable", Shape.NOTHING, Hash.UNIT),
    /** 量过：铁剑带 {@code custom_name} 那 9 字节 {@code 08 0006 名字} 就是一个网络 NBT 字符串标签。 */
    CUSTOM_NAME(6, "minecraft:custom_name", Shape.NBT, Hash.NBT),
    ITEM_NAME(9, "minecraft:item_name", Shape.NBT, Hash.NBT),
    ITEM_MODEL(10, "minecraft:item_model", Shape.UTF, Hash.STRING),
    RARITY(12, "minecraft:rarity", Shape.VARINT, Hash.RARITY_NAME),
    /**
     * 活服务端量过（{@code build-out/shape-probe17.log}）：{@code varint 营养 + 大端 float 饱和 + byte 随时可吃}，
     * 苹果 = {@code 04 4019999a 00}（营养 4、饱和 2.4、false）。普查里 6 个样本全是 6 字节，
     * 营养过 127 时 varint 多占一字节，所以按形状读而不是按宽度读。
     */
    FOOD(23, "minecraft:food", Shape.FOOD, Hash.UNHASHABLE),
    /**
     * 消耗品的<b>前缀</b>量到了，尾部没量到（{@code shape-probe17.log} 的 14 串互不相同的组件字节，
     * 最短 9 最长 47，前 9 字节全都对得上这一条）：
     * {@code 大端 float 秒 + varint 动画号 + varint 音效号 + byte 粒子 + varint 效果数 + 效果列表}。
     * 音效号写的是 {@code id + 1}（{@code SoundEvent.STREAM_CODEC} 是 optional holder：0 = 空），
     * 苹果的 {@code 9c05} = 668 = 注册表 667 {@code entity.generic.eat} 加一。
     * 效果列表是多态的（{@code ApplyStatusEffects}/{@code ClearAllStatusEffects}/{@code TeleportRandomly}/
     * {@code PlaySound}…，序号表与各型宽度还没量），所以这一型<b>读得尽前缀、读不尽整项</b>：
     * 按住几 tick 靠的就是前缀那四个字节，不受影响；带效果的消耗品在改动表里仍算「哈希未量」。
     */
    CONSUMABLE(24, "minecraft:consumable", Shape.CONSUMABLE, Hash.UNHASHABLE),
    REPAIR_COST(19, "minecraft:repair_cost", Shape.VARINT, Hash.INT),
    ENCHANTMENT_GLINT_OVERRIDE(21, "minecraft:enchantment_glint_override", Shape.BOOL, Hash.BOOL),
    ENCHANTABLE(31, "minecraft:enchantable", Shape.VARINT, Hash.MAP_VALUE_INT),
    GLIDER(34, "minecraft:glider", Shape.NOTHING, Hash.UNIT),
    OMINOUS_BOTTLE_AMPLIFIER(61, "minecraft:ominous_bottle_amplifier", Shape.VARINT, Hash.INT),
    BREAK_SOUND(78, "minecraft:break_sound", Shape.VARINT, Hash.UNHASHABLE);

    /**
     * 一型组件在<b>序列化</b>侧的形状 —— 服务端 {@code HashedPatchMap} 的哈希打的是这个，
     * 跟 {@link Shape}（线上字节怎么读）是两件事：{@code enchantable} 线上是一个 varint，
     * 序列化却是 {@code {"value":9}} 那个复合体；{@code break_sound} 线上是注册表号，序列化是 id 串。
     * 每一档都是 {@code build-out/hashops-probe.log} 里「服务端给的哈希 == MSC 按这条规则算的哈希」量出来的。
     */
    public enum Hash {
        /** 整数（{@code damage}/{@code max_damage}/{@code repair_cost}/{@code max_stack_size}）。 */
        INT,
        /** 布尔（{@code enchantment_glint_override}）。 */
        BOOL,
        /** 字符串（{@code item_model} 的 {@code minecraft:stick}、{@code rarity} 的小写名）。 */
        STRING,
        /** 序号换名（{@code rarity}：线上是 {@code Rarity} 的序号，序列化是小写名串）。 */
        RARITY_NAME,
        /** 整棵网络 NBT 树按结构打（{@code custom_name} 串标签、{@code item_name} 复合标签）。 */
        NBT,
        /** unit 编解码：值恒为空复合体，哈希恒为 {@link dev.msc.hash.HashOps#EMPTY_MAP}。 */
        UNIT,
        /** 复合体 {@code {"value":N}}（{@code enchantable}）。 */
        MAP_VALUE_INT,
        /** 读得出但打不出哈希（需要别的注册表才能还原序列化值）—— 带这一项的槽一律不发改动表。 */
        UNHASHABLE;
    }

    /** {@link Hash#RARITY_NAME} 的序号表：顺序照服务端 {@code Rarity.values()}，探针核验。 */
    private static final String[] RARITY_NAMES = {"common", "uncommon", "rare", "epic"};

    /**
     * {@code ItemUseAnimation} 的序号表：顺序照枚举声明序，与 {@code getId()} 一致
     * （{@code build-out/use-animation.txt} 的常量顺序 + {@code use-animation-c.txt} 里构造函数收到的那个 id）。
     * 消耗品前缀里的动画号就是它，界面拿它决定「按住时手怎么动」。
     */
    public static final String[] ANIMATION_NAMES = {"none", "eat", "drink", "block", "bow", "trident",
            "crossbow", "spyglass", "toot_horn", "brush", "bundle", "spear"};

    /** 动画号 → 原名；号在表外（服务端加了新档）就回 {@code #N}，不猜。 */
    public static String animationName(int id) {
        return id >= 0 && id < ANIMATION_NAMES.length ? ANIMATION_NAMES[id] : "#" + id;
    }

    /**
     * 一型组件值的读法。
     *
     * {@link #selfDelimiting()} 说的是「<b>光看形状</b>能不能读到项尾」——{@link #CONSUMABLE} 是这里唯一的例外：
     * 前缀（秒/动画/音效/粒子/效果数）一定读得尽，效果列表读不尽，所以它标成可读，
     * 由 {@link Consumable#complete()} 在读出值之后再判一次，见 {@link PlayWire#readItemStack}。
     */
    public enum Shape {
        /** 整段是一个网络 NBT 标签。 */
        NBT,
        /** 整段是一个 varint。 */
        VARINT,
        /** varint 长度 + 那么多个 UTF-8 字节。 */
        UTF,
        /** 一字节布尔。 */
        BOOL,
        /** 零宽：出现即有意义。 */
        NOTHING,
        /** {@code varint 营养 + 大端 float 饱和 + byte 随时可吃}。 */
        FOOD,
        /** {@code 大端 float 秒 + varint 动画 + varint 音效号 + byte 粒子 + varint 效果数 + 效果列表}。 */
        CONSUMABLE,
        /** 量过但没量出自收尾的形状 —— 撞上必须停。 */
        UNKNOWN;

        /** MSC 能不能只靠这段字节自己读到项尾。 */
        public boolean selfDelimiting() {
            return this != UNKNOWN;
        }
    }

    /**
     * {@code minecraft:food} 读出来的值。
     *
     * 它本身不管「按住几 tick 结算」—— 那在 {@link Consumable} 里；{@code food} 只回答「饿不饿、能不能撑着吃」。
     * 留着它是因为服务端在 {@code use_item} 之后会校验这两格，且消耗完成后数量变化要能对得上。
     */
    public record Food(int nutrition, float saturation, boolean canAlwaysEat) {
    }

    /**
     * {@code minecraft:consumable} 的<b>前缀</b>（尾部效果列表没量，见 {@link #effectCount()}）。
     *
     * {@code holdTicks()} 是「按住多久服务端才会结算」：{@code Consumable#consumeTicks} 在字节码里就是
     * {@code (int) (consumeSeconds * 20.0f)}（{@code build-out/use-consumable-c.txt}）—— <b>截断</b>，
     * 不是四舍五入，所以 1.6s 的干海带是 32 tick 而不是 33。
     *
     * {@code soundHolder} 是线上那个 varint 原值（optional holder：0 = 没音效，注册表号要减一），
     * 没查 SOUND_EVENT 注册表前它只是个号，因此这里只留原值 + {@link #soundId()}。
     */
    public record Consumable(float seconds, int animationId, int soundHolder,
                             boolean particles, int effectCount) {
        /** 按住多少 tick 才结算（服务端 {@code consumeTicks()} 的同款算法）。 */
        public int holdTicks() {
            return (int) (seconds * 20.0f);
        }

        /** 动画原名（{@code eat}/{@code drink}/…）。 */
        public String animationName() {
            return ItemComponents.animationName(animationId);
        }

        /** 音效在 SOUND_EVENT 注册表里的号；线上 0 表示「没有音效」，这里回 -1。 */
        public int soundId() {
            return soundHolder <= 0 ? -1 : soundHolder - 1;
        }

        /** 效果列表是空的，整项算读尽了。 */
        public boolean complete() {
            return effectCount == 0;
        }
    }

    private final int id;
    private final String name;
    private final Shape shape;
    private final Hash hashShape;

    ItemComponents(int id, String name, Shape shape, Hash hashShape) {
        this.id = id;
        this.name = name;
        this.shape = shape;
        this.hashShape = hashShape;
    }

    public int id() {
        return id;
    }

    /** 注册表里的原名（{@code minecraft:damage} 这种），界面用它而不是枚举名。 */
    public String registryName() {
        return name;
    }

    public Shape shape() {
        return shape;
    }

    /** 号 → 项；没登记（或 MSC 没量出读法）就回 null。 */
    public static ItemComponents of(int id) {
        for (ItemComponents component : values()) {
            if (component.id == id) {
                return component;
            }
        }
        return null;
    }

    /** 这个号的值 MSC 能不能自己读尽（不能就只能停在补丁这里）。 */
    public static boolean readable(int id) {
        ItemComponents component = of(id);
        return component != null && component.shape.selfDelimiting();
    }

    /** 按量到的形状把值取走；{@link Shape#UNKNOWN} 什么都不读。返回 null 表示「读得出宽度但读不出值」。 */
    public Object read(PacketBuffer body) {
        return switch (shape) {
            case NBT -> NetworkNbt.read(body);
            case VARINT -> body.readVarInt();
            case UTF -> body.readString();
            case BOOL -> body.readBoolean();
            case FOOD -> new Food(body.readVarInt(), body.readFloat(), body.readBoolean());
            // 只吃到「效果数」为止：效果列表的多态编码还没量，读它等于猜
            case CONSUMABLE -> new Consumable(body.readFloat(), body.readVarInt(), body.readVarInt(),
                    body.readBoolean(), body.readVarInt());
            case NOTHING -> null;
            case UNKNOWN -> null;
        };
    }

    /** 一行的形状说明，界面/日志用。 */
    public String describe() {
        return name + "(" + shape.name().toLowerCase() + ")";
    }

    public Hash hashShape() {
        return hashShape;
    }

    /**
     * 服务端 {@code HashedPatchMap.HashGenerator} 会给这一项打出的整数；打不出就 null。
     *
     * 入参是 {@link #read(PacketBuffer)} 从线上读出的值（{@code Integer}/{@code String}/{@code Boolean}
     * /NBT 树/{@code null}）—— 形状对不上（比如把字符串喂给 {@link Hash#INT}）也返回 null，
     * 因为那只说明 MSC 读错了，猜一个哈希比报「算不出」更糟。
     */
    public Integer hash(Object value) {
        return switch (hashShape) {
            case INT -> value instanceof Integer number ? HashOps.ofInt(number) : null;
            case BOOL -> value instanceof Boolean flag ? HashOps.ofBoolean(flag) : null;
            case STRING -> value instanceof String text ? HashOps.ofString(text) : null;
            case RARITY_NAME -> value instanceof Integer ordinal
                    && ordinal >= 0 && ordinal < RARITY_NAMES.length
                    ? HashOps.ofString(RARITY_NAMES[ordinal]) : null;
            case NBT -> NbtHashes.hash(value);
            case UNIT -> HashOps.EMPTY_MAP;
            case MAP_VALUE_INT -> value instanceof Integer number
                    ? HashOps.ofMap(new int[] {HashOps.ofString("value")}, new int[] {HashOps.ofInt(number)})
                    : null;
            case UNHASHABLE -> null;
        };
    }

    /** 这一项在线上是读得尽的，但它带的值 MSC 打得了哈希吗（改动表要用）。 */
    public static boolean hashable(int id, Object value) {
        ItemComponents component = of(id);
        return component != null && component.hash(value) != null;
    }

    /** 打不出哈希时说清是哪一条卡住的，界面与日志都要用它而不是笼统的「未量」。 */
    public String unhashableReason() {
        if (this == CONSUMABLE) {
            return name + " 的效果列表是多态编码、还没量宽度，整项哈希打不出（前缀只够算按住时长）";
        }
        return switch (hashShape) {
            case UNHASHABLE -> name + " 的序列化形式 MSC 还原不出（" + shape.name().toLowerCase()
                    + " 读来的值不是哈希要的那个形状）";
            default -> name + " 的序列化形状还没进表";
        };
    }
}
