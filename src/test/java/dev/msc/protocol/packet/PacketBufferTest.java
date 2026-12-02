package dev.msc.protocol.packet;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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

    /**
     * {@code BlockPos} 的 long packing：y 是有符号的 12 位，所以 {@code (0,-1,0)} 不是 1 而是
     * {@code 0xfff}，而 {@code (-1,-1,-1)} 整段全是 1。这些值是从 {@code BlockPos.asLong} 现量来的。
     */
    @Test
    void blockPositionKeepsYSignedAndXZTwoSix() {
        assertHex("0000193ffff38040", buffer -> buffer.writeBlockPosition(100, 64, -200));
        assertHex("0000004000003002", buffer -> buffer.writeBlockPosition(1, 2, 3));
        assertHex("ffffffffffffffff", buffer -> buffer.writeBlockPosition(-1, -1, -1));
        assertHex("7270dfe363c8107f", buffer -> buffer.writeBlockPosition(29999999, 127, -29999999));
        assertHex("0000000000000fff", buffer -> buffer.writeBlockPosition(0, -1, 0));
        assertHex("0000000000000fc0", buffer -> buffer.writeBlockPosition(0, -64, 0));

        // 拆回去要连负 y、负 x/z 一起对得上，否则区块里的坐标一过 0 就翻成别的方块
        assertPosition(100, 64, -200, "0000193ffff38040");
        assertPosition(-1, -1, -1, "ffffffffffffffff");
        assertPosition(-29999999, -64, 29999999, "8d8f205c9c37ffc0");
        assertPosition(0, -64, 0, "0000000000000fc0");
    }

    private static void assertPosition(int x, int y, int z, String packedHex) {
        PacketBuffer.BlockPosition read = PacketBuffer.wrap(hex(packedHex)).readBlockPositionAsRecord();
        assertEquals(new PacketBuffer.BlockPosition(x, y, z), read, "拆出来的坐标对不上 " + packedHex);
        assertEquals(packedHex, hex(read.packed()), "再打包回去应当是同一枚 long");
    }

    /**
     * {@code LpVec3} 的每一帧都是从 1.21.11 的 {@code LpVec3.write} 现量来的（{@code build-out/online-accept/wire3.log}）。
     * 注意两个反直觉的地方：零向量只写一字节 {@code 00}；而 {@code (0.5,-0.5,0.25)} 这种小量本身就有损
     * （读回 0.5000305194），所以断言一律带容差，别指望它等于送进去的数。
     */
    @Test
    void lpVec3MatchesTheMeasuredFrames() {
        assertHex("00", buffer -> buffer.writeLpVec3(0, 0, 0));
        assertHex("f1ff7ffeffff", buffer -> buffer.writeLpVec3(1, 0, 0));
        assertHex("f9ff7ffffff9", buffer -> buffer.writeLpVec3(0, 1, 0));
        assertHex("010000000000", buffer -> buffer.writeLpVec3(-1, -1, -1));
        assertHex("a4aafffdaaa64b", buffer -> buffer.writeLpVec3(100, 200, 300));
        // 比例 8000 一位装不下 → 头字节置续位，尾巴再补一个 varint（共 8 字节）
        assertHex("1400fffcffdad00f", buffer -> buffer.writeLpVec3(1.5, -4.25, 8000));
        assertHex("f4ff7ffeffff8010", buffer -> buffer.writeLpVec3(8192, 0, 0));
        assertHex("f4ff7ffeffff80cab5ee01", buffer -> buffer.writeLpVec3(2.0E9, 0, 0));
    }

    /** 读侧要能把上面每一帧原样解回服务端自己读出来的那三个数。 */
    @Test
    void lpVec3ReadsBackWhatTheServerSent() {
        assertLp("f1ff7ffeffff", 1, 0, 0);
        assertLp("f9ff7ffffff9", 0, 1, 0);
        assertLp("f9ff0000fffd", 0, 0, -1);
        assertLp("010000000000", -1, -1, -1);
        assertLp("a4aafffdaaa64b", 100, 200, 300);
        assertLp("1400fffcffdad00f", 1.464933162, -4.394799487, 8000);
        assertLp("f9ff9ffe8002", 0.5000305194, -0.4999694806, 0.2500152597);
        assertLp("2de6c9d6ffff03", 12.34535799, 0.0, 7.500213636);
        // 头字节为 0 是「这一包压根没带位移」，解出来是精确的零而不是接近零
        assertLp("00", 0, 0, 0);
    }

    private static void assertLp(String frameHex, double x, double y, double z) {
        PacketBuffer frame = PacketBuffer.wrap(hex(frameHex));
        double[] read = frame.readLpVec3();
        assertEquals(x, read[0], 1.0E-6, frameHex + " 的 x 轴");
        assertEquals(y, read[1], 1.0E-6, frameHex + " 的 y 轴");
        assertEquals(z, read[2], 1.0E-6, frameHex + " 的 z 轴");
        assertEquals(0, frame.readableBytes(), frameHex + " 整帧应当正好读完");
    }

    /**
     * 对着服务端自己的 {@code LpVec3.write} / {@code BlockPos.asLong} 再比一遍：
     * 上面那些 hex 是抄下来的样本，这条是**每次跑测试都现量**的对照表。
     * 本机没下载过 jar 就跳过（{@code assumeTrue}），跳过原因照实说。
     */
    @Test
    void lpVec3AndBlockPositionAgreeWithTheServerJar() throws Exception {
        List<URL> urls = serverClasspath();
        assumeTrue(urls.size() >= 5, "本机缺服务端 jar 或 netty/datafixerupper，跳过对照（表内样本仍由前面两条测试钉住）");
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), null)) {
            Class<?> lp = Class.forName("net.minecraft.network.LpVec3", true, loader);
            Class<?> vec3 = Class.forName("net.minecraft.world.phys.Vec3", true, loader);
            Class<?> pos = Class.forName("net.minecraft.core.BlockPos", true, loader);
            Class<?> byteBuf = Class.forName("io.netty.buffer.ByteBuf", true, loader);
            Class<?> unpooled = Class.forName("io.netty.buffer.Unpooled", true, loader);
            Method write = lp.getMethod("write", byteBuf, vec3);
            Method newBuffer = unpooled.getMethod("buffer");
            long theirs = (long) pos.getMethod("asLong", int.class, int.class, int.class)
                    .invoke(null, -1234567, 89, 452);

            double[][] vectors = {{0, 0, 0}, {1, 0, 0}, {-1, -1, -1}, {100, 200, 300},
                    {1.5, -4.25, 8000}, {8192, 0, 0}, {2.0E9, 0, 0}, {0.5, -0.5, 0.25},
                    {-40000.5, 12.75, 3.0E8}, {12.3456, -0.0001, 7.5}};
            for (double[] v : vectors) {
                Object fresh = newBuffer.invoke(null);
                write.invoke(null, fresh, vec3.getConstructor(double.class, double.class, double.class)
                        .newInstance(v[0], v[1], v[2]));
                byte[] frame = bytes(fresh);
                PacketBuffer mine = new PacketBuffer(16);
                mine.writeLpVec3(v[0], v[1], v[2]);
                assertArrayEquals(frame, mine.toArray(),
                        String.format(Locale.ROOT, "LpVec3 (%.6g,%.6g,%.6g) 的线上字节对不上", v[0], v[1], v[2]));
            }
            assertEquals(theirs, new PacketBuffer.BlockPosition(-1234567, 89, 452).packed(),
                    "BlockPos.asLong 与 MSC 的 packing 对不上");
        }
    }

    /** 把 netty 缓冲里可读的那段抄出来（反射调用，不引第三方类型）。 */
    private static byte[] bytes(Object nettyBuffer) throws ReflectiveOperationException {
        Class<?> type = nettyBuffer.getClass();
        int readable = (int) type.getMethod("readableBytes").invoke(nettyBuffer);
        byte[] out = new byte[readable];
        type.getMethod("getBytes", int.class, byte[].class).invoke(nettyBuffer, 0, out);
        return out;
    }

    /**
     * 对照用的类路径：服务端 jar 加它自己那一大堆依赖。
     * {@code BlockPos} 的静态初始化能一路摸到 netty-handler 与 datafixerupper，逐个点名太脆 ——
     * 少一条就是 {@code NoClassDefFoundError}，看不出到底量没量过。整目录扫一遍，有就带上。
     */
    private static List<URL> serverClasspath() {
        List<URL> urls = new ArrayList<>();
        add(urls, jarUnder(Path.of("server", "versions"), "paper-1.21.11"));
        add(urls, jarUnder(Path.of("server", "downloads"), "paper-1.21.11"));
        if (urls.isEmpty()) {
            return urls;
        }
        if (Files.isDirectory(Path.of("server", "libraries"))) {
            try (Stream<Path> walk = Files.walk(Path.of("server", "libraries"))) {
                walk.filter(path -> path.getFileName().toString().endsWith(".jar"))
                        .forEach(path -> add(urls, path));
            } catch (IOException unreadable) {
                return List.of();
            }
        }
        return urls;
    }

    private static void add(List<URL> urls, Path found) {
        if (found == null) {
            return;
        }
        try {
            urls.add(found.toUri().toURL());
        } catch (IOException unusable) {
            throw new IllegalStateException("对照用的 jar 读不出 URL：" + found, unusable);
        }
    }

    private static Path jarUnder(Path directory, String namePrefix) {
        if (!Files.isDirectory(directory)) {
            return null;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(path -> path.getFileName().toString().startsWith(namePrefix)
                            && path.getFileName().toString().endsWith(".jar"))
                    .findFirst().orElse(null);
        } catch (IOException unreadable) {
            return null;
        }
    }

    private static byte[] hex(String text) {
        byte[] out = new byte[text.length() / 2];
        for (int index = 0; index < out.length; index++) {
            out[index] = (byte) Integer.parseInt(text.substring(index * 2, index * 2 + 2), 16);
        }
        return out;
    }

    private static String hex(long value) {
        return String.format("%016x", value);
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
