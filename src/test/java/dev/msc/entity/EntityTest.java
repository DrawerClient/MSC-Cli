package dev.msc.entity;

import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.play.PlayWire;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 实体侧最容错的两件事：位移的累加规则（{@code VecDeltaCodec}）与角度的换算（{@code Mth}）。
 * 这两处的数都来自 jar 的实测（{@code TRUNCATION_STEPS = 4096.0}、字节 × 360 ÷ 256），
 * 所以钉的是**手算得出的具体值**，不是把实现里的公式再抄一遍。
 */
class EntityTest {
    private static final UUID SAMPLE = UUID.fromString("8a9c0e6a-3f5a-4f6b-9c1d-2e3f40516273");

    private static PlayWire.AddEntity spawned(double x, double y, double z) {
        return new PlayWire.AddEntity(17, SAMPLE, 42, x, y, z,
                new double[]{1.464933162, -4.394799487, 8000.0},
                (byte) -64, (byte) 64, (byte) 32, 0);
    }

    /** {@code add_entity} 的头：位置原样、角度换算成度、速度取 LpVec3 解出来的三轴。 */
    @Test
    void headFromAddEntitySetsPositionAnglesAndVelocity() {
        Entity entity = new ClientEntities().spawn(spawned(1.5, 66.0, -8.5));
        assertEquals(17, entity.id());
        assertEquals(SAMPLE, entity.uuid());
        assertEquals(42, entity.typeId());
        assertEquals(1.5, entity.x());
        assertEquals(66.0, entity.y());
        assertEquals(-8.5, entity.z());
        assertEquals(-90.0F, entity.xRot());
        assertEquals(90.0F, entity.yRot());
        assertEquals(45.0F, entity.headYaw());
        assertEquals(8000.0, entity.velocityZ());
        assertEquals("add_entity", entity.lastUpdate());
        assertFalse(entity.onGround(), "1.21.11 的 add_entity 不带着地位，这里不猜");
    }

    /**
     * 某一轴增量为 0 = 那一轴**没动**：保持原值，连量化都不做。
     * 写成「加 0」的话 z=-8.5 会被抹成 -8.5（看着一样），但 1.5001234 这种就被吸到 1.500244140625，
     * 几十包之后位置就飘了。
     */
    @Test
    void zeroDeltaLeavesThatAxisAlone() {
        Entity entity = new ClientEntities().spawn(spawned(1.5, 66.0, -8.5));
        assertTrue(entity.applyDelta((short) 0, (short) -10, (short) 0));
        assertEquals(1.5, entity.x(), "x 轴增量 0 → 原值一个比特都不动");
        assertEquals(65.99755859375, entity.y(), "(round(66×4096)-10)/4096 = 270326/4096");
        assertEquals(-8.5, entity.z());
    }

    /** 非零那几轴是「基准先乘 4096 取整，再加增量，再除回来」——基准本身也被量化一次。 */
    @Test
    void nonZeroDeltaQuantizesTheBaseThenAdds() {
        Entity entity = new ClientEntities().spawn(spawned(1.5, 66.0, -8.5));
        assertTrue(entity.applyDelta((short) 10, (short) 0, (short) 2048));
        assertEquals(1.50244140625, entity.x(), "(6144+10)/4096");
        assertEquals(66.0, entity.y());
        assertEquals(-8.0, entity.z(), "(-34816+2048)/4096");
    }

    /** 三轴全 0 表达的是「位置没变」，返回值要能叫调用方区分开。 */
    @Test
    void allZeroDeltaMeansNothingMoved() {
        Entity entity = new ClientEntities().spawn(spawned(1.5001234, 66.0, -8.5));
        assertFalse(entity.applyDelta((short) 0, (short) 0, (short) 0));
        assertEquals(1.5001234, entity.x());
        assertEquals(2, entity.updates(), "动过一包还是要记，只是位置没换");
    }

    /** 字节是**绝对方位**，第二包覆盖第一包，不是累加。 */
    @Test
    void rotationOverwritesInsteadOfAccumulating() {
        Entity entity = new ClientEntities().spawn(spawned(1.5, 66.0, -8.5));
        entity.applyRotation((byte) 0, (byte) 64);
        assertEquals(0.0F, entity.yRot());
        assertEquals(90.0F, entity.xRot());
        entity.applyRotation((byte) -128, (byte) 0);
        assertEquals(-180.0F, entity.yRot());
        assertEquals(0.0F, entity.xRot());
    }

    /** {@code Mth.pack/unpackDegrees}：字节 × 360 ÷ 256，来回要对得上（jar 实测的五个点）。 */
    @Test
    void degreesMatchTheJar() {
        assertEquals(-180.0F, Entity.unpackDegrees((byte) -128));
        assertEquals(-90.0F, Entity.unpackDegrees((byte) -64));
        assertEquals(0.0F, Entity.unpackDegrees((byte) 0));
        assertEquals(90.0F, Entity.unpackDegrees((byte) 64));
        assertEquals(178.59375F, Entity.unpackDegrees((byte) 127));
        assertEquals(-128, Entity.packDegrees(-180.0F));
        assertEquals(-64, Entity.packDegrees(-90.0F));
        assertEquals(64, Entity.packDegrees(90.0F));
        assertEquals(127, Entity.packDegrees(178.59375F));
    }

    /** {@code set_entity_data} 索引 0 那枚字节 → 七个标志位。 */
    @Test
    void sharedFlagsComeFromDataIndexZero() {
        ClientEntities entities = new ClientEntities();
        entities.spawn(spawned(1.5, 66.0, -8.5));
        // 0b0000_1010 = bit1 潜行 + bit3 疾跑
        entities.applyData(new PlayWire.EntityData(17, List.of(
                new PlayWire.EntityDataEntry(0, 0, "byte", 10)), PlayWire.STOPPED_CLEAN, 0));
        Entity entity = entities.get(17);
        assertEquals(10, entity.flags());
        assertTrue(entity.crouching());
        assertTrue(entity.sprinting());
        assertFalse(entity.onFire());
        assertFalse(entity.invisible());
        assertTrue(entity.flagLine().contains("潜行"));
    }

    /**
     * 四百包 {@code set_entity_data} 不能只看第一包：撞停的号要逐包累计并在读数里点名，
     * 不然「第一次解得很干净」会把后面全卡在同一个序列化器上这件事藏起来。
     */
    @Test
    void dataStopsAreCountedPerPacketNotPerFirstFrame() {
        ClientEntities entities = new ClientEntities();
        entities.applyData(new PlayWire.EntityData(17, List.of(), PlayWire.STOPPED_CLEAN, 0));
        entities.applyData(new PlayWire.EntityData(17, List.of(), 21, 9));
        entities.applyData(new PlayWire.EntityData(18, List.of(), 21, 4));
        entities.applyData(new PlayWire.EntityData(18, List.of(), PlayWire.STOPPED_TRUNCATED, 0));
        assertEquals(1, entities.cleanDataPackets());
        assertEquals(2, entities.stalledDataPackets());
        assertEquals(1, entities.truncatedDataPackets());
        assertEquals(Map.of(21, 2), entities.stalledSerializers());
        String line = entities.summary();
        assertTrue(line.contains("数据 4（到 0xFF 收尾 1 - 停在没量过宽度的序列化器 2"), line);
        assertTrue(line.contains("帧先到头 1"), line);
        assertTrue(line.contains("停在 21×2"), line);
    }

    /** 表里没有的号：只计数，不凭空造实体。 */
    @Test
    void movesForUnknownIdsOnlyCount() {
        ClientEntities entities = new ClientEntities();
        assertNull(entities.applyMove(new PlayWire.Move(99, true, (short) 4, (short) 0, (short) 0,
                false, (byte) 0, (byte) 0, true)));
        assertEquals(0, entities.size());
        assertEquals(1, entities.unknownMoves());
        assertEquals(List.of(), entities.remove(List.of(99)));
        assertEquals(1, entities.unknownRemovals());
    }

    /** 同号重发（换维度、重生）走「换头」：条目数不变，位姿以最新一包为准。 */
    @Test
    void respawnWithTheSameIdReplacesTheHead() {
        ClientEntities entities = new ClientEntities();
        entities.spawn(spawned(1.5, 66.0, -8.5));
        entities.spawn(new PlayWire.AddEntity(17, UUID.fromString("00000000-0000-0000-0000-000000000001"),
                43, 4.0, 5.0, 6.0, new double[]{0, 0, 0}, (byte) 0, (byte) 0, (byte) 0, 0));
        assertEquals(1, entities.size());
        Entity entity = entities.get(17);
        assertEquals(4.0, entity.x());
        assertEquals(43, entity.typeId());
        assertEquals(UUID.fromString("00000000-0000-0000-0000-000000000001"), entity.uuid());
        assertEquals(2, entities.spawns());
    }

    /** {@code move_entity_pos} 的一帧走完「解字节 → 累加」整条路（帧里 {@code fff6} = -10）。 */
    @Test
    void decodedMovePacketMovesTheEntity() {
        ClientEntities entities = new ClientEntities();
        entities.spawn(spawned(1.5, 66.0, -8.5));
        Entity moved = entities.applyMove(PlayWire.readMovePos(
                PacketBuffer.wrap(fromHex("11" + "000a" + "fff6" + "0800" + "01"))));
        assertEquals(moved, entities.get(17));
        Entity entity = entities.get(17);
        assertEquals(1.50244140625, entity.x());
        assertEquals(65.99755859375, entity.y());
        assertEquals(-8.0, entity.z());
        assertTrue(entity.onGround());
        assertEquals("move_entity", entity.lastUpdate());
    }

    /** 一行读数要说清「在场几个、各包多少、有没有对不上号的」。 */
    @Test
    void summaryCountsWhatHappened() {
        ClientEntities entities = new ClientEntities();
        entities.spawn(spawned(1.5, 66.0, -8.5));
        entities.applyMove(new PlayWire.Move(17, true, (short) 1, (short) 1, (short) 1, false,
                (byte) 0, (byte) 0, true));
        entities.applyMove(new PlayWire.Move(88, true, (short) 1, (short) 1, (short) 1, false,
                (byte) 0, (byte) 0, true));
        String line = entities.summary();
        assertTrue(line.contains("在场 1"), line);
        assertTrue(line.contains("位移包 1"), line);
        assertTrue(line.contains("对不上号的位移 1"), line);
        assertFalse(line.contains("被摘"), line);
    }

    private static byte[] fromHex(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int at = 0; at < bytes.length; at++) {
            bytes[at] = (byte) Integer.parseInt(hex.substring(at * 2, at * 2 + 2), 16);
        }
        return bytes;
    }
}
