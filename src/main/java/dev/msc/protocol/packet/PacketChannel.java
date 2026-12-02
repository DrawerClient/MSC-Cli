package dev.msc.protocol.packet;

import dev.msc.protocol.crypto.LoginCrypto;

import javax.crypto.Cipher;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * 一条包帧通道：{@code varint 帧长 + (varint 包号 + 载荷)}；开了压缩，帧长里面再套一层
 * {@code varint 解压后长度 + zlib 数据}；装了加密，帧长往后整段过 AES。
 *
 * 压缩阈值是服务端在 login 阶段用 set_compression 给的，不是客户端说了算 —— 所以默认关，
 * 读到那个包才 enableCompression()。Paper 默认阈值 256，不实现这一层，登录之后的包就只能
 * 当一坨随机字节读。
 *
 * 加密同一理：{@link #enableEncryption(byte[])} 只在客户端把 {@code minecraft:key} 发出去之后调用，
 * 谁先谁后错一帧，服务端读到的是随机字节，直接断连。装好以后**帧长 varint 也在密文里**，
 * 这是原版的摆法（{@code AesCipher} 包的是 socket 那两条流，不是包体），
 * 所以读帧长的那几口也得逐字节解密。
 */
public final class PacketChannel implements AutoCloseable {
    /** 单个帧的上限：超过就当坏包，免得一个错读把堆吃光。 */
    private static final int MAX_FRAME_BYTES = 4 * 1024 * 1024;

    /** 收到的一个包：包号 + 已经停在包号之后的载荷缓冲。 */
    public record Received(int id, PacketBuffer body) {
    }

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private final String label;
    /** -1 = 没开压缩；否则就是服务端给的阈值。 */
    private int compressionThreshold = -1;
    private String lastFrameHex = "";
    /** 装加密之后最近一帧解密出来的原文（不含帧长那串 varint），只为把日志说清。 */
    private String lastPlainFrameHex = "";
    private String secretHex = "";
    /** 两条各自有状态的流加密器：CFB8 的反馈寄存器一边一份，共用一把会把两边都搅乱。 */
    private Cipher sendCipher;
    private Cipher recvCipher;
    /** 当前帧已经从流里吃掉的字节数：超时发生在这里面 = 半帧，下一口读到的是残包。 */
    private int frameBytesRead;

    private PacketChannel(Socket socket, String label) throws IOException {
        this.socket = socket;
        this.label = label;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    public static PacketChannel open(String host, int port, int connectTimeoutMs) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), connectTimeoutMs);
            socket.setSoTimeout(connectTimeoutMs);
        } catch (IOException | RuntimeException failure) {
            socket.close();
            throw failure;
        }
        return new PacketChannel(socket, host + ":" + port);
    }

    public String label() {
        return label;
    }

    /**
     * 本端端口。服务端记的是「对端地址」，也就是这里的本端端口 —— 拿它才能在十几个在线玩家里
     * 认出「这条连接是本程序开的」，而不是同名别人的连接。
     */
    public int localPort() {
        return socket.getLocalPort();
    }

    /**
     * 一次读最多等多久。开了它，{@link #receive()} 在没包时抛
     * {@link java.net.SocketTimeoutException} 而不是一直卡住 ——
     * play 状态要「等一下没消息就去做别的事」（发心跳回包、发聊天），不能把线程钉死在读上。
     */
    public void setReadTimeout(int millis) throws IOException {
        socket.setSoTimeout(millis);
    }

    public int compressionThreshold() {
        return compressionThreshold;
    }

    public void enableCompression(int threshold) {
        this.compressionThreshold = threshold;
    }

    /**
     * 装上 AES/CFB8：{@code secret} 既是密钥也是 IV，与原版 {@code Crypt.createCipher} 同一份摆法。
     * 调用时机只有一个 —— {@code minecraft:key} 已经发出去、还没读任何后续包。
     */
    public void enableEncryption(byte[] secret) throws IOException {
        this.sendCipher = LoginCrypto.encryptor(secret);
        this.recvCipher = LoginCrypto.decryptor(secret);
        this.secretHex = LoginCrypto.hex(secret);
    }

    /** 通道现在是不是密文。界面那一行「加密 = AES/CFB8 已装」读的就是它。 */
    public boolean encrypted() {
        return sendCipher != null;
    }

    /** 装上的那把共享密钥（hex），只为让日志能和客户端发出去的那一份对上号。 */
    public String secretHex() {
        return secretHex;
    }

    /** 最近一帧解密后的原文（包号 varint 起头）。没装加密就是空串。 */
    public String lastPlainFrameHex() {
        return lastPlainFrameHex;
    }

    /** 发一个包：body 是包号之后的载荷，包号与帧长在这里补齐。 */
    public void send(int packetId, PacketBuffer body) throws IOException {
        byte[] payload = framePayload(packetId, body);
        PacketBuffer frame = new PacketBuffer(payload.length + 16);
        if (compressionThreshold >= 0 && payload.length >= compressionThreshold) {
            byte[] deflated = deflate(payload);
            frame.writeVarInt(varintSize(payload.length) + deflated.length);
            frame.writeVarInt(payload.length);
            frame.writeBytes(deflated);
        } else if (compressionThreshold >= 0) {
            // 开了压缩但没过阈值：解压后长度写 0，后面直接跟未压缩的包，这是原版的约定
            frame.writeVarInt(1 + payload.length);
            frame.writeVarInt(0);
            frame.writeBytes(payload);
        } else {
            frame.writeVarInt(payload.length);
            frame.writeBytes(payload);
        }
        out.write(encryptIfNeeded(frame.toArray()));
        out.flush();
    }

    /** 读一个包；对面把连接关掉时是 null，读坏是 IOException。 */
    public Received receive() throws IOException {
        frameBytesRead = 0;
        int length;
        try {
            length = readVarIntFromStream();
        } catch (EOFException eof) {
            return null;
        }
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw new IOException(label + " 帧长 " + length + " 不在 0.." + MAX_FRAME_BYTES + " 里");
        }
        byte[] raw = readExactly(length);
        frameBytesRead = 0;
        PacketBuffer frameHead = new PacketBuffer(8);
        frameHead.writeVarInt(length);
        lastFrameHex = frameHead.remainingHex(8) + " + " + PacketBuffer.wrap(raw).remainingHex(96);
        byte[] plain = decryptIfNeeded(raw);
        lastPlainFrameHex = encrypted() ? PacketBuffer.wrap(plain).remainingHex(96) : "";
        PacketBuffer payload = PacketBuffer.wrap(plain);
        if (compressionThreshold >= 0) {
            int uncompressed = payload.readVarInt();
            byte[] rest = payload.readBytes(payload.readableBytes());
            payload = PacketBuffer.wrap(uncompressed == 0 ? rest : inflate(rest, uncompressed));
        }
        return new Received(payload.readVarInt(), payload);
    }

    /**
     * 是不是卡在半个帧里：{@code SocketTimeoutException} 落在帧中间时，流已经对齐不上了，
     * 调用方必须换连接，不能继续读 —— 下一口读到的是残包的中间。
     */
    public boolean midFrame() {
        return frameBytesRead > 0;
    }

    /** 半帧里已经吃掉几个字节，只为把日志说清楚。 */
    public int frameBytesInProgress() {
        return frameBytesRead;
    }

    /** 最近一帧的原始字节（帧长 varint + 载荷），解析对不对只有看它才知道。 */
    public String lastFrameHex() {
        return lastFrameHex;
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // 已经读到 EOF 或对面先断了，关不干净不算错误
        }
    }

    private static byte[] framePayload(int packetId, PacketBuffer body) {
        byte[] content = body.toArray();
        PacketBuffer payload = new PacketBuffer(content.length + 8);
        payload.writeVarInt(packetId);
        payload.writeBytes(content);
        return payload.toArray();
    }

    private int readVarIntFromStream() throws IOException {
        int value = 0;
        for (int seen = 0; seen < 5; seen++) {
            int current = in.read();
            if (current < 0) {
                throw new EOFException(label + " 在读帧长时连接结束");
            }
            frameBytesRead++;
            current = decryptByte(current);
            value |= (current & 0x7F) << (seen * 7);
            if ((current & 0x80) == 0) {
                return value;
            }
        }
        throw new IOException(label + " 帧长 VarInt 超过 5 字节");
    }

    private byte[] readExactly(int length) throws IOException {
        byte[] frame = new byte[length];
        int filled = 0;
        while (filled < length) {
            int read = in.read(frame, filled, length - filled);
            if (read < 0) {
                throw new EOFException(label + " 帧只读到 " + filled + "/" + length + " 字节");
            }
            filled += read;
            frameBytesRead += read;
        }
        return frame;
    }

    /** 没装加密就原样出去；装了就把整帧（含帧长 varint）过一遍 CFB8，长度不变。 */
    private byte[] encryptIfNeeded(byte[] frame) {
        return sendCipher == null ? frame : sendCipher.update(frame);
    }

    /** 密文进、明文出；CFB8 逐字节自同步，所以 update 出来的长度和吃进去的一样。 */
    private byte[] decryptIfNeeded(byte[] frame) {
        return recvCipher == null ? frame : recvCipher.update(frame);
    }

    /**
     * 帧长那几字节也得解密。CFB8 一次喂一字节和一次喂一串出的是同一条密钥流，
     * 所以这里逐字节走解密器不会把后面的流搞乱。
     */
    private int decryptByte(int raw) {
        if (recvCipher == null) {
            return raw;
        }
        return recvCipher.update(new byte[] {(byte) raw})[0] & 0xFF;
    }

    private static byte[] deflate(byte[] raw) {
        Deflater deflater = new Deflater();
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream sink = new ByteArrayOutputStream(raw.length);
            byte[] window = new byte[8192];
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
                    throw new IOException("zlib 数据不够：解出 " + filled + " 字节，包说该有 " + expectedLength);
                }
                filled += produced;
            }
            return restored;
        } catch (DataFormatException failure) {
            throw new IOException("zlib 数据坏了: " + failure.getMessage(), failure);
        } finally {
            inflater.end();
        }
    }

    private static int varintSize(int value) {
        PacketBuffer probe = new PacketBuffer(8);
        probe.writeVarInt(value);
        return probe.toArray().length;
    }
}
