package dev.msc.protocol.packet;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VarInt / 字符串 / 整数的线上格式：这些是协议栈的地基，错了后面全错，所以按对照表逐个钉死。
 */
class PacketBufferTest {
    @Test
    void varintMatchesTheWireTable() {
        assertHex("00", buffer -> buffer.writeVarInt(0));
        assertHex("01", buffer -> buffer.writeVarInt(1));
        assertHex("7f", buffer -> buffer.writeVarInt(127));
        assertHex("8001", buffer -> buffer.writeVarInt(128));
        assertHex("ff01", buffer -> buffer.writeVarInt(255));
        // 25565 是原版默认端口，最常见的一个 varint
        assertHex("ddc701", buffer -> buffer.writeVarInt(25565));
        assertHex("ffff7f", buffer -> buffer.writeVarInt(2097151));
        // MAX_VALUE 的 31 位要 5 字节：前 4 个都带续位，最后只剩最高那 1 位
        assertHex("ffffffff07", buffer -> buffer.writeVarInt(Integer.MAX_VALUE));
        // 负数走补码的位，5 字节，不是特例
        assertHex("ffffffff0f", buffer -> buffer.writeVarInt(-1));
        assertHex("8080808008", buffer -> buffer.writeVarInt(Integer.MIN_VALUE));
    }

    @Test
    void varintRoundTripsAcrossEveryBoundary() {
        int[] values = {0, 1, 63, 64, 127, 128, 255, 256, 8191, 8192, 16383, 16384, 2097151, 2097152,
                268435455, 268435456, Integer.MAX_VALUE, -1, -128, Integer.MIN_VALUE, 25565, 774};
        PacketBuffer buffer = new PacketBuffer(256);
        for (int value : values) {
            buffer.writeVarInt(value);
        }
        buffer.writeVarLong(Long.MAX_VALUE);
        buffer.writeVarLong(-1L);

        PacketBuffer read = PacketBuffer.wrap(buffer.toArray());
        for (int value : values) {
            assertEquals(value, read.readVarInt(), "varint 回读对不上");
        }
        assertEquals(Long.MAX_VALUE, read.readVarLong());
        assertEquals(-1L, read.readVarLong());
        assertEquals(0, read.readableBytes(), "读完应当正好见底");
    }

    /** 第 6 个续位不是「长一点的数」，是坏包：必须炸，不能默默读出一个错值。 */
    @Test
    void overlongVarintIsRejected() {
        PacketBuffer buffer = PacketBuffer.wrap(new byte[] {(byte) 0x80, (byte) 0x80, (byte) 0x80,
                (byte) 0x80, (byte) 0x80, 0x01});
        assertThrows(IllegalStateException.class, buffer::readVarInt);
    }

    @Test
    void stringsAreLengthPrefixedUtf8() {
        PacketBuffer buffer = new PacketBuffer(64);
        buffer.writeString("MscProbePlayer");
        buffer.writeString("中文abc😀");
        buffer.writeString("");

        PacketBuffer read = PacketBuffer.wrap(buffer.toArray());
        assertEquals("MscProbePlayer", read.readString());
        assertEquals("中文abc😀", read.readString());
        assertEquals("", read.readString());
        assertEquals(0, read.readableBytes());
    }

    /** 前缀写的是 UTF-8 字节数，不是字符数 —— 这条规则由 ProtocolProbe 拿服务端的编解码器对过。 */
    @Test
    void stringPrefixCountsUtf8Bytes() {
        PacketBuffer buffer = new PacketBuffer(64);
        buffer.writeString("中文abc😀");
        byte[] written = buffer.toArray();
        assertEquals("中文abc😀".getBytes(StandardCharsets.UTF_8).length, written[0]);
        assertEquals(1 + written[0], written.length);
    }

    @Test
    void integersAndBooleansKeepTheirWidth() {
        PacketBuffer buffer = new PacketBuffer(64);
        buffer.writeBoolean(true);
        buffer.writeBoolean(false);
        buffer.writeByte(0xFF);
        buffer.writeShort(0x1234);
        buffer.writeInt(0x89ABCDEF);
        buffer.writeLong(0x0102030405060708L);
        buffer.writeUuid(new UUID(0x1122334455667788L, 0x99AABBCCDDEEFF00L));

        PacketBuffer read = PacketBuffer.wrap(buffer.toArray());
        assertTrue(read.readBoolean());
        assertFalse(read.readBoolean());
        assertEquals(255, read.readUnsignedByte());
        assertEquals((short) 0x1234, read.readShort());
        assertEquals(0x89ABCDEF, read.readInt());
        assertEquals(0x0102030405060708L, read.readLong());
        assertEquals(new UUID(0x1122334455667788L, 0x99AABBCCDDEEFF00L), read.readUuid());
        assertEquals(0, read.readableBytes(), "读完应当正好见底");

        // 同一个字段的两种看法，各读各的：u16 不能把 0xFFFF 读成 -1，游标也不能停在原地
        assertEquals(65535, PacketBuffer.wrap(new byte[] {(byte) 0xFF, (byte) 0xFF}).readUnsignedShort());
        assertEquals(-1, PacketBuffer.wrap(new byte[] {(byte) 0xFF, (byte) 0xFF}).readShort());
    }

    /** 传送包一次要读三个 double 两个 float，位型就是 IEEE 754 大端，和整数同一套摆法。 */
    @Test
    void floatsAndDoublesUseBigEndianIeee754() {
        assertHex("40480000", buffer -> buffer.writeFloat(3.125F));
        assertHex("400921fb54442d18", buffer -> buffer.writeDouble(Math.PI));
        assertHex("0000000000000000", buffer -> buffer.writeDouble(0.0));
        assertHex("4050800000000000", buffer -> buffer.writeDouble(66.0));

        PacketBuffer buffer = new PacketBuffer(64);
        buffer.writeDouble(1.5);
        buffer.writeDouble(66.0);
        buffer.writeDouble(-8.5);
        buffer.writeFloat(90.0F);
        buffer.writeFloat(-180.0F);
        PacketBuffer read = PacketBuffer.wrap(buffer.toArray());
        assertEquals(1.5, read.readDouble());
        assertEquals(66.0, read.readDouble());
        assertEquals(-8.5, read.readDouble());
        assertEquals(90.0F, read.readFloat());
        assertEquals(-180.0F, read.readFloat());
        assertEquals(0, read.readableBytes(), "读完应当正好见底");
    }

    /** 读过头要炸在「还差几个字节」上，不然调试时只会看到一个莫名其妙的错值。 */
    @Test
    void readingPastTheEndSaysHowMuchIsMissing() {
        PacketBuffer buffer = PacketBuffer.wrap(new byte[] {0x01});
        buffer.readByte();
        IllegalStateException failure = assertThrows(IllegalStateException.class, buffer::readByte);
        assertTrue(failure.getMessage().contains("还要 1 字节"), failure.getMessage());
    }

    @Test
    void negativeLengthIsRejectedInsteadOfAllocatingHugeArray() {
        PacketBuffer buffer = PacketBuffer.wrap(new byte[] {0x01});
        buffer.readByte();
        assertThrows(IllegalStateException.class, () -> buffer.readBytes(-5));
    }

    @Test
    void remainingHexIsCappedButStillCountsTheWholeBody() {
        PacketBuffer buffer = PacketBuffer.wrap("0123456789".getBytes(StandardCharsets.US_ASCII));
        buffer.readByte();
        assertEquals("313233…(共 9 字节)", buffer.remainingHex(3));
    }

    /** 缓冲会翻倍长大，写超过初始容量的内容不能丢字节。 */
    @Test
    void growingKeepsEveryByte() {
        PacketBuffer buffer = new PacketBuffer(4);
        for (int index = 0; index < 5000; index++) {
            buffer.writeInt(index);
        }
        byte[] written = buffer.toArray();
        assertEquals(20000, written.length);
        PacketBuffer read = PacketBuffer.wrap(written);
        for (int index = 0; index < 5000; index++) {
            assertEquals(index, read.readInt());
        }
        assertTrue(Arrays.equals(written, buffer.toArray()), "回读时写入缓冲不该被改动");
    }

    private static void assertHex(String expected, Consumer<PacketBuffer> write) {
        PacketBuffer buffer = new PacketBuffer(16);
        write.accept(buffer);
        StringBuilder text = new StringBuilder();
        for (byte value : buffer.toArray()) {
            text.append(String.format("%02x", value));
        }
        assertEquals(expected, text.toString());
    }
}
