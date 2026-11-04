import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Content bounds of the title logos: canvas size vs the box that actually has ink (alpha > 0).
 * The high-res files are cropped differently than the old 1.12 atlas, so the draw code needs the
 * real aspect ratio of the ink, not of the canvas. Read-only, English output.
 */
public final class LogoBounds {
    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0]
                : "src/main/resources/msc/textures/gui/title");
        for (String name : new String[] {"minecraft.png", "edition.png", "mojang.png"}) {
            report(new File(dir, name));
        }
    }

    private static void report(File file) throws Exception {
        if (!file.isFile()) {
            System.out.println(name(file) + " MISSING");
            return;
        }
        BufferedImage image = ImageIO.read(file);
        if (image == null) {
            System.out.println(name(file) + " no reader (" + file.length() + "B)");
            return;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        int minX = width;
        int minY = height;
        int maxX = -1;
        int maxY = -1;
        int ink = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if ((image.getRGB(x, y) >>> 24) == 0) {
                    continue;
                }
                ink++;
                if (x < minX) {
                    minX = x;
                }
                if (x > maxX) {
                    maxX = x;
                }
                if (y < minY) {
                    minY = y;
                }
                if (y > maxY) {
                    maxY = y;
                }
            }
        }
        if (maxX < 0) {
            System.out.println(name(file) + " " + width + "x" + height + " fully transparent");
            return;
        }
        int inkWidth = maxX - minX + 1;
        int inkHeight = maxY - minY + 1;
        System.out.println(name(file) + " " + file.length() + "B canvas " + width + "x" + height
                + " ink x=" + minX + ".." + maxX + " y=" + minY + ".." + maxY
                + " -> " + inkWidth + "x" + inkHeight
                + " aspect=" + String.format("%.3f", (double) inkWidth / inkHeight)
                + " coverage=" + String.format("%.1f%%", 100.0 * ink / (width * height)));
    }

    private static String name(File file) {
        return file.getName();
    }
}
