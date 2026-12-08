package dev.msc.protocol.play;

import dev.msc.block.BlockChange;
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
 *   minecraft:add_entity           game.ClientboundAddEntityPacket
 *                                 = varint(id) + uuid + varint(类型号) + 3×double + LpVec3
 *                                 + byte + byte + byte + varint(data)   —— 末尾不带着地位
 *   minecraft:move_entity_pos      $Pos      = varint(id) + 3×short + bool(着地)
 *   minecraft:move_entity_rot      $Rot      = varint(id) + 2×byte + bool
 *   minecraft:move_entity_pos_rot  $PosRot   = varint(id) + 3×short + 2×byte + bool
 *   minecraft:rotate_head          game.ClientboundRotateHeadPacket = varint(id) + byte
 *   minecraft:set_entity_motion    game.ClientboundSetEntityMotionPacket = varint(id) + LpVec3
 *   minecraft:remove_entities      game.ClientboundRemoveEntitiesPacket = varint(个数) + 逐个 varint
 *   minecraft:set_entity_data      game.ClientboundSetEntityDataPacket
 *                                 = varint(id) + 若干组 (byte 索引 + varint 序列化器号 + 值)，0xFF 收尾
 *   minecraft:block_update         game.ClientboundBlockUpdatePacket = BlockPos(long) + varint(状态号)
 * </pre>
 * 位移那三枚 short 的换算在 jar 的 {@code VecDeltaCodec}（{@code TRUNCATION_STEPS = 4096.0}）：
 * 增量的意义是「{@code round(基准 × 4096) + 增量} 再除回 4096」，而某轴增量是 0 表示那一轴**没动**、
 * 保持基准原值 —— 两条都在 {@link dev.msc.entity.Entity#applyDelta} 里实现，这里只负责把字节读出来。
 *
 * 包号一个都不在这里写：{@link dev.msc.protocol.PacketTables} 从服务端注册表查。
 * 这里只管号之后的载荷。
 */
public final class PlayWire {
    /** {@code MessageSignature.BYTES}：签名要么整段来，要么根本不来（无签名 = 一个 false 字节）。 */
    private static final int SIGNATURE_BYTES = 256;
    /** {@code LastSeenMessages$Update.write} 里写死的位图宽度。 */
    private static final int LAST_SEEN_BITS = 20;
    /**
     * {@code LastSeenMessages$Update.IGNORE_CHECKSUM}。服务端 {@code verifyChecksum} 的判据是
     * {@code checksum == 0 || checksum == lastSeen.computeChecksum()}，而 {@code computeChecksum()}
     * 从 1 起乘 —— 空清单的真值是 {@code (byte) 1}。写 0 才是「这一项别核」，
     * MSC 不跟踪已阅清单，所以核不了、也不该核。
     */
    private static final byte LAST_SEEN_IGNORE_CHECKSUM = 0;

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

    /**
     * {@code minecraft:player_chat}：签名消息。
     *
     * {@code globalIndex} 是服务端自己那个累加号（{@code chat_ack} 的 offset 数的是它），
     * {@code linkIndex} 才是发送者签名链里的 {@code SignedMessageLink.index}；
     * {@code signed} 为假表示服务端收到的是无签名消息（{@code enforce-secure-profile=false} 才可能发生）。
     * 正文在服务端发的 utf 字段里，尾巴上还有未解析的字节。
     */
    public record SignedChat(int globalIndex, UUID sender, int linkIndex, boolean signed,
                             String message, int unparsedBytes) {
    }

    /**
     * {@code minecraft:add_entity} 的头：位置是绝对 double，速度是低精度向量，
     * 角度是三枚字节（{@code Mth.packDegrees}），末尾的 {@code data} 按类型另作解释
     * （玩家=那串 UUID 的哈希、投射物=射它的实体号、掉落物=…），这里只留数字不猜。
     */
    public record AddEntity(int id, UUID uuid, int typeId, double x, double y, double z,
                            double[] movement, byte xRot, byte yRot, byte yHeadRot, int data) {
    }

    /**
     * {@code move_entity_pos} / {@code move_entity_rot} / {@code move_entity_pos_rot} 三包合成一个形状。
     * 没发的那几项留 0，靠 {@link #hasPosition()} / {@link #hasRotation()} 分清「没发」和「发了 0」——
     * 位移的 0 在 {@code VecDeltaCodec} 里另有含义（那一轴保持原值），不能和缺字段混为一谈。
     */
    public record Move(int id, boolean hasPosition, short deltaX, short deltaY, short deltaZ,
                       boolean hasRotation, byte yRot, byte xRot, boolean onGround) {
    }

    /** {@code minecraft:rotate_head}：只转头，身体角度不动。 */
    public record HeadYaw(int id, byte yHeadRot) {
    }

    /** {@code minecraft:set_entity_motion}：三轴速度，低精度向量（不是 4096 分之一的短整数）。 */
    public record Motion(int id, double[] movement) {
    }

    /**
     * {@code minecraft:entity_position_sync}：**绝对**位姿，服务端用它把某个实体的位置钉回来
     * （{@code ClientboundEntityPositionSyncPacket} = varint id + {@code PositionMoveRotation} + bool，
     * 而 {@code PositionMoveRotation} = {@code Vec3} 位置 + {@code Vec3} 速度 + float yRot + float xRot，
     * {@code Vec3} 是三个 double —— 一包正好 1+24+24+4+4+1 = 58 字节，2026-12-02 真帧实测对得上）。
     *
     * 这一包是 {@code move_entity_*} 的**基准重置**：只跟增量而不吃它，实体传送之后 MSC 攒出来的
     * 绝对坐标会一直留在传送前那个位置附近，越跟越偏。
     */
    public record PositionSync(int id, double[] position, double[] movement,
                               float yRot, float xRot, boolean onGround) {
    }

    /**
     * {@code minecraft:set_entity_data}：解出来的项，加上「为什么停」。
     *
     * {@code stoppedAtSerializer} 三档：{@link #STOPPED_CLEAN} 是正常读到 0xFF 收尾；
     * {@link #STOPPED_TRUNCATED} 是帧到头还没见收尾（服务端发了截断的包，或 MSC 读多了）；
     * 其余值是撞上了 MSC 没量过宽度的那个序列化器号 —— 后面的项一律不猜，
     * {@link #unparsedBytes} 报的是停下的那一刻还剩几字节。
     */
    public record EntityData(int id, List<EntityDataEntry> entries, int stoppedAtSerializer, int unparsedBytes) {
    }

    /** {@link EntityData} 的 {@code stoppedAtSerializer}：正常读到 0xFF 收尾。 */
    public static final int STOPPED_CLEAN = -1;
    /** {@link EntityData} 的 {@code stoppedAtSerializer}：帧读到头，没见 0xFF。 */
    public static final int STOPPED_TRUNCATED = -2;

    /** 一项实体数据。可选字段「没有值」也是 null，要分辨得看 {@code serializerId} 是不是 optional 那几档。 */
    public record EntityDataEntry(int index, int serializerId, String serializerName, Object value) {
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
        int linkIndex = body.readVarInt();
        boolean signed = body.readBoolean();
        if (signed) {
            body.readBytes(SIGNATURE_BYTES);
        }
        String message = body.readString();
        int left = body.readableBytes();
        return new SignedChat(globalIndex, sender, linkIndex, signed, message, left);
    }

    /** {@code minecraft:player_abilities} 的第一字节是标志位；飞与不飞从这里能看出来。 */
    public static boolean readAbilityCanFly(PacketBuffer body) {
        return (body.readUnsignedByte() & 0x02) != 0;
    }

    /**
     * {@code minecraft:add_entity}：{@code varint(id) + UUID + varint(类型号) + 3×double + LpVec3
     * + byte + byte + byte + varint(data)}。
     * 顺序照 {@code ClientboundAddEntityPacket} 的 read/write 两段字节码（末尾就是 data 那枚 varint，
     * 这版**没有**「带地位」那一项）。
     */
    public static AddEntity readAddEntity(PacketBuffer body) {
        int id = body.readVarInt();
        UUID uuid = body.readUuid();
        int typeId = body.readVarInt();
        double x = body.readDouble();
        double y = body.readDouble();
        double z = body.readDouble();
        double[] movement = body.readLpVec3();
        byte xRot = body.readByte();
        byte yRot = body.readByte();
        byte yHeadRot = body.readByte();
        int data = body.readVarInt();
        return new AddEntity(id, uuid, typeId, x, y, z, movement, xRot, yRot, yHeadRot, data);
    }

    /** {@code minecraft:move_entity_pos}：三枚 short 增量 + 着地位，没有角度。 */
    public static Move readMovePos(PacketBuffer body) {
        int id = body.readVarInt();
        short deltaX = body.readShort();
        short deltaY = body.readShort();
        short deltaZ = body.readShort();
        boolean onGround = body.readBoolean();
        return new Move(id, true, deltaX, deltaY, deltaZ, false, (byte) 0, (byte) 0, onGround);
    }

    /** {@code minecraft:move_entity_rot}：只有两枚角度字节 + 着地位。 */
    public static Move readMoveRot(PacketBuffer body) {
        int id = body.readVarInt();
        byte yRot = body.readByte();
        byte xRot = body.readByte();
        boolean onGround = body.readBoolean();
        return new Move(id, false, (short) 0, (short) 0, (short) 0, true, yRot, xRot, onGround);
    }

    /** {@code minecraft:move_entity_pos_rot}：上一包的合体。 */
    public static Move readMovePosRot(PacketBuffer body) {
        int id = body.readVarInt();
        short deltaX = body.readShort();
        short deltaY = body.readShort();
        short deltaZ = body.readShort();
        byte yRot = body.readByte();
        byte xRot = body.readByte();
        boolean onGround = body.readBoolean();
        return new Move(id, true, deltaX, deltaY, deltaZ, true, yRot, xRot, onGround);
    }

    /** {@code minecraft:entity_position_sync}：绝对位姿整份覆盖，读法见 {@link PositionSync}。 */
    public static PositionSync readEntityPositionSync(PacketBuffer body) {
        int id = body.readVarInt();
        double[] position = new double[]{body.readDouble(), body.readDouble(), body.readDouble()};
        double[] movement = new double[]{body.readDouble(), body.readDouble(), body.readDouble()};
        float yRot = body.readFloat();
        float xRot = body.readFloat();
        return new PositionSync(id, position, movement, yRot, xRot, body.readBoolean());
    }

    /** {@code minecraft:rotate_head}。 */
    public static HeadYaw readRotateHead(PacketBuffer body) {
        return new HeadYaw(body.readVarInt(), body.readByte());
    }

    /** {@code minecraft:set_entity_motion}：实体号 + 低精度速度向量。 */
    public static Motion readSetEntityMotion(PacketBuffer body) {
        int id = body.readVarInt();
        return new Motion(id, body.readLpVec3());
    }

    /**
     * {@code minecraft:remove_entities}：{@code FriendlyByteBuf.readIntIdList} 就是
     * 「varint 个数 + 逐个 varint」。个数读不完（帧先到头）就照读到的那些返回，不抛。
     */
    public static List<Integer> readRemoveEntities(PacketBuffer body) {
        int count = body.readVarInt();
        List<Integer> ids = new ArrayList<>(Math.max(0, Math.min(count, 256)));
        for (int index = 0; index < count && body.readableBytes() > 0; index++) {
            ids.add(body.readVarInt());
        }
        return ids;
    }

    /**
     * {@code minecraft:set_entity_data}：一组「byte 索引 + varint 序列化器号 + 值」，索引 0xFF 收尾。
     * 循环形状照 {@code ClientboundSetEntityDataPacket.unpack}（{@code readUnsignedByte}，比 255 就停）。
     * 序列化器号认不出来的那一项**不读值**：宽度不知道，往下读会把整个列表读歪，所以停下并报剩余字节。
     */
    public static EntityData readSetEntityData(PacketBuffer body) {
        int id = body.readVarInt();
        List<EntityDataEntry> entries = new ArrayList<>();
        while (body.readableBytes() > 0) {
            int index = body.readUnsignedByte();
            if (index == EntityDataSerializers.TERMINATOR) {
                return new EntityData(id, entries, STOPPED_CLEAN, body.readableBytes());
            }
            int serializerId = body.readVarInt();
            EntityDataSerializers serializer = EntityDataSerializers.of(serializerId);
            if (serializer == null) {
                return new EntityData(id, entries, serializerId, body.readableBytes());
            }
            entries.add(new EntityDataEntry(index, serializerId, serializer.name().toLowerCase(),
                    serializer.read(body)));
        }
        return new EntityData(id, entries, STOPPED_TRUNCATED, 0);
    }

    /** {@code minecraft:block_update}：8 字节的 {@code BlockPos} long + varint 状态号。 */
    public static BlockChange readBlockUpdate(PacketBuffer body) {
        return new BlockChange(body.readBlockPositionAsRecord(), body.readVarInt());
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
     * 校验字节为什么是 0 而不是空清单的真值，见 {@link #LAST_SEEN_IGNORE_CHECKSUM}。
     */
    public static void writeUnsignedChat(PacketBuffer body, String message, long timestampMillis, long salt) {
        writeChat(body, message, timestampMillis, salt, null);
    }

    /**
     * 带签名的聊天：与无签名只差 {@code signature} 那一档写 {@code true} 再跟 {@code 256} 字节
     * （{@code ServerboundChatPacket} 读的是 {@code readNullable(MessageSignature.STREAM_CODEC)}，
     * {@code MessageSignature.read/write} 是定长 256 字节、没有长度前缀）。
     *
     * 签的是 {@link dev.msc.protocol.chat.ChatSigner} 那串字节：里面的时间戳用**秒**，
     * 这一包线上写的是**毫秒**（{@code FriendlyByteBuf.writeInstant} = {@code writeLong(epochMilli)}）。
     * 两者必须来自同一个 {@code Instant}，否则服务端验签必失败。
     */
    public static void writeSignedChat(PacketBuffer body, String message, long timestampMillis, long salt,
                                       byte[] signature) {
        if (signature.length != dev.msc.protocol.chat.ProfileKey.SIGNATURE_BYTES) {
            throw new IllegalArgumentException("签名 " + signature.length + " 字节，线上只写 "
                    + dev.msc.protocol.chat.ProfileKey.SIGNATURE_BYTES + " 字节");
        }
        writeChat(body, message, timestampMillis, salt, signature);
    }

    private static void writeChat(PacketBuffer body, String message, long timestampMillis, long salt,
                                  byte[] signature) {
        body.writeString(message);
        body.writeLong(timestampMillis);
        body.writeLong(salt);
        body.writeBoolean(signature != null);
        if (signature != null) {
            body.writeBytes(signature);
        }
        body.writeVarInt(0);
        body.writeBytes(new byte[(LAST_SEEN_BITS + 7) / 8]);
        body.writeByte(LAST_SEEN_IGNORE_CHECKSUM);
    }

    /**
     * {@code minecraft:chat_session_update}：把本次会话的档案钥匙公告给服务端。
     *
     * 顺序照 {@code ServerboundChatSessionUpdatePacket → RemoteChatSession$Data.write →
     * ProfilePublicKey$Data.write}（javap，1.21.11），一共四段：
     * {@code uuid(会话号) + long(到期毫秒) + varint+X.509 DER 公钥 + varint+Mojang 的钥匙签章}。
     * 没有别的字段 —— 玩家 UUID 不在这一包里（服务端知道你是谁），
     * 私钥更不上线（它只用来签 {@code chat}）。
     *
     * 1.21.11 的 login 阶段**没有** {@code login_key_exchange}（{@code build-out/protocol-ids.txt}
     * 里 login 上行只有 hello/key/custom_query_answer/login_acknowledged/cookie_response），
     * 所以公告钥匙只剩这一条路。
     */
    public static void writeChatSessionUpdate(PacketBuffer body, java.util.UUID sessionId, long expiryMillis,
                                             byte[] publicKeyDer, byte[] keySignature) {
        body.writeUuid(sessionId);
        body.writeLong(expiryMillis);
        body.writeVarInt(publicKeyDer.length);
        body.writeBytes(publicKeyDer);
        body.writeVarInt(keySignature.length);
        body.writeBytes(keySignature);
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
