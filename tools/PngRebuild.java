// 把「deflate 流本身是好的、只是块 CRC 写错或尾部被截」的 PNG 重写成干净文件。
// 做法：自己走块 → 拼 IDAT → 解压（允许尾部缺，只要够一帧）→ 逐行反滤波 → BufferedImage → ImageIO 重新编码。
// 跑法：java tools/PngRebuild.java <输入.png> <输出.png>
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.Inflater;
import javax.imageio.ImageIO;

public class PngRebuild {
    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        byte[] all = Files.readAllBytes(input);
        int p = 8;
        int width = 0;
        int height = 0;
        int depth = -1;
        int color = -1;
        int interlace = -1;
        ByteArrayOutputStream idat = new ByteArrayOutputStream();
        while (p + 8 <= all.length) {
            int len = readInt(all, p);
            if (len < 0 || p + 12 + (long) len > all.length) {
                System.out.println("tail broken at " + p + " (chunk len " + len + " runs past EOF)");
                break;
            }
            String type = new String(all, p + 4, 4, "ASCII");
            if (type.equals("IHDR")) {
                width = readInt(all, p + 8);
                height = readInt(all, p + 12);
                depth = all[p + 16] & 0xFF;
                color = all[p + 17] & 0xFF;
                interlace = all[p + 20] & 0xFF;
            }
            if (type.equals("IDAT")) {
                byte[] body = new byte[len];
                System.arraycopy(all, p + 8, body, 0, len);
                idat.write(body);
            }
            p += 12 + (long) len;
        }
        if (interlace != 0) {
            throw new IllegalStateException("这个工具只处理非隔行图");
        }
        int channels = switch (color) {
            case 0 -> 1;
            case 2 -> 3;
            case 4 -> 2;
            case 6 -> 4;
            default -> throw new IllegalStateException("颜色类型 " + color + " 不支持（调色板图请另想办法）");
        };
        int bytesPerPixel = Math.max(1, channels * depth / 8);
        int rowBytes = width * bytesPerPixel;
        long need = (long) height * (1 + rowBytes);
        System.out.println("IHDR " + width + "x" + height + " depth=" + depth + " color=" + color
                + " | IDAT " + idat.size() + " bytes | raw rows need " + need);
        byte[] filtered = inflate(idat.toByteArray(), need);
        if (filtered.length < need) {
            throw new IllegalStateException("只解出 " + filtered.length + " 字节，像素行不全，救不回来");
        }
        byte[] decoded = unfilter(filtered, height, rowBytes, bytesPerPixel);
        BufferedImage image = new BufferedImage(width, height,
                channels == 4 || channels == 2 ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int at = y * rowBytes + x * bytesPerPixel;
                int argb = switch (channels) {
                    case 1 -> 0xFF000000 | (decoded[at] & 0xFF) * 0x00010101;
                    case 2 -> (decoded[at + 1] & 0xFF) << 24 | (decoded[at] & 0xFF) * 0x00010101;
                    case 3 -> 0xFF000000 | (decoded[at] & 0xFF) << 16 | (decoded[at + 1] & 0xFF) << 8
                            | (decoded[at + 2] & 0xFF);
                    default -> (decoded[at + 3] & 0xFF) << 24 | (decoded[at] & 0xFF) << 16
                            | (decoded[at + 1] & 0xFF) << 8 | (decoded[at + 2] & 0xFF);
                };
                image.setRGB(x, y, argb);
            }
        }
        Files.createDirectories(output.toAbsolutePath().getParent());
        if (!ImageIO.write(image, "png", output.toFile())) {
            throw new IllegalStateException("ImageIO 写不出去");
        }
        System.out.println("wrote " + output + " (" + Files.size(output) + " bytes)");
    }

    /** 滤波引用的是**已解码**的邻居字节，所以必须逐行解、留着上一行的结果。 */
    private static byte[] unfilter(byte[] filtered, int height, int rowBytes, int bpp) {
        byte[] out = new byte[height * rowBytes];
        for (int y = 0; y < height; y++) {
            int filter = filtered[y * (1 + rowBytes)] & 0xFF;
            int src = y * (1 + rowBytes) + 1;
            int dst = y * rowBytes;
            int prior = dst - rowBytes;
            for (int x = 0; x < rowBytes; x++) {
                int value = filtered[src + x] & 0xFF;
                int left = x >= bpp ? out[dst + x - bpp] & 0xFF : 0;
                int up = y > 0 ? out[prior + x] & 0xFF : 0;
                int upLeft = y > 0 && x >= bpp ? out[prior + x - bpp] & 0xFF : 0;
                int raw = switch (filter) {
                    case 0 -> value;
                    case 1 -> value + left;
                    case 2 -> value + up;
                    case 3 -> value + (left + up) / 2;
                    case 4 -> value + paeth(left, up, upLeft);
                    default -> throw new IllegalStateException("未知滤波 " + filter + " 在第 " + y + " 行");
                };
                out[dst + x] = (byte) raw;
            }
        }
        return out;
    }

    private static byte[] inflate(byte[] zlib, long need) {
        Inflater z = new Inflater();
        z.setInput(zlib);
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(need, 1 << 24));
        byte[] window = new byte[1 << 16];
        while (out.size() < need) {
            try {
                int n = z.inflate(window);
                if (n == 0) {
                    break;
                }
                out.write(window, 0, n);
            } catch (Exception broken) {
                System.out.println("inflate stopped at " + out.size() + " bytes: " + broken.getMessage());
                break;
            }
        }
        z.end();
        return out.toByteArray();
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a);
        int pb = Math.abs(p - b);
        int pc = Math.abs(p - c);
        return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
    }

    private static int readInt(byte[] b, int at) {
        return (b[at] & 0xFF) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | (b[at + 3] & 0xFF);
    }
}
