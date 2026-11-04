package dev.msc.sound;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Ogg Vorbis 解码，用 LWJGL 自带的 stb_vorbis，不另引第三方库。
 *
 * 两种用法共用一套：按钮声那种几十 KB 的整段解完；背景音乐一首就 10MB，
 * 全解出来是几十 MB 的 PCM，所以边解边往声卡写，一次只占一块小缓冲。
 */
public final class Vorbis implements AutoCloseable {
    /** 一次取的样点数（所有声道合计）：44.1k 立体声下约 0.19 秒，够细也够省。 */
    private static final int CHUNK_SHORTS = 16384;

    /** {@link #decodeInto} 的输出缓冲至少要这么大，调用方照这个数分配。 */
    public static int outputCapacityBytes() {
        return CHUNK_SHORTS * 2;
    }

    private final long handle;
    private final ByteBuffer compressed;
    private final ShortBuffer shorts;
    private final int channels;
    private final int sampleRate;

    private Vorbis(long handle, ByteBuffer compressed, int channels, int sampleRate) {
        this.handle = handle;
        this.compressed = compressed;
        this.channels = channels;
        this.sampleRate = sampleRate;
        this.shorts = MemoryUtil.memAllocShort(CHUNK_SHORTS);
    }

    /** 解不开就带话说清（格式不对 / 流坏了），调用方原样报给界面，不静默当没这个文件。 */
    public static Vorbis open(byte[] ogg) {
        ByteBuffer buffer = MemoryUtil.memAlloc(ogg.length);
        try {
            buffer.put(ogg);
            buffer.flip();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var error = stack.mallocInt(1);
                // LWJGL 3.4.3 的签名是 (data, error, alloc)：声道与采样率不在这儿出，得再问一次 get_info
                long handle = STBVorbis.stb_vorbis_open_memory(buffer, error, null);
                if (handle == 0L) {
                    throw new SoundFormatException("解不开，stb_vorbis 报 " + reason(error.get(0)));
                }
                STBVorbisInfo info = STBVorbisInfo.malloc(stack);
                STBVorbis.stb_vorbis_get_info(handle, info);
                int channels = info.channels();
                int sampleRate = info.sample_rate();
                // stb 解码期间一直引用这块内存，所以所有权交给这个对象，close 时才还
                Vorbis stream = new Vorbis(handle, buffer, channels, sampleRate);
                buffer = null;
                return stream;
            }
        } finally {
            if (buffer != null) {
                MemoryUtil.memFree(buffer);
            }
        }
    }

    /** 错误码直接印出来没人看得懂，换成 stb 自己的名字。 */
    private static String reason(int code) {
        return switch (code) {
            case STBVorbis.VORBIS_invalid_first_page -> "invalid_first_page（不是 Ogg 流）";
            case STBVorbis.VORBIS_invalid_setup -> "invalid_setup（头里的编码表读不出）";
            case STBVorbis.VORBIS_invalid_stream -> "invalid_stream（流本身坏了）";
            case STBVorbis.VORBIS_outofmem -> "outofmem";
            case STBVorbis.VORBIS_too_many_channels -> "too_many_channels";
            case STBVorbis.VORBIS_feature_not_supported -> "feature_not_supported";
            case STBVorbis.VORBIS_unexpected_eof -> "unexpected_eof（文件截断）";
            case STBVorbis.VORBIS_cant_find_last_page -> "cant_find_last_page";
            default -> "错误码 " + code;
        };
    }

    public int channels() {
        return channels;
    }

    public int sampleRate() {
        return sampleRate;
    }

    /**
     * 解一段并按音量写成小端 PCM 字节，返回字节数；0 表示这首放完了。
     * 音量每段现读，滑条拖完下一段就是新响度，不用重开。
     */
    public int decodeInto(ByteBuffer out, double gain) {
        shorts.clear();
        // 实测（tools/VorbisProbe）这个返回值是「帧数」不是 short 个数：16384 槽位、双声道时它给 8192
        int frames = STBVorbis.stb_vorbis_get_samples_short_interleaved(handle, channels, shorts);
        if (frames <= 0) {
            return 0;
        }
        int samples = Math.min(frames * channels, shorts.limit());
        out.clear();
        for (int index = 0; index < samples; index++) {
            double scaled = shorts.get(index) * gain;
            out.putShort((short) Math.max(-32768, Math.min(32767, Math.round(scaled))));
        }
        out.flip();
        return samples * 2;
    }

    /** 整段解成 PCM，给短音效用：一次解完，之后每次点击只重放这一份。 */
    public byte[] decodeAll(double gain) {
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        ByteBuffer chunk = MemoryUtil.memAlloc(CHUNK_SHORTS * 2);
        chunk.order(ByteOrder.LITTLE_ENDIAN);
        try {
            int written;
            while ((written = decodeInto(chunk, gain)) > 0) {
                byte[] bytes = new byte[written];
                chunk.get(bytes);
                pcm.write(bytes, 0, written);
            }
        } finally {
            MemoryUtil.memFree(chunk);
        }
        return pcm.toByteArray();
    }

    @Override
    public void close() {
        STBVorbis.stb_vorbis_close(handle);
        MemoryUtil.memFree(shorts);
        MemoryUtil.memFree(compressed);
    }
}
