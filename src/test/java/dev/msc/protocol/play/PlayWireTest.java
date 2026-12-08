package dev.msc.protocol.play;

import dev.msc.block.BlockChange;
import dev.msc.protocol.packet.PacketBuffer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * play 包的字段的线上摆法：能一眼数清的（心跳、认传送、命令）直接钉 hex，
 * 长的（聊天、客户端信息、进服包）钉「每个字段各占几字节」与读写往返。
 * 这些是 MSC 自己写的形状，服务端认不认由 {@code ProtocolProbe} 拿服务端编解码器再对一遍。
 */
class PlayWireTest {
    /** {@code minecraft:keep_alive} = 一个 long，方向两边一样。 */
    @Test
    void keepAliveIsOneLong() {
        PacketBuffer buffer = new PacketBuffer(16);
        PlayWire.writeKeepAlive(buffer, 0x0102030405060708L);
        assertEquals("0102030405060708", hex(buffer));
        assertEquals(8, buffer.toArray().length);
        assertEquals(0x0102030405060708L, PlayWire.readKeepAliveId(rewind(buffer)));
    }

    /** {@code minecraft:accept_teleportation} = 一个 varint，就是要认的那个传送 id。 */
    @Test
    void acceptTeleportIsOneVarint() {
        PacketBuffer buffer = new PacketBuffer(8);
        PlayWire.writeAcceptTeleport(buffer, 42);
        assertEquals("2a", hex(buffer));
        PacketBuffer big = new PacketBuffer(8);
        PlayWire.writeAcceptTeleport(big, 300);
        assertEquals("ac02", hex(big));
    }

    /** {@code minecraft:ping} 回 {@code pong}：固定 int，不是 varint。 */
    @Test
    void pongIsAFixedWidthInt() {
        PacketBuffer buffer = new PacketBuffer(8);
        PlayWire.writePong(buffer, 0x11223344);
        assertEquals("11223344", hex(buffer));
        assertEquals(0x11223344, PlayWire.readPingId(rewind(buffer)));
    }

    /**
     * {@code minecraft:player_position}：id + 位置 + 位移 + 两个视角 + 相对位掩码。
     * hex 逐段可读：varint id、3 个 double、3 个 double、2 个 float、1 个 int。
     */
    @Test
    void teleportLayoutIsIdThenThreeDoublesThriceThenTwoFloatsThenInt() {
        PacketBuffer buffer = new PacketBuffer(64);
        PlayWire.writeAcceptTeleport(buffer, 42);
        buffer.writeDouble(1.5);
        buffer.writeDouble(66.0);
        buffer.writeDouble(-8.5);
        buffer.writeDouble(0.0);
        buffer.writeDouble(0.0);
        buffer.writeDouble(0.0);
        buffer.writeFloat(90.0F);
        buffer.writeFloat(180.0F);
        buffer.writeInt(0);
        assertEquals("2a"
                + "3ff8000000000000" + "4050800000000000" + "c021000000000000"
                + "0000000000000000".repeat(3)
                + "42b40000" + "43340000"
                + "00000000", hex(buffer));
        assertEquals(1 + 48 + 8 + 4, buffer.toArray().length);

        PlayWire.Teleport read = PlayWire.readTeleport(rewind(buffer));
        assertEquals(42, read.id());
        assertEquals(1.5, read.x());
        assertEquals(66.0, read.y());
        assertEquals(-8.5, read.z());
        assertEquals(0.0, read.moveY());
        assertEquals(90.0F, read.yRot());
        assertEquals(180.0F, read.xRot());
        assertEquals(0, read.relatives());
        assertEquals("id=42 位置=(1.500, 66.000, -8.500) 视角=90.0/180.0 相对位=0x00000000",
                PlayWire.describe(read));
    }

    /** {@code minecraft:chat_command} 只有一个 utf，而且线上**没有前导斜杠**。 */
    @Test
    void chatCommandIsBareUtf() {
        PacketBuffer buffer = new PacketBuffer(64);
        PlayWire.writeChatCommand(buffer, "time query day");
        byte[] written = buffer.toArray();
        assertEquals("time query day".length(), written[0], "varint 前缀是 UTF-8 字节数");
        assertEquals(1 + "time query day".length(), written.length);
        // 中文按 UTF-8 字节计：7 个汉字 = 21 字节前缀，不是 7
        assertEquals(21, PlayWire.utf8Length("这条命令不存在"));
    }

    /** {@code minecraft:chat_ack} = 一个 varint（已接受的消息数）。 */
    @Test
    void chatAckIsOneVarint() {
        PacketBuffer buffer = new PacketBuffer(8);
        PlayWire.writeChatAck(buffer, 0);
        assertEquals("00", hex(buffer));
        buffer = new PacketBuffer(8);
        PlayWire.writeChatAck(buffer, 20);
        assertEquals("14", hex(buffer));
    }

    /** {@code minecraft:chunk_batch_received} = 一个 float（每 tick 收了几块）。 */
    @Test
    void chunkBatchReceivedIsAFloat() {
        PacketBuffer buffer = new PacketBuffer(8);
        PlayWire.writeChunkBatchReceived(buffer, 1.0F);
        assertEquals("3f800000", hex(buffer));
    }

    /**
     * {@code minecraft:chat} 无签名写法：正文 utf、时间戳 long、salt long、签名 false、
     * 已阅清单 = offset 0 + 3 字节位图 + 校验 0。字段一多，顺序错一位就整包废掉，所以逐段数。
     */
    @Test
    void unsignedChatHasTheDocumentedFieldWidths() {
        PacketBuffer buffer = new PacketBuffer(64);
        PlayWire.writeUnsignedChat(buffer, "hi", 1_700_000_000_000L, 0x0102030405060708L);
        byte[] written = buffer.toArray();
        // 1(前缀) + 2(hi) + 8(时间戳) + 8(salt) + 1(无签名) + 1(offset) + 3(位图) + 1(校验)
        assertEquals(25, written.length);
        assertEquals("026869" + String.format("%016x", 1_700_000_000_000L) + "0102030405060708"
                + "00" + "00" + "000000" + "00", hex(buffer));

        PacketBuffer read = rewind(buffer);
        assertEquals("hi", read.readString());
        assertEquals(1_700_000_000_000L, read.readLong());
        assertEquals(0x0102030405060708L, read.readLong());
        assertFalse(read.readBoolean(), "签名段是 false，后面不该有 256 字节");
        assertEquals(0, read.readVarInt(), "已阅清单 offset");
        assertEquals(3, read.readBytes(3).length, "位图宽度 = (20+7)/8 = 3");
        assertEquals(0, read.readByte());
        assertEquals(0, read.readableBytes(), "写完正好见底，没多也没少");
    }

    /**
     * 同一包带签名写法：只多「签名段 = true + 256 字节裸签名」，别的一个字节都不动。
     * {@code ServerboundChatPacket} 读的是 {@code readNullable(MessageSignature::read)}，
     * 而 {@code MessageSignature.read} 是定长 256、不带长度前缀 —— 多写一枚 varint 就整包错位。
     */
    @Test
    void signedChatOnlyFlipsTheSignatureFlagAndAdds256Bytes() {
        byte[] signature = new byte[256];
        for (int index = 0; index < signature.length; index++) {
            signature[index] = (byte) index;
        }
        PacketBuffer unsigned = new PacketBuffer(400);
        PlayWire.writeUnsignedChat(unsigned, "hi", 1_700_000_000_000L, 0x0102030405060708L);
        PacketBuffer signed = new PacketBuffer(400);
        PlayWire.writeSignedChat(signed, "hi", 1_700_000_000_000L, 0x0102030405060708L, signature);

        byte[] plain = unsigned.toArray();
        byte[] withSignature = signed.toArray();
        // 那枚 bool 两边都有（false/true 各占一字节），多的只有 256 字节签名本身
        assertEquals(plain.length + 256, withSignature.length, "无签名那包 25 字节，带签名就是 281 字节");
        assertEquals(25, plain.length);

        PacketBuffer read = rewind(signed);
        assertEquals("hi", read.readString());
        assertEquals(1_700_000_000_000L, read.readLong(), "线上时间戳是毫秒");
        assertEquals(0x0102030405060708L, read.readLong());
        assertTrue(read.readBoolean(), "签名段是 true");
        byte[] back = read.readBytes(256);
        assertEquals(256, back.length);
        assertEquals(0, java.util.Arrays.compareUnsigned(signature, back));
        assertEquals(0, read.readVarInt());
        assertEquals(3, read.readBytes(3).length);
        assertEquals(0, read.readByte());
        assertEquals(0, read.readableBytes());
    }

    /** 签名长度不对就不写：宁可抛，也别把半截签名塞进线上让服务端验一枚错位的摘要。 */
    @Test
    void signedChatRejectsAWrongLengthSignature() {
        PacketBuffer buffer = new PacketBuffer(400);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> PlayWire.writeSignedChat(buffer, "hi", 1_700_000_000_000L, 1L, new byte[64]));
        assertTrue(failure.getMessage().contains("64"), failure.getMessage());
        assertEquals(0, buffer.toArray().length, "抛之前不该已经写出去半包");
    }

    /**
     * {@code minecraft:chat_session_update}：会话 UUID + 到期毫秒 + varint 长公钥 + varint 长签章。
     * 顺序照 {@code RemoteChatSession$Data.write → ProfilePublicKey$Data.write}，
     * 里面**没有**玩家 UUID、也没有私钥 —— 少写或多写一段，服务端都会把它当畸形包。
     */
    @Test
    void chatSessionUpdateIsUuidExpiryKeyThenSignature() {
        UUID session = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
        byte[] der = {(byte) 0x30, (byte) 0x82, 0x01, 0x22};
        byte[] keySignature = {0x0a, 0x0b, 0x0c};
        PacketBuffer buffer = new PacketBuffer(64);
        PlayWire.writeChatSessionUpdate(buffer, session, 1_700_000_999_000L, der, keySignature);

        assertEquals("00112233445566778899aabbccddeeff"
                + String.format("%016x", 1_700_000_999_000L)
                + "04" + "30820122"
                + "03" + "0a0b0c", hex(buffer));

        PacketBuffer read = rewind(buffer);
        assertEquals(session, read.readUuid());
        assertEquals(1_700_000_999_000L, read.readLong());
        assertEquals(4, read.readVarInt());
        assertEquals("30820122", hex(read.readBytes(4)));
        assertEquals(3, read.readVarInt());
        assertEquals("0a0b0c", hex(read.readBytes(3)));
        assertEquals(0, read.readableBytes());
    }

    /** {@code minecraft:client_information} 的字段序照 {@code ClientInformation.write}。 */
    @Test
    void clientInformationFieldOrder() {
        PacketBuffer buffer = new PacketBuffer(64);
        PlayWire.writeClientInformation(buffer, "zh-cn", 8, 0, true);
        assertEquals("05" + hexOf("zh-cn") + "08" + "00" + "01" + "00" + "01" + "00" + "00" + "00", hex(buffer));
        assertEquals(14, buffer.toArray().length, "1+5 lang + 1 视距 + 1 可见性 + 1 配色 + 1 皮肤位"
                + " + 1 主手 + 1 过滤 + 1 列表 + 1 粒子");

        PacketBuffer read = rewind(buffer);
        assertEquals("zh-cn", read.readString());
        assertEquals(8, read.readByte());
        assertEquals(0, read.readVarInt());
        assertTrue(read.readBoolean());
        assertEquals(0, read.readByte());
        assertEquals(1, read.readVarInt(), "主手");
        assertFalse(read.readBoolean());
        assertFalse(read.readBoolean());
        assertEquals(0, read.readVarInt());
        assertEquals(0, read.readableBytes());
    }

    /**
     * {@code minecraft:login}：解到 gameType 就停。这里按服务端写入顺序造一条，
     * 检查每个字段落在正确的位置上，尾巴留字节也不报错。
     */
    @Test
    void loginDecodesUpToGameType() {
        PacketBuffer buffer = new PacketBuffer(256);
        buffer.writeInt(7);
        buffer.writeBoolean(false);
        buffer.writeVarInt(2);
        buffer.writeString("minecraft:overworld");
        buffer.writeString("minecraft:the_nether");
        buffer.writeVarInt(20);
        buffer.writeVarInt(4);
        buffer.writeVarInt(4);
        buffer.writeBoolean(false);
        buffer.writeBoolean(true);
        buffer.writeBoolean(false);
        buffer.writeVarInt(0);
        buffer.writeString("minecraft:overworld");
        buffer.writeLong(1234567890123L);
        buffer.writeVarInt(1);
        buffer.writeInt(1234); // 后面的字段本轮不解，留着证明「停在 gameType」而不是读崩

        PlayWire.Login login = PlayWire.readLogin(rewind(buffer));
        assertEquals(7, login.playerId());
        assertFalse(login.hardcore());
        assertEquals(List.of("minecraft:overworld", "minecraft:the_nether"), login.levels());
        assertEquals(20, login.maxPlayers());
        assertEquals(4, login.chunkRadius());
        assertEquals(4, login.simulationDistance());
        assertFalse(login.reducedDebugInfo());
        assertTrue(login.showDeathScreen());
        assertFalse(login.doLimitedCrafting());
        assertEquals(0, login.dimensionType());
        assertEquals("minecraft:overworld", login.dimension());
        assertEquals(1234567890123L, login.seed());
        assertEquals(1, login.gameType());
        assertEquals("creative", PlayWire.gameTypeName(login.gameType()));
        assertEquals("未知(9)", PlayWire.gameTypeName(9));
    }

    /** {@code minecraft:system_chat} = 组件 + overlay 位；空组件（只有一个 00）是合法输入。 */
    @Test
    void systemChatReadsComponentThenOverlayFlag() {
        PacketBuffer buffer = new PacketBuffer(64);
        byte[] component = plainComponent("[MSC] 说话");
        buffer.writeBytes(component);
        buffer.writeBoolean(true);
        assertEquals(11 + "[MSC] 说话".getBytes(StandardCharsets.UTF_8).length, component.length,
                "0a + 08 + u16 名长 + text + u16 串长 + 正文 + 00");

        PlayWire.Chat chat = PlayWire.readSystemChat(rewind(buffer));
        assertEquals("[MSC] 说话", chat.text());
        assertTrue(chat.overlay(), "overlay=true 是 actionbar，不进聊天框");

        PacketBuffer empty = new PacketBuffer(8);
        empty.writeByte(0x00);
        empty.writeBoolean(false);
        PlayWire.Chat none = PlayWire.readSystemChat(rewind(empty));
        assertEquals("", none.text());
        assertFalse(none.overlay());
    }

    /**
     * {@code minecraft:player_chat}：签名消息只解到正文，后面的尾巴如实报字节数。
     * 一帧一个包，尾巴留着不会污染下一包，所以宁可少解也不猜。
     */
    @Test
    void playerChatStopsAfterTheMessageAndReportsTheTail() {
        UUID sender = UUID.nameUUIDFromBytes("OfflinePlayer:MscProbePlayer".getBytes(StandardCharsets.UTF_8));
        PacketBuffer buffer = new PacketBuffer(64);
        buffer.writeVarInt(3);
        buffer.writeUuid(sender);
        buffer.writeVarInt(0);
        buffer.writeBoolean(false);
        buffer.writeString("你好 MSC");
        buffer.writeLong(1_700_000_000_000L);
        buffer.writeLong(7L);

        PlayWire.SignedChat read = PlayWire.readPlayerChat(rewind(buffer));
        assertEquals(3, read.globalIndex());
        assertEquals(sender, read.sender());
        assertEquals("你好 MSC", read.message());
        assertEquals(16, read.unparsedBytes(), "时间戳 8 + salt 8 留在尾巴上");
        assertEquals("12e0964f-dd2e-3d54-9f28-5300084b183c", sender.toString());
    }

    /** {@code minecraft:player_abilities} 首字节的 bit1 = 能不能飞。 */
    @Test
    void abilityFlagsBitOneIsMayfly() {
        assertTrue(PlayWire.readAbilityCanFly(PacketBuffer.wrap(new byte[] {0x02})));
        assertFalse(PlayWire.readAbilityCanFly(PacketBuffer.wrap(new byte[] {0x00})));
        assertTrue(PlayWire.readAbilityCanFly(PacketBuffer.wrap(new byte[] {0x06})), "飞 + 创造位也不影响");
    }

    /** {@code minecraft:custom_payload} = 通道名 utf + 原样字节，插件通道以后走这里。 */
    @Test
    void customPayloadKeepsRawBytes() {
        PacketBuffer buffer = new PacketBuffer(64);
        PlayWire.writeCustomPayload(buffer, "msc:probe", new byte[] {(byte) 0xAB, 0x01});
        byte[] written = buffer.toArray();
        assertEquals(1 + "msc:probe".length() + 2, written.length);
        PacketBuffer read = rewind(buffer);
        assertEquals("msc:probe", read.readString());
        assertEquals("ab01", hex(read.readBytes(2)));
        assertEquals(0, read.readableBytes());
    }

    /**
     * {@code minecraft:move_player_pos} = 3 个 double + 1 枚标志位（共 25 字节）。
     * 位是 {@code packFlags} 来的：bit0 着地、bit1 水平碰撞，所以「着地且碰撞」是 0x03 而不是 0x02。
     */
    @Test
    void movePosIsThreeDoublesThenOneFlagByte() {
        PacketBuffer buffer = new PacketBuffer(32);
        PlayWire.writeMovePos(buffer, 1.5, 66.0, -8.5, true, false);
        assertEquals("3ff8000000000000" + "4050800000000000" + "c021000000000000" + "01", hex(buffer));
        assertEquals(25, buffer.toArray().length);

        PacketBuffer both = new PacketBuffer(32);
        PlayWire.writeMovePos(both, 0.0, 0.0, 0.0, true, true);
        assertEquals("03", hex(both.toArray()).substring(48), "着地=bit0、水平碰撞=bit1");

        PacketBuffer none = new PacketBuffer(32);
        PlayWire.writeMovePos(none, 0.0, 0.0, 0.0, false, false);
        assertEquals("00", hex(none.toArray()).substring(48));
    }

    /** {@code move_player_pos_rot} = 位置三个 double，紧跟 yRot、xRot 两个 float，最后才是标志位（33 字节）。 */
    @Test
    void movePosRotPutsTheTwoAnglesBeforeTheFlag() {
        PacketBuffer buffer = new PacketBuffer(40);
        PlayWire.writeMovePosRot(buffer, 1.5, 66.0, -8.5, 90.0F, -45.0F, false, true);
        assertEquals("3ff8000000000000" + "4050800000000000" + "c021000000000000"
                + "42b40000" + "c2340000" + "02", hex(buffer));
        assertEquals(33, buffer.toArray().length, "24 + 8 + 1");
    }

    /** {@code move_player_rot} 不报位置：只给两个 float 加标志位，位置一个字都不动。 */
    @Test
    void moveRotSendsAnglesOnly() {
        PacketBuffer buffer = new PacketBuffer(16);
        PlayWire.writeMoveRot(buffer, -170.0F, 12.5F, true, false);
        assertEquals(9, buffer.toArray().length, "2 个 float + 1 字节标志位");
        assertEquals("01", hex(buffer).substring(16));

        PacketBuffer read = rewind(buffer);
        assertEquals(-170.0F, read.readFloat());
        assertEquals(12.5F, read.readFloat());
        assertEquals(1, read.readByte());
        assertEquals(0, read.readableBytes());
    }

    /** {@code move_player_status_only} 只剩一枚标志位 —— 单独报「着地」用，不能顺手多写一个字。 */
    @Test
    void moveStatusOnlyIsASingleFlagByte() {
        PacketBuffer buffer = new PacketBuffer(8);
        PlayWire.writeMoveStatusOnly(buffer, true, true);
        assertEquals("03", hex(buffer));
        assertEquals(1, buffer.toArray().length);
    }

    /**
     * {@code minecraft:player_command} = 三个 varint。动作序号是 {@code Action} 枚举的位置，
     * 起飞在 1.21.11 是 6（START_FALL_FLYING），这一个数错了服务端只会当没发生。
     */
    @Test
    void playerCommandIsThreeVarIntsAndTheActionOrdinalMatters() {
        PacketBuffer buffer = new PacketBuffer(16);
        PlayWire.writePlayerCommand(buffer, 7, 6, 0);
        assertEquals("070600", hex(buffer));

        PacketBuffer wide = new PacketBuffer(16);
        PlayWire.writePlayerCommand(wide, 300, 1, 4);
        assertEquals("ac02" + "01" + "04", hex(wide));

        PacketBuffer read = rewind(wide);
        assertEquals(300, read.readVarInt());
        assertEquals(1, read.readVarInt(), "1 = START_SPRINTING，不是随便一个数");
        assertEquals(4, read.readVarInt());
        assertEquals(0, read.readableBytes());
    }

    /**
     * {@code minecraft:add_entity}。帧是按 {@code ClientboundAddEntityPacket} 的字节码一段段拼的：
     * varint id、16 字节 UUID、varint 类型号、3 个 double、jar 实测的 LpVec3
     * （{@code (1.5,-4.25,8000) → 1400fffcffdad00f}，见 {@code wire3.log} 第 7 行）、三枚角度字节、varint data。
     */
    @Test
    void addEntityIsIdUuidTypePositionLpVec3AnglesThenData() {
        PlayWire.AddEntity spawned = PlayWire.readAddEntity(frame("11"
                + "8a9c0e6a3f5a4f6b9c1d2e3f40516273" + "2a"
                + "3ff8000000000000" + "4050800000000000" + "c021000000000000"
                + "1400fffcffdad00f" + "c0" + "40" + "20" + "00"));
        assertEquals(17, spawned.id());
        assertEquals(UUID.fromString("8a9c0e6a-3f5a-4f6b-9c1d-2e3f40516273"), spawned.uuid());
        assertEquals(42, spawned.typeId(), "类型号是注册表下标，名字要另查表");
        assertEquals(1.5, spawned.x());
        assertEquals(66.0, spawned.y());
        assertEquals(-8.5, spawned.z());
        assertEquals(3, spawned.movement().length);
        assertEquals(1.464933162, spawned.movement()[0], 1.0E-6);
        assertEquals(-4.394799487, spawned.movement()[1], 1.0E-6);
        assertEquals(8000.0, spawned.movement()[2], 1.0E-6);
        assertEquals(-64, spawned.xRot());
        assertEquals(64, spawned.yRot());
        assertEquals(32, spawned.yHeadRot());
        assertEquals(0, spawned.data());
    }

    /**
     * {@code move_entity_pos} = varint + 3 枚 short + bool。
     * 三枚 short 是**有符号**的：{@code fff6} 是 -10，不是 65526。
     */
    @Test
    void movePosIsThreeSignedShortsAndAGroundFlag() {
        PlayWire.Move move = PlayWire.readMovePos(frame("11" + "000a" + "fff6" + "0800" + "01"));
        assertEquals(17, move.id());
        assertTrue(move.hasPosition());
        assertFalse(move.hasRotation(), "这一包压根没有角度字段");
        assertEquals(10, move.deltaX());
        assertEquals(-10, move.deltaY());
        assertEquals(2048, move.deltaZ());
        assertTrue(move.onGround());
    }

    /** {@code move_entity_rot} = varint + 2 枚 byte + bool；位置那三段一个字节都没有。 */
    @Test
    void moveRotCarriesAnglesOnly() {
        PlayWire.Move move = PlayWire.readMoveRot(frame("11" + "40" + "c0" + "00"));
        assertFalse(move.hasPosition());
        assertTrue(move.hasRotation());
        assertEquals(0, move.deltaX());
        assertEquals(64, move.yRot());
        assertEquals(-64, move.xRot());
        assertFalse(move.onGround());
    }

    /** {@code move_entity_pos_rot} = 上面两包合体：3 枚 short 在前、2 枚 byte 在后、bool 收尾。 */
    @Test
    void movePosRotPutsTheShortsBeforeTheAngleBytes() {
        PlayWire.Move move = PlayWire.readMovePosRot(frame("11" + "000a" + "fff6" + "0800" + "40" + "c0" + "01"));
        assertTrue(move.hasPosition());
        assertTrue(move.hasRotation());
        assertEquals(-10, move.deltaY());
        assertEquals(64, move.yRot());
        assertEquals(-64, move.xRot());
        assertTrue(move.onGround());
    }

    /** {@code minecraft:rotate_head} = varint + 一枚 byte。 */
    @Test
    void rotateHeadIsIdThenOneByte() {
        PlayWire.HeadYaw head = PlayWire.readRotateHead(frame("11" + "c0"));
        assertEquals(17, head.id());
        assertEquals(-64, head.yHeadRot());
    }

    /** {@code minecraft:set_entity_motion} = varint + LpVec3（{@code (100,200,300) → a4aafffdaaa64b}，jar 实测）。 */
    @Test
    void setEntityMotionIsIdThenALowPrecisionVector() {
        PlayWire.Motion motion = PlayWire.readSetEntityMotion(frame("11" + "a4aafffdaaa64b"));
        assertEquals(17, motion.id());
        assertEquals(100.0, motion.movement()[0], 1.0E-6);
        assertEquals(200.0, motion.movement()[1], 1.0E-6);
        assertEquals(300.0, motion.movement()[2], 1.0E-6);
    }

    /** {@code minecraft:remove_entities} = {@code readIntIdList}：varint 个数 + 逐个 varint。 */
    @Test
    void removeEntitiesIsACountThenThatManyVarInts() {
        assertEquals(List.of(1, 17, 300), PlayWire.readRemoveEntities(frame("03" + "01" + "11" + "ac02")));
        assertEquals(List.of(), PlayWire.readRemoveEntities(frame("00")));
    }

    /** 包说有三个号却只带来一个：照读到的返回，不抛异常把整条连接带崩。 */
    @Test
    void removeEntitiesStopsWhenTheFrameRunsDry() {
        assertEquals(List.of(5), PlayWire.readRemoveEntities(frame("02" + "05")));
    }

    /**
     * {@code minecraft:set_entity_data} 的全已知一路：byte 索引 + varint 序列化器号 + 值，0xFF 收尾。
     * 号按 1.21.11 的 {@code EntityDataSerializers.<clinit>} 注册顺序（BYTE=0、FLOAT=3、STRING=4、BOOLEAN=8）。
     */
    @Test
    void entityDataReadsEveryItemUntilTheTerminator() {
        PlayWire.EntityData data = PlayWire.readSetEntityData(frame("11"
                + "00" + "00" + "06"
                + "01" + "03" + "41a00000"
                + "02" + "01" + "9601"
                + "03" + "04" + "02" + "6869"
                + "04" + "08" + "01"
                + "ff"));
        assertEquals(17, data.id());
        assertEquals(PlayWire.STOPPED_CLEAN, data.stoppedAtSerializer());
        assertEquals(0, data.unparsedBytes());
        assertEquals(5, data.entries().size());
        assertEquals(List.of(0, 1, 2, 3, 4), data.entries().stream().map(PlayWire.EntityDataEntry::index).toList());
        assertEquals("byte", data.entries().get(0).serializerName());
        assertEquals(6, data.entries().get(0).value());
        assertEquals(20.0F, data.entries().get(1).value());
        assertEquals(150, data.entries().get(2).value());
        assertEquals("hi", data.entries().get(3).value());
        assertEquals(Boolean.TRUE, data.entries().get(4).value());
    }

    /**
     * 撞上没量过宽度的序列化器（COMPONENT=5）就**停下**：剩下的原样按字节数报出来。
     * 这条是防线 —— 拿猜的宽度往下读，后面每一项都会读歪，而歪掉的读数看上去是正常的。
     */
    @Test
    void entityDataStopsAtAnUnknownSerializerAndReportsTheRest() {
        PlayWire.EntityData data = PlayWire.readSetEntityData(frame("11"
                + "00" + "00" + "02"
                + "06" + "05" + "0a" + "00" + "ff"));
        assertEquals(1, data.entries().size());
        assertEquals(2, data.entries().get(0).value());
        assertEquals(5, data.stoppedAtSerializer());
        assertEquals(3, data.unparsedBytes(), "停下的那一刻还剩 0a 00 ff 三字节");
    }

    /**
     * 剩下几项的形状各有实测出处：BLOCK_POS 是 jar 实测的 long（{@code (1,2,3)=0000004000003002}）、
     * ROTATIONS 是**三个 float**（{@code c28000004280000042000000} = -64/64/32 度，不是旧版三枚字节）、
     * 两个 optional 各自 0=空。
     */
    @Test
    void entityDataKnowsTheMeasuredWidths() {
        PlayWire.EntityData data = PlayWire.readSetEntityData(frame("11"
                + "0a" + "0a" + "0000004000003002"
                + "0b" + "0b" + "01" + "0000000000000fff"
                + "0c" + "0b" + "00"
                + "0d" + "13" + "8c01"
                + "0e" + "13" + "00"
                + "0f" + "09" + "c28000004280000042000000"
                + "ff"));
        assertEquals(PlayWire.STOPPED_CLEAN, data.stoppedAtSerializer());
        assertEquals(6, data.entries().size());
        assertEquals(new PacketBuffer.BlockPosition(1, 2, 3), data.entries().get(0).value());
        assertEquals(new PacketBuffer.BlockPosition(0, -1, 0), data.entries().get(1).value());
        assertNull(data.entries().get(2).value(), "bool=0 是「没有坐标」");
        assertEquals(139, data.entries().get(3).value(), "OPTIONAL_UNSIGNED_INT 写的是值 +1");
        assertNull(data.entries().get(4).value());
        assertEquals(List.of(-64.0F, 64.0F, 32.0F), asFloats((float[]) data.entries().get(5).value()));
    }

    /** 帧到头都没见 0xFF：不算「解完了」，也不抛。 */
    @Test
    void entityDataMarksATruncatedFrame() {
        PlayWire.EntityData data = PlayWire.readSetEntityData(frame("11" + "00" + "00" + "01"));
        assertEquals(1, data.entries().size());
        assertEquals(PlayWire.STOPPED_TRUNCATED, data.stoppedAtSerializer());
    }

    /** {@code minecraft:block_update} = 8 字节 BlockPos long + varint 状态号（两段的数都来自 jar 实测）。 */
    @Test
    void blockUpdateIsAPackedPositionThenAStateVarInt() {
        BlockChange first = PlayWire.readBlockUpdate(frame("0000193ffff38040" + "0a"));
        assertEquals(new PacketBuffer.BlockPosition(100, 64, -200), first.pos());
        assertEquals(10, first.stateId());

        BlockChange wide = PlayWire.readBlockUpdate(frame("8d8f205c9c37ffc0" + "ac02"));
        assertEquals(new PacketBuffer.BlockPosition(-29999999, -64, 29999999), wide.pos());
        assertEquals(300, wide.stateId());
    }

    /**
     * {@code minecraft:entity_position_sync} 的 58 字节用的是 **2026-12-02 本机 Paper 抓来的真帧**
     * （{@code build-out/probe-entity.log} 里那条 {@code 原始帧 = 3c + 0023...}）：
     * varint 实体号 + {@code Vec3} 位置（3×double）+ {@code Vec3} 速度（3×double）+ float yRot
     * + float xRot + bool 着地。下面这些数不是从 MSC 自己的读法回抄的，是拿 Node 的 DataView
     * 独立解出来再钉进来的，所以这条用例真能证明宽度读对了。
     */
    @Test
    void entityPositionSyncMatchesALiveFrame() {
        PacketBuffer body = frame("01" + "4022f650a7bb108a" + "404ad69600d7eda9" + "401dda25db51e85b"
                + "0000000000000000" + "bf747b007a3f6cc9" + "0000000000000000" + "43246952" + "00000000"
                + "00");
        PlayWire.PositionSync sync = PlayWire.readEntityPositionSync(body);

        assertEquals(1, sync.id());
        assertEquals(9.481084100327525, sync.position()[0]);
        assertEquals(53.67645273726823, sync.position()[1]);
        assertEquals(7.463035036920782, sync.position()[2]);
        assertEquals(0.0, sync.movement()[0]);
        assertEquals(-0.005000116219856917, sync.movement()[1]);
        assertEquals(0.0, sync.movement()[2]);
        assertEquals(164.41140747070312F, sync.yRot());
        assertEquals(0.0F, sync.xRot());
        assertFalse(sync.onGround());
        assertEquals(0, body.readableBytes());
    }

    /**
     * {@code minecraft:itemstack}（{@code set_slot} 里那枚）：varint 数量 + varint 物品号 + 补丁。
     * 六条帧全是服务端编码器写出来的原样字节，见 {@code build-out/shape-probe2.log} 第 520～565 行。
     * 数量 0 就是空栈，<b>后面不再跟物品号</b> —— 空气 x1 也只写一个 {@code 00}。
     */
    @Test
    void itemStackMatchesTheFramesTheServerEncoderProduced() {
        PlayWire.WireItem stone = PlayWire.readItemStack(frame("01010000"));
        assertEquals(1, stone.count());
        assertEquals(1, stone.itemId());
        assertEquals("minecraft:stone", stone.id());
        assertTrue(stone.complete());
        assertEquals(0, stone.unparsedBytes());

        PlayWire.WireItem air = PlayWire.readItemStack(frame("00"));
        assertTrue(air.isEmpty());
        assertEquals(0, air.count());
        assertEquals(-1, air.itemId(), "count<=0 即空栈：线上没有物品号");
        assertEquals(PlayWire.STOPPED_CLEAN, air.stoppedAtComponent());

        PlayWire.WireItem sword = PlayWire.readItemStack(frame("01a3070000"));
        assertEquals(931, sword.itemId());
        assertEquals("minecraft:iron_sword", sword.id());
        assertTrue(sword.added().isEmpty());
        assertTrue(sword.removed().isEmpty());

        // 数量是 varint：127 一字节，128 两字节，后面的物品号跟着挪一位
        assertEquals(127, PlayWire.readItemStack(frame("7f010000")).count());
        PlayWire.WireItem many = PlayWire.readItemStack(frame("8001010000"));
        assertEquals(128, many.count());
        assertEquals("minecraft:stone", many.id());
    }

    /**
     * 组件补丁 = varint 加项数 + varint 去项数 + 逐加项「varint 类型号 + 值」+ 逐去项「varint 类型号」。
     * 值<b>不带头长度</b>，所以宽度只能问量过的表（{@link ItemComponents}）：
     * {@code damage}=varint、{@code max_damage} 只在去项里出现、{@code custom_name}=一整段网络 NBT 字符串。
     */
    @Test
    void itemStackPatchReadsMeasuredComponentsInOrder() {
        PlayWire.WireItem damaged = PlayWire.readItemStack(frame("01a30701000303"));
        assertEquals(List.of(3), damaged.added().stream().map(PlayWire.Component::typeId).toList());
        assertEquals("minecraft:damage", damaged.added().get(0).name());
        assertEquals(3, damaged.added().get(0).value());
        assertEquals(PlayWire.STOPPED_CLEAN, damaged.stoppedAtComponent());
        assertEquals(0, damaged.unparsedBytes());

        PlayWire.WireItem named = PlayWire.readItemStack(frame("01a307010006080006e5908de5ad97"));
        assertEquals("名字", named.added().get(0).value(), "custom_name 的 9 字节就是一个无名网络 NBT 字符串标签");
        assertEquals(0, named.unparsedBytes());

        PlayWire.WireItem stripped = PlayWire.readItemStack(frame("03a307000102"));
        assertEquals(3, stripped.count());
        assertEquals(List.of(2), stripped.removed());
        assertTrue(stripped.added().isEmpty());
        assertEquals(PlayWire.STOPPED_CLEAN, stripped.stoppedAtComponent());

        // utf 型：#10 item_model 写的是 varint 长度 + UTF-8（服务端帧第 586 行，26 字节）
        PlayWire.WireItem model = PlayWire.readItemStack(frame("010101000a146d696e6563726166743a746573745f6d6f64656c"));
        assertEquals("minecraft:item_model", model.added().get(0).name());
        assertEquals("minecraft:test_model", model.added().get(0).value());
        assertEquals(0, model.unparsedBytes());

        // 枚举型在线上就是一枚 varint 序号（Rarity.EPIC=3），名字留在服务端枚举里
        assertEquals(3, PlayWire.readItemStack(frame("010101000c03")).added().get(0).value());
        assertEquals(9, PlayWire.readItemStack(frame("05a30701001309")).added().get(0).value());
        assertEquals(16, PlayWire.readItemStack(frame("011c01000110")).added().get(0).value());
    }

    /**
     * 没量过宽度的类型（{@code lore} 这类集合组件的宽度只在空表上取过样）一律<b>停下并报状态</b>：
     * 物品号与数量在补丁之前，永远读得到；补丁里读到第几项、剩几字节，原样交出去。
     */
    @Test
    void itemStackStopsAtAnUnmeasuredComponentInsteadOfGuessingItsWidth() {
        PlayWire.WireItem lore = PlayWire.readItemStack(frame("01a30701000b00"));
        assertEquals("minecraft:iron_sword", lore.id());
        assertEquals(11, lore.stoppedAtComponent(), "#11 = minecraft:lore，宽度没量过");
        assertFalse(lore.complete());
        assertTrue(lore.added().isEmpty());
        assertEquals(1, lore.unparsedBytes(), "停在类型号之后，值的一个字节没动");

        assertNull(ItemComponents.of(11), "表里没登记 = 读不了，不是读成 0");
        assertEquals(3, ItemComponents.of(3).id(), "#3 = minecraft:damage，量过宽度才进表");
    }

    /**
     * {@code minecraft:food}(#23) 与 {@code minecraft:consumable}(#24) 是「按住几 tick 结算」唯一的凭据，
     * 字节全来自活服务端普查（{@code build-out/shape-probe18.log} 的 {@code 组件=} 那一段）：
     * 苹果 {@code 3fcccccd019c050100}、干海带 {@code 3f4ccccd019c050100}、牛奶 {@code 3fcccccd029b05000102}。
     * 音效号写的是 {@code id + 1}（optional holder），苹果的 668 就是注册表 667 {@code entity.generic.eat} 加一。
     *
     * <b>带效果的消耗品读得尽前缀、读不尽整项</b>：效果列表是多态编码、还没量宽度，
     * 所以那一格仍然记「停在 #24」并把剩余字节报出来 —— 但时长已经拿到了，不受影响。
     *
     * 时长是 {@code consumeSeconds × 20} <b>截断</b>（服务端 {@code Consumable#consumeTicks} 的字节码），
     * 所以 1.6s 与 0.8s 分别落在 32 与 16，而不是任何「默认 32」。
     */
    @Test
    void consumableAndFoodComponentsGiveTheHoldLength() {
        // 苹果：加 2 项（#24 consumable、#23 food），去 0 项
        PlayWire.WireItem apple = PlayWire.readItemStack(
                frame("01fd060200183fcccccd019c05010017044019999a00"));
        assertEquals("minecraft:apple", apple.id());
        assertTrue(apple.complete(), "效果数为 0 的 consumable 整项读尽");
        assertEquals(2, apple.added().size());
        ItemComponents.Consumable eaten = (ItemComponents.Consumable) apple.added().get(0).value();
        assertEquals(1.6f, eaten.seconds(), 0.0001f);
        assertEquals(32, eaten.holdTicks());
        assertEquals("eat", eaten.animationName());
        assertEquals(668, eaten.soundHolder(), "线上是 optional holder 的 id+1");
        assertEquals(667, eaten.soundId());
        assertTrue(eaten.particles());
        assertEquals(0, eaten.effectCount());
        ItemComponents.Food nutrition = (ItemComponents.Food) apple.added().get(1).value();
        assertEquals(4, nutrition.nutrition());
        assertEquals(2.4f, nutrition.saturation(), 0.0001f);
        assertFalse(nutrition.canAlwaysEat());
        assertEquals(32, apple.holdTicks(), "按住时长取自线上前缀，不是猜的 32");

        // 干海带 0.8s → 16 tick：这一条就是「不能写死 32」的证据
        PlayWire.WireItem kelp = PlayWire.readItemStack(frame("01d3080100183f4ccccd019c050100"));
        assertEquals(16, kelp.holdTicks());

        // 蜂蜜瓶 2.0s → 40 tick，且带 1 个效果：前缀读尽，尾部留给服务端
        PlayWire.WireItem honey = PlayWire.readItemStack(frame("01e50a0100184000000002a8060001010212"));
        ItemComponents.Consumable drank = (ItemComponents.Consumable) honey.added().get(0).value();
        assertEquals(40, drank.holdTicks());
        assertEquals(1, drank.effectCount());
        assertFalse(drank.complete());
        assertEquals(24, honey.stoppedAtComponent());
        assertEquals(3, honey.unparsedBytes(), "效果列表还剩 010212");

        // 牛奶：清空状态效果那一档，同样停在 #24，剩 1 字节
        PlayWire.WireItem milk = PlayWire.readItemStack(frame("01fa070100183fcccccd029b05000102"));
        assertEquals("drink", ((ItemComponents.Consumable) milk.added().get(0).value()).animationName());
        assertEquals(24, milk.stoppedAtComponent());
        assertEquals(1, milk.unparsedBytes());

        // 没带 consumable 的栈：holdTicks 是 0（「按住不结算」），不是查不到就兜一个数
        assertEquals(0, PlayWire.readItemStack(frame("01a3070000")).holdTicks());
    }

    /**
     * consumable/food 读得尽字节，但 MSC 还原不出它们的序列化形式（{@code Hash.UNHASHABLE}），
     * 所以带这两项的槽<b>不进改动表</b>，服务端会补发 {@code set_slot} 回正。
     * 停在未读尽的项也要在 {@code blocked} 里说清是「效果列表」而不是笼统的「未量」。
     */
    @Test
    void foodAndConsumableKeepTheirSlotOutOfTheChangeList() {
        PlayWire.WireItem apple = PlayWire.readItemStack(
                frame("01fd060200183fcccccd019c05010017044019999a00"));
        PlayWire.HashedStack hashed = PlayWire.hashed(apple);
        assertFalse(hashed.sendable());
        assertTrue(apple.complete(), "苹果这项本身是读尽的，卡在哈希不在读");
        assertEquals(2, hashed.blocked().size(), "food 与 consumable 各报一条原因");
        assertTrue(hashed.blocked().get(0).contains("效果列表"), hashed.blocked().toString());

        PlayWire.WireItem milk = PlayWire.readItemStack(frame("01fa070100183fcccccd029b05000102"));
        PlayWire.HashedStack stuck = PlayWire.hashed(milk);
        assertFalse(stuck.sendable());
        assertTrue(stuck.blocked().stream().anyMatch(line -> line.contains("补丁未读尽")),
                stuck.blocked().toString());
    }

    /** 动画表是 {@code ItemUseAnimation} 的声明序（12 档），表外的号原样报成 {@code #N}，不挪用别的档。 */
    @Test
    void useAnimationTableStaysInsideTheMeasuredOrdinals() {
        assertEquals(12, ItemComponents.ANIMATION_NAMES.length);
        assertEquals("eat", ItemComponents.animationName(1));
        assertEquals("spear", ItemComponents.animationName(11));
        assertEquals("#12", ItemComponents.animationName(12), "服务端加了新档时要看得见，不是悄悄当成 spear");
        assertEquals("#-1", ItemComponents.animationName(-1));
    }

    /** {@code ServerboundPlayerActionPacket$Action} 的声明序（{@code build-out/use-actionenum.txt}）。 */
    @Test
    void playerActionTypesTheEightMeasuredOrdinals() {
        assertEquals("start_dig", PlayWire.actionTypeName(0));
        assertEquals("drop_stack", PlayWire.actionTypeName(PlayWire.ACTION_DROP_STACK));
        assertEquals("drop_one", PlayWire.actionTypeName(PlayWire.ACTION_DROP_ITEM));
        assertEquals("release_use", PlayWire.actionTypeName(PlayWire.ACTION_RELEASE_USE));
        assertEquals("swap_offhand", PlayWire.actionTypeName(PlayWire.ACTION_SWAP_OFFHAND));
        assertEquals("stab", PlayWire.actionTypeName(PlayWire.ACTION_STAB));
        assertEquals("未知(8)", PlayWire.actionTypeName(8));
    }

    /** {@code minecraft:container_set_slot}：byte 容器号 + varint 状态号 + <b>short</b> 槽位 + 栈。 */
    @Test
    void containerSetSlotUsesAShortForTheSlotNumber() {
        PlayWire.SetSlot thirteen = PlayWire.readContainerSetSlot(frame("0005000d01a3070000"));
        assertEquals(0, thirteen.containerId());
        assertEquals(5, thirteen.stateId());
        assertEquals(13, thirteen.slot());
        assertEquals("minecraft:iron_sword", thirteen.item().id());

        assertEquals(-1, PlayWire.readContainerSetSlot(frame("0005ffff01a3070000")).slot(),
                "槽位 -1 = 光标，short 是有符号的");

        PlayWire.SetSlot empty = PlayWire.readContainerSetSlot(frame("0005000800"));
        assertEquals(8, empty.slot());
        assertTrue(empty.item().isEmpty());
        assertEquals(PlayWire.STOPPED_CLEAN, empty.item().stoppedAtComponent());
    }

    /** {@code minecraft:container_set_content}：byte + varint 状态号 + varint 槽数 + 逐槽栈 + 光标栈。 */
    @Test
    void containerSetContentListsEverySlotThenTheCursor() {
        PlayWire.SetContent content = PlayWire.readContainerSetContent(
                frame("0009030101000001a30700000001a3070000"));
        assertEquals(0, content.containerId());
        assertEquals(9, content.stateId());
        assertEquals(3, content.slots().size(), "槽数是包里写的，不是 MSC 按菜单类型猜的");
        assertEquals("minecraft:stone", content.slots().get(0).id());
        assertEquals("minecraft:iron_sword", content.slots().get(1).id());
        assertTrue(content.slots().get(2).isEmpty());
        assertEquals("minecraft:iron_sword", content.cursor().id());
    }

    /** {@code minecraft:open_screen}：byte 容器号 + varint 菜单类型号 + 标题（无名网络 NBT 字符串）。 */
    @Test
    void openScreenCarriesMenuTypeIdAndAPlainTitleTag() {
        PlayWire.OpenScreen screen = PlayWire.readOpenScreen(frame("1102080006e7aeb1e5ad90"));
        assertEquals(17, screen.containerId());
        assertEquals(2, screen.menuTypeId());
        assertEquals("箱子", screen.title());
        assertEquals("minecraft:generic_9x3", dev.msc.menu.MenuTypes.byId(2).name());
    }

    /**
     * {@code minecraft:set_equipment}：varint 实体号 + 若干项「byte 槽位（最高位 = 后面还有）+ 栈」。
     * 服务端写的槽位是 {@code EquipmentSlot} 的<b>声明序</b>（MAINHAND=0、CHEST=4），
     * 和 {@code EquipmentSlot.STREAM_CODEC} 那张重排表（OFFHAND=05、CHEST=03）不是一套号 ——
     * 同一次探针里两边都量过，见 {@code build-out/shape-probe2.log} 第 568 与 573 行。
     */
    @Test
    void setEquipmentFlagsContinueOnTheHighBit() {
        PlayWire.SetEquipment equipment = PlayWire.readSetEquipment(frame("228001a30700000401010000"));
        assertEquals(34, equipment.entityId());
        assertEquals(2, equipment.slots().size());
        assertEquals(0, equipment.slots().get(0).slotCode(), "0x80 = 主手 + 后面还有");
        assertEquals("minecraft:iron_sword", equipment.slots().get(0).item().id());
        assertEquals(4, equipment.slots().get(1).slotCode(), "0x04 = 胸甲，高位 0 = 这是最后一项");
        assertEquals("minecraft:stone", equipment.slots().get(1).item().id());
    }

    /** {@code minecraft:container_data}：byte 容器号 + short 属性号 + short 值。 */
    @Test
    void containerDataIsABByteThenTwoShorts() {
        PlayWire.ContainerData data = PlayWire.readContainerData(frame("110000002a"));
        assertEquals(17, data.containerId());
        assertEquals(0, data.property());
        assertEquals(42, data.value());
    }

    /** {@code minecraft:swing} = 一枚 varint 手序；副手不是 1 号「手」而是 {@code OFF_HAND}。 */
    @Test
    void swingIsASingleVarIntHand() {
        PacketBuffer main = new PacketBuffer(4);
        PlayWire.writeSwing(main, PlayWire.HAND_MAIN);
        assertEquals("00", hex(main));

        PacketBuffer off = new PacketBuffer(4);
        PlayWire.writeSwing(off, PlayWire.HAND_OFF);
        assertEquals("01", hex(off));
    }

    /** {@code minecraft:set_carried_item} 的槽位是 <b>short</b>，不是 varint（服务端帧 2 字节）。 */
    @Test
    void setCarriedItemIsAShortNotAVarInt() {
        PacketBuffer buffer = new PacketBuffer(4);
        PlayWire.writeSetCarriedItem(buffer, 3);
        assertEquals("0003", hex(buffer));

        PacketBuffer wide = new PacketBuffer(4);
        PlayWire.writeSetCarriedItem(wide, 300);
        assertEquals("012c", hex(wide));
    }

    /**
     * {@code minecraft:player_action}：varint 动作 + 8 字节 BlockPos + <b>byte</b> 方向 + varint 序列。
     * 方向是定长字节（javap 的 {@code writeByte}），序列才是 varint。
     * 帧与 {@code build-out/shape-probe2.log} 第 591 行那条服务端字节同形。
     */
    @Test
    void playerActionIsActionThenBlockPosThenABByteDirectionThenSequence() {
        long above = new PacketBuffer.BlockPosition(-7, 64, 12).packed();
        PacketBuffer buffer = new PacketBuffer(24);
        PlayWire.writePlayerAction(buffer, PlayWire.ACTION_START_DIG, above, 1, 7);
        assertEquals("00fffffe400000c0400107", hex(buffer));
        assertEquals(11, buffer.toArray().length);

        PacketBuffer stop = new PacketBuffer(24);
        PlayWire.writePlayerAction(stop, PlayWire.ACTION_STOP_DIG, above, 1, 8);
        assertEquals("02fffffe400000c0400108", hex(stop));
    }

    /** {@code minecraft:use_item}：varint 手 + varint 序列 + float yRot + float xRot（服务端 10 字节）。 */
    @Test
    void useItemIsHandSequenceThenTwoFloats() {
        PacketBuffer buffer = new PacketBuffer(16);
        PlayWire.writeUseItem(buffer, PlayWire.HAND_MAIN, 11, 1.5F, -0.25F);
        assertEquals("000b" + "3fc00000" + "be800000", hex(buffer));
        assertEquals(10, buffer.toArray().length, "服务端同一组参数的帧也是 10 字节");
    }

    /**
     * {@code minecraft:use_item_on}：varint 手 + BlockPos + varint 方向 + 3×float 命中点
     * + bool 在方块内 + bool 贴边界 + varint 序列。
     *
     * 线上那三个 float 是<b>方块局部</b>命中点（服务端写的是 {@code location - blockPos}，
     * 见 {@code build-out/shape-probe2.log} 第 597 行：探针把相对点当成绝对点交出去，写出的就是
     * {@code 40f00000 c27f0000 c1480000} = 0.5-(-7)、0.25-64、-0.5-12）。
     * MSC 直接把相对点写上线，字节自然落在 [0,1] 里，整包长度与服务端一致。
     */
    @Test
    void useItemOnWritesTheBlockLocalHitPoint() {
        long pos = new PacketBuffer.BlockPosition(-7, 64, 12).packed();
        PacketBuffer buffer = new PacketBuffer(32);
        PlayWire.writeUseItemOn(buffer, PlayWire.HAND_MAIN, pos, 1, 0.5F, 0.25F, -0.5F, false, false, 12);
        assertEquals("00" + "fffffe400000c040" + "01"
                + "3f000000" + "3e800000" + "bf000000"
                + "0000" + "0c", hex(buffer));
        assertEquals(25, buffer.toArray().length, "服务端同一布局的帧 = 25 字节");
    }

    /**
     * {@code minecraft:interact}：varint 实体号 + varint 动作 +（除 ATTACK 外）varint 手 + bool 副动作。
     * 攻击档不带手 —— 服务端两帧的字节（{@code 3d0100} / {@code 3d000001}）就是这么差的。
     */
    @Test
    void interactSkipsTheHandWhenAttacking() {
        PacketBuffer punch = new PacketBuffer(8);
        PlayWire.writeInteract(punch, 61, PlayWire.INTERACT_ATTACK, PlayWire.HAND_MAIN, false);
        assertEquals("3d0100", hex(punch));

        PacketBuffer right = new PacketBuffer(8);
        PlayWire.writeInteract(right, 61, 0, PlayWire.HAND_MAIN, true);
        assertEquals("3d000001", hex(right));
    }

    /** {@code INTERACT_AT} 档的载荷是 <b>3×float 命中点 + varint 手</b>（不是 double）。 */
    @Test
    void interactAtLocationUsesFloatsThenHand() {
        PacketBuffer buffer = new PacketBuffer(16);
        PlayWire.writeInteractAtLocation(buffer, 61, 0.5, 0.25, -0.5, PlayWire.HAND_MAIN, false);
        assertEquals("3d" + "02" + "3f000000" + "3e800000" + "bf000000" + "00" + "00", hex(buffer));
        assertEquals(16, buffer.toArray().length);
    }

    /** {@code container_close} / {@code container_button_click}：各一到两枚 varint。 */
    @Test
    void containerCloseAndButtonAreVarInts() {
        PacketBuffer close = new PacketBuffer(8);
        PlayWire.writeContainerClose(close, 17);
        assertEquals("11", hex(close));

        PacketBuffer button = new PacketBuffer(8);
        PlayWire.writeContainerButtonClick(button, 17, 1);
        assertEquals("1101", hex(button));
    }

    /**
     * {@code container_click} 的<b>空改动</b>形态：byte 容器号 + varint 状态号 + short 槽位
     * + byte 按钮 + varint 点击类型 + varint(0) 改动表 + HashedStack 光标（absent = 00）。
     * 带改动要算 {@code HashedPatchMap} 的哈希（任务 #28），现在只发这一种。
     */
    @Test
    void containerClickEmptyPadsTwoZeroLengthSections() {
        PacketBuffer buffer = new PacketBuffer(16);
        PlayWire.writeContainerClickEmpty(buffer, 17, 5, 13, 0, 0);
        assertEquals("1105000d00000000", hex(buffer));
        assertEquals(8, buffer.toArray().length);
    }

    /**
     * 哈希就是活服务端 16 号探针逐条量到的那几个整数（{@code build-out/shape-probe16.log}
     * 「服务端生成器 …」那几行，22 项全对、0 项不符）：{@code damage=3} → {@code 0xe237f49d}，
     * {@code repair_cost=9} → {@code 0xab14b4fa}，{@code unbreakable} → {@code 0xc574b4c8}
     * （unit 编解码，零宽 + 哈希恒等于 {@code HashOps.EMPTY_MAP}）。
     * 补丁项序 MSC 保持线上原序 —— 服务端 {@code HashedPatchMap} 走 {@code IdentityHashMap} 遍历，
     * 项序不参与协议语义（同一组组件，服务端写出的序和补丁序两回都不一样，内容仍然 matches）。
     */
    @Test
    void hashedStackUsesTheComponentHashesMeasuredOnTheLiveServer() {
        PlayWire.HashedStack sword = PlayWire.hashed(PlayWire.readItemStack(frame("01a30701000303")));
        assertTrue(sword.sendable());
        assertEquals(1, sword.added().size());
        assertEquals(3, sword.added().get(0).typeId());
        assertEquals(0xe237f49d, sword.added().get(0).hash());
        assertEquals(931, sword.itemId());
        assertEquals(1, sword.count());

        PlayWire.HashedStack unit = PlayWire.hashed(PlayWire.readItemStack(frame("01a307010004")));
        assertEquals(4, unit.added().get(0).typeId());
        assertEquals(0xc574b4c8, unit.added().get(0).hash());

        // 加一项（repair_cost=9）+ 去一项（max_damage）：服务端解 MSC 整包时读到的就是这两段
        PlayWire.HashedStack patched = PlayWire.hashed(PlayWire.readItemStack(frame("01a3070101130902")));
        assertEquals(List.of(19), patched.added().stream().map(PlayWire.HashedComponent::typeId).toList());
        assertEquals(0xab14b4fa, patched.added().get(0).hash());
        assertEquals(List.of(2), patched.removed());
        assertTrue(patched.sendable());

        // 空栈就是 HashedStack.EMPTY：present 位 0，后面什么都不写
        assertEquals(PlayWire.HashedStack.EMPTY, PlayWire.hashed(PlayWire.readItemStack(frame("00"))));
    }

    /**
     * 打不出哈希的两种情形都必须进 {@code blocked}，而不是被悄悄当成「这格没有那个组件」：
     * 组件序列化形式还原不出（{@code break_sound} 线上只是 SOUND_EVENT 注册表的号），
     * 以及<b>补丁没读尽</b>（后面还有 MSC 没量过宽度的项）。服务端 {@code HashedPatchMap.matches}
     * 只比整数，少报一项会让它把本该补的那包 {@code set_slot} 省掉。
     */
    @Test
    void unhashableOrUnreadComponentsBlockTheClaim() {
        PlayWire.HashedStack sound = PlayWire.hashed(PlayWire.readItemStack(frame("01a30701004e01")));
        assertFalse(sound.sendable());
        assertEquals(List.of(), sound.added());
        assertTrue(sound.blocked().toString().contains("break_sound"), sound.blocked().toString());

        PlayWire.HashedStack truncated = PlayWire.hashed(new PlayWire.WireItem(1, 931, "minecraft:iron_sword",
                List.of(), List.of(), 99, 4));
        assertFalse(truncated.sendable());
        assertTrue(truncated.blocked().toString().contains("未读尽"), truncated.blocked().toString());
    }

    /**
     * 带真改动表的整包，钉的是活服务端那一轮实际吃下、又原样写回的 21 字节
     * （{@code shape-probe16.log}：「服务端解 MSC 的整包 … matches=true」、「服务端写同值包 … 一致」）：
     * 容器 17 / 状态 5 / 槽 13 / 键 0 / PICKUP，改动表一格（槽 77 = 铁剑 x1，加 repair_cost=9、去 max_damage），
     * 光标石头 x7。改动槽号是 <b>short</b>，不是 varint —— 19 字节样例只有按 short 才对得齐。
     */
    @Test
    void containerClickCarriesRealChangedSlotsAndCursor() {
        PlayWire.HashedStack changed = PlayWire.hashed(PlayWire.readItemStack(frame("01a3070101130902")));
        PlayWire.HashedStack carried = PlayWire.hashed(PlayWire.readItemStack(frame("07010000")));
        PacketBuffer buffer = new PacketBuffer(64);
        PlayWire.writeContainerClick(buffer, 17, 5, 13, 0, PlayWire.CLICK_PICKUP,
                List.of(new PlayWire.ChangedSlot(77, changed)), carried);
        assertEquals("1105000d000001004d01a307010113ab14b4fa01020101070000", hex(buffer));

        // 两格改动：条数在前，每格各带一份 HashedStack；空栈就是 00
        PacketBuffer two = new PacketBuffer(64);
        PlayWire.writeContainerClick(two, 0, 1, 5, 0, PlayWire.CLICK_QUICK_MOVE,
                List.of(new PlayWire.ChangedSlot(5, PlayWire.HashedStack.EMPTY),
                        new PlayWire.ChangedSlot(6, carried)),
                PlayWire.HashedStack.EMPTY);
        assertEquals("000100050001020005000006010107000000", hex(two));
    }

    /**
     * 换手档：{@code player_action} 的字节布局在所有档位都一样 —— varint 动作 + 8 字节 BlockPos
     * + <b>byte</b> + varint 序列；{@code SWAP_ITEM_WITH_OFFHAND}(=6) 时那枚 byte 是 hotbar 槽号，
     * 服务端 {@code getSwapIndex()} 读的就是它（不是方向）。
     */
    @Test
    void swapOffhandReusesTheDirectionByteAsTheHotbarSlot() {
        PacketBuffer buffer = new PacketBuffer(16);
        PlayWire.writeSwapOffhand(buffer, 4, 9);
        assertEquals("06" + "0000000000000000" + "04" + "09", hex(buffer));
        assertEquals(11, buffer.toArray().length, "服务端同一档的帧也是 11 字节");
    }

    private static List<Float> asFloats(float[] values) {
        List<Float> out = new ArrayList<>(values.length);
        for (float value : values) {
            out.add(value);
        }
        return out;
    }

    private static PacketBuffer rewind(PacketBuffer buffer) {
        return PacketBuffer.wrap(buffer.toArray());
    }

    /** 从 hex 造一帧：这些帧的段（LpVec3、BlockPos）是 jar 自己写出来的，见 {@code build-out/online-accept/wire4.log}。 */
    private static PacketBuffer frame(String hex) {
        byte[] bytes = new byte[hex.length() / 2];
        for (int at = 0; at < bytes.length; at++) {
            bytes[at] = (byte) Integer.parseInt(hex.substring(at * 2, at * 2 + 2), 16);
        }
        return PacketBuffer.wrap(bytes);
    }

    private static String hex(PacketBuffer buffer) {
        return hex(buffer.toArray());
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte value : bytes) {
            text.append(String.format("%02x", value & 0xFF));
        }
        return text.toString();
    }

    private static String hexOf(String value) {
        return hex(value.getBytes(StandardCharsets.UTF_8));
    }

    /** 手写的网络 NBT 纯文本组件：{@code 0a | 08 名长4 "text" 串长N 内容 | 00}，共 11+N 字节。 */
    private static byte[] plainComponent(String value) {
        byte[] body = value.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[11 + body.length];
        int at = 0;
        out[at++] = 0x0A;
        out[at++] = 0x08;
        out[at++] = 0x00;
        out[at++] = 0x04;
        System.arraycopy("text".getBytes(StandardCharsets.UTF_8), 0, out, at, 4);
        at += 4;
        out[at++] = (byte) (body.length >> 8);
        out[at++] = (byte) body.length;
        System.arraycopy(body, 0, out, at, body.length);
        at += body.length;
        out[at] = 0x00;
        return out;
    }
}
