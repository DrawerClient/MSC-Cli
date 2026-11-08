package dev.msc.sound;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.UnsupportedAudioFileException;

/**
 * 解好的一段 PCM，配「按某个音量放一次」。
 *
 * 解出来的字节一直是原样，音量在写声卡那一刻才乘上去 —— 滑条拖完不用重新解码，
 * 下一次点击就是新响度。只有 16 位小端 PCM 能这么乘（我们的素材全是这一种）；
 * 换成别的编码就原样放，不硬猜字节布局把声音弄坏。
 */
public record SoundClip(String origin, AudioFormat format, byte[] pcm) {
    private static final int CHUNK_BYTES = 8192;

    public static SoundClip decode(SoundFiles.Item item) throws IOException {
        byte[] raw = item.bytes();
        if (isFsb(raw)) {
            throw new SoundFormatException("是 FMOD 音色库（FSB5），不是能直接播的容器；换成 .ogg/.wav 就响");
        }
        if (item.name().toLowerCase().endsWith(".ogg")) {
            try (Vorbis stream = Vorbis.open(raw)) {
                return new SoundClip(item.origin(),
                        new AudioFormat(stream.sampleRate(), 16, stream.channels(), true, false),
                        stream.decodeAll(1.0));
            }
        }
        if (item.name().toLowerCase().endsWith(".mp3")) {
            return decodeMp3(item.origin(), raw);
        }
        try (AudioInputStream in = AudioSystem.getAudioInputStream(new ByteArrayInputStream(raw))) {
            return new SoundClip(item.origin(), in.getFormat(), in.readAllBytes());
        } catch (UnsupportedAudioFileException unsupported) {
            throw new SoundFormatException("Java 音频不支持此格式: " + unsupported.getMessage());
        }
    }

    /** 放完才返回，所以调用方要么在音频线程上、要么丢给 {@link Sounds} 的单线程队列。 */
    public void play(double gain) {
        play(gain, () -> false, 0.0);
    }

    public void play(double gain, java.util.function.BooleanSupplier cancelled) {
        play(gain, cancelled, 0.0);
    }

    /** fadeSeconds 在首尾各做一段线性淡入淡出；白噪音循环用。 */
    public void play(double gain, java.util.function.BooleanSupplier cancelled, double fadeSeconds) {
        if (pcm.length == 0 || gain <= 0.0005) {
            return;
        }
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        if (!AudioSystem.isLineSupported(info)) {
            throw new SoundFormatException("声卡不支持 " + format);
        }
        SourceDataLine line = null;
        try {
            line = (SourceDataLine) AudioSystem.getLine(info);
            line.open(format);
            line.start();
            byte[] chunk = new byte[CHUNK_BYTES - CHUNK_BYTES % Math.max(1, format.getFrameSize())];
            double totalSeconds = pcm.length / (double) Math.max(1, format.getFrameSize())
                    / Math.max(1.0, format.getFrameRate());
            for (int offset = 0; offset < pcm.length; offset += chunk.length) {
                if (cancelled.getAsBoolean()) {
                    return;
                }
                int take = Math.min(chunk.length, pcm.length - offset);
                double at = offset / (double) Math.max(1, format.getFrameSize())
                        / Math.max(1.0, format.getFrameRate());
                double envelope = 1.0;
                if (fadeSeconds > 0.0) {
                    envelope = Math.min(1.0, Math.min(at / fadeSeconds,
                            (totalSeconds - at) / fadeSeconds));
                }
                int written = scale(pcm, offset, take, chunk, gain * envelope);
                line.write(chunk, 0, written);
            }
            line.drain();
        } catch (LineUnavailableException unavailable) {
            throw new SoundFormatException("声卡开不出线: " + unavailable.getMessage());
        } finally {
            if (line != null) {
                line.stop();
                line.close();
            }
        }
    }

    /** 返回实际写出的字节数；不能按样乘的格式就原样搬（此时音量不生效，调用方会看到说明）。 */
    private int scale(byte[] from, int offset, int take, byte[] to, double gain) {
        if (!gainable()) {
            System.arraycopy(from, offset, to, 0, take);
            return take;
        }
        for (int at = 0; at + 1 < take; at += 2) {
            short sample = (short) ((from[offset + at] & 0xFF) | ((from[offset + at + 1] & 0xFF) << 8));
            short scaled = (short) Math.max(-32768, Math.min(32767, Math.round(sample * gain)));
            to[at] = (byte) scaled;
            to[at + 1] = (byte) (scaled >> 8);
        }
        return take - take % 2;
    }

    private static SoundClip decodeMp3(String origin, byte[] raw) throws IOException {
        try {
            javazoom.jl.decoder.Bitstream bitstream = new javazoom.jl.decoder.Bitstream(
                    new ByteArrayInputStream(raw));
            javazoom.jl.decoder.Decoder decoder = new javazoom.jl.decoder.Decoder();
            java.io.ByteArrayOutputStream pcm = new java.io.ByteArrayOutputStream();
            javazoom.jl.decoder.Header header;
            int channels = 2;
            int sampleRate = 44100;
            while ((header = bitstream.readFrame()) != null) {
                javazoom.jl.decoder.SampleBuffer buffer =
                        (javazoom.jl.decoder.SampleBuffer) decoder.decodeFrame(header, bitstream);
                channels = decoder.getOutputChannels();
                sampleRate = decoder.getOutputFrequency();
                short[] samples = buffer.getBuffer();
                int length = buffer.getBufferLength();
                for (int i = 0; i < length; i++) {
                    short sample = samples[i];
                    pcm.write(sample & 0xFF);
                    pcm.write((sample >> 8) & 0xFF);
                }
                bitstream.closeFrame();
            }
            if (pcm.size() == 0) {
                throw new SoundFormatException("MP3 没有可解码的音频帧");
            }
            return new SoundClip(origin,
                    new AudioFormat(sampleRate, 16, channels, true, false), pcm.toByteArray());
        } catch (SoundFormatException format) {
            throw format;
        } catch (Exception failure) {
            throw new SoundFormatException("MP3 解码失败: " + failure.getMessage());
        }
    }

    public boolean gainable() {
        return format.getEncoding() == AudioFormat.Encoding.PCM_SIGNED
                && format.getSampleSizeInBits() == 16 && !format.isBigEndian();
    }

    /** FSB 的头就是这四个字节，先认出来再报错，比让 AudioSystem 抛一句含糊的「不支持」有用。 */
    private static boolean isFsb(byte[] raw) {
        return raw.length > 4 && raw[0] == 'F' && raw[1] == 'S' && raw[2] == 'B' && raw[3] == '5';
    }
}
