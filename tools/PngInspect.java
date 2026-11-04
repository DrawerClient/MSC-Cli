// 结构体检 + 尽可能救回像素：逐块走（带边界检查），自己算 CRC，然后把 IDAT 拼起来试解压。
// 解压跑完 = 像素其实是好的，只是 CRC 被人写错/尾部被截 → PngRepair 能直接重写成一个干净文件。
// 解压中途报 data error = 像素真烂，救不回来。
// 跑法：java tools/PngInspect.java <文件...>
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.Inflater;

public class PngInspect {
    public static void main(String[] args) throws Exception {
        for (String arg : args) {
            inspect(Path.of(arg));
        }
    }

    static void inspect(Path file) throws Exception {
        byte[] all = Files.readAllBytes(file);
        System.out.println("== " + file.getFileName() + "  " + all.length + " bytes");
        int p = 8;
        ByteArrayOutputStream idat = new ByteArrayOutputStream();
        int badCrc = 0;
        int width = 0;
        int height = 0;
        int colorType = -1;
        int bitDepth = -1;
        boolean sawIend = false;
        while (p + 8 <= all.length) {
            int len = readInt(all, p);
            if (len < 0 || p + 12 + (long) len > all.length) {
                System.out.println("   chunk at " + p + ": length " + len + " runs past EOF (only "
                        + (all.length - p - 8) + " bytes left) -> truncated tail");
                break;
            }
            String type = new String(all, p + 4, 4, "ASCII");
            byte[] body = new byte[len];
            System.arraycopy(all, p + 8, body, 0, len);
            int stored = readInt(all, p + 8 + len);
            CRC32 crc = new CRC32();
            crc.update(all, p + 4, len + 4);
            boolean ok = (int) crc.getValue() == stored;
            if (!ok) {
                badCrc++;
                System.out.println("   CRC wrong: " + type + " len=" + len + " stored="
                        + String.format("%08x", stored) + " computed=" + String.format("%08x", crc.getValue()));
            }
            if (type.equals("IHDR")) {
                width = readInt(body, 0);
                height = readInt(body, 4);
                bitDepth = body[8] & 0xFF;
                colorType = body[9] & 0xFF;
                System.out.println("   IHDR " + width + "x" + height + " depth=" + bitDepth
                        + " color=" + colorType + " interlace=" + (body[12] & 0xFF));
            }
            if (type.equals("IDAT")) {
                idat.write(body);
            }
            if (type.equals("IEND")) {
                sawIend = true;
                System.out.println("   IEND at " + p + " (file ends at " + all.length + ")");
            }
            p += 12 + (long) len;
        }
        System.out.println("   walked to " + p + " / " + all.length + ", badCrc=" + badCrc
                + ", IDAT bytes=" + idat.size() + ", IEND=" + sawIend);
        inflate(idat.toByteArray(), width, height, colorType, bitDepth);
    }

    static void inflate(byte[] raw, int width, int height, int colorType, int bitDepth) {
        Inflater z = new Inflater();
        z.setInput(raw);
        byte[] window = new byte[1 << 20];
        long total = 0;
        String verdict = "?";
        try {
            while (!z.finished()) {
                int n = z.inflate(window);
                if (n == 0) {
                    verdict = z.needsInput() ? "stream truncated (produced " + total + ")" : "stalled";
                    System.out.println("   inflate: " + verdict);
                    return;
                }
                total += n;
            }
            int channels = switch (colorType) {
                case 0 -> 1;
                case 2 -> 3;
                case 4 -> 2;
                case 6 -> 4;
                default -> -1;
            };
            long expected = channels < 0 ? -1 : height * (1L + (long) width * channels * bitDepth / 8);
            System.out.println("   inflate: OK, " + total + " bytes" + (expected > 0
                    ? " (raw rows need " + expected + ")" + (expected == total ? " <- 正好" : " <- 对不上") : ""));
        } catch (Exception broken) {
            System.out.println("   inflate: DATA ERROR after " + total + " bytes: " + broken.getMessage());
        } finally {
            z.end();
        }
    }

    static int readInt(byte[] b, int at) {
        return (b[at] & 0xFF) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | (b[at + 3] & 0xFF);
    }
}
