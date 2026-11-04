package dev.msc.protocol.packet;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/**
 * 线上字节缓冲：写侧可增长，读侧一个游标。全部大端，整数按 MC 的 VarInt/VarLong 规则走。
 *
 * 只列协议实际用到的类型（bool / u8 / u16 / u32 / u64 / var* / string / uuid / 裸字节），
 * 不做通用 ByteBuf 的替身 —— 加字段时这里跟着加一个读写对，别的地方不会因此膨胀。
 */
public final class PacketBuffer {
    /** VarInt 最多 5 字节（32 位），第 6 个续位就是坏包，宁可当场炸。 */
    private static final int MAX_VARINT_BYTES = 5;
    private static final int MAX_VARLONG_BYTES = 10;

    private byte[] data;
    private int writer;
    private int reader;

    public PacketBuffer() {
        this(256);
    }

    public PacketBuffer(int capacity) {
        this.data = new byte[Math.max(1, capacity)];
    }

    /** 现成的字节当读缓冲用，游标从头开始。 */
    public static PacketBuffer wrap(byte[] payload) {
        PacketBuffer buffer = new PacketBuffer(payload.length);
        buffer.data = payload;
        buffer.writer = payload.length;
        return buffer;
    }

    // ------------------------------------------------------------------ 写

    public void writeBoolean(boolean value) {
        writeByte(value ? 1 : 0);
    }

    public void writeByte(int value) {
        ensure(1);
        data[writer++] = (byte) value;
    }

    public void writeShort(int value) {
        ensure(2);
        data[writer++] = (byte) (value >> 8);
        data[writer++] = (byte) value;
    }

    public void writeInt(int value) {
        ensure(4);
        data[writer++] = (byte) (value >> 24);
        data[writer++] = (byte) (value >> 16);
        data[writer++] = (byte) (value >> 8);
        data[writer++] = (byte) value;
    }

    public void writeLong(long value) {
        ensure(8);
        for (int shift = 56; shift >= 0; shift -= 8) {
            data[writer++] = (byte) (value >> shift);
        }
    }

    /** 坐标与视角是 float/double，位型照 IEEE 754 大端摆 —— 传送包一次要读三个 double 两个 float。 */
    public void writeFloat(float value) {
        writeInt(Float.floatToRawIntBits(value));
    }

    public void writeDouble(double value) {
        writeLong(Double.doubleToRawLongBits(value));
    }

    /**
     * VarInt：每字节 7 位有效、高位是续位，按无符号右移切 32 位整数的位。
     * 负数因此是 5 字节（补码的高位全 1），不是特例。
     */
    public void writeVarInt(int value) {
        for (int seen = 0; seen < MAX_VARINT_BYTES; seen++) {
            int chunk = value & 0x7F;
            value >>>= 7;
            if (value == 0) {
                writeByte(chunk);
                return;
            }
            writeByte(chunk | 0x80);
        }
        throw new IllegalStateException("VarInt 超过 " + MAX_VARINT_BYTES + " 字节");
    }

    public void writeVarLong(long value) {
        for (int seen = 0; seen < MAX_VARLONG_BYTES; seen++) {
            long chunk = value & 0x7FL;
            value >>>= 7;
            if (value == 0) {
                writeByte((int) chunk);
                return;
            }
            writeByte((int) (chunk | 0x80));
        }
        throw new IllegalStateException("VarLong 超过 " + MAX_VARLONG_BYTES + " 字节");
    }

    /** 字符串：varint 前缀是 **UTF-8 字节数**，后面紧跟那些字节（服务端自己就是这么写的）。 */
    public void writeString(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(bytes.length);
        writeBytes(bytes);
    }

    public void writeUuid(UUID value) {
        writeLong(value.getMostSignificantBits());
        writeLong(value.getLeastSignificantBits());
    }

    public void writeBytes(byte[] value) {
        writeBytes(value, 0, value.length);
    }

    public void writeBytes(byte[] value, int offset, int length) {
        ensure(length);
        System.arraycopy(value, offset, data, writer, length);
        writer += length;
    }

    // ------------------------------------------------------------------ 读

    public int readableBytes() {
        return writer - reader;
    }

    public boolean readBoolean() {
        return readByte() != 0;
    }

    public int readUnsignedByte() {
        return readByte() & 0xFF;
    }

    public byte readByte() {
        require(1);
        return data[reader++];
    }

    public int readUnsignedShort() {
        require(2);
        int value = ((data[reader] & 0xFF) << 8) | (data[reader + 1] & 0xFF);
        reader += 2;
        return value;
    }

    public short readShort() {
        return (short) readUnsignedShort();
    }

    public int readInt() {
        require(4);
        int value = ((data[reader] & 0xFF) << 24) | ((data[reader + 1] & 0xFF) << 16)
                | ((data[reader + 2] & 0xFF) << 8) | (data[reader + 3] & 0xFF);
        reader += 4;
        return value;
    }

    public long readLong() {
        require(8);
        long value = 0;
        for (int index = 0; index < 8; index++) {
            value = (value << 8) | (data[reader + index] & 0xFFL);
        }
        reader += 8;
        return value;
    }

    public float readFloat() {
        return Float.intBitsToFloat(readInt());
    }

    public double readDouble() {
        return Double.longBitsToDouble(readLong());
    }

    public int readVarInt() {
        int value = 0;
        for (int seen = 0; seen < MAX_VARINT_BYTES; seen++) {
            int current = readUnsignedByte();
            value |= (current & 0x7F) << (seen * 7);
            if ((current & 0x80) == 0) {
                return value;
            }
        }
        throw new IllegalStateException("VarInt 超过 " + MAX_VARINT_BYTES + " 字节");
    }

    public long readVarLong() {
        long value = 0;
        for (int seen = 0; seen < MAX_VARLONG_BYTES; seen++) {
            long current = readUnsignedByte();
            value |= (current & 0x7FL) << (seen * 7);
            if ((current & 0x80) == 0) {
                return value;
            }
        }
        throw new IllegalStateException("VarLong 超过 " + MAX_VARLONG_BYTES + " 字节");
    }

    public String readString() {
        int length = readVarInt();
        return new String(readBytes(length), StandardCharsets.UTF_8);
    }

    public UUID readUuid() {
        return new UUID(readLong(), readLong());
    }

    public byte[] readBytes(int length) {
        if (length < 0) {
            throw new IllegalStateException("包说要以负数当长度: " + length);
        }
        require(length);
        byte[] value = Arrays.copyOfRange(data, reader, reader + length);
        reader += length;
        return value;
    }

    /** 已经写出来的那一段，正好是要发出去的帧内容。 */
    public byte[] toArray() {
        return Arrays.copyOfRange(data, 0, writer);
    }

    /** 调试用：读游标之后的剩余字节，hex 展开。 */
    public String remainingHex(int maxBytes) {
        byte[] rest = Arrays.copyOfRange(data, reader, Math.min(writer, reader + maxBytes));
        StringBuilder text = new StringBuilder();
        for (byte value : rest) {
            text.append(String.format("%02x", value));
        }
        if (readableBytes() > maxBytes) {
            text.append("…(共 ").append(readableBytes()).append(" 字节)");
        }
        return text.toString();
    }

    private void ensure(int extra) {
        if (writer + extra <= data.length) {
            return;
        }
        int capacity = data.length;
        while (writer + extra > capacity) {
            capacity *= 2;
        }
        data = Arrays.copyOf(data, capacity);
    }

    private void require(int needed) {
        if (needed > readableBytes()) {
            throw new IllegalStateException("包不够长：还要 " + needed + " 字节，只剩 " + readableBytes());
        }
    }
}
