// PNG 解码体检：能不能真的解出像素，以及解出来是多大、内容哈希是多少。
// 用途是把「结构看起来对但解不开」和「内容其实一样、只是 CRC 写错」分开——CRC32 只算块，不算像素。
// 跑法：java tools/PngDecode.java <文件...>
import java.awt.image.BufferedImage;
import java.io.File;
import java.security.MessageDigest;
import javax.imageio.ImageIO;

public class PngDecode {
    public static void main(String[] args) throws Exception {
        for (String arg : args) {
            File f = new File(arg);
            System.out.print(pad(f.getName()) + "  " + f.length() + "B  ");
            try {
                BufferedImage img = ImageIO.read(f);
                if (img == null) {
                    System.out.println("ImageIO 不认这个格式");
                    continue;
                }
                int[] px = img.getRGB(0, 0, img.getWidth(), img.getHeight(), null, 0, img.getWidth());
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] bytes = new byte[px.length * 4];
                for (int i = 0; i < px.length; i++) {
                    bytes[i * 4] = (byte) (px[i] >> 24);
                    bytes[i * 4 + 1] = (byte) (px[i] >> 16);
                    bytes[i * 4 + 2] = (byte) (px[i] >> 8);
                    bytes[i * 4 + 3] = (byte) px[i];
                }
                md.update(bytes);
                StringBuilder hex = new StringBuilder();
                for (byte b : md.digest()) {
                    hex.append(String.format("%02x", b));
                }
                System.out.println("解出 " + img.getWidth() + "x" + img.getHeight()
                        + " type=" + img.getType() + " 像素sha=" + hex.substring(0, 16));
            } catch (Throwable broken) {
                System.out.println("解码失败: " + broken.getClass().getSimpleName() + ": "
                        + broken.getMessage());
            }
        }
    }

    private static String pad(String name) {
        String shortName = name.length() > 34 ? name.substring(name.length() - 34) : name;
        StringBuilder sb = new StringBuilder(shortName);
        while (sb.length() < 34) {
            sb.insert(0, ' ');
        }
        return sb.toString();
    }
}
