/**
 * 资源探针：把一张 PNG 的真实版面打出来（尺寸、不透明包围盒、ASCII 概览、按行的不透明跨度），
 * 用来决定取样区域，不靠记忆猜原版贴图长什么样。
 *
 * 用法：java tools/AssetProbe.java C:/path/to/minecraft.png
 */
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public class AssetProbe {
    public static void main(String[] args) throws Exception {
        BufferedImage img = ImageIO.read(new File(args[0]));
        int w = img.getWidth();
        int h = img.getHeight();
        System.out.println("文件 = " + args[0]);
        System.out.println("尺寸 = " + w + "x" + h + " 类型 = " + img.getType());

        int minX = w, minY = h, maxX = -1, maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((img.getRGB(x, y) >>> 24) == 0) {
                    continue;
                }
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
            }
        }
        System.out.println("不透明包围盒 = [" + minX + "," + minY + " -> " + maxX + "," + maxY + "]"
                + " 宽=" + (maxX - minX + 1) + " 高=" + (maxY - minY + 1));

        System.out.println("横向条带（连续有内容的 y 区间 + 该区间内 x 包围盒）：");
        int bandStart = -1;
        for (int y = 0; y <= h; y++) {
            boolean filled = false;
            if (y < h) {
                for (int x = 0; x < w; x++) {
                    if ((img.getRGB(x, y) >>> 24) != 0) {
                        filled = true;
                        break;
                    }
                }
            }
            if (filled && bandStart < 0) {
                bandStart = y;
            } else if (!filled && bandStart >= 0) {
                int first = w;
                int last = -1;
                for (int x = 0; x < w; x++) {
                    for (int yy = bandStart; yy < y; yy++) {
                        if ((img.getRGB(x, yy) >>> 24) != 0) {
                            first = Math.min(first, x);
                            last = Math.max(last, x);
                            break;
                        }
                    }
                }
                System.out.println("  y=" + pad(bandStart, 3) + ".." + pad(y - 1, 3)
                        + " 高=" + pad(y - bandStart, 3)
                        + " x=" + pad(first, 3) + ".." + pad(last, 3)
                        + " 宽=" + pad(last - first + 1, 3));
                bandStart = -1;
            }
        }

        System.out.println("逐行不透明跨度（y: 首个/末个不透明像素 x，计数）：");
        for (int y = 0; y < h; y++) {
            int first = -1, last = -1, count = 0;
            for (int x = 0; x < w; x++) {
                if ((img.getRGB(x, y) >>> 24) != 0) {
                    if (first < 0) {
                        first = x;
                    }
                    last = x;
                    count++;
                }
            }
            if (count > 0) {
                System.out.println("  y=" + pad(y, 3) + " x=" + pad(first, 3) + ".." + pad(last, 3)
                        + " 不透明=" + pad(count, 4));
            }
        }

        System.out.println("ASCII 概览（每格 4x4 像素，# 表示超过一半不透明）：");
        for (int y = 0; y < h; y += 4) {
            StringBuilder line = new StringBuilder();
            for (int x = 0; x < w; x += 4) {
                int solid = 0;
                for (int dy = 0; dy < 4 && y + dy < h; dy++) {
                    for (int dx = 0; dx < 4 && x + dx < w; dx++) {
                        if ((img.getRGB(x + dx, y + dy) >>> 24) > 128) {
                            solid++;
                        }
                    }
                }
                line.append(solid > 8 ? '#' : solid > 0 ? '.' : ' ');
            }
            System.out.println("  " + line);
        }
    }

    private static String pad(int value, int width) {
        String text = Integer.toString(value);
        return " ".repeat(Math.max(0, width - text.length())) + text;
    }
}
