package dev.msc.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.lwjgl.opengl.GL11;

/** 方块被破坏时溅出的小贴图碎片：每片取对应方块图集里的一小块，短寿命、受重力。 */
public final class BlockParticles {
    private static final int COUNT = 14;
    private static final double LIFE = 0.8;
    private final List<Particle> particles = new ArrayList<>();
    private final Random random = new Random();

    private static final class Particle {
        private double x;
        private double y;
        private double z;
        private double vx;
        private double vy;
        private double vz;
        private double life;
        private float size;
        private float u;
        private float v;
    }

    public void spawn(int blockX, int blockY, int blockZ, int blockId) {
        int mode = dev.msc.config.GlobalSettings.shared().particleMode();
        if (mode == 2) {
            return;
        }
        int count = mode == 1 ? Math.max(1, COUNT / 3) : COUNT;
        BlockAtlas atlas = BlockAtlas.shared();
        int tile = atlas.tile(blockId, 2);
        if (tile < 0) {
            return;
        }
        float u0 = atlas.u(tile);
        float v0 = atlas.v(tile);
        float maxOffset = Math.max(0f, atlas.span() - 0.09f);
        for (int index = 0; index < count; index++) {
            Particle particle = new Particle();
            particle.x = blockX + 0.25 + random.nextDouble() * 0.5;
            particle.y = blockY + 0.25 + random.nextDouble() * 0.5;
            particle.z = blockZ + 0.25 + random.nextDouble() * 0.5;
            particle.vx = (random.nextDouble() - 0.5) * 3.0;
            particle.vy = 1.5 + random.nextDouble() * 2.5;
            particle.vz = (random.nextDouble() - 0.5) * 3.0;
            particle.life = LIFE * (0.6 + random.nextDouble() * 0.4);
            particle.size = 0.07f + random.nextFloat() * 0.06f;
            particle.u = u0 + random.nextFloat() * maxOffset;
            particle.v = v0 + random.nextFloat() * maxOffset;
            particles.add(particle);
        }
    }

    public void update(double delta) {
        for (int index = particles.size() - 1; index >= 0; index--) {
            Particle particle = particles.get(index);
            particle.life -= delta;
            if (particle.life <= 0) {
                particles.remove(index);
                continue;
            }
            particle.vy -= 18.0 * delta;
            particle.x += particle.vx * delta;
            particle.y += particle.vy * delta;
            particle.z += particle.vz * delta;
        }
    }

    public int size() {
        return particles.size();
    }

    public void render(float yaw) {
        BlockAtlas atlas = BlockAtlas.shared();
        if (particles.isEmpty() || !atlas.ready()) {
            return;
        }
        atlas.sprite().bind();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glDisable(GL11.GL_CULL_FACE);
        float rightX = (float) -Math.cos(Math.toRadians(yaw));
        float rightZ = (float) -Math.sin(Math.toRadians(yaw));
        float uvSize = 0.07f;
        for (Particle particle : particles) {
            float half = particle.size / 2f;
            float x0 = (float) particle.x - rightX * half;
            float z0 = (float) particle.z - rightZ * half;
            float x1 = (float) particle.x + rightX * half;
            float z1 = (float) particle.z + rightZ * half;
            float y0 = (float) particle.y;
            float y1 = y0 + particle.size;
            float u0 = particle.u;
            float v0 = particle.v;
            float u1 = u0 + uvSize;
            float v1 = v0 + uvSize;
            GL11.glColor3f(0.85f, 0.85f, 0.85f);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glTexCoord2f(u0, v1);
            GL11.glVertex3f(x0, y0, z0);
            GL11.glTexCoord2f(u1, v1);
            GL11.glVertex3f(x1, y0, z1);
            GL11.glTexCoord2f(u1, v0);
            GL11.glVertex3f(x1, y1, z1);
            GL11.glTexCoord2f(u0, v0);
            GL11.glVertex3f(x0, y1, z0);
            GL11.glEnd();
        }
    }
}
