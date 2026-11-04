package dev.msc.protocol.nbt;

import dev.msc.protocol.packet.PacketBuffer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网络 NBT 读侧：每层是「类型字节 + 载荷」，容器里的条目再夹一个 {@code u16 名长 + 名}，
 * 根标签**没有名字** —— 这是上线格式和存盘格式唯一的区别。
 *
 * 需要它只为一件事：1.21.11 的聊天组件是 {@code ComponentSerialization.STREAM_CODEC}
 * （= {@code ByteBufCodecs.fromCodec(CODEC)}）写的，也就是一棵 NBT；组件为空时只上线一个
 * {@code 0x00}（TAG_End）。不解析它就只看得到一坨字节，命令回话与插件消息全读不出内容。
 *
 * 值直接用 Java 类型摆出来：Byte/Short/Integer/Long/Float/Double/String/byte[]/int[]/long[]/
 * {@code List<Object>}/{@code Map<String,Object>}。只读不写 —— MSC 发的是纯文本消息，
 * 用不着把整棵树写回去。
 */
public final class NetworkNbt {
    public static final byte TAG_END = 0x00;
    public static final byte TAG_BYTE = 0x01;
    public static final byte TAG_SHORT = 0x02;
    public static final byte TAG_INT = 0x03;
    public static final byte TAG_LONG = 0x04;
    public static final byte TAG_FLOAT = 0x05;
    public static final byte TAG_DOUBLE = 0x06;
    public static final byte TAG_BYTE_ARRAY = 0x07;
    public static final byte TAG_STRING = 0x08;
    public static final byte TAG_LIST = 0x09;
    public static final byte TAG_COMPOUND = 0x0A;
    public static final byte TAG_INT_ARRAY = 0x0B;
    public static final byte TAG_LONG_ARRAY = 0x0C;

    private NetworkNbt() {
    }

    /**
     * 读根标签。类型字节是 TAG_End 时返回 null —— 对组件来说那就是「空组件」，不是读坏了。
     */
    public static Object read(PacketBuffer buffer) {
        byte type = buffer.readByte();
        if (type == TAG_END) {
            return null;
        }
        return readPayload(type, buffer);
    }

    /** 读一个已知类型的载荷（名字已经被调用方吃掉）。 */
    private static Object readPayload(byte type, PacketBuffer buffer) {
        return switch (type) {
            case TAG_BYTE -> buffer.readByte();
            case TAG_SHORT -> buffer.readShort();
            case TAG_INT -> buffer.readInt();
            case TAG_LONG -> buffer.readLong();
            case TAG_FLOAT -> Float.intBitsToFloat(buffer.readInt());
            case TAG_DOUBLE -> Double.longBitsToDouble(buffer.readLong());
            case TAG_BYTE_ARRAY -> buffer.readBytes(buffer.readInt());
            case TAG_STRING -> readNamedPayload(buffer);
            case TAG_LIST -> readList(buffer);
            case TAG_COMPOUND -> readCompound(buffer);
            case TAG_INT_ARRAY -> {
                int count = buffer.readInt();
                int[] values = new int[count];
                for (int index = 0; index < count; index++) {
                    values[index] = buffer.readInt();
                }
                yield values;
            }
            case TAG_LONG_ARRAY -> {
                int count = buffer.readInt();
                long[] values = new long[count];
                for (int index = 0; index < count; index++) {
                    values[index] = buffer.readLong();
                }
                yield values;
            }
            default -> throw new IllegalStateException("NBT 类型字节 0x" + Integer.toHexString(type & 0xFF)
                    + " 不是原版用过的（" + TAG_BYTE + ".." + TAG_LONG_ARRAY + "）");
        };
    }

    private static String readNamedPayload(PacketBuffer buffer) {
        int length = buffer.readUnsignedShort();
        return new String(buffer.readBytes(length), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static List<Object> readList(PacketBuffer buffer) {
        byte elementType = buffer.readByte();
        int count = buffer.readInt();
        List<Object> items = new ArrayList<>(Math.max(0, count));
        for (int index = 0; index < count; index++) {
            items.add(readPayload(elementType, buffer));
        }
        return items;
    }

    private static Map<String, Object> readCompound(PacketBuffer buffer) {
        Map<String, Object> entries = new LinkedHashMap<>();
        while (true) {
            byte type = buffer.readByte();
            if (type == TAG_END) {
                return entries;
            }
            int nameLength = buffer.readUnsignedShort();
            String name = new String(buffer.readBytes(nameLength), java.nio.charset.StandardCharsets.UTF_8);
            entries.put(name, readPayload(type, buffer));
        }
    }
}
