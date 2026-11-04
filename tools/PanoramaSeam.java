import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Seam check for the bundled panorama faces: which column of one wall must equal which column of
 * the next wall, decided by pixel evidence instead of by reading the cube tables by eye.
 *
 * Read-only. Prints English only (stdout encoding on this box mangles Chinese).
 */
public final class PanoramaSeam {
    private static final String[] NAMES = {
        "panorama_0.png", "panorama_1.png", "panorama_2.png",
        "panorama_3.png", "panorama_4.png", "panorama_5.png",
    };

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0]
                : "src/main/resources/msc/textures/gui/title/background");
        BufferedImage[] faces = new BufferedImage[6];
        for (int index = 0; index < 6; index++) {
            File file = new File(dir, NAMES[index]);
            System.out.print("face " + index + " " + (file.isFile() ? file.length() + "B " : "MISSING "));
            try {
                faces[index] = ImageIO.read(file);
                System.out.println(faces[index] == null ? "no reader"
                        : "decoded " + faces[index].getWidth() + "x" + faces[index].getHeight());
            } catch (Exception failure) {
                System.out.println("UNREADABLE (" + failure.getClass().getSimpleName() + ": "
                        + failure.getMessage() + ")");
            }
        }
        // Our cube maps wall 0 to -Z and wall 3 to -X, so the shared vertical edge is
        // wall0 u=0 (left column) against wall3 u=1 (right column). Check all four pairings.
        compare(faces, 0, 3);
        compare(faces, 3, 0);
    }

    private static void compare(BufferedImage[] faces, int first, int second) {
        BufferedImage a = faces[first];
        BufferedImage b = faces[second];
        if (a == null || b == null || a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
            System.out.println("pair " + first + "/" + second + " not comparable");
            return;
        }
        int leftLeft = diff(a, 0, b, 0);
        int leftRight = diff(a, 0, b, b.getWidth() - 1);
        int rightLeft = diff(a, a.getWidth() - 1, b, 0);
        int rightRight = diff(a, a.getWidth() - 1, b, b.getWidth() - 1);
        System.out.println("edge distance face" + first + " vs face" + second
                + ": L-L=" + leftLeft + " L-R=" + leftRight + " R-L=" + rightLeft + " R-R=" + rightRight);
    }

    /** Mean absolute per-channel difference between two columns, ignoring alpha. */
    private static int diff(BufferedImage a, int columnA, BufferedImage b, int columnB) {
        long total = 0;
        int count = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            int px = a.getRGB(columnA, y);
            int py = b.getRGB(columnB, y);
            for (int shift = 16; shift >= 0; shift -= 8) {
                total += Math.abs(((px >> shift) & 0xFF) - ((py >> shift) & 0xFF));
            }
            count++;
        }
        return count == 0 ? -1 : (int) (total / count);
    }
}
