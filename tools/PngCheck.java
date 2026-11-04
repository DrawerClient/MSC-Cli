// PNG 结构体检：逐块读、自己算 CRC、单独试解压 IDAT。
// 用途是分清「只是块 CRC 写错（数据其实好）」和「像素真烂」，前者重写文件就能救。
// 跑法：java tools/PngCheck.java <文件...>
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.Inflater;

public class PngCheck {
    public static void main(String[] args) throws Exception {
        for (String arg : args) {
            check(Path.of(arg));
        }
    }

    static void check(Path file) throws Exception {
        byte[] all = Files.readAllBytes(file);
        System.out.println("== " + file.getFileName() + "  " + all.length + " 字节");
        if (all.length < 8) {
            System.out.println("   太短，连签名都放不下");
            return;
        }
        StringBuilder signature = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            signature.append(String.format("%02x", all[i]));
        }
        System.out.println("   签名 " + signature + (signature.toString().equals("89504e470d0a1a0a") ? " 对" : " 不对"));
        int p = 8;
        ByteArrayOutputStream idat = new ByteArrayOutputStream();
        int idatChunks = 0;
        int badCrc = 0;
        String type = "";
        while (p + 12 <= all.length) {
            int len = readInt(all, p);
            type = new String(all, p + 4, 4, "US-ASCII");
            byte[] body = new byte[len];
            System.arraycopy(all, p + 8, body, 0, len);
            int stored = readInt(all, p + 8 + len);
            CRC32 crc = new CRC32();
            crc.update(all, p + 4, len + 4);
            boolean ok = (int) crc.getValue() == stored;
            if (!ok) {
                badCrc++;
                System.out.println("   CRC 不符: " + type + " 长度 " + len + " 块里写 "
                        + String.format("%08x", stored) + " 该是 " + String.format("%08x", crc.getValue()));
            }
            if (type.equals("IHDR")) {
                System.out.println("   IHDR 宽 " + readInt(body, 0) + " 高 " + readInt(body, 4)
                        + " 位深 " + (body[8] & 0xFF) + " 颜色类型 " + (body[9] & 0xFF)
                        + " 压缩 " + (body[10] & 0xFF) + " 滤波 " + (body[11] & 0xFF)
                        + " 隔行 " + (body[12] & 0xFF));
            }
            if (type.equals("PLTE")) {
                System.out.println("   PLTE " + (len / 3) + " 色");
            }
            if (type.equals("IDAT")) {
                idatChunks++;
                idat.write(body);
            }
            if (type.equals("IEND")) {
                System.out.println("   IEND 在偏移 " + p);
            }
            p += 12 + len;
        }
        System.out.println("   块尾停在 " + p + "（文件 " + all.length + "），"
                + (p == all.length ? "刚好走完" : "后面还剩 " + (all.length - p) + " 字节")
                + "；CRC 不符 " + badCrc + " 块；IDAT " + idatChunks + " 块 " + idat.size() + " 字节");
        inflate(idat.toByteArray());
    }

    static void inflate(byte[] raw) {
        Inflater z = new Inflater();
        z.setInput(raw);
        byte[] window = new byte[1 << 20];
        long total = 0;
        try {
            while (!z.finished()) {
                int n = z.inflate(window);
                if (n == 0) {
                    if (z.needsInput()) {
                        System.out.println("   解压：数据不够了但流没结束（已出 " + total + " 字节）");
                        return;
                    }
                    if (z.needsDictionary()) {
                        System.out.println("   解压：要字典");
                        return;
                    }
                    System.out.println("   解压：卡住（已出 " + total + " 字节）");
                    return;
                }
                total += n;
            }
            System.out.println("   解压：整条 zlib 流跑完，共 " + total + " 字节 —— 像素数据是好的");
        } catch (java.util.zip.DataFormatException broken) {
            System.out.println("   解压：data " + broken.getMessage() + "（已出 " + total + " 字节）");
        } finally {
            z.end();
        }
    }

    static int readInt(byte[] b, int at) {
        return (b[at] & 0xFF) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | (b[at + 3] & 0xFF);
    }
}
