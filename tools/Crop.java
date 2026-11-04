import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Crop a rectangle out of a PNG and blow it up with nearest-neighbour, for eyeballing UI dumps
 * at 1:1 without opening an image viewer. Read-only on the source; writes a sibling file.
 *
 * usage: java tools/Crop.java in.png out.png x y w h [zoom]
 */
public final class Crop {
    public static void main(String[] args) throws Exception {
        if (args.length < 6) {
            System.out.println("usage: Crop in.png out.png x y w h [zoom]");
            return;
        }
        BufferedImage source = ImageIO.read(new File(args[0]));
        int x = Integer.parseInt(args[2]);
        int y = Integer.parseInt(args[3]);
        int width = Math.min(Integer.parseInt(args[4]), source.getWidth() - x);
        int height = Math.min(Integer.parseInt(args[5]), source.getHeight() - y);
        int zoom = args.length > 6 ? Integer.parseInt(args[6]) : 1;
        BufferedImage crop = new BufferedImage(width * zoom, height * zoom, BufferedImage.TYPE_INT_ARGB);
        for (int row = 0; row < height; row++) {
            for (int column = 0; column < width; column++) {
                int argb = source.getRGB(x + column, y + row);
                for (int dy = 0; dy < zoom; dy++) {
                    for (int dx = 0; dx < zoom; dx++) {
                        crop.setRGB(column * zoom + dx, row * zoom + dy, argb);
                    }
                }
            }
        }
        File out = new File(args[1]);
        ImageIO.write(crop, "png", out);
        System.out.println("wrote " + out.getAbsolutePath() + " " + crop.getWidth() + "x" + crop.getHeight()
                + " from " + x + "," + y + " " + width + "x" + height + " zoom " + zoom);
    }
}
