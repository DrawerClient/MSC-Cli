package dev.msc.protocol.play;

import dev.msc.protocol.packet.PacketBuffer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    private static PacketBuffer rewind(PacketBuffer buffer) {
        return PacketBuffer.wrap(buffer.toArray());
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
