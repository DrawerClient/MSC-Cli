package dev.msc.protocol.packet;

import dev.msc.protocol.crypto.LoginCrypto;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 包帧格式对着**另一套实现**验：测试里的「对面」自己按规矩拼字节，不用 PacketChannel，
 * 所以过的不是「我的代码等于我的代码」，而是「我的代码等于线上格式」。
 *
 * <pre>
 * 未压缩：        varint(帧长) varint(包号) 载荷
 * 压缩且过阈值：  varint(帧长) varint(解压后长度) zlib(varint(包号) 载荷)
 * 压缩但没过阈值：varint(帧长) 0x00          varint(包号) 载荷
 * 装了加密：      以上整条（含帧长 varint）再过一遍 AES/CFB8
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

    /** 装了加密：帧长与帧体一起过 AES/CFB8，对面用自己建的解密器就该还原出「varint 帧长 + varint 包号 + 载荷」。 */
    @Test
    void sentFramesAreAesCfb8OverTheWholeStream() throws Exception {
        byte[] secret = new byte[16];
        new SecureRandom().nextBytes(secret);
        AtomicReference<byte[]> restored = new AtomicReference<>();
        withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                restored.set(aes(secret, Cipher.DECRYPT_MODE).doFinal(readAll(socket.getInputStream())));
            }
        }, channel -> {
            channel.enableEncryption(secret);
            assertTrue(channel.encrypted(), "enableEncryption 之后 encrypted() 还说不加密");
            assertEquals(LoginCrypto.hex(secret), channel.secretHex(), "日志里报的密钥不是装上的那把");
            PacketBuffer body = new PacketBuffer(16);
            body.writeString("hi");
            channel.send(0x02, body);
        });
        assertArrayEquals(new byte[] {0x04, 0x02, 0x02, 'h', 'i'}, restored.get());
    }

    /**
     * 对面发来加密帧，且帧长跨两个 varint 字节：帧长是逐字节解密的、帧体是整段解密的，
     * 两种喂法在同一条流上必须接得上（CFB8 自同步），否则进 play 后第一包就解歪。
     */
    @Test
    void readsEncryptedFramesFromThePeer() throws Exception {
        byte[] secret = new byte[16];
        new SecureRandom().nextBytes(secret);
        PacketBuffer content = new PacketBuffer(512);
        content.writeVarInt(0x33);
        content.writeBytes(new byte[200]);
        byte[] wire = aes(secret, Cipher.ENCRYPT_MODE).doFinal(frame(content.toArray()));

        withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                socket.getOutputStream().write(wire);
                socket.getOutputStream().flush();
            }
        }, channel -> {
            channel.enableEncryption(secret);
            PacketChannel.Received packet = channel.receive();
            assertNotNull(packet, "加密帧没读出来");
            assertEquals(0x33, packet.id());
            assertEquals(200, packet.body().readableBytes());
            assertTrue(channel.lastPlainFrameHex().startsWith("33"),
                    "解密后原文不是从包号起头：" + channel.lastPlainFrameHex());
        });
    }

    /** 加密与压缩叠在一起（登录握手后半程的真实状态）：先解密、再按帧内约定解 zlib。 */
    @Test
    void encryptionAndCompressionStack() throws Exception {
        byte[] secret = new byte[16];
        new SecureRandom().nextBytes(secret);
        byte[] text = "两层都上了还得读得回来".getBytes(StandardCharsets.UTF_8);
        PacketBuffer content = new PacketBuffer(128);
        content.writeVarInt(0x41);
        content.writeBytes(text);
        byte[] deflated = deflate(content.toArray());
        PacketBuffer plainFrame = new PacketBuffer(deflated.length + 16);
        plainFrame.writeVarInt(content.toArray().length);
        plainFrame.writeBytes(deflated);
        byte[] wire = aes(secret, Cipher.ENCRYPT_MODE).doFinal(frame(plainFrame.toArray()));

        AtomicReference<byte[]> restored = new AtomicReference<>();
        withPeer(listener -> {
            try (Socket socket = listener.accept()) {
                socket.setSoTimeout(3000);
                socket.getOutputStream().write(wire);
                socket.getOutputStream().flush();

                InputStream in = socket.getInputStream();
                Cipher decrypting = aes(secret, Cipher.DECRYPT_MODE);
                // 帧长逐字节解，帧体整段解 —— 对面故意按「客户端会怎么喂」的样子写，好把两边对齐
                ByteArrayOutputStream head = new ByteArrayOutputStream();
                int current;
                do {
                    current = decrypting.update(new byte[] {(byte) in.read()})[0] & 0xFF;
                    head.write(current);
                } while ((current & 0x80) != 0);
                restored.set(decrypting.doFinal(readFully(in, varInt(head.toByteArray()))));
            }
        }, channel -> {
            channel.enableCompression(4);
            channel.enableEncryption(secret);
            PacketChannel.Received packet = channel.receive();
            assertNotNull(packet);
            assertEquals(0x41, packet.id());
            assertArrayEquals(text, packet.body().readBytes(text.length));

            PacketBuffer answer = new PacketBuffer(64);
            answer.writeByte(0x7F);
            answer.writeBytes(new byte[40]);
            channel.send(0x42, answer);
        });
        // restored 是帧体（不含帧长 varint）：varint(解压后长度) + zlib(varint(包号) 载荷)
        PacketBuffer decoded = PacketBuffer.wrap(unwrapCompressed(restored.get()));
        assertEquals(0x42, decoded.readVarInt(), "对面解出来的包号不对");
        assertEquals(0x7F, decoded.readUnsignedByte(), "对面解出来的载荷不对");
        assertEquals(40, decoded.readableBytes(), "对面解出来的载荷长度不对");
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
        void serve(ServerSocket listener) throws Exception;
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

    /** 对面自己建的 AES/CFB8，变换串与「key 即 IV」的摆法照协议写，不复用 MSC 那份。 */
    private static Cipher aes(byte[] secret, int mode) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CFB8/NoPadding");
        cipher.init(mode, new SecretKeySpec(secret, "AES"), new IvParameterSpec(secret));
        return cipher;
    }

    private static int varInt(byte[] bytes) {
        return PacketBuffer.wrap(bytes).readVarInt();
    }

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
