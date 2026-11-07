package dev.msc.engine;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 焦点服务端这一侧的「世界数据源」：直接反射读同进程 Paper 的 {@code ServerLevel}。
 *
 * 为什么走 NMS 而不是解析网络区块包：焦点服务端就在本进程里，服务端对象上的区块就是权威数据，
 * 不用再写一遍 1.21.11 的 paletted container。代价是只能在 tick 线程读 —— 所以快照是
 * 排给 {@code MinecraftServer.executeIfPossible} 做的，渲染线程只读不可变的 {@link WorldSnapshot}。
 *
 * 方块颜色按 BlockState 缓存（同一个状态只解析一次方块名），一张快照 25 个区块量级，
 * 不会每帧去碰注册表。
 */
public final class NmsWorld {
    private final ClassLoader loader;
    private final Object server;
    private final Consumer<String> log;
    /** BlockState 在服务端是单例，用 identity 缓存就够；只在 tick 线程写。 */
    private final Map<Object, Integer> stateColors = new IdentityHashMap<>();
    private final AtomicBoolean building = new AtomicBoolean();
    private final AtomicBoolean entityBuilding = new AtomicBoolean();
    private final AtomicBoolean chunkBuilding = new AtomicBoolean();
    private volatile WorldSnapshot latest = new WorldSnapshot(-4, Map.of(), "尚未读取世界");
    private volatile String note = "尚未请求";

    public NmsWorld(ClassLoader loader, Object server, Consumer<String> log) {
        this.loader = loader;
        this.server = server;
        this.log = log == null ? line -> {
        } : log;
    }

    public WorldSnapshot latest() {
        return latest;
    }

    /** 破坏方块后本地立刻抹掉这一格；下一次整块快照会以服务端为准。 */
    public void applyLocalAir(int x, int y, int z) {
        WorldSnapshot current = latest;
        latest = current.withAir(x, y, z);
    }

    public String note() {
        return note;
    }

    /** 只重建一个区块：放置/破坏后不必把 5x5 区块全读一遍。 */
    public void requestChunk(int chunkX, int chunkZ) {
        if (server == null || loader == null || !chunkBuilding.compareAndSet(false, true)) {
            return;
        }
        try {
            server.getClass().getMethod("executeIfPossible", Runnable.class).invoke(server,
                    (Runnable) () -> {
                        try {
                            Object level = level();
                            if (level == null) {
                                return;
                            }
                            int[][] sections = sections(level.getClass()
                                    .getMethod("getChunk", int.class, int.class)
                                    .invoke(level, chunkX, chunkZ));
                            WorldSnapshot current = latest;
                            Map<Long, int[][]> chunks = new HashMap<>(current.chunks());
                            long key = WorldSnapshot.key(chunkX, chunkZ);
                            if (sections == null) {
                                chunks.remove(key);
                            } else {
                                chunks.put(key, sections);
                            }
                            latest = new WorldSnapshot(current.minSectionY(), Map.copyOf(chunks),
                                    current.note(), current.entities());
                        } catch (Throwable failure) {
                            log.accept("[世界] 单区块刷新失败: " + failure);
                        } finally {
                            chunkBuilding.set(false);
                        }
                    });
        } catch (Throwable cannotSchedule) {
            chunkBuilding.set(false);
        }
    }

    /** 只刷新实体列表，不重读区块；实体位置靠这条路径做到近实时。 */
    public void requestEntities(double centerX, double centerZ) {
        if (server == null || loader == null || !entityBuilding.compareAndSet(false, true)) {
            return;
        }
        try {
            server.getClass().getMethod("executeIfPossible", Runnable.class).invoke(server,
                    (Runnable) () -> {
                        try {
                            Object level = level();
                            if (level != null) {
                                WorldSnapshot current = latest;
                                latest = new WorldSnapshot(current.minSectionY(), current.chunks(),
                                        current.note(), entities(level, centerX, centerZ));
                            }
                        } catch (Throwable failure) {
                            log.accept("[实体] 刷新失败: " + failure);
                        } finally {
                            entityBuilding.set(false);
                        }
                    });
        } catch (Throwable cannotSchedule) {
            entityBuilding.set(false);
        }
    }

    /**
     * 排一次快照：中心区块 + 半径。上一张还在做就跳过这一轮，不排队堆积。
     * 真正读区块的动作在服务端 tick 线程上跑。
     */
    public void request(int centerChunkX, int centerChunkZ, int radius) {
        if (server == null || loader == null) {
            note = "服务端未运行，无可读取的世界";
            return;
        }
        if (!building.compareAndSet(false, true)) {
            return;
        }
        try {
            server.getClass().getMethod("executeIfPossible", Runnable.class).invoke(server,
                    (Runnable) () -> {
                        try {
                            build(centerChunkX, centerChunkZ, radius);
                        } catch (Throwable failure) {
                            note = "读取世界失败：" + root(failure);
                            log.accept("[世界] " + note);
                        } finally {
                            building.set(false);
                        }
                    });
        } catch (Throwable cannotSchedule) {
            building.set(false);
            note = "无法排入 tick 线程：" + root(cannotSchedule);
            log.accept("[世界] " + note);
        }
    }

    private void build(int centerChunkX, int centerChunkZ, int radius) throws Exception {
        Object level = level();
        if (level == null) {
            note = "无法取得 ServerLevel（服务端未完成启动）";
            return;
        }
        int minSectionY = integer(level, "getMinSectionY", -4);
        WorldSnapshot previous = latest;
        Method getChunk = level.getClass().getMethod("getChunk", int.class, int.class);
        Map<Long, int[][]> chunks = new HashMap<>();
        int failed = 0;
        for (int offsetX = -radius; offsetX <= radius; offsetX++) {
            for (int offsetZ = -radius; offsetZ <= radius; offsetZ++) {
                int chunkX = centerChunkX + offsetX;
                int chunkZ = centerChunkZ + offsetZ;
                try {
                    Object chunk = getChunk.invoke(level, chunkX, chunkZ);
                    int[][] sections = sections(chunk);
                    if (sections != null) {
                        long key = WorldSnapshot.key(chunkX, chunkZ);
                        int[][] old = previous == null ? null : previous.chunks().get(key);
                        // 没变的区块复用旧数组：渲染器只重建真正变了的那一块
                        chunks.put(key, sameSections(old, sections) ? old : sections);
                    }
                } catch (Throwable failure) {
                    failed++;
                }
            }
        }
        latest = new WorldSnapshot(minSectionY, Map.copyOf(chunks),
                "NMS 快照 " + (radius * 2 + 1) + "x" + (radius * 2 + 1)
                        + "，读到 " + chunks.size() + " 个区块"
                        + (failed == 0 ? "" : "，失败 " + failed),
                entities(level, centerChunkX * 16 + 8, centerChunkZ * 16 + 8));
        note = latest.note();
        log.accept("[世界] " + note);
    }

    /** 一个区块的 24 段颜色；全空气的段留 null，快照体积只跟看得见的地形走。 */
    private static boolean sameSections(int[][] old, int[][] fresh) {
        if (old == null || fresh == null || old.length != fresh.length) {
            return false;
        }
        for (int index = 0; index < old.length; index++) {
            if (old[index] == fresh[index]) {
                continue;
            }
            if (old[index] == null || fresh[index] == null
                    || !Arrays.equals(old[index], fresh[index])) {
                return false;
            }
        }
        return true;
    }

    /** 实体快照：只取服务端世界里看得到的实体，给占位盒渲染用。 */
    private List<EntitySnapshot> entities(Object level, double centerX, double centerZ) {
        List<EntitySnapshot> result = new ArrayList<>();
        try {
            Object raw;
            try {
                raw = level.getClass().getMethod("getAllEntities").invoke(level);
            } catch (NoSuchMethodException older) {
                raw = level.getClass().getMethod("getEntities").invoke(level);
            }
            Iterable<?> iterable = raw instanceof Iterable<?> list ? list : List.of();
            for (Object entity : iterable) {
                double x = (Double) entity.getClass().getMethod("getX").invoke(entity);
                double y = (Double) entity.getClass().getMethod("getY").invoke(entity);
                double z = (Double) entity.getClass().getMethod("getZ").invoke(entity);
                if (Math.abs(x - centerX) > 64 || Math.abs(z - centerZ) > 64) {
                    continue;
                }
                int id = (Integer) entity.getClass().getMethod("getId").invoke(entity);
                float yaw = (Float) entity.getClass().getMethod("getYRot").invoke(entity);
                float width = number(entity, "getBbWidth", 0.6f);
                float height = number(entity, "getBbHeight", 1.8f);
                String type = String.valueOf(entity.getClass().getMethod("getType").invoke(entity));
                result.add(new EntitySnapshot(id, type, x, y, z, yaw, width, height,
                        colorOfEntity(type)));
                if (result.size() >= 256) {
                    break;
                }
            }
        } catch (Throwable failure) {
            log.accept("[实体] 快照失败: " + failure);
        }
        return result;
    }

    private static float number(Object target, String method, float fallback) {
        try {
            return ((Number) target.getClass().getMethod(method).invoke(target)).floatValue();
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int colorOfEntity(String type) {
        String lower = type.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("player")) {
            return 0x4C8DFF;
        }
        if (lower.contains("zombie") || lower.contains("skeleton") || lower.contains("creeper")
                || lower.contains("spider") || lower.contains("witch")) {
            return 0xD9534F;
        }
        if (lower.contains("cow") || lower.contains("pig") || lower.contains("sheep")
                || lower.contains("chicken")) {
            return 0x7ED321;
        }
        if (lower.contains("item") || lower.contains("experience")) {
            return 0xF5C542;
        }
        return 0xB07CFF;
    }

    private int[][] sections(Object chunk) throws Exception {
        Object[] source = (Object[]) chunk.getClass().getMethod("getSections").invoke(chunk);
        int[][] sections = new int[source.length][];
        Method hasOnlyAir = source.length == 0 ? null
                : source[0].getClass().getMethod("hasOnlyAir");
        Method getBlockState = source.length == 0 ? null
                : source[0].getClass().getMethod("getBlockState", int.class, int.class, int.class);
        if (getBlockState == null) {
            return null;
        }
        for (int index = 0; index < source.length; index++) {
            Object section = source[index];
            if (hasOnlyAir != null && Boolean.TRUE.equals(hasOnlyAir.invoke(section))) {
                continue;
            }
            int[] colors = new int[4096];
            boolean any = false;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int color = colorOf(getBlockState.invoke(section, x, y, z));
                        if (color != WorldSnapshot.AIR) {
                            colors[(y << 8) | (z << 4) | x] = color;
                            any = true;
                        }
                    }
                }
            }
            if (any) {
                sections[index] = colors;
            }
        }
        return sections;
    }

    private int colorOf(Object state) {
        Integer cached = stateColors.get(state);
        if (cached != null) {
            return cached;
        }
        int color;
        try {
            boolean air = Boolean.TRUE.equals(state.getClass().getMethod("isAir").invoke(state));
            if (air) {
                color = WorldSnapshot.AIR;
            } else {
                String name = blockName(state);
                color = (BlockColors.of(name) & 0xFFFFFF)
                        | (BlockTextures.id(name) << WorldSnapshot.BLOCK_SHIFT);
                if (isSolid(state, name)) {
                    color |= WorldSnapshot.SOLID;
                }
            }
        } catch (Throwable unreadable) {
            color = WorldSnapshot.AIR;
        }
        stateColors.put(state, color);
        return color;
    }

    /** 能不能挡人：优先问服务端的 isSolid()，读不到就按名字排除水/草/火把这类非实心块。 */
    private static boolean isSolid(Object state, String name) {
        try {
            Object value = state.getClass().getMethod("isSolid").invoke(state);
            return Boolean.TRUE.equals(value);
        } catch (Throwable absent) {
            return !(name.contains("water") || name.contains("lava") || name.contains("short_grass")
                    || name.contains("tall_grass") || name.contains("fern") || name.contains("torch")
                    || name.contains("flower") || name.contains("sapling") || name.contains("air"));
        }
    }

    /** {@code BlockState.getBlock()} 再问静态注册表要名字；拿不到就按 "minecraft:unknown" 处理。 */
    private String blockName(Object state) throws Exception {
        Object block = state.getClass().getMethod("getBlock").invoke(state);
        Class<?> registries = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, loader);
        Object registry = registries.getField("BLOCK").get(null);
        Object key = registry.getClass().getMethod("getKey", Object.class).invoke(registry, block);
        return String.valueOf(key);
    }

    /** 主世界；{@code overworld()} 不在就退回 getAllLevels() 的第一个。 */
    private Object level() {
        try {
            return server.getClass().getMethod("overworld").invoke(server);
        } catch (Throwable absent) {
            try {
                Object levels = server.getClass().getMethod("getAllLevels").invoke(server);
                for (Object level : (Iterable<?>) levels) {
                    return level;
                }
            } catch (Throwable alsoAbsent) {
                return null;
            }
        }
        return null;
    }

    private static int integer(Object target, String method, int fallback) {
        try {
            return ((Number) target.getClass().getMethod(method).invoke(target)).intValue();
        } catch (Throwable absent) {
            return fallback;
        }
    }

    private static String root(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current.getClass().getSimpleName() + ": " + current.getMessage();
    }
}
