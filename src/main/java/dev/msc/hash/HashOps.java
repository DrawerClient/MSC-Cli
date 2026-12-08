package dev.msc.hash;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32C;

/**
 * MSC 侧复算服务端 {@code net.minecraft.util.HashOps.CRC32C_INSTANCE}：给一个「序列化形式的值」算出
 * 它在 {@code container_click} 改动表里那 4 字节整数哈希。
 *
 * 全部形状是从 {@code paper-1.21.11.jar} 现量的（{@code javap -c} 反编译 + 进程内跑真哈希器对表，
 * 原始读数在 {@code build-out/hashops-probe.log}，171 例 0 失败）：
 * <pre>
 *   每个值先写成一段带 tag 的字节，再对整段跑 CRC32C，取 asInt
 *   tag: empty=1 map{=2 }=3 list[=4 ]=5 byte=6 short=7 int=8 long=9 float=10 double=11
 *        string=12 bool=13 byte[]{=14 }=15 int[]{=16 }=17 long[]{=18 }=19
 *   段写法：byte 1 个；short/int/long/float/double 是 Guava Hasher 的**小端** 2/4/8 字节；
 *          string 是 长度(int 小端) + 每个 char 的 UTF-16 码元**小端**两字节（不是 UTF-8）；
 *          bool 是 13 后跟 00/01；map/list 的每个成员写的是**子哈希的 4 字节小端**（asBytes 就是这个序）
 * </pre>
 * 两条最容易踩的：
 * <ul>
 *   <li>map 的条目要按子哈希的无符号值排序（服务端是 {@code comparingLong(HashCode::padToLong)}，
 *       同键再比值）——量过：两条 {@code {k_a:a, k_b:b}} 换插入序，哈希都是 {@code 0xd3a97c79}；</li>
 *   <li>线上（{@code HashedPatchMap}）写的是 {@code ByteBufCodecs.INT}，即**大端**；这里是小端字节序的
 *       哈希输入，两者别混。{@code build-out/hashops-probe.log} 第四段的
 *       {@code 01 a807 01 02 04 c574b4c8 03 e237f49d 00} 就是大端那份。</li>
 * </ul>
 *
 * 为什么不能靠对象哈希或 UUID 凑：服务端在 {@code HashedPatchMap.matches} 里逐个组件比整数，
 * 取不到对应整数就直接判「不匹配」。
 */
public final class HashOps {

    public static final int TAG_EMPTY = 1;
    public static final int TAG_MAP_START = 2;
    public static final int TAG_MAP_END = 3;
    public static final int TAG_LIST_START = 4;
    public static final int TAG_LIST_END = 5;
    public static final int TAG_BYTE = 6;
    public static final int TAG_SHORT = 7;
    public static final int TAG_INT = 8;
    public static final int TAG_LONG = 9;
    public static final int TAG_FLOAT = 10;
    public static final int TAG_DOUBLE = 11;
    public static final int TAG_STRING = 12;
    public static final int TAG_BOOLEAN = 13;
    public static final int TAG_BYTE_ARRAY_START = 14;
    public static final int TAG_BYTE_ARRAY_END = 15;
    public static final int TAG_INT_ARRAY_START = 16;
    public static final int TAG_INT_ARRAY_END = 17;
    public static final int TAG_LONG_ARRAY_START = 18;
    public static final int TAG_LONG_ARRAY_END = 19;

    /** {@code HashOps.EMPTY_MAP_PAYLOAD} / {@code EMPTY_LIST_PAYLOAD} 这类常量，直接按 tag 段算。 */
    public static final int EMPTY_MAP = emptyMap();
    public static final int EMPTY_LIST = emptyList();
    public static final int EMPTY_VALUE = empty();
    public static final int TRUE_VALUE = ofBoolean(true);
    public static final int FALSE_VALUE = ofBoolean(false);

    private HashOps() {
    }

    // ------------------------------------------------------------------ 基元

    /** {@code ops.empty()}——单位值（零宽结构）走这里。 */
    public static int empty() {
        return crc(new byte[] {(byte) TAG_EMPTY});
    }

    public static int emptyMap() {
        return crc(new byte[] {(byte) TAG_MAP_START, (byte) TAG_MAP_END});
    }

    public static int emptyList() {
        return crc(new byte[] {(byte) TAG_LIST_START, (byte) TAG_LIST_END});
    }

    public static int ofBoolean(boolean value) {
        return crc(new byte[] {(byte) TAG_BOOLEAN, (byte) (value ? 1 : 0)});
    }

    public static int ofByte(int value) {
        return crc(new byte[] {(byte) TAG_BYTE, (byte) value});
    }

    public static int ofShort(int value) {
        return crc(concat(new byte[] {(byte) TAG_SHORT}, little(value, 2)));
    }

    public static int ofInt(int value) {
        return crc(concat(new byte[] {(byte) TAG_INT}, little(value, 4)));
    }

    public static int ofLong(long value) {
        return crc(concat(new byte[] {(byte) TAG_LONG}, little(value, 8)));
    }

    public static int ofFloat(float value) {
        return crc(concat(new byte[] {(byte) TAG_FLOAT}, little(Float.floatToIntBits(value), 4)));
    }

    public static int ofDouble(double value) {
        return crc(concat(new byte[] {(byte) TAG_DOUBLE},
                little(Double.doubleToLongBits(value), 8)));
    }

    /** 长度是 int 小端，字符是 UTF-16 码元小端（{@code putUnencodedChars}），不是 UTF-8。 */
    public static int ofString(String value) {
        byte[] chars = new byte[value.length() * 2];
        for (int i = 0; i < value.length(); i++) {
            chars[i * 2] = (byte) value.charAt(i);
            chars[i * 2 + 1] = (byte) (value.charAt(i) >> 8);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(TAG_STRING);
        out.write(little(value.length(), 4), 0, 4);
        out.write(chars, 0, chars.length);
        return crc(out.toByteArray());
    }

    /**
     * {@code createNumeric(Number)}：按装箱后的具体类分派，落不到六种之一就是 {@code doubleValue()}。
     * 量过：Byte 7 与 {@link #ofByte} 同为 {@code 0x4c64420b}，Short/Integer/Long/Float/Double 各走自己的 tag。
     */
    public static int ofNumeric(Object value) {
        if (value instanceof Byte v) {
            return ofByte(v);
        }
        if (value instanceof Short v) {
            return ofShort(v);
        }
        if (value instanceof Integer v) {
            return ofInt(v);
        }
        if (value instanceof Long v) {
            return ofLong(v);
        }
        if (value instanceof Float v) {
            return ofFloat(v);
        }
        if (value instanceof Double v) {
            return ofDouble(v);
        }
        if (value instanceof Number v) {
            return ofDouble(v.doubleValue());
        }
        throw new IllegalArgumentException("不是 Number：" + (value == null ? "null" : value.getClass()));
    }

    // ------------------------------------------------------------------ 复合

    /** 数组/集合的成员写的是子哈希的小端 4 字节；list 保序，map 不保序（见 {@link #ofMap}）。 */
    public static int ofList(int... elementHashes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(TAG_LIST_START);
        for (int element : elementHashes) {
            out.write(little(element, 4), 0, 4);
        }
        out.write(TAG_LIST_END);
        return crc(out.toByteArray());
    }

    /**
     * map：条目 = 键哈希 + 值哈希，按 {@code (键的无符号哈希, 值的无符号哈希)} 升序——服务端排序就这样，
     * 所以 MSC 这边的条目顺序随便给，结果一样。
     */
    public static int ofMap(int[] keyHashes, int[] valueHashes) {
        if (keyHashes.length != valueHashes.length) {
            throw new IllegalArgumentException("键值条数不等：" + keyHashes.length + " / " + valueHashes.length);
        }
        long[] pairs = new long[keyHashes.length];
        for (int i = 0; i < pairs.length; i++) {
            pairs[i] = padToLong(keyHashes[i]) << 32 | padToLong(valueHashes[i]);
        }
        Arrays.sort(pairs);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(TAG_MAP_START);
        for (long pair : pairs) {
            out.write(little((int) (pair >>> 32), 4), 0, 4);
            out.write(little((int) pair, 4), 0, 4);
        }
        out.write(TAG_MAP_END);
        return crc(out.toByteArray());
    }

    /** {@code byte[]} 型值（如自定义数据的原始字节）：14 开头 15 收尾，中间原样。 */
    public static int ofBytes(byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(TAG_BYTE_ARRAY_START);
        out.write(payload, 0, payload.length);
        out.write(TAG_BYTE_ARRAY_END);
        return crc(out.toByteArray());
    }

    public static int ofIntList(int... values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(TAG_INT_ARRAY_START);
        for (int value : values) {
            out.write(little(value, 4), 0, 4);
        }
        out.write(TAG_INT_ARRAY_END);
        return crc(out.toByteArray());
    }

    public static int ofLongList(long... values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(TAG_LONG_ARRAY_START);
        for (long value : values) {
            out.write(little(value, 8), 0, 8);
        }
        out.write(TAG_LONG_ARRAY_END);
        return crc(out.toByteArray());
    }

    /** 已经自己拼好 tag 段时的出口（例如照某组件的序列化形状手工铺字节）。 */
    public static int ofPayload(byte... payload) {
        return crc(payload);
    }

    // ------------------------------------------------------------------ 工具

    /** {@code HashCode.padToLong()}：4 字节哈希按无符号整数摆位，map 排序比的就是它。 */
    public static long padToLong(int hash) {
        return Integer.toUnsignedLong(hash);
    }

    /** {@code HashCode.asBytes()}：小端四字节，线上写进 map/list 的就是它。 */
    public static byte[] bytesOf(int hash) {
        return little(hash, 4);
    }

    /** 界面/日志用的摆法：{@code 0x98ae26e0}。 */
    public static String hex(int hash) {
        return String.format("0x%08x", hash);
    }

    /** UTF-8 字节的哈希常被当作字符串型值用；这里显式区分，避免和 {@link #ofString} 混。 */
    public static int ofUtf8Bytes(String value) {
        return ofBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static int crc(byte[] payload) {
        CRC32C checksum = new CRC32C();
        checksum.update(payload);
        return (int) checksum.getValue();
    }

    private static byte[] little(long value, int width) {
        byte[] out = new byte[width];
        for (int i = 0; i < width; i++) {
            out[i] = (byte) (value >>> (8 * i));
        }
        return out;
    }

    private static byte[] concat(byte[] head, byte[] tail) {
        byte[] out = new byte[head.length + tail.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(tail, 0, out, head.length, tail.length);
        return out;
    }
}
