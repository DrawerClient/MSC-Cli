package dev.msc.protocol.play;

import dev.msc.protocol.chat.ComponentText;
import dev.msc.protocol.packet.PacketBuffer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * play 状态那几个包的线上格式：一个方法一个包，读写各一对，字段顺序照服务端自己的类抄。
 *
 * **顺序的出处**是 {@code server/versions/1.21.11/paper-1.21.11.jar} 里对应类的
 * {@code STREAM_CODEC} 组装（{@code javap -p -c} 看调用序列），不是记忆里的位置：
 * <pre>
 *   minecraft:keep_alive          common.ClientboundKeepAlivePacket / ServerboundKeepAlivePacket  = long
 *   minecraft:player_position     game.ClientboundPlayerPositionPacket
 *                                 = varint(id) + Vec3 + Vec3 + float + float + int(相对位)
 *   minecraft:accept_teleportation game.ServerboundAcceptTeleportationPacket = varint(id)
 *   minecraft:login               game.ClientboundLoginPacket               = 见 readLogin
 *   minecraft:system_chat         game.ClientboundSystemChatPacket          = 组件 + bool(overlay)
 *   minecraft:player_chat         game.ClientboundPlayerChatPacket          = varint + uuid + varint
 *                                 + nullable(256 字节签名) + utf 正文 + ...
 *   minecraft:chat                game.ServerboundChatPacket                = utf + long(毫秒) + long(salt)
 *                                 + nullable 签名 + varint(offset) + 3 字节位图 + byte(校验)
 *   minecraft:chat_command        game.ServerboundChatCommandPacket         = utf
 *   minecraft:chat_ack            game.ServerboundChatAckPacket             = varint
 *   minecraft:move_player_pos     game.ServerboundMovePlayerPacket$Pos      = 3×double + byte(标志位)
 *   minecraft:move_player_pos_rot game.ServerboundMovePlayerPacket$PosRot   = 3×double + 2×float + byte
 *   minecraft:move_player_rot     game.ServerboundMovePlayerPacket$Rot      = 2×float + byte
 *   minecraft:move_player_status_only $StatusOnly                           = byte
 *                                 标志位 = bit0 着地 | bit1 水平碰撞（packFlags 的字节码）
 *   minecraft:client_information  common.ServerboundClientInformationPacket → level.ClientInformation.write
 *   minecraft:ping / pong         common.ClientboundPingPacket / ServerboundPongPacket = int
 *   minecraft:chunk_batch_received game.ServerboundChunkBatchReceivedPacket = float
 * </pre>
 * 包号一个都不在这里写：{@link dev.msc.protocol.PacketTables} 从服务端注册表查。
 * 这里只管号之后的载荷。
 */
public final class PlayWire {
    /** {@code MessageSignature.BYTES}：签名要么整段来，要么根本不来（无签名 = 一个 false 字节）。 */
    private static final int SIGNATURE_BYTES = 256;
    /** {@code LastSeenMessages$Update.write} 里写死的位图宽度。 */
    private static final int LAST_SEEN_BITS = 20;

    /** {@code minecraft:player_position}：服务端把玩家钉在哪儿。 */
    public record Teleport(int id, double x, double y, double z, double moveX, double moveY, double moveZ,
                           float yRot, float xRot, int relatives) {
    }

    /** {@code minecraft:login} 里 MSC 现在用得上的那几项（后面的字段本轮不解，只报剩余字节）。 */
    public record Login(int playerId, boolean hardcore, List<String> levels, int maxPlayers, int chunkRadius,
                        int simulationDistance, boolean reducedDebugInfo, boolean showDeathScreen,
                        boolean doLimitedCrafting, int dimensionType, String dimension, long seed, int gameType) {
    }

    /** 一条收到的聊天：文字 + 是不是 actionbar（overlay=true 时不进聊天框）。 */
    public record Chat(String text, boolean overlay) {
    }

    /** {@code minecraft:player_chat}：签名消息。正文在服务端发的 utf 字段里，尾巴上还有未解析的字节。 */
    public record SignedChat(int globalIndex, UUID sender, String message, int unparsedBytes) {
    }

    private PlayWire() {
    }

    // ------------------------------------------------------------------ 读（服务端 → MSC）

    public static long readKeepAliveId(PacketBuffer body) {
        return body.readLong();
    }

    public static int readPingId(PacketBuffer body) {
        return body.readInt();
    }

    public static Teleport readTeleport(PacketBuffer body) {
        int id = body.readVarInt();
        double x = body.readDouble();
        double y = body.readDouble();
        double z = body.readDouble();
        double moveX = body.readDouble();
        double moveY = body.readDouble();
        double moveZ = body.readDouble();
        float yRot = body.readFloat();
        float xRot = body.readFloat();
        int relatives = body.readInt();
        return new Teleport(id, x, y, z, moveX, moveY, moveZ, yRot, xRot, relatives);
    }

    /**
     * 进 play 的第一包。解到 {@code gameType} 就停：后面还有 previousGameType、是否超平坦、
     * 上次死亡位置、海平面等，MSC 现在用不上，硬解只会在某个可选字段上读歪。
     */
    public static Login readLogin(PacketBuffer body) {
        int playerId = body.readInt();
        boolean hardcore = body.readBoolean();
        int levelCount = body.readVarInt();
        List<String> levels = new ArrayList<>(levelCount);
        for (int index = 0; index < levelCount; index++) {
            levels.add(body.readString());
        }
        int maxPlayers = body.readVarInt();
        int chunkRadius = body.readVarInt();
        int simulationDistance = body.readVarInt();
        boolean reducedDebugInfo = body.readBoolean();
        boolean showDeathScreen = body.readBoolean();
        boolean doLimitedCrafting = body.readBoolean();
        int dimensionType = body.readVarInt();
        String dimension = body.readString();
        long seed = body.readLong();
        int gameType = body.readVarInt();
        return new Login(playerId, hardcore, levels, maxPlayers, chunkRadius, simulationDistance,
                reducedDebugInfo, showDeathScreen, doLimitedCrafting, dimensionType, dimension, seed, gameType);
    }

    public static Chat readSystemChat(PacketBuffer body) {
        String text = ComponentText.read(body);
        boolean overlay = body.readableBytes() > 0 && body.readBoolean();
        return new Chat(text, overlay);
    }

    /** {@code minecraft:disguised_chat}：服务端替别人说的话（如 {@code /me}），只有一个组件加聊天类型。 */
    public static String readDisguisedChat(PacketBuffer body) {
        return ComponentText.read(body);
    }

    /** 被踢时服务端给的理由，本身就是一个组件。 */
    public static String readDisconnectReason(PacketBuffer body) {
        return ComponentText.read(body);
    }

    /**
     * 签名聊天：读 {@code globalIndex}、发送者、{@code index}、可选签名，然后取正文那一串 utf。
     * 正文之后还剩 {@code 时间戳 / salt / 已阅清单 / 未签名副本 / 过滤器 / 聊天类型}，
     * 这些不解也不影响下一个包（一帧一个包），所以 {@code unparsedBytes} 如实报数。
     */
    public static SignedChat readPlayerChat(PacketBuffer body) {
        int globalIndex = body.readVarInt();
        UUID sender = body.readUuid();
        body.readVarInt();
        if (body.readBoolean()) {
            body.readBytes(SIGNATURE_BYTES);
        }
        String message = body.readString();
        int left = body.readableBytes();
        return new SignedChat(globalIndex, sender, message, left);
    }

    /** {@code minecraft:player_abilities} 的第一字节是标志位；飞与不飞从这里能看出来。 */
    public static boolean readAbilityCanFly(PacketBuffer body) {
        return (body.readUnsignedByte() & 0x02) != 0;
    }

    // ------------------------------------------------------------------ 写（MSC → 服务端）

    public static void writeKeepAlive(PacketBuffer body, long id) {
        body.writeLong(id);
    }

    public static void writeAcceptTeleport(PacketBuffer body, int id) {
        body.writeVarInt(id);
    }

    public static void writePong(PacketBuffer body, int id) {
        body.writeInt(id);
    }

    public static void writeChatAck(PacketBuffer body, int lastSeenAccepted) {
        body.writeVarInt(lastSeenAccepted);
    }

    public static void writeChunkBatchReceived(PacketBuffer body, float chunksPerTick) {
        body.writeFloat(chunksPerTick);
    }

    /** {@code minecraft:chat_command} 只有一个字段，而且**不带前导斜杠** —— 斜杠是界面上的写法。 */
    public static void writeChatCommand(PacketBuffer body, String command) {
        body.writeString(command);
    }

    /**
     * {@code minecraft:move_player_pos}：三个 double 加一枚标志位。
     * 标志位的 packing 照 {@code ServerboundMovePlayerPacket.packFlags(onGround, horizontalCollision)}：
     * bit0 着地、bit1 水平碰撞（javap 该类的静态方法确认，不是照 wiki 猜）。
     */
    public static void writeMovePos(PacketBuffer body, double x, double y, double z,
                                    boolean onGround, boolean horizontalCollision) {
        body.writeDouble(x);
        body.writeDouble(y);
        body.writeDouble(z);
        body.writeByte(packFlags(onGround, horizontalCollision));
    }

    /** {@code minecraft:move_player_pos_rot}：位置之后紧跟 yRot、xRot，再是同一枚标志位。 */
    public static void writeMovePosRot(PacketBuffer body, double x, double y, double z,
                                       float yRot, float xRot, boolean onGround, boolean horizontalCollision) {
        body.writeDouble(x);
        body.writeDouble(y);
        body.writeDouble(z);
        body.writeFloat(yRot);
        body.writeFloat(xRot);
        body.writeByte(packFlags(onGround, horizontalCollision));
    }

    /** {@code minecraft:move_player_rot}：只有视角，位置一个字都不报。 */
    public static void writeMoveRot(PacketBuffer body, float yRot, float xRot, boolean onGround,
                                    boolean horizontalCollision) {
        body.writeFloat(yRot);
        body.writeFloat(xRot);
        body.writeByte(packFlags(onGround, horizontalCollision));
    }

    /** {@code minecraft:move_player_status_only}：只剩标志位，用来把「着地」这个状态单独报上去。 */
    public static void writeMoveStatusOnly(PacketBuffer body, boolean onGround, boolean horizontalCollision) {
        body.writeByte(packFlags(onGround, horizontalCollision));
    }

    private static int packFlags(boolean onGround, boolean horizontalCollision) {
        return (onGround ? 1 : 0) | (horizontalCollision ? 2 : 0);
    }

    /**
     * {@code minecraft:player_command}：{@code varint(实体号) + varint(动作序号) + varint(data)}。
     * 序号是枚举在 {@code Action} 里的位置，不是随意的小整数 —— 写之前要照 jar 数过。
     */
    public static void writePlayerCommand(PacketBuffer body, int entityId, int actionOrdinal, int data) {
        body.writeVarInt(entityId);
        body.writeVarInt(actionOrdinal);
        body.writeVarInt(data);
    }

    /**
     * 无签名聊天：{@code signature} 那一档写 {@code false}（后面就没有 256 字节），
     * 已阅清单写「空」（offset=0、三位 0 的位图、校验字节 0）。
     * 服务端要不要接受无签名，由 {@code enforce-secure-profile} 决定，不由这段代码决定。
     */
    public static void writeUnsignedChat(PacketBuffer body, String message, long timestampMillis, long salt) {
        body.writeString(message);
        body.writeLong(timestampMillis);
        body.writeLong(salt);
        body.writeBoolean(false);
        body.writeVarInt(0);
        body.writeBytes(new byte[(LAST_SEEN_BITS + 7) / 8]);
        body.writeByte(0);
    }

    /**
     * 客户端信息：语言、视距、聊天可见性、配色、皮肤位、主手、两项开关、粒子状态。
     * 顺序照 {@code ClientInformation.write}，{@code chatVisibility}=0(全量)、
     * {@code mainHand}=0(左手? 原版右手是 1)、{@code particleStatus}=0(全部)。
     */
    public static void writeClientInformation(PacketBuffer body, String locale, int viewDistance,
                                             int skinParts, boolean chatColors) {
        body.writeString(locale);
        body.writeByte(viewDistance);
        body.writeVarInt(0);
        body.writeBoolean(chatColors);
        body.writeByte(skinParts);
        body.writeVarInt(1);
        body.writeBoolean(false);
        body.writeBoolean(false);
        body.writeVarInt(0);
    }

    /** {@code minecraft:custom_payload}：通道名 + 原样字节。 */
    public static void writeCustomPayload(PacketBuffer body, String channel, byte[] data) {
        body.writeString(channel);
        body.writeBytes(data);
    }

    /** 调试用：把字段顺序摆出来看一眼，别拿 hex 猜。 */
    public static String describe(Teleport teleport) {
        return String.format("id=%d 位置=(%.3f, %.3f, %.3f) 视角=%.1f/%.1f 相对位=0x%08x",
                teleport.id(), teleport.x(), teleport.y(), teleport.z(), teleport.yRot(), teleport.xRot(),
                teleport.relatives());
    }

    /** {@code gameType} 的号：原版 0=生存 1=创造 2=冒险 3=旁观。 */
    public static String gameTypeName(int gameType) {
        return switch (gameType) {
            case 0 -> "survival";
            case 1 -> "creative";
            case 2 -> "adventure";
            case 3 -> "spectator";
            default -> "未知(" + gameType + ")";
        };
    }

    /** 供测试与探针复用：字符串上线的实际字节数。 */
    public static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
