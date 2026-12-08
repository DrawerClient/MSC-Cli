package dev.msc.hash;

import java.util.List;
import java.util.Map;

/**
 * 把 {@link dev.msc.protocol.nbt.NetworkNbt NetworkNbt} 读出来的那棵树按 {@link HashOps} 的规则打成整数。
 *
 * 为什么按 NBT 打：服务端算组件哈希走的是
 * {@code TypedDataComponent.encodeValue(registryAccess().createSerializationContext(HashOps.CRC32C_INSTANCE))}
 * —— 上下文是「网络 NBT 形式 + HashOps」，也就是<b>组件在补丁里那份 NBT 的结构</b>，
 * 和 MSC 从 {@code set_slot} 读到的字节是同一棵树。两件事在日志里对得上：
 * <ul>
 *   <li>{@code custom_name} 是字符串标签 {@code "abc"} → 哈希 {@code 0x1bb9d8c1} 就是
 *       {@link HashOps#ofString(String)} 对 {@code "abc"} 的读数（{@code hashops-probe.log} 第 87 行区间）；</li>
 *   <li>{@code item_name} 是复合标签 {@code {translate:"block.minecraft.stone"}} → 哈希
 *       {@code 0xea8ee7f0} 对得上 {@code ofMap(ofString("translate"), ofString(...))}。</li>
 * </ul>
 *
 * <b>唯一的坑是注册表引用</b>：{@code break_sound} 的哈希确实是 id 串的（{@code 0x075ba750}
 * == {@code ofString("minecraft:entity.item.break")}），可线上写的是 varint 注册表号 —— 号在 MSC 手里
 * 变不回名字（{@code SOUND_EVENT} 表还没导），所以那一型在 {@link dev.msc.protocol.play.ItemComponents}
 * 里标成算不出，而不是拿号当字符串硬算。
 *
 * 数值标签按<b>标签类型</b>分派：{@code TAG_Byte} 走 {@link HashOps#ofByte(int)} 而不是 {@code ofInt}，
 * 这两者的哈希不同（服务端 {@code createNumeric} 看的是装箱类型）。
 */
public final class NbtHashes {
    private NbtHashes() {
    }

    /** 一棵 NBT 树的哈希；树里有 MSC 认不得的节点就返回 null（不猜）。 */
    public static Integer hash(Object tag) {
        if (tag == null) {
            // 根标签是 TAG_End：MSC 没量过「没有载荷」在服务端那侧算成什么，不猜
            return null;
        }
        if (tag instanceof String text) {
            return HashOps.ofString(text);
        }
        if (tag instanceof Byte b) {
            return HashOps.ofByte(b);
        }
        if (tag instanceof Short s) {
            return HashOps.ofShort(s);
        }
        if (tag instanceof Integer i) {
            return HashOps.ofInt(i);
        }
        if (tag instanceof Long l) {
            return HashOps.ofLong(l);
        }
        if (tag instanceof Float f) {
            return HashOps.ofFloat(f);
        }
        if (tag instanceof Double d) {
            return HashOps.ofDouble(d);
        }
        if (tag instanceof byte[] bytes) {
            return HashOps.ofBytes(bytes);
        }
        if (tag instanceof int[] ints) {
            return HashOps.ofIntList(ints);
        }
        if (tag instanceof long[] longs) {
            return HashOps.ofLongList(longs);
        }
        if (tag instanceof List<?> list) {
            int[] children = new int[list.size()];
            for (int index = 0; index < children.length; index++) {
                Integer child = hash(list.get(index));
                if (child == null) {
                    return null;
                }
                children[index] = child;
            }
            return HashOps.ofList(children);
        }
        if (tag instanceof Map<?, ?> compound) {
            int[] keys = new int[compound.size()];
            int[] values = new int[compound.size()];
            int index = 0;
            for (Map.Entry<?, ?> entry : compound.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    return null;
                }
                Integer value = hash(entry.getValue());
                if (value == null) {
                    return null;
                }
                keys[index] = HashOps.ofString(key);
                values[index] = value;
                index++;
            }
            return HashOps.ofMap(keys, values);
        }
        return null;
    }

    /** 这棵树 MSC 打得了哈希吗 —— 界面报原因用。 */
    public static String explain(Object tag) {
        return hash(tag) == null
                ? "NBT 节点类型 " + (tag == null ? "null" : tag.getClass().getName()) + " MSC 没量过哈希规则"
                : "按 NBT 结构打";
    }
}
