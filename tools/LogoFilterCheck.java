import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * 只读诊断：把源 logo 的墨迹框用软件双三次缩到界面实际用的设备像素尺寸，
 * 再从离屏截图里裁出同一块，逐像素比。差得大 = GL 那边还是 NEAREST 在硬降采样。
 *
 * 用法：java tools/LogoFilterCheck.java <source.png> <dump.png> <dumpX> <dumpY> <dumpW> <dumpH> <outRef.png> <outGot.png>
 */
public class LogoFilterCheck {
    public static void main(String[] args) throws Exception {
        if (args.length < 8) {
            System.out.println("usage: LogoFilterCheck source.png dump.png x y w h outRef.png outGot.png");
            return;
        }
        BufferedImage source = ImageIO.read(new File(args[0]));
        BufferedImage dump = ImageIO.read(new File(args[1]));
        int x = Integer.parseInt(args[2]);
        int y = Integer.parseInt(args[3]);
        int w = Integer.parseInt(args[4]);
        int h = Integer.parseInt(args[5]);

        int[] ink = inkBounds(source);
        System.out.println("source " + source.getWidth() + "x" + source.getHeight()
                + " ink " + ink[2] + "x" + ink[3] + " at " + ink[0] + "," + ink[1]);

        BufferedImage cropped = source.getSubimage(ink[0], ink[1], ink[2], ink[3]);
        BufferedImage reference = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = reference.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
        g.drawImage(cropped, 0, 0, w, h, null);
        g.dispose();

        BufferedImage got = dump.getSubimage(x, y, w, h);
        // 截图是黑底上叠了半透明遮罩的 panorama，比对只看"有墨迹的地方差多少"
        long sum = 0;
        int worst = 0;
        int counted = 0;
        for (int row = 0; row < h; row++) {
            for (int column = 0; column < w; column++) {
                int want = reference.getRGB(column, row);
                int have = got.getRGB(column, row);
                int wantAlpha = want >>> 24;
                if (wantAlpha < 200) {
                    continue;
                }
                int diff = Math.abs(((want >> 16) & 0xFF) - ((have >> 16) & 0xFF))
                        + Math.abs(((want >> 8) & 0xFF) - ((have >> 8) & 0xFF))
                        + Math.abs((want & 0xFF) - (have & 0xFF));
                sum += diff;
                counted++;
                if (diff > worst) {
                    worst = diff;
                }
            }
        }
        System.out.println("compared " + counted + " opaque px, mean channel-sum diff="
                + (counted == 0 ? "n/a" : String.format("%.1f", (double) sum / counted)) + " worst=" + worst);

        ImageIO.write(sideBySide(reference, got), "png", new File(args[6]));
        System.out.println("ref(top) vs gl(bottom) -> " + args[6]);
        ImageIO.write(got, "png", new File(args[7]));
    }

    private static BufferedImage sideBySide(BufferedImage top, BufferedImage bottom) {
        BufferedImage out = new BufferedImage(top.getWidth(), top.getHeight() + bottom.getHeight() + 4,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(top, 0, 0, null);
        g.drawImage(bottom, 0, top.getHeight() + 4, null);
        g.dispose();
        return out;
    }

    private static int[] inkBounds(BufferedImage image) {
        int minX = image.getWidth();
        int minY = image.getHeight();
        int maxX = -1;
        int maxY = -1;
        for (int row = 0; row < image.getHeight(); row++) {
            for (int column = 0; column < image.getWidth(); column++) {
                if (image.getRGB(column, row) >>> 24 != 0) {
                    minX = Math.min(minX, column);
                    maxX = Math.max(maxX, column);
                    minY = Math.min(minY, row);
                    maxY = Math.max(maxY, row);
                }
            }
        }
        if (maxX < 0) {
            return new int[] {0, 0, image.getWidth(), image.getHeight()};
        }
        return new int[] {minX, minY, maxX - minX + 1, maxY - minY + 1};
    }
}
