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
