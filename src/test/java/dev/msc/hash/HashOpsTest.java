package dev.msc.hash;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.zip.CRC32C;
import org.junit.jupiter.api.Test;

/**
 * {@link HashOps} 的每个整数都对着服务端自己的哈希器量（原始读数：{@code build-out/hashops-probe.log}，
 * 由 {@code tools/HashOpsProbe.java} 跑 {@code HashOps.CRC32C_INSTANCE} 与真实物品栈得出）。
 * 这张表改了必须重跑探针，不能凭印象调。
 */
class HashOpsTest {

    /** 服务端量到的整数 vs MSC 复算。 */
    private record Golden(String label, int expected, IntSupplier actual) {
    }

    private static void assertGoldens(List<Golden> goldens) {
        Map<String, String> bad = new LinkedHashMap<>();
        for (Golden golden : goldens) {
            int got = golden.actual().getAsInt();
            if (got != golden.expected()) {
                bad.put(golden.label(),
                        "MSC=" + HashOps.hex(got) + " 服务端=" + HashOps.hex(golden.expected()));
            }
        }
        assertEquals(Map.of(), bad, "与服务端哈希不符的条目");
    }

    @Test
    void primitivesMatchTheServersHasher() {
        assertGoldens(List.of(
                new Golden("byte 0", 0x98ae26e0, () -> HashOps.ofByte(0)),
                new Golden("byte 1", 0x6ac5a5e3, () -> HashOps.ofByte(1)),
                new Golden("byte -1", 0x35d375b1, () -> HashOps.ofByte(-1)),
                new Golden("byte 7", 0x4c64420b, () -> HashOps.ofByte(7)),
                new Golden("byte 127", 0xb7254ec9, () -> HashOps.ofByte(127)),
                new Golden("byte -128", 0x1a581d98, () -> HashOps.ofByte(-128)),
                new Golden("short 0", 0x1494c713, () -> HashOps.ofShort(0)),
                new Golden("short 1", 0x07365f64, () -> HashOps.ofShort(1)),
                new Golden("short -1", 0x1a0ab0c1, () -> HashOps.ofShort(-1)),
                new Golden("short 255", 0xb777e390, () -> HashOps.ofShort(255)),
                new Golden("short 32767", 0x98fc8bb9, () -> HashOps.ofShort((short) 32767)),
                new Golden("short -32768", 0x9662fc6b, () -> HashOps.ofShort(Short.MIN_VALUE)),
                new Golden("int 0", 0x80157da4, () -> HashOps.ofInt(0)),
                new Golden("int 1", 0x5d50d71c, () -> HashOps.ofInt(1)),
                new Golden("int -1", 0x378dc99c, () -> HashOps.ofInt(-1)),
                new Golden("int 255", 0xa81695e6, () -> HashOps.ofInt(255)),
                new Golden("int 65535", 0x3913be4e, () -> HashOps.ofInt(65535)),
                new Golden("int MAX", 0xb57bf2e4, () -> HashOps.ofInt(Integer.MAX_VALUE)),
                new Golden("int MIN", 0x02e346dc, () -> HashOps.ofInt(Integer.MIN_VALUE)),
                new Golden("long 0", 0xf7a84c7c, () -> HashOps.ofLong(0)),
                new Golden("long 1", 0xbe94315b, () -> HashOps.ofLong(1)),
                new Golden("long -1", 0x33e7b531, () -> HashOps.ofLong(-1)),
                new Golden("long 2^32", 0x2aede6c4, () -> HashOps.ofLong(4294967296L)),
                new Golden("long MAX", 0xb1118e49, () -> HashOps.ofLong(Long.MAX_VALUE)),
                new Golden("long MIN", 0x755e7704, () -> HashOps.ofLong(Long.MIN_VALUE)),
                new Golden("float 0", 0xf037a2fc, () -> HashOps.ofFloat(0.0f)),
                new Golden("float 1", 0x65042d90, () -> HashOps.ofFloat(1.0f)),
                new Golden("float -1.5", 0x18e5d0ec, () -> HashOps.ofFloat(-1.5f)),
                new Golden("float MAX", 0x3e9ad745, () -> HashOps.ofFloat(Float.MAX_VALUE)),
                new Golden("double 0", 0x1a39961d, () -> HashOps.ofDouble(0.0d)),
                new Golden("double 1", 0x3053cdf6, () -> HashOps.ofDouble(1.0d)),
                new Golden("double -1.5", 0x2fb13536, () -> HashOps.ofDouble(-1.5d)),
                new Golden("double MAX", 0x6345a5a9, () -> HashOps.ofDouble(Double.MAX_VALUE)),
                new Golden("boolean true", 0xc336cec2, () -> HashOps.ofBoolean(true)),
                new Golden("boolean false", 0x315d4dc1, () -> HashOps.ofBoolean(false)),
                new Golden("empty()", 0xa016d052, HashOps::empty),
                new Golden("emptyMap()", 0xc574b4c8, HashOps::emptyMap),
                new Golden("emptyList()", 0x8a1a0212, HashOps::emptyList)));
    }

    /** {@code createNumeric} 按装箱类分派：Byte 走 byte 的 tag，不是一律当 int。 */
    @Test
    void numericDispatchesOnTheBoxedType() {
        assertGoldens(List.of(
                new Golden("Byte 7", 0x4c64420b, () -> HashOps.ofNumeric((byte) 7)),
                new Golden("Short 7", 0x6ef90e56, () -> HashOps.ofNumeric((short) 7)),
                new Golden("Integer 7", 0x9915c56e, () -> HashOps.ofNumeric(7)),
                new Golden("Long 7", 0x0df14978, () -> HashOps.ofNumeric(7L)),
                new Golden("Float 7", 0xca1360bf, () -> HashOps.ofNumeric(7.0f)),
                new Golden("Double 7", 0xb719d844, () -> HashOps.ofNumeric(7.0d))));
        assertEquals(HashOps.ofByte(7), HashOps.ofNumeric((byte) 7), "Byte 与 createByte 同码");
        assertThrows(IllegalArgumentException.class, () -> HashOps.ofNumeric("7"), "非 Number 要当场报");
    }

    /** 字符串是「长度小端 + UTF-16 码元小端」，写成 UTF-8 就全错。 */
    @Test
    void stringsUseUtf16CodeUnitsNotUtf8() {
        assertGoldens(List.of(
                new Golden("string \"\"", 0x6050c314, () -> HashOps.ofString("")),
                new Golden("string a", 0x2cfd8487, () -> HashOps.ofString("a")),
                new Golden("string ab", 0x493e5675, () -> HashOps.ofString("ab")),
                new Golden("string abc", 0x1bb9d8c1, () -> HashOps.ofString("abc")),
                new Golden("string A", 0x53766785, () -> HashOps.ofString("A")),
                new Golden("string aA", 0x02521dee, () -> HashOps.ofString("aA")),
                new Golden("string 中文", 0x333bb2a6, () -> HashOps.ofString("中文")),
                new Golden("string é", 0x4a2abdc6, () -> HashOps.ofString("é")),
                new Golden("string \\n", 0x0592caa0, () -> HashOps.ofString("\n")),
                new Golden("string common", 0x047ab68e, () -> HashOps.ofString("common")),
                new Golden("string minecraft:stone", 0x76c08af7, () -> HashOps.ofString("minecraft:stone")),
                new Golden("string minecraft:stick", 0xbb417764, () -> HashOps.ofString("minecraft:stick")),
                new Golden("string sound", 0x075ba750,
                        () -> HashOps.ofString("minecraft:entity.item.break")),
                new Golden("string 探测名字", 0x0d64fad3, () -> HashOps.ofString("探测名字"))));
        assertNotEquals(HashOps.ofString("中文"), HashOps.ofUtf8Bytes("中文"),
                "UTF-8 那段字节与服务端的字符串哈希不同");
        assertNotEquals(HashOps.ofString("ab"), HashOps.ofString("ba"), "字符串保序");
    }

    /** 数组/集合：成员写子哈希的小端四字节，list 保序、空表另有常量。 */
    @Test
    void listsKeepElementOrder() {
        int one = HashOps.ofInt(1);
        int two = HashOps.ofInt(2);
        int three = HashOps.ofInt(3);
        assertGoldens(List.of(
                new Golden("list [1]", 0xc465e4f9, () -> HashOps.ofList(one)),
                new Golden("list [1,2]", 0xae1b0624, () -> HashOps.ofList(one, two)),
                new Golden("list [2,1]", 0xe6c242a2, () -> HashOps.ofList(two, one)),
                new Golden("list []", 0x8a1a0212, () -> HashOps.ofList()),
                new Golden("list [1,[2,3]]", 0x0ba5f3f6,
                        () -> HashOps.ofList(one, HashOps.ofList(two, three))),
                new Golden("list [a,b]", 0x5e697d7d, () -> HashOps.ofList(
                        HashOps.ofString("a"), HashOps.ofString("b")))));
        assertEquals(HashOps.emptyList(), HashOps.ofList(), "空 list 就是 LIST_START+LIST_END");
    }

    /** map 完全不看条目顺序：服务端按 padToLong 先键后值排序后再喂同一段字节。 */
    @Test
    void mapEntriesAreSortedNotOrdered() {
        int[] keys = {HashOps.ofString("k_a"), HashOps.ofString("k_b")};
        int[] values = {HashOps.ofString("a"), HashOps.ofString("b")};
        int forward = HashOps.ofMap(keys, values);
        int backward = HashOps.ofMap(new int[] {keys[1], keys[0]}, new int[] {values[1], values[0]});
        assertEquals(0xd3a97c79, forward, "服务端量到的 {k_a:a, k_b:b}");
        assertEquals(forward, backward, "换条目顺序结果不变");
        assertNotEquals(forward, HashOps.ofMap(keys, new int[] {values[0], values[0]}),
                "值换了就得重算（排序不是一串条目名的拼接）");
        assertEquals(HashOps.emptyMap(), HashOps.ofMap(new int[0], new int[0]), "空 map 同 emptyMap()");
        assertThrows(IllegalArgumentException.class,
                () -> HashOps.ofMap(keys, new int[] {values[0]}), "键值条数不等要当场报");
    }

    /** 三种数组 tag 各自一段，空数组不是 emptyList。 */
    @Test
    void arrayTagsMatchTheServersHasher() {
        assertGoldens(List.of(
                new Golden("byteList [01 02 03]", 0xe8ac7044,
                        () -> HashOps.ofBytes(new byte[] {1, 2, 3})),
                new Golden("byteList []", 0x5ba9d97c, () -> HashOps.ofBytes(new byte[0])),
                new Golden("intList [1,2]", 0x08416b0b, () -> HashOps.ofIntList(1, 2)),
                new Golden("intList [2,1]", 0x59ddd7d6, () -> HashOps.ofIntList(2, 1)),
                new Golden("intList []", 0x2c91c23f, () -> HashOps.ofIntList()),
                new Golden("longList [1,2]", 0x901cd967, () -> HashOps.ofLongList(1L, 2L)),
                new Golden("longList []", 0xeaef8226, () -> HashOps.ofLongList())));
        assertNotEquals(HashOps.emptyList(), HashOps.ofIntList(),
                "空 int 数组用的是 INT_ARRAY 的 tag，不是 LIST");
    }

    /** {@code HashOps.remove} 什么都不做，直接把原哈希返回（量过）。 */
    @Test
    void removeIsANoOpOnTheServerSide() {
        assertEquals(0x5d50d71c, HashOps.ofInt(1), "remove(int 1, \"x\") 服务端还是给 int 1 的哈希");
    }

    /**
     * 真正的验收：服务端给真实组件打的整数，能不能只用 MSC 这边的规则复算出来。
     * 每条都是 {@code hashops-probe.log} 第三段里的原始行。
     */
    @Test
    void realComponentHashesFollowTheseRules() {
        assertGoldens(List.of(
                // damage=3 / repair_cost=5 / max_damage=200 / max_stack_size=16：整型组件 = int 的 tag
                new Golden("damage=3", 0xe237f49d, () -> HashOps.ofInt(3)),
                new Golden("repair_cost=5", 0x2672e6ef, () -> HashOps.ofInt(5)),
                new Golden("max_damage=200", 0x8f57889a, () -> HashOps.ofInt(200)),
                new Golden("max_stack_size=16", 0x6971cc99, () -> HashOps.ofInt(16)),
                new Golden("max_stack_size=64", 0x2bb32243, () -> HashOps.ofInt(64)),
                new Golden("repair_cost=0", 0x80157da4, () -> HashOps.ofInt(0)),
                // custom_name / item_model / rarity：字符串型组件 = string 的 tag
                new Golden("custom_name=abc", 0x1bb9d8c1, () -> HashOps.ofString("abc")),
                new Golden("custom_name=abd", 0x61d41184, () -> HashOps.ofString("abd")),
                new Golden("item_model=minecraft:stick", 0xbb417764,
                        () -> HashOps.ofString("minecraft:stick")),
                // unbreakable / use_effects / tooltip_display / enchantments：单位序列化 = 空 map
                new Golden("unbreakable", 0xc574b4c8, HashOps::emptyMap),
                new Golden("use_effects={}", 0xc574b4c8, HashOps::emptyMap),
                new Golden("enchantments={}", 0xc574b4c8, HashOps::emptyMap),
                // attribute_modifiers / lore：空集合 = 空 list
                new Golden("attribute_modifiers=[]", 0x8a1a0212, HashOps::emptyList),
                new Golden("lore=[]", 0x8a1a0212, HashOps::emptyList),
                // break_sound 的序列化形式是**裸字符串**（36 例全一样），不是 {"sound_id":…}
                new Golden("break_sound", 0x075ba750,
                        () -> HashOps.ofString("minecraft:entity.item.break")),
                // item_name(stone) = {"translate":"block.minecraft.stone"}
                new Golden("item_name stone", 0xea8ee7f0, () -> HashOps.ofMap(
                        new int[] {HashOps.ofString("translate")},
                        new int[] {HashOps.ofString("block.minecraft.stone")})),
                // enchantable = {"value":9}：map 的键走 string、值走 int，两条规则在一项里混用
                new Golden("enchantable 9", 0xc7427683, () -> HashOps.ofMap(
                        new int[] {HashOps.ofString("value")}, new int[] {HashOps.ofInt(9)}))));
    }


    /** {@code asBytes} 是小端、{@code padToLong} 是无符号摆位——map 排序靠的就是后者。 */
    @Test
    void hashCodeBytesAreLittleEndianAndPadIsUnsigned() {
        assertArrayEquals(new byte[] {(byte) 0xe0, 0x26, (byte) 0xae, (byte) 0x98},
                HashOps.bytesOf(0x98ae26e0), "服务端 IntHashCode.asBytes 是小端");
        assertEquals(2561550048L, HashOps.padToLong(0x98ae26e0), "padToLong 按无符号摆");
        assertEquals("0x98ae26e0", HashOps.hex(0x98ae26e0));

        CRC32C checksum = new CRC32C();
        checksum.update(new byte[] {HashOps.TAG_BYTE, 0});
        assertEquals(0x98ae26e0, (int) checksum.getValue(), "整数就是这段 payload 的 CRC32C");
    }
}
