package dev.msc.protocol.nbt;

import dev.msc.protocol.packet.PacketBuffer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 网络 NBT 的读侧：字节全部手写，不是「我的写器对我的读器」那种自证。
 * 每段 hex 旁边注明它代表哪棵树，出错时能一眼看出是哪一个字段读歪了。
 */
class NetworkNbtTest {
    /** {@code 0a} 根复合标签 + {@code 00} 收尾；条目是「类型 + u16 名长 + 名 + 载荷」。 */
    @Test
    void emptyComponentIsASingleTagEnd() {
        PacketBuffer buffer = fromHex("00");
        assertNull(NetworkNbt.read(buffer));
        assertEquals(0, buffer.readableBytes(), "TAG_End 吃掉一个字节就到底了");
    }

    /** {@code {"text":"Hello MSC"}} —— 组件最常见的形状。 */
    @Test
    void flatTextCompound() {
        PacketBuffer buffer = fromHex("0a"
                + "08" + "0004" + hexOf("text") + "0009" + hexOf("Hello MSC")
                + "00");
        Object read = NetworkNbt.read(buffer);
        Map<?, ?> compound = assertInstanceOf(Map.class, read);
        assertEquals("Hello MSC", compound.get("text"));
        assertEquals(1, compound.size());
        assertEquals(0, buffer.readableBytes(), "读完应当正好见底");
    }

    /**
     * {@code {"text":"a","extra":[{"text":"b"},{"text":"c"}]}}：
     * 列表载荷是「元素类型 + int 元素数」，元素本身**不带名字**，所以复合标签列表里
     * 每项直接以它的第一条目的类型字节开头。
     */
    @Test
    void listOfUnnamedCompounds() {
        PacketBuffer buffer = fromHex("0a"
                + "08" + "0004" + hexOf("text") + "0001" + hexOf("a")
                + "09" + "0005" + hexOf("extra") + "0a" + "00000002"
                + "08" + "0004" + hexOf("text") + "0001" + hexOf("b") + "00"
                + "08" + "0004" + hexOf("text") + "0001" + hexOf("c") + "00"
                + "00");
        Map<?, ?> compound = assertInstanceOf(Map.class, NetworkNbt.read(buffer));
        assertEquals("a", compound.get("text"));
        List<?> extra = assertInstanceOf(List.class, compound.get("extra"));
        assertEquals(2, extra.size());
        assertEquals("b", assertInstanceOf(Map.class, extra.get(0)).get("text"));
        assertEquals("c", assertInstanceOf(Map.class, extra.get(1)).get("text"));
        assertEquals(0, buffer.readableBytes());
    }

    /** 十种载荷各来一遍：宽度与位型都由 hex 钉死，读错一个字节后面全部错位。 */
    @Test
    void everyScalarPayloadType() {
        PacketBuffer buffer = fromHex("0a"
                + "01" + "0001" + hexOf("b") + "ff"
                + "02" + "0001" + hexOf("s") + "0102"
                + "03" + "0001" + hexOf("i") + "01020304"
                + "04" + "0001" + hexOf("l") + "0102030405060708"
                + "05" + "0001" + hexOf("f") + "40480000"
                + "06" + "0001" + hexOf("d") + "400921fb54442d18"
                + "07" + "0001" + hexOf("A") + "00000003" + "0a0b0c"
                + "0b" + "0001" + hexOf("I") + "00000002" + "00000001" + "00000002"
                + "0c" + "0001" + hexOf("L") + "00000002" + "0000000000000001" + "0000000000000002"
                + "00");
        Map<?, ?> compound = assertInstanceOf(Map.class, NetworkNbt.read(buffer));
        assertEquals((byte) -1, compound.get("b"));
        assertEquals((short) 0x0102, compound.get("s"));
        assertEquals(0x01020304, compound.get("i"));
        assertEquals(0x0102030405060708L, compound.get("l"));
        assertEquals(3.125F, compound.get("f"));
        assertEquals(Math.PI, compound.get("d"));
        assertTrue(java.util.Arrays.equals(new byte[] {0x0A, 0x0B, 0x0C}, (byte[]) compound.get("A")));
        assertTrue(java.util.Arrays.equals(new int[] {1, 2}, (int[]) compound.get("I")));
        assertTrue(java.util.Arrays.equals(new long[] {1, 2}, (long[]) compound.get("L")));
        assertEquals(0, buffer.readableBytes(), "十种载荷读完应当正好见底");
    }

    /** 原版没用过的类型字节不是「跳过去」，是读歪了：必须炸在这里。 */
    @Test
    void unknownTagTypeIsRejected() {
        // 根复合标签里第一条条目的类型字节 = 0x7f（名字 "x"，载荷随便）
        PacketBuffer buffer = fromHex("0a" + "7f" + "0001" + hexOf("x") + "00");
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> NetworkNbt.read(buffer));
        assertTrue(failure.getMessage().contains("0x7f"), failure.getMessage());
    }

    /** 字符串在 NBT 里是 u16 长度，在包里是 varint 长度 —— 读法混了不会静默出错，会当场炸。 */
    @Test
    void stringLengthIsU16NotVarint() {
        PacketBuffer buffer = fromHex("0a"
                + "08" + "0004" + hexOf("text") + "0005" + hexOf("hello")
                + "00");
        assertEquals("hello", ((Map<?, ?>) NetworkNbt.read(buffer)).get("text"));

        // 把同一棵树改成 varint 前缀（单个 05）：05 68 会被当成「长度 0x0568」，直接读穿包
        PacketBuffer varintShaped = fromHex("0a" + "08" + "0004" + hexOf("text") + "05" + hexOf("hello") + "00");
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> NetworkNbt.read(varintShaped));
        assertTrue(failure.getMessage().contains("还要"), failure.getMessage());
    }

    private static PacketBuffer fromHex(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int index = 0; index < bytes.length; index++) {
            bytes[index] = (byte) Integer.parseInt(hex.substring(index * 2, index * 2 + 2), 16);
        }
        return PacketBuffer.wrap(bytes);
    }

    private static String hexOf(String value) {
        StringBuilder text = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            text.append(String.format("%02x", b));
        }
        return text.toString();
    }
}
