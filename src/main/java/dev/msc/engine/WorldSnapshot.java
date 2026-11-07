package dev.msc.engine;

import java.util.List;
import java.util.Map;

/**
 * 一次世界快照：每个方块一个 0xRRGGBB 颜色，0 表示空气。
 *
 * 快照在服务端 tick 线程上生成、渲染线程只读，所以它必须是不可变的 —— 区块数据整块替换，
 * 不在原数组上改。区块按 (cx,cz) 存，section 下标沿用原版的「16 格一段」。
 */
public final class WorldSnapshot {
    /** 1.21 世界高度：-64..320，共 24 段。 */
    public static final int SECTIONS = 24;
    public static final int AIR = 0;
    /** 颜色整数的最高位：这一格是实心（可碰撞），低 24 位仍是颜色。 */
    public static final int SOLID = 1 << 31;
    /** 24..30 位放方块贴图槽位（0 = 空气/无贴图），供图集渲染取面。 */
    public static final int BLOCK_SHIFT = 24;
    public static final int BLOCK_MASK = 0x7F;

    private final int minSectionY;
    private final Map<Long, int[][]> chunks;
    private final String note;
    private final List<EntitySnapshot> entities;

    public WorldSnapshot(int minSectionY, Map<Long, int[][]> chunks, String note) {
        this(minSectionY, chunks, note, List.of());
    }

    public WorldSnapshot(int minSectionY, Map<Long, int[][]> chunks, String note,
                         List<EntitySnapshot> entities) {
        this.minSectionY = minSectionY;
        this.chunks = chunks;
        this.note = note;
        this.entities = entities == null ? List.of() : List.copyOf(entities);
    }

    public static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }

    /**
     * 世界坐标上的方块颜色；区块没读过、越界、空气都返回 {@link #AIR}。
     * 越界当空气会让区块边缘多画一层侧面，但不会把相邻区块的方块画丢。
     */
    public int colorAt(int x, int y, int z) {
        int sectionIndex = (y >> 4) - minSectionY;
        if (sectionIndex < 0 || sectionIndex >= SECTIONS) {
            return AIR;
        }
        int[][] sections = chunks.get(key(x >> 4, z >> 4));
        if (sections == null) {
            return AIR;
        }
        int[] section = sections[sectionIndex];
        if (section == null) {
            return AIR;
        }
        return section[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
    }

    public Map<Long, int[][]> chunks() {
        return chunks;
    }

    public List<EntitySnapshot> entities() {
        return entities;
    }

    /** 这一格能不能挡住玩家：空气、水、草这类非实心方块都不能。 */
    public boolean solidAt(int x, int y, int z) {
        return (colorAt(x, y, z) & SOLID) != 0;
    }

    public int blockIdAt(int x, int y, int z) {
        return (colorAt(x, y, z) >>> BLOCK_SHIFT) & BLOCK_MASK;
    }

    /**
     * 本地先改一格为空气：只复制受影响区块的 section 数组，其余区块原样复用。
     * 破坏方块后立刻看到结果，同时让渲染器只重建这一个区块。
     */
    public WorldSnapshot withAir(int x, int y, int z) {
        int sectionIndex = (y >> 4) - minSectionY;
        if (sectionIndex < 0 || sectionIndex >= SECTIONS) {
            return this;
        }
        long key = key(x >> 4, z >> 4);
        int[][] sections = chunks.get(key);
        if (sections == null || sections[sectionIndex] == null) {
            return this;
        }
        int[][] copied = sections.clone();
        int[] section = sections[sectionIndex].clone();
        section[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] = AIR;
        copied[sectionIndex] = section;
        java.util.Map<Long, int[][]> map = new java.util.HashMap<>(chunks);
        map.put(key, copied);
        return new WorldSnapshot(minSectionY, Map.copyOf(map), note, entities);
    }

    public int minSectionY() {
        return minSectionY;
    }

    public String note() {
        return note;
    }

    public boolean isEmpty() {
        return chunks.isEmpty();
    }
}
