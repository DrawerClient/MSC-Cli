import java.nio.ByteBuffer;
import java.nio.ShortBuffer;

import org.lwjgl.stb.STBVorbis;
import org.lwjgl.stb.STBVorbisInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * 只读探测：确认 stb_vorbis 在 LWJGL 3.4.3 里的调用形状（open_memory 的第二参是 error 不是 channels），
 * 以及 get_samples_short_interleaved 返回的到底是「帧数」还是「short 个数」——
 * 这个搞反了声音会变调，所以先量一次再写进 Vorbis.java。
 *
 * java -cp <lwjgl.jar;lwjgl-stb.jar;lwjgl-stb-natives-windows.jar> tools/VorbisProbe.java <a.ogg>
 */
public class VorbisProbe {
    public static void main(String[] args) throws Exception {
        byte[] ogg = java.nio.file.Files.readAllBytes(java.nio.file.Path.of(args[0]));
        ByteBuffer data = MemoryUtil.memAlloc(ogg.length);
        data.put(ogg);
        data.flip();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var error = stack.mallocInt(1);
            long handle = STBVorbis.stb_vorbis_open_memory(data, error, null);
            if (handle == 0L) {
                System.out.println("open failed, error=" + error.get(0));
                return;
            }
            STBVorbisInfo info = STBVorbisInfo.malloc(stack);
            STBVorbis.stb_vorbis_get_info(handle, info);
            int channels = info.channels();
            System.out.println("channels=" + channels + " rate=" + info.sample_rate() + " error=" + error.get(0));

            ShortBuffer shorts = MemoryUtil.memAllocShort(16384);
            int returned = STBVorbis.stb_vorbis_get_samples_short_interleaved(handle, channels, shorts);
            System.out.println("capacityShorts=16384 returned=" + returned
                    + " | 按帧数解释写满 " + (returned * channels) + " shorts"
                    + " | 按 short 个数解释写满 " + returned + " shorts");
            int peak = 0;
            for (int index = 0; index < Math.min(128, returned * channels); index++) {
                peak = Math.max(peak, Math.abs(shorts.get(index)));
            }
            System.out.println("first peak=" + peak);
            MemoryUtil.memFree(shorts);
            STBVorbis.stb_vorbis_close(handle);
        }
        MemoryUtil.memFree(data);
    }
}
