package dev.msc.engine;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.lwjgl.opengl.GL11;

/**
 * 把 {@link WorldSnapshot} 编译成显示列表。
 *
 * 每个区块一张表，快照换了只排队重建；新表编译好之前旧表继续画，
 * 所以不会出现整张世界先消失再逐块出现的「刷新感」。
 */
public final class WorldRenderer {
    private final Map<Long, Integer> lists = new LinkedHashMap<>();
    private final ArrayDeque<Chunk> pending = new ArrayDeque<>();
    private WorldSnapshot built;

    private record Chunk(long key, int x, int z, int[][] sections) {
    }

    public void update(WorldSnapshot snapshot) {
        if (snapshot == built) {
            return;
        }
        WorldSnapshot previous = built;
        built = snapshot;
        pending.clear();
        BlockAtlas.shared().ensureBuilt();
        for (Map.Entry<Long, int[][]> entry : snapshot.chunks().entrySet()) {
            long key = entry.getKey();
            // 局部改一格只换了受影响区块的数组；其余区块沿用旧显示列表
            int[][] old = previous == null ? null : previous.chunks().get(key);
            if (old == entry.getValue()) {
                continue;
            }
            pending.add(new Chunk(key, (int) (key >> 32), (int) key, entry.getValue()));
        }
    }

    public void render() {
        buildPending(2);
        for (int list : lists.values()) {
            GL11.glCallList(list);
        }
    }

    /** 实体占位盒：先让画面里“有这个东西”，模型与贴图之后再换。 */
    public void renderEntities(WorldSnapshot snapshot, double cameraX, double cameraY,
                               double cameraZ, float yaw, float pitch) {
        if (snapshot == null || snapshot.entities().isEmpty()) {
            return;
        }
        double yawRadians = Math.toRadians(yaw);
        double pitchRadians = Math.toRadians(pitch);
        double dirX = -Math.sin(yawRadians) * Math.cos(pitchRadians);
        double dirY = -Math.sin(pitchRadians);
        double dirZ = Math.cos(yawRadians) * Math.cos(pitchRadians);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        for (EntitySnapshot entity : snapshot.entities()) {
            double centerX = entity.x();
            double centerY = entity.y() + Math.max(0.4f, entity.height()) / 2.0;
            double centerZ = entity.z();
            double toX = centerX - cameraX;
            double toY = centerY - cameraY;
            double toZ = centerZ - cameraZ;
            double distance = Math.sqrt(toX * toX + toY * toY + toZ * toZ);
            double maxDistance = 64.0 * dev.msc.config.GlobalSettings.shared()
                    .entityDistancePercent() / 100.0;
            // 自己、太近、太远都不画
            if (distance < 1.5 || distance > maxDistance) {
                continue;
            }
            // 视锥：实体中心必须在视线前约 81° 的锥内
            double dot = (toX * dirX + toY * dirY + toZ * dirZ) / distance;
            if (dot < 0.15) {
                continue;
            }
            int occlusion = dev.msc.config.GlobalSettings.shared().occlusionMode();
            if (occlusion == 1
                    && occluded(snapshot, cameraX, cameraY, cameraZ, toX, toY, toZ, distance)) {
                continue;
            }
            if (occlusion == 2 && strictlyOccluded(snapshot, cameraX, cameraY, cameraZ, entity,
                    distance)) {
                continue;
            }
            float red = ((entity.color() >> 16) & 0xFF) / 255f;
            float green = ((entity.color() >> 8) & 0xFF) / 255f;
            float blue = (entity.color() & 0xFF) / 255f;
            GL11.glColor4f(red, green, blue, 1f);
            GL11.glPushMatrix();
            GL11.glTranslated(entity.x(), entity.y(), entity.z());
            GL11.glRotatef(-entity.yaw(), 0f, 1f, 0f);
            float half = Math.max(0.2f, entity.width()) / 2f;
            box(-half, 0f, -half, half, Math.max(0.4f, entity.height()), half);
            GL11.glPopMatrix();
        }
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    private static boolean strictlyOccluded(WorldSnapshot snapshot, double cameraX,
                                            double cameraY, double cameraZ,
                                            EntitySnapshot entity, double centerDistance) {
        double height = Math.max(0.4f, entity.height());
        double[] offsets = {0.15, height * 0.5, height - 0.15};
        for (double offset : offsets) {
            double toX = entity.x() - cameraX;
            double toY = entity.y() + offset - cameraY;
            double toZ = entity.z() - cameraZ;
            double distance = Math.sqrt(toX * toX + toY * toY + toZ * toZ);
            if (distance < 1.5) {
                continue;
            }
            if (!occluded(snapshot, cameraX, cameraY, cameraZ, toX, toY, toZ, distance)) {
                return false;
            }
        }
        return true;
    }

    private static boolean occluded(WorldSnapshot snapshot, double cameraX, double cameraY,
                                    double cameraZ, double toX, double toY, double toZ,
                                    double distance) {
        double step = 0.25;
        for (double travelled = 1.0; travelled < distance - 0.8; travelled += step) {
            double ratio = travelled / distance;
            int blockX = (int) Math.floor(cameraX + toX * ratio);
            int blockY = (int) Math.floor(cameraY + toY * ratio);
            int blockZ = (int) Math.floor(cameraZ + toZ * ratio);
            if (snapshot.solidAt(blockX, blockY, blockZ)) {
                return true;
            }
        }
        return false;
    }

    private static void box(float x0, float y0, float z0, float x1, float y1, float z1) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex3f(x0, y0, z0); GL11.glVertex3f(x1, y0, z0);
        GL11.glVertex3f(x1, y0, z1); GL11.glVertex3f(x0, y0, z1);
        GL11.glVertex3f(x0, y1, z0); GL11.glVertex3f(x0, y1, z1);
        GL11.glVertex3f(x1, y1, z1); GL11.glVertex3f(x1, y1, z0);
        GL11.glVertex3f(x0, y0, z0); GL11.glVertex3f(x0, y1, z0);
        GL11.glVertex3f(x1, y1, z0); GL11.glVertex3f(x1, y0, z0);
        GL11.glVertex3f(x0, y0, z1); GL11.glVertex3f(x1, y0, z1);
        GL11.glVertex3f(x1, y1, z1); GL11.glVertex3f(x0, y1, z1);
        GL11.glVertex3f(x0, y0, z0); GL11.glVertex3f(x0, y0, z1);
        GL11.glVertex3f(x0, y1, z1); GL11.glVertex3f(x0, y1, z0);
        GL11.glVertex3f(x1, y0, z0); GL11.glVertex3f(x1, y1, z0);
        GL11.glVertex3f(x1, y1, z1); GL11.glVertex3f(x1, y0, z1);
        GL11.glEnd();
    }

    private void buildPending(int budget) {
        BlockAtlas atlas = BlockAtlas.shared();
        boolean textured = atlas.ready();
        int builtCount = 0;
        while (builtCount < budget && !pending.isEmpty()) {
            Chunk chunk = pending.poll();
            int list = GL11.glGenLists(1);
            GL11.glNewList(list, GL11.GL_COMPILE);
            if (textured) {
                atlas.sprite().bind();
                GL11.glEnable(GL11.GL_TEXTURE_2D);
                GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glEnable(GL11.GL_ALPHA_TEST);
                GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glColor3f(1f, 1f, 1f);
            }
            buildChunk(built, chunk.x(), chunk.z(), chunk.sections(), textured);
            GL11.glEndList();
            Integer previous = lists.put(chunk.key(), list);
            if (previous != null) {
                GL11.glDeleteLists(previous, 1);
            }
            builtCount++;
        }
        if (pending.isEmpty() && built != null) {
            Set<Long> current = built.chunks().keySet();
            lists.entrySet().removeIf(entry -> {
                if (current.contains(entry.getKey())) {
                    return false;
                }
                GL11.glDeleteLists(entry.getValue(), 1);
                return true;
            });
        }
    }

    public void dispose() {
        for (int list : lists.values()) {
            GL11.glDeleteLists(list, 1);
        }
        lists.clear();
        pending.clear();
        built = null;
    }

    public int chunkCount() {
        return lists.size();
    }

    /** 准星指着的方块画一圈黑框；调用方已经在 3D 视图里。 */
    public void renderHighlight(int blockX, int blockY, int blockZ) {
        float minX = blockX - 0.002f;
        float minY = blockY - 0.002f;
        float minZ = blockZ - 0.002f;
        float maxX = blockX + 1.002f;
        float maxY = blockY + 1.002f;
        float maxZ = blockZ + 1.002f;
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(0f, 0f, 0f, 0.55f);
        GL11.glLineWidth(2f);
        GL11.glBegin(GL11.GL_LINES);
        edge(minX, minY, minZ, maxX, minY, minZ);
        edge(maxX, minY, minZ, maxX, minY, maxZ);
        edge(maxX, minY, maxZ, minX, minY, maxZ);
        edge(minX, minY, maxZ, minX, minY, minZ);
        edge(minX, maxY, minZ, maxX, maxY, minZ);
        edge(maxX, maxY, minZ, maxX, maxY, maxZ);
        edge(maxX, maxY, maxZ, minX, maxY, maxZ);
        edge(minX, maxY, maxZ, minX, maxY, minZ);
        edge(minX, minY, minZ, minX, maxY, minZ);
        edge(maxX, minY, minZ, maxX, maxY, minZ);
        edge(maxX, minY, maxZ, maxX, maxY, maxZ);
        edge(minX, minY, maxZ, minX, maxY, maxZ);
        GL11.glEnd();
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glDisable(GL11.GL_BLEND);
    }

    private static void edge(float x1, float y1, float z1, float x2, float y2, float z2) {
        GL11.glVertex3f(x1, y1, z1);
        GL11.glVertex3f(x2, y2, z2);
    }

    private static void buildChunk(WorldSnapshot snapshot, int chunkX, int chunkZ, int[][] sections,
                                   boolean textured) {
        int baseX = chunkX * 16;
        int baseZ = chunkZ * 16;
        for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
            int[] section = sections[sectionIndex];
            if (section == null) {
                continue;
            }
            int baseY = (snapshot.minSectionY() + sectionIndex) * 16;
            for (int y = 0; y < 16; y++) {
                int worldY = baseY + y;
                for (int z = 0; z < 16; z++) {
                    int worldZ = baseZ + z;
                    for (int x = 0; x < 16; x++) {
                        int color = section[(y << 8) | (z << 4) | x];
                        if (color == WorldSnapshot.AIR) {
                            continue;
                        }
                        // 最高位是碰撞标记，24..30 是贴图槽
                        int rgb = color & 0xFFFFFF;
                        int blockId = (color >>> WorldSnapshot.BLOCK_SHIFT) & WorldSnapshot.BLOCK_MASK;
                        int worldX = baseX + x;
                        if (textured && BlockTextures.cross(blockId)) {
                            cross(BlockAtlas.shared(), blockId, worldX, worldY, worldZ);
                            continue;
                        }
                        // 只有邻块实心才挡面：草、水这类非实心方块不再把下面的地面剔掉
                        if (!snapshot.solidAt(worldX, worldY + 1, worldZ)
                                && snapshot.blockIdAt(worldX, worldY + 1, worldZ) != blockId) {
                            face(rgb, blockId, 0, 1.00f, textured, false, worldX, worldY + 1, worldZ,
                                    worldX + 1, worldY + 1, worldZ,
                                    worldX + 1, worldY + 1, worldZ + 1, worldX, worldY + 1, worldZ + 1);
                        }
                        if (!snapshot.solidAt(worldX, worldY - 1, worldZ)
                                && snapshot.blockIdAt(worldX, worldY - 1, worldZ) != blockId) {
                            face(rgb, blockId, 1, 0.45f, textured, false, worldX, worldY, worldZ,
                                    worldX, worldY, worldZ + 1,
                                    worldX + 1, worldY, worldZ + 1, worldX + 1, worldY, worldZ);
                        }
                        if (!snapshot.solidAt(worldX, worldY, worldZ + 1)
                                && snapshot.blockIdAt(worldX, worldY, worldZ + 1) != blockId) {
                            face(rgb, blockId, 2, 0.80f, textured, true, worldX, worldY, worldZ + 1,
                                    worldX + 1, worldY, worldZ + 1,
                                    worldX + 1, worldY + 1, worldZ + 1, worldX, worldY + 1, worldZ + 1);
                        }
                        if (!snapshot.solidAt(worldX, worldY, worldZ - 1)
                                && snapshot.blockIdAt(worldX, worldY, worldZ - 1) != blockId) {
                            face(rgb, blockId, 2, 0.80f, textured, true, worldX + 1, worldY, worldZ,
                                    worldX, worldY, worldZ,
                                    worldX, worldY + 1, worldZ, worldX + 1, worldY + 1, worldZ);
                        }
                        if (!snapshot.solidAt(worldX + 1, worldY, worldZ)
                                && snapshot.blockIdAt(worldX + 1, worldY, worldZ) != blockId) {
                            face(rgb, blockId, 2, 0.62f, textured, true, worldX + 1, worldY, worldZ + 1,
                                    worldX + 1, worldY, worldZ,
                                    worldX + 1, worldY + 1, worldZ, worldX + 1, worldY + 1, worldZ + 1);
                        }
                        if (!snapshot.solidAt(worldX - 1, worldY, worldZ)
                                && snapshot.blockIdAt(worldX - 1, worldY, worldZ) != blockId) {
                            face(rgb, blockId, 2, 0.62f, textured, true, worldX, worldY, worldZ,
                                    worldX, worldY, worldZ + 1,
                                    worldX, worldY + 1, worldZ + 1, worldX, worldY + 1, worldZ);
                        }
                    }
                }
            }
        }
    }

    private static void face(int color, int blockId, int faceKind, float shade, boolean textured,
                             boolean flipV,
                             float x1, float y1, float z1, float x2, float y2, float z2,
                             float x3, float y3, float z3, float x4, float y4, float z4) {
        BlockAtlas atlas = BlockAtlas.shared();
        int tile = textured ? atlas.tile(blockId, faceKind) : -1;
        if (tile >= 0) {
            GL11.glColor3f(shade, shade, shade);
        } else {
            GL11.glColor3f(((color >> 16) & 0xFF) / 255f * shade,
                    ((color >> 8) & 0xFF) / 255f * shade,
                    (color & 0xFF) / 255f * shade);
        }
        GL11.glBegin(GL11.GL_QUADS);
        if (textured) {
            int used = Math.max(0, tile);
            float u0 = atlas.u(used);
            float v0 = atlas.v(used);
            float u1 = u0 + atlas.span();
            float v1 = v0 + atlas.span();
            // 侧面两条底边配贴图底行，否则草方块侧面的绿边会跑到下面
            float firstV = flipV ? v1 : v0;
            float lastV = flipV ? v0 : v1;
            GL11.glTexCoord2f(u0, firstV);
            GL11.glVertex3f(x1, y1, z1);
            GL11.glTexCoord2f(u1, firstV);
            GL11.glVertex3f(x2, y2, z2);
            GL11.glTexCoord2f(u1, lastV);
            GL11.glVertex3f(x3, y3, z3);
            GL11.glTexCoord2f(u0, lastV);
            GL11.glVertex3f(x4, y4, z4);
        } else {
            GL11.glVertex3f(x1, y1, z1);
            GL11.glVertex3f(x2, y2, z2);
            GL11.glVertex3f(x3, y3, z3);
            GL11.glVertex3f(x4, y4, z4);
        }
        GL11.glEnd();
    }

    /** 十字植物：两张交叉面片，透明像素交给混合与 alpha 测试。 */
    private static void cross(BlockAtlas atlas, int blockId, float x, float y, float z) {
        int tile = atlas.tile(blockId, 2);
        if (tile < 0) {
            return;
        }
        float u0 = atlas.u(tile);
        float v0 = atlas.v(tile);
        float u1 = u0 + atlas.span();
        float v1 = v0 + atlas.span();
        float a = 0.15f;
        float b = 0.85f;
        GL11.glColor3f(1f, 1f, 1f);
        GL11.glBegin(GL11.GL_QUADS);
        crossQuad(x + a, z + a, x + b, z + b, y, u0, v0, u1, v1);
        crossQuad(x + a, z + b, x + b, z + a, y, u0, v0, u1, v1);
        GL11.glEnd();
    }

    private static void crossQuad(float x1, float z1, float x2, float z2, float y,
                                  float u0, float v0, float u1, float v1) {
        GL11.glTexCoord2f(u0, v1);
        GL11.glVertex3f(x1, y, z1);
        GL11.glTexCoord2f(u1, v1);
        GL11.glVertex3f(x2, y, z2);
        GL11.glTexCoord2f(u1, v0);
        GL11.glVertex3f(x2, y + 1, z2);
        GL11.glTexCoord2f(u0, v0);
        GL11.glVertex3f(x1, y + 1, z1);
    }
}
