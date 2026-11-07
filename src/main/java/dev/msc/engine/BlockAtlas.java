package dev.msc.engine;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import javax.imageio.ImageIO;

import org.lwjgl.system.MemoryUtil;

import dev.msc.ui.MinecraftAssets;
import dev.msc.ui.ResourcePacks;
import dev.msc.ui.Sprite;

/**
 * 把方块贴图拼成一张 256x256 的图集，渲染时只绑一次。
 *
 * 贴图按原版资源结构找：先看已选游戏资源包的 {@code assets/minecraft/textures/block/...}，
 * 再看本机 .minecraft 的 assets；都没有就退回纯色。图集 0 号格是纯白，
 * 没有贴图的方块用它乘方块颜色，和原来的平面色完全一致。
 */
public final class BlockAtlas {
    private static final int SIZE = 256;
    private static final int TILE = 16;
    private static final int COLS = SIZE / TILE;
    private static final BlockAtlas INSTANCE = new BlockAtlas();

    private final Map<String, Integer> tiles = new HashMap<>();
    private final int[][] blockTiles = new int[128][3];
    private Sprite sprite;
    private boolean built;
    private boolean failed;

    private BlockAtlas() {
        for (int[] row : blockTiles) {
            row[0] = -1;
            row[1] = -1;
            row[2] = -1;
        }
    }

    public static BlockAtlas shared() {
        return INSTANCE;
    }

    public synchronized void ensureBuilt() {
        if (built || failed) {
            return;
        }
        try {
            build();
            built = true;
            System.out.println("[贴图] 方块图集已建，贴图槽 " + tiles.size() + " 个");
        } catch (Throwable failure) {
            failed = true;
            System.err.println("[贴图] 图集构建失败，退回纯色: " + failure);
        }
    }

    public boolean ready() {
        return sprite != null;
    }

    public Sprite sprite() {
        return sprite;
    }

    /** 方块 id 的某一面：0 上、1 下、2 侧；-1 表示没有贴图。 */
    public int tile(int blockId, int face) {
        if (blockId <= 0 || blockId >= blockTiles.length) {
            return -1;
        }
        return blockTiles[blockId][Math.max(0, Math.min(2, face))];
    }

    public float u(int tile) {
        return ((tile % COLS) * TILE + 0.5f) / SIZE;
    }

    public float v(int tile) {
        return ((tile / COLS) * TILE + 0.5f) / SIZE;
    }

    /** 采样到格子内沿半个像素：贴图边缘不会采到隔壁格（隔壁可能是透明的）。 */
    public float span() {
        return (TILE - 1.0f) / SIZE;
    }

    private void build() throws Exception {
        BufferedImage atlas = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < TILE; y++) {
            for (int x = 0; x < TILE; x++) {
                atlas.setRGB(x, y, 0xFFFFFFFF);
            }
        }
        int next = 1;
        for (int id = 1; id < 128; id++) {
            BlockTextures.Faces faces = BlockTextures.faces(id);
            if (faces == null) {
                continue;
            }
            int top = tile(atlas, faces.top(), next);
            if (top == next) {
                next++;
            }
            int side = tile(atlas, faces.side(), next);
            if (side == next) {
                next++;
            }
            int bottom = tile(atlas, faces.bottom(), next);
            if (bottom == next) {
                next++;
            }
            blockTiles[id][0] = top;
            blockTiles[id][1] = bottom;
            blockTiles[id][2] = side;
            if (next >= COLS * COLS) {
                break;
            }
        }
        ByteBuffer buffer = MemoryUtil.memAlloc(SIZE * SIZE * 4);
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                int argb = atlas.getRGB(x, y);
                // Sprite.rgba 要的是内存里的 R,G,B,A；putInt 在 little-endian 上写成 B,G,R,A，
                // 草会变蓝、水会变红，必须逐字节排。
                buffer.put((byte) (argb >> 16));
                buffer.put((byte) (argb >> 8));
                buffer.put((byte) argb);
                buffer.put((byte) (argb >>> 24));
            }
        }
        buffer.flip();
        sprite = Sprite.rgba(buffer, SIZE, SIZE);
        MemoryUtil.memFree(buffer);
    }

    private int tile(BufferedImage atlas, String path, int next) {
        Integer existing = tiles.get(path);
        if (existing != null) {
            return existing;
        }
        byte[] bytes = bytes(path);
        if (bytes == null) {
            return -1;
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                return -1;
            }
            int tx = (next % COLS) * TILE;
            int ty = (next / COLS) * TILE;
            for (int y = 0; y < TILE; y++) {
                int sy = Math.min(image.getHeight() - 1, y * image.getHeight() / TILE);
                for (int x = 0; x < TILE; x++) {
                    int sx = Math.min(image.getWidth() - 1, x * image.getWidth() / TILE);
                    atlas.setRGB(tx + x, ty + y, image.getRGB(sx, sy));
                }
            }
            tiles.put(path, next);
            return next;
        } catch (Exception unreadable) {
            return -1;
        }
    }

    private static byte[] bytes(String path) {
        String logical = "textures/" + path + ".png";
        Optional<byte[]> pack = ResourcePacks.game(logical);
        if (pack.isPresent()) {
            return pack.get();
        }
        // 随 MSC 打包的 1.18 贴图：src/main/resources/msc/assets/textures/block/...
        try (InputStream bundled = BlockAtlas.class.getResourceAsStream("/msc/assets/" + logical)) {
            if (bundled != null) {
                return bundled.readAllBytes();
            }
        } catch (Exception ignored) {
            // 读不动再试本机 .minecraft
        }
        for (MinecraftAssets.Blob blob : MinecraftAssets.shared().blobs(logical)) {
            return blob.bytes();
        }
        return null;
    }
}
