package dev.msc.protocol.packet;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 包帧格式对着**另一套实现**验：测试里的「对面」自己按规矩拼字节，不用 PacketChannel，
 * 所以过的不是「我的代码等于我的代码」，而是「我的代码等于线上格式」。
 *
 * <pre>
 * 未压缩：        varint(帧长) varint(包号) 载荷
 * 压缩且过阈值：  varint(帧长) varint(解压后长度) zlib(varint(包号) 载荷)
 * 压缩但没过阈值：varint(帧长) 0x00          varint(包号) 载荷
 * </pre>
 */
class PacketChannelTest {
    @Test
    void sendWritesPlainFrameLayout() throws Exception {
        AtomicReference<byte[]> captured = new AtomicReference<>();
        withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                captured.set(readAll(socket.getInputStream()));
            }
        }, channel -> {
            PacketBuffer body = new PacketBuffer(16);
            body.writeString("hi");
            channel.send(0x00, body);
        });
        // 帧长 4，包号 0，字符串前缀 2，'h' 'i'
        assertArrayEquals(new byte[] {0x04, 0x00, 0x02, 'h', 'i'}, captured.get());
    }

    @Test
    void receiveReadsPlainFrameLayout() throws Exception {
        withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                OutputStream out = socket.getOutputStream();
                out.write(frame(new byte[] {0x01, (byte) 0xFF, 0x7F}));
                out.flush();
            }
        }, channel -> {
            PacketChannel.Received packet = channel.receive();
            assertNotNull(packet, "对面明明写了一个包");
            assertEquals(0x01, packet.id());
            assertEquals(0xFF, packet.body().readUnsignedByte());
            assertEquals(0x7F, packet.body().readUnsignedByte());
            assertEquals(0, packet.body().readableBytes());
        });
    }

    /** 对面关掉连接：receive() 给出「没有更多包」这个事实，而不是抛一个看不懂的异常。 */
    @Test
    void closedConnectionReadsAsNull() throws Exception {
        withPeer(listener -> {
            try (Socket ignored = listener.accept()) {
                // 立刻关
            }
        }, channel -> assertNull(channel.receive()));
    }

    @Test
    void compressionRoundTripsThroughZlib() throws Exception {
        byte[] text = "压缩阈值以下的包不压缩，以上才压".getBytes(StandardCharsets.UTF_8);
        AtomicReference<byte[]> captured = new AtomicReference<>();
        withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                InputStream in = socket.getInputStream();
                captured.set(unwrapCompressed(readFully(in, readVarInt(in))));
            }
        }, channel -> {
            channel.enableCompression(4);
            PacketBuffer body = new PacketBuffer(16);
            body.writeBytes(text);
            channel.send(0x2A, body);
        });
        PacketBuffer decoded = PacketBuffer.wrap(captured.get());
        assertEquals(0x2A, decoded.readVarInt(), "包号是解压后内容的第一个 varint");
        assertArrayEquals(text, decoded.readBytes(text.length));
    }

    @Test
    void compressedFramesFromThePeerAreInflated() throws Exception {
        PacketBuffer content = new PacketBuffer(64);
        content.writeVarInt(0x04);
        content.writeString("服务端说的话");
        byte[] payload = content.toArray();
        byte[] compressed = deflate(payload);

        PacketBuffer frameBody = new PacketBuffer(compressed.length + 16);
        frameBody.writeVarInt(payload.length);
        frameBody.writeBytes(compressed);
        byte[] wire = frame(frameBody.toArray());

        withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                socket.getOutputStream().write(wire);
                socket.getOutputStream().flush();
            }
        }, channel -> {
            channel.enableCompression(1);
            PacketChannel.Received packet = channel.receive();
            assertNotNull(packet);
            assertEquals(0x04, packet.id());
            assertEquals("服务端说的话", packet.body().readString());
            assertEquals(0, packet.body().readableBytes());
        });
    }

    /** 开了压缩但没过阈值：解压后长度写 0，后面直接跟未压缩内容。 */
    @Test
    void belowThresholdStaysPlainWhenCompressionIsOn() throws Exception {
        AtomicReference<byte[]> captured = new AtomicReference<>();
        withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                InputStream in = socket.getInputStream();
                PacketBuffer payload = PacketBuffer.wrap(readFully(in, readVarInt(in)));
                assertEquals(0, payload.readVarInt(), "没过阈值就该写 0");
                captured.set(payload.readBytes(payload.readableBytes()));
            }
        }, channel -> {
            channel.enableCompression(256);
            PacketBuffer body = new PacketBuffer(16);
            body.writeByte(0x11);
            channel.send(0x03, body);
        });
        assertArrayEquals(new byte[] {0x03, 0x11}, captured.get());
    }

    @Test
    void absurdFrameLengthIsRejected() {
        // 5 字节 varint，说帧长是 1.8 GB —— 超上限必须当场炸，不能去分配
        byte[] wire = {(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x07};
        assertThrows(IOException.class, () -> withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                socket.getOutputStream().write(wire);
                socket.getOutputStream().flush();
            }
        }, channel -> channel.receive()));
    }

    // ------------------------------------------------------------------ 测试用的「对面」

    private interface Peer {
        void serve(ServerSocket listener) throws IOException;
    }

    private interface Client {
        void run(PacketChannel channel) throws Exception;
    }

    /** 本地起一个一次性监听：对面按 peer 的脚本来，客户端这边用 PacketChannel 连过去。 */
    private static void withPeer(Peer peer, Client client) throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            AtomicReference<Exception> peerFailure = new AtomicReference<>();
            Thread thread = new Thread(() -> {
                try {
                    peer.serve(listener);
                } catch (Exception failure) {
                    peerFailure.set(failure);
                }
            }, "msc-test-peer");
            thread.setDaemon(true);
            thread.start();
            try (PacketChannel channel = PacketChannel.open("127.0.0.1", listener.getLocalPort(), 3000)) {
                client.run(channel);
            }
            thread.join(5000);
            if (thread.isAlive()) {
                fail("对面线程没结束，脚本大概卡在读写上");
            }
            Exception failure = peerFailure.get();
            if (failure != null) {
                throw failure;
            }
        }
    }

    // ------------------------------------------------------------------ 对面用的裸字节工具

    /** 帧内容 = varint(解压后长度) + (0 就是原样 / 否则 zlib)；返回解压后的「包号 + 载荷」。 */
    private static byte[] unwrapCompressed(byte[] frame) throws IOException {
        PacketBuffer payload = PacketBuffer.wrap(frame);
        int uncompressed = payload.readVarInt();
        byte[] rest = payload.readBytes(payload.readableBytes());
        return uncompressed == 0 ? rest : inflate(rest, uncompressed);
    }

    private static byte[] frame(byte[] payload) {
        PacketBuffer length = new PacketBuffer(8);
        length.writeVarInt(payload.length);
        byte[] head = length.toArray();
        byte[] wire = new byte[head.length + payload.length];
        System.arraycopy(head, 0, wire, 0, head.length);
        System.arraycopy(payload, 0, wire, head.length, payload.length);
        return wire;
    }

    private static int readVarInt(InputStream in) throws IOException {
        int value = 0;
        for (int seen = 0; seen < 5; seen++) {
            int current = in.read();
            if (current < 0) {
                throw new IOException("对面读到 EOF");
            }
            value |= (current & 0x7F) << (seen * 7);
            if ((current & 0x80) == 0) {
                return value;
            }
        }
        throw new IOException("对面的 varint 超过 5 字节");
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        byte[] value = new byte[length];
        int filled = 0;
        while (filled < length) {
            int read = in.read(value, filled, length - filled);
            if (read < 0) {
                throw new IOException("对面只读到 " + filled + "/" + length);
            }
            filled += read;
        }
        return value;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        byte[] window = new byte[4096];
        for (; ; ) {
            int read = in.read(window);
            if (read < 0) {
                return sink.toByteArray();
            }
            sink.write(window, 0, read);
        }
    }

    private static byte[] deflate(byte[] raw) {
        Deflater deflater = new Deflater();
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream sink = new ByteArrayOutputStream(raw.length);
            byte[] window = new byte[4096];
            while (!deflater.finished()) {
                sink.write(window, 0, deflater.deflate(window));
            }
            return sink.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflate(byte[] compressed, int expectedLength) throws IOException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            byte[] restored = new byte[expectedLength];
            int filled = 0;
            while (filled < expectedLength) {
                int produced = inflater.inflate(restored, filled, expectedLength - filled);
                if (produced == 0) {
                    throw new IOException("对面的 zlib 数据不够");
                }
                filled += produced;
            }
            return restored;
        } catch (DataFormatException failure) {
            throw new IOException(failure.getMessage(), failure);
        } finally {
            inflater.end();
        }
    }
}
