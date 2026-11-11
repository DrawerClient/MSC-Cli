package dev.msc.remote;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import dev.msc.engine.WorldSnapshot;

/** 房主插件导出的轻量高度图：每列一个最高方块与 MapColor。 */
public final class RemoteTerrain {
    private record Chunk(int[] heights, int[] colors) {
    }

    private static final int MIN_SECTION = -4;
    private final Map<Long, Chunk> chunks = new HashMap<>();
    private volatile long version;

    public synchronized void ingest(String encoded) {
        try {
            byte[] data = Base64.getDecoder().decode(encoded);
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
                int cx = in.readInt();
                int cz = in.readInt();
                int[] heights = new int[256];
                int[] colors = new int[256];
                for (int i = 0; i < 256; i++) {
                    heights[i] = in.readShort();
                    colors[i] = in.readInt() | WorldSnapshot.SOLID;
                }
                chunks.put(WorldSnapshot.key(cx, cz), new Chunk(heights, colors));
                version++;
            }
        } catch (Exception ignored) {
            // 坏包不覆盖已有地形
        }
    }

    public long version() {
        return version;
    }

    public synchronized WorldSnapshot snapshot() {
        Map<Long, int[][]> sections = new HashMap<>();
        for (var entry : chunks.entrySet()) {
            int[][] chunk = new int[WorldSnapshot.SECTIONS][];
            Chunk data = entry.getValue();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    int index = x * 16 + z;
                    int height = data.heights()[index];
                    int color = data.colors()[index];
                    for (int depth = 0; depth < 3; depth++) {
                        int y = height - depth;
                        int section = (y >> 4) - MIN_SECTION;
                        if (section < 0 || section >= chunk.length) continue;
                        if (chunk[section] == null) chunk[section] = new int[4096];
                        chunk[section][((y & 15) << 8) | (z << 4) | x] = color;
                    }
                }
            }
            sections.put(entry.getKey(), chunk);
        }
        return new WorldSnapshot(MIN_SECTION, Map.copyOf(sections), "远程高度图");
    }
}
