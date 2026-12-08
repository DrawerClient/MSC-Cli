package dev.msc.protocol.play;

import dev.msc.protocol.nbt.NetworkNbt;
import dev.msc.protocol.packet.PacketBuffer;

/**
 * {@code minecraft:set_slot} / {@code container_set_content} 里那串组件补丁：**每项的类型号在 MSC 这儿怎么读尽**。
 *
 * 补丁本身的形状是量出来的（{@code build-out/shape-probe.log}，服务端 {@code ItemStack.STREAM_CODEC} 写的字节）：
 * <pre>
 *   varint count；count&lt;=0 就是空栈，后面**没有** item id
 *   varint itemId
 *   varint toAdd    → toAdd 次 (varint typeId + 该类型的 streamCodec 写的值)
 *   varint toRemove → toRemove 次 (varint typeId)
 * </pre>
 * 铁剑 x1 带 3 点耐久 = {@code 01 a307 01 00 03 03}：count=1、id=931、加 1 项、去 0 项、
 * 项号 #3（{@code minecraft:damage}）、值 {@code 03}。去掉默认的 max_damage = {@code 03 a307 00 01 02}。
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
 *   <li>{@link Shape#NOTHING} —— 零宽，「有这一项」本身就是意思（{@code glider} 量到 0 字节）。</li>
 * </ul>
 *
 * **没在表里的类型号一律不停不下读**：{@link PlayWire#readItemStack} 撞上就带着「停在第几项、还剩几字节」返回。
 * 尤其是那几个看着像 varint 其实是集合的 —— {@code lore}(#11)、{@code enchantments}(#13)、
 * {@code container}(#73)、{@code bundle_contents}(#48)：普查时它们的样本全是「空集合」，
 * 编出来只剩一个 {@code 00} 计数，宽度证据不足，所以**不进表**，等带真内容的样本量过再收。
 * 依据：{@code build-out/registry/data_component_wire.json}（104 项，58 项有默认值样本）。
 */
public enum ItemComponents {
    MAX_STACK_SIZE(1, "minecraft:max_stack_size", Shape.VARINT),
    MAX_DAMAGE(2, "minecraft:max_damage", Shape.VARINT),
    DAMAGE(3, "minecraft:damage", Shape.VARINT),
    /** 量过：铁剑带 {@code custom_name} 那 9 字节 {@code 08 0006 名字} 就是一个网络 NBT 字符串标签。 */
    CUSTOM_NAME(6, "minecraft:custom_name", Shape.NBT),
    ITEM_NAME(9, "minecraft:item_name", Shape.NBT),
    ITEM_MODEL(10, "minecraft:item_model", Shape.UTF),
    RARITY(12, "minecraft:rarity", Shape.VARINT),
    REPAIR_COST(19, "minecraft:repair_cost", Shape.VARINT),
    ENCHANTMENT_GLINT_OVERRIDE(21, "minecraft:enchantment_glint_override", Shape.BOOL),
    ENCHANTABLE(31, "minecraft:enchantable", Shape.VARINT),
    GLIDER(34, "minecraft:glider", Shape.NOTHING),
    OMINOUS_BOTTLE_AMPLIFIER(61, "minecraft:ominous_bottle_amplifier", Shape.VARINT),
    BREAK_SOUND(78, "minecraft:break_sound", Shape.VARINT);

    /** 一型组件值的读法。 */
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
        /** 量过但没量出自收尾的形状 —— 撞上必须停。 */
        UNKNOWN;

        /** MSC 能不能只靠这段字节自己读到项尾。 */
        public boolean selfDelimiting() {
            return this != UNKNOWN;
        }
    }

    private final int id;
    private final String name;
    private final Shape shape;

    ItemComponents(int id, String name, Shape shape) {
        this.id = id;
        this.name = name;
        this.shape = shape;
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
            case NOTHING -> null;
            case UNKNOWN -> null;
        };
    }

    /** 一行的形状说明，界面/日志用。 */
    public String describe() {
        return name + "(" + shape.name().toLowerCase() + ")";
    }
}
