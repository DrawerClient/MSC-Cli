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

    /**
     * 线上一个物品栈（{@code set_slot} / {@code set_content} / {@code set_equipment} 里那段）。
     *
     * {@code count<=0} 就是空栈，服务端**不写 item id**（空气 x1 也走这条，量到就一个 {@code 00}）；
     * 其余 {@code 01 a307 01 00 03 03} 那种是「铁剑 x1 + 耐久 3」。
     * {@code added}/{@code removed} 是补丁里 MSC 读得出来的那部分，
     * {@code stoppedAtComponent} 非 {@link #STOPPED_CLEAN} 说明补丁没读尽 —— 物品本身照样认得出来，
     * 只是它带的某个组件 MSC 还没量过读法，后面的项一律不猜。
     */
    public record WireItem(int count, int itemId, String id, List<Component> added, List<Integer> removed,
                           int stoppedAtComponent, int unparsedBytes) {
        public boolean isEmpty() {
            return count <= 0;
        }

        public boolean complete() {
            return stoppedAtComponent == STOPPED_CLEAN;
        }

        /**
         * 这一件<b>按住</b>多少 tick 才结算（{@code consumable.consumeSeconds × 20} 截断）。
         *
         * 没带 {@code minecraft:consumable} 组件就回 0，意思是「服务端不会因为它按住而结算」——
         * 那不是「不知道」，是量过的事实：{@code Item.getUseDuration} 在没有消耗品、又不能格挡时返回 0
         * （{@code build-out/use-itemduration.txt}）。0 档的道具走的是「点一下就结算」那条路。
         */
        public int holdTicks() {
            for (Component component : added) {
                if (component.value() instanceof ItemComponents.Consumable consumable) {
                    return consumable.holdTicks();
                }
            }
            return 0;
        }
    }

    /** 补丁里的一项：类型号 + 原名 + 按量到的形状读出的值（形状只给宽度不给值的就留 null）。 */
    public record Component(int typeId, String name, Object value) {
    }

    /** {@code HashedPatchMap} 里加进去的一项：类型号 + 服务端生成器会给它打的整数。 */
    public record HashedComponent(int typeId, int hash) {
    }

    /**
     * MSC 眼里「服务端会拿去做比对」的那个栈 —— {@code container_click} 的改动表与光标带的就是它。
     *
     * 线上形状量自服务端自己的 {@code HashedStack.STREAM_CODEC}（{@code build-out/hashops-probe.log}
     * 第五段）：{@code bool 存在位 + varint itemId + varint count + varint 加项数 + 每项(varint 类型号
     * + 4 字节哈希) + varint 去项数 + 每项(varint 类型号)}，空栈只剩一个 {@code 00}。
     * 那 4 字节哈希<b>线上是大端</b>（{@code ByteBufCodecs.INT}），而算哈希时喂给 CRC32C 的子哈希
     * 是<b>小端</b>（{@code HashCode.asBytes()}）—— 两处字节序不同，抄错一边服务端就判「客户端状态不符」。
     *
     * 另两条是活服务端那一轮量出来的（{@code build-out/shape-probe16.log}，逐项 22 符合 0 不符）：
     * <b>加项的顺序不参与协议语义</b> —— 服务端 {@code HashedPatchMap.matches} 在 {@code IdentityHashMap}
     * 上遍历，只看「类型号→整数」这一份集合，所以 MSC 保持线上补丁序即可，字节序不同不能判成状态不符；
     * {@code unbreakable}/{@code glider} 这种单位型组件编码成空表，它的子哈希恰好等于
     * {@code HashOps.EMPTY_MAP = 0xc574b4c8}，而 {@code damage}/{@code repair_cost} 每个值各一个整数，
     * 已在 {@link ItemComponents} 里逐项登记。
     *
     * {@code blocked} 非空表示补丁里有 MSC 打不出哈希的组件：这时<b>不该发</b>这一项，
     * 因为服务端 {@code HashedPatchMap.matches} 只比整数，随便填一个号等于对服务端说「我这格是空的」。
     */
    public record HashedStack(boolean present, int itemId, int count,
                              List<HashedComponent> added, List<Integer> removed, List<String> blocked) {
        /** 空栈（{@code HashedStack.EMPTY}）：就一个 {@code 00}。 */
        public static final HashedStack EMPTY = new HashedStack(false, 0, 0, List.of(), List.of(), List.of());

        public boolean sendable() {
            return blocked.isEmpty();
        }
    }

    /**
     * {@code minecraft:open_screen}：容器号 + 菜单类型号（{@code MENU} 注册表的网络号）+ 标题。
     * 标题是组件，走网络 NBT，这里直接摊平成文字（{@code 11 02 08 0006 箱子} 那种）。
     */
    public record OpenScreen(int containerId, int menuTypeId, String title) {
    }

    /** {@code minecraft:container_set_slot}：容器号 + 状态号 + <b>短整数</b>槽位（-1 = 掉落/光标外）+ 栈。 */
    public record SetSlot(int containerId, int stateId, int slot, WireItem item) {
    }

    /** {@code minecraft:container_set_content}：整屏槽位一次给齐，末尾再带光标那件。 */
    public record SetContent(int containerId, int stateId, List<WireItem> slots, WireItem cursor) {
    }

    /**
     * {@code minecraft:set_equipment}：一个实体身上的若干件装备。
     * 每项前面那枚字节是 {@code 槽位序号 | 0x80}（{@code 0x80} = 后面还有），量到 {@code 22 80 剑 04 石头}：
     * 主手带标志、胸甲不带，说明「最后一项的高位是 0」；老格式则是末尾再补一个 0 字节。
     * {@link #readSetEquipment} 两种都吃，见那里的注释。
     */
    public record SetEquipment(int entityId, List<Equipment> slots) {
    }

    /** 一件装备：{@code slotCode} 是 {@code EquipmentSlot} 的序号（0 主手 / 1 副手 / 2 脚 / 3 腿 / 4 胸 / 5 头）。 */
    public record Equipment(int slotCode, WireItem item) {
    }

    /** {@code minecraft:container_data}：容器号 + 属性号 + 值，后两枚都是 <b>short</b>（17/0/42 → {@code 11 0000 002a}）。 */
    public record ContainerData(int containerId, int property, int value) {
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

    /**
     * 线上物品栈。形状见 {@link WireItem}，读法只有服务端写出来的字节定得了：
     * {@code build-out/shape-probe.log} 里 {@code 01a30701000303}（铁剑 x1 耐久 3）与
     * {@code 03a307000102}（铁剑 x3 去 max_damage）两条就是这块的单测样本。
     *
     * 补丁里每项 = varint 类型号 + 该类型的值，而值**不带头长度**，所以宽度只能问 {@link ItemComponents}。
     * 问到就继续，问不到就带着「停在哪一项、补丁还剩几字节」返回 —— 物品号与数量在补丁之前，永远读得到。
     * 唯一的例外是 {@code consumable}：前缀一定读得尽（按住时长要用它），效果列表读不尽，
     * 所以读完前缀后还要看 {@link ItemComponents.Consumable#complete()}，带效果的就照旧记「停在 #24」。
     */
    public static WireItem readItemStack(PacketBuffer body) {
        if (body.readableBytes() == 0) {
            return new WireItem(0, -1, "", List.of(), List.of(), STOPPED_TRUNCATED, 0);
        }
        int count = body.readVarInt();
        if (count <= 0) {
            return new WireItem(0, -1, "", List.of(), List.of(), STOPPED_CLEAN, body.readableBytes());
        }
        int itemId = body.readVarInt();
        var entry = dev.msc.item.ItemTable.byId(itemId);
        String id = entry == null ? "#" + itemId : entry.name();
        List<Component> added = new ArrayList<>();
        List<Integer> removed = new ArrayList<>();
        if (body.readableBytes() == 0) {
            return new WireItem(count, itemId, id, added, removed, STOPPED_TRUNCATED, 0);
        }
        int toAdd = body.readVarInt();
        int toRemove = body.readableBytes() == 0 ? 0 : body.readVarInt();
        for (int index = 0; index < toAdd; index++) {
            if (body.readableBytes() == 0) {
                return new WireItem(count, itemId, id, added, removed, STOPPED_TRUNCATED, 0);
            }
            int typeId = body.readVarInt();
            ItemComponents component = ItemComponents.of(typeId);
            if (component == null || !component.shape().selfDelimiting()) {
                return new WireItem(count, itemId, id, added, removed, typeId, body.readableBytes());
            }
            Object value;
            try {
                value = component.read(body);
            } catch (RuntimeException truncated) {
                return new WireItem(count, itemId, id, added, removed, STOPPED_TRUNCATED, 0);
            }
            added.add(new Component(typeId, component.registryName(), value));
            // consumable 是唯一「形状说自己收得尽、其实未必」的一型：前缀一定读得到，
            // 效果列表读不到。前缀照样进 added（按住时长要用），但补丁算没读尽。
            if (value instanceof ItemComponents.Consumable consumable && !consumable.complete()) {
                return new WireItem(count, itemId, id, added, removed, typeId, body.readableBytes());
            }
        }
        for (int index = 0; index < toRemove; index++) {
            if (body.readableBytes() == 0) {
                return new WireItem(count, itemId, id, added, removed, STOPPED_TRUNCATED, 0);
            }
            removed.add(body.readVarInt());
        }
        return new WireItem(count, itemId, id, added, removed, STOPPED_CLEAN, body.readableBytes());
    }

    /** {@code minecraft:open_screen}：byte 容器号 + varint 菜单类型号 + 标题组件（网络 NBT）。 */
    public static OpenScreen readOpenScreen(PacketBuffer body) {
        int containerId = body.readUnsignedByte();
        int menuTypeId = body.readVarInt();
        return new OpenScreen(containerId, menuTypeId, ComponentText.read(body));
    }

    /** {@code minecraft:container_set_slot}：byte + varint 状态号 + <b>short</b> 槽位 + 栈。 */
    public static SetSlot readContainerSetSlot(PacketBuffer body) {
        int containerId = body.readUnsignedByte();
        int stateId = body.readVarInt();
        int slot = body.readShort();
        return new SetSlot(containerId, stateId, slot, readItemStack(body));
    }

    /** {@code minecraft:container_set_content}：byte + varint 状态号 + varint 槽数 + 逐槽栈 + 光标栈。 */
    public static SetContent readContainerSetContent(PacketBuffer body) {
        int containerId = body.readUnsignedByte();
        int stateId = body.readVarInt();
        int slots = body.readVarInt();
        List<WireItem> content = new ArrayList<>(Math.max(0, Math.min(slots, 368)));
        for (int index = 0; index < slots && body.readableBytes() > 0; index++) {
            content.add(readItemStack(body));
        }
        WireItem cursor = body.readableBytes() > 0 ? readItemStack(body) : null;
        return new SetContent(containerId, stateId, content, cursor);
    }

    /**
     * {@code minecraft:set_equipment}：varint 实体号 + 若干项「byte 槽位（最高位 = 后面还有）+ 栈」。
     * 1.21.11 量到的是「最后一项高位为 0」，早期版本是「末尾再补一个 0 字节」；两种都在下面吃下，
     * 吃不到的那种也不会读歪：高位为 0 就收工。
     */
    public static SetEquipment readSetEquipment(PacketBuffer body) {
        int entityId = body.readVarInt();
        List<Equipment> slots = new ArrayList<>();
        while (body.readableBytes() > 0) {
            int flag = body.readUnsignedByte();
            if (flag == 0) {
                break;
            }
            slots.add(new Equipment(flag & 0x7F, readItemStack(body)));
            if ((flag & 0x80) == 0) {
                break;
            }
        }
        return new SetEquipment(entityId, slots);
    }

    /** {@code minecraft:container_data}：byte 容器号 + short 属性号 + short 值。 */
    public static ContainerData readContainerData(PacketBuffer body) {
        int containerId = body.readUnsignedByte();
        return new ContainerData(containerId, body.readShort(), body.readShort());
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

    // ------------------------------------------------ 交互与容器（MSC → 服务端，形状量自服务端自己的包类）

    /** {@code minecraft:swing} 的手位：0 = 主手，1 = 副手（{@code InteractionHand} 声明序）。 */
    public static final int HAND_MAIN = 0;
    public static final int HAND_OFF = 1;

    /** {@code minecraft:block_dig} 的三种「挖」与两种丢弃，序号量自 {@code ServerboundPlayerActionPacket$Action}
     *  的声明序（{@code build-out/use-actionenum.txt}）：start0 abort1 stop2 drop_all3 drop4 release5 swap6 stab7。 */
    public static final int ACTION_START_DIG = 0;
    public static final int ACTION_ABORT_DIG = 1;
    public static final int ACTION_STOP_DIG = 2;
    public static final int ACTION_DROP_ITEM = 4;
    public static final int ACTION_DROP_STACK = 3;
    public static final int ACTION_RELEASE_USE = 5;
    public static final int ACTION_SWAP_OFFHAND = 6;
    /**
     * {@code STAB}(=7)：三叉戟掷出后原版客户端补的那一档。服务端确实有分支（反查
     * {@code build-out/use-switchmap.txt} + {@code build-out/use-stab.txt}），但它读的是主手物品的
     * {@code PIERCING_WEAPON} 组件，组件不在就 <b>直接 return</b> —— 普通物品发 07 只是白发。
     */
    public static final int ACTION_STAB = 7;

    /** 动作号的名，日志与界面用；表外的号原样报出来，不猜。 */
    public static String actionTypeName(int actionOrdinal) {
        return switch (actionOrdinal) {
            case ACTION_START_DIG -> "start_dig";
            case ACTION_ABORT_DIG -> "abort_dig";
            case ACTION_STOP_DIG -> "stop_dig";
            case ACTION_DROP_STACK -> "drop_stack";
            case ACTION_DROP_ITEM -> "drop_one";
            case ACTION_RELEASE_USE -> "release_use";
            case ACTION_SWAP_OFFHAND -> "swap_offhand";
            case ACTION_STAB -> "stab";
            default -> "未知(" + actionOrdinal + ")";
        };
    }

    /** {@code minecraft:interact} 的三档：右点 / 攻击 / 定点右点（{@code ActionType} 声明序）。 */
    public static final int INTERACT_ATTACK = 1;
    /** {@code minecraft:interact} 里 {@code INTERACT_AT} 那档的序号。 */
    public static final int INTERACT_AT_LOCATION = 2;

    /**
     * {@code minecraft:container_click} 的点击类型，序号 = {@code ClickType} 的<b>声明序</b>
     * （{@code FriendlyByteBuf.writeEnum} 写 {@code varint(ordinal)}）。
     * 实测过两次：{@code build-out/hashops-probe.log} 里服务端写的样例最后一字节 {@code 00} = PICKUP，
     * 探针 16 的 {@code 01 …} = QUICK_MOVE，与这张表对得上。
     */
    public static final int CLICK_PICKUP = 0;
    public static final int CLICK_QUICK_MOVE = 1;
    public static final int CLICK_SWAP = 2;
    public static final int CLICK_CLONE = 3;
    public static final int CLICK_THROW = 4;
    public static final int CLICK_QUICK_CRAFT = 5;
    public static final int CLICK_PICKUP_ALL = 6;

    /** {@code container_click} 的槽号哨兵：{@code -999} = 「动的是光标，不是某一格」。 */
    public static final int SLOT_CARRIED = -999;

    /** 点击类型的名，给日志与界面；MSC 表里没有的号原样报出来。 */
    public static String clickTypeName(int clickTypeOrdinal) {
        return switch (clickTypeOrdinal) {
            case CLICK_PICKUP -> "pickup";
            case CLICK_QUICK_MOVE -> "quick_move";
            case CLICK_SWAP -> "swap";
            case CLICK_CLONE -> "clone";
            case CLICK_THROW -> "throw";
            case CLICK_QUICK_CRAFT -> "quick_craft";
            case CLICK_PICKUP_ALL -> "pickup_all";
            default -> "未知(" + clickTypeOrdinal + ")";
        };
    }

    /**
     * {@code minecraft:swing}：只有一个 {@code writeEnum(hand)}，而 {@code FriendlyByteBuf.writeEnum}
     * 写的是 {@code varint(ordinal)}（量到主手 = {@code 00}、副手 = {@code 01}）。
     */
    public static void writeSwing(PacketBuffer body, int handOrdinal) {
        body.writeVarInt(handOrdinal);
    }

    /** {@code minecraft:set_carried_item}：槽位是 <b>short</b>，不是 varint（量到 3 → {@code 0003}）。 */
    public static void writeSetCarriedItem(PacketBuffer body, int slot) {
        body.writeShort(slot);
    }

    /**
     * {@code minecraft:player_action}（挖/停/丢/换手都走这一包）：
     * {@code varint(action) + long(BlockPos) + byte(direction 的 3DDataValue) + varint(sequence)}。
     * 方向那枚是<b>字节</b>，别的包里的 Direction 是 varint —— 两边不一样，别混。
     * 换手那档服务端读的是「{@code ItemStack} 的序号」放在 {@code direction} 位置，序号 6 时 {@code swapIndex}。
     */
    public static void writePlayerAction(PacketBuffer body, int actionOrdinal, long blockPosition,
                                         int directionOrdinal, int sequence) {
        body.writeVarInt(actionOrdinal);
        body.writeBlockPosition(blockPosition);
        body.writeByte(directionOrdinal);
        body.writeVarInt(sequence);
    }

    /**
     * {@code minecraft:player_action} 的换手档：{@code SWAP_ITEM_WITH_OFFHAND}(=6) 后面那枚字节写的是
     * .hotbar 槽号（服务端 {@code getSwapIndex()} 读的就是它），量到 {@code 06 …slot… 00}。
     */
    public static void writeSwapOffhand(PacketBuffer body, int hotbarSlot, int sequence) {
        body.writeVarInt(ACTION_SWAP_OFFHAND);
        body.writeBlockPosition(0L);
        body.writeByte(hotbarSlot);
        body.writeVarInt(sequence);
    }

    /**
     * {@code minecraft:use_item}（右键长按/吃东西）：{@code varint(hand) + varint(sequence)
     * + float(yRot) + float(xRot)} —— 视角是<b>浮点</b>，量到 {@code 000b3fc00000be800000}。
     */
    public static void writeUseItem(PacketBuffer body, int handOrdinal, int sequence, float yRot, float xRot) {
        body.writeVarInt(handOrdinal);
        body.writeVarInt(sequence);
        body.writeFloat(yRot);
        body.writeFloat(xRot);
    }

    /**
     * {@code minecraft:use_item_on}（把东西放在方块上）：{@code varint(hand) + BlockHitResult
     * + varint(sequence)}，而 {@code BlockHitResult} = {@code long 坐标 + varint 方向 + 3×float  hitPos
     * + bool(isInside) + bool(撞世界边界)}。量到 25 字节：{@code 00 fffefe400000c040 01 40f00000 c27f0000 c1480000 00 00 0c}。
     */
    public static void writeUseItemOn(PacketBuffer body, int handOrdinal, long blockPosition, int directionOrdinal,
                                      float hitX, float hitY, float hitZ, boolean inside, boolean worldBorder,
                                      int sequence) {
        body.writeVarInt(handOrdinal);
        body.writeBlockPosition(blockPosition);
        body.writeVarInt(directionOrdinal);
        body.writeFloat(hitX);
        body.writeFloat(hitY);
        body.writeFloat(hitZ);
        body.writeBoolean(inside);
        body.writeBoolean(worldBorder);
        body.writeVarInt(sequence);
    }

    /**
     * {@code minecraft:interact}（右点/攻击实体）：{@code varint(实体号) + varint(ActionType) + 动作载荷
     * + bool(usingSecondaryAction)}。载荷量到两种：{@code INTERACT} 只有 {@code varint(hand)}（4 字节整包），
     * {@code ATTACK} 什么都没有（3 字节整包）。
     */
    public static void writeInteract(PacketBuffer body, int entityId, int actionTypeOrdinal, int handOrdinal,
                                     boolean secondary) {
        body.writeVarInt(entityId);
        body.writeVarInt(actionTypeOrdinal);
        if (actionTypeOrdinal != INTERACT_ATTACK) {
            body.writeVarInt(handOrdinal);
        }
        body.writeBoolean(secondary);
    }

    /**
     * {@code minecraft:interact} 的 {@code INTERACT_AT} 档：载荷是 <b>3×float 的命中点 + varint(hand)</b>
     * —— 点在手持前面（{@code InteractionAtLocationAction.write} 的调用序），和 {@code use_item_on}
     * 里那个「先 hand」正好相反。
     */
    public static void writeInteractAtLocation(PacketBuffer body, int entityId, double x, double y, double z,
                                               int handOrdinal, boolean secondary) {
        body.writeVarInt(entityId);
        body.writeVarInt(INTERACT_AT_LOCATION);
        body.writeFloat((float) x);
        body.writeFloat((float) y);
        body.writeFloat((float) z);
        body.writeVarInt(handOrdinal);
        body.writeBoolean(secondary);
    }

    /** {@code minecraft:container_close}：一个 varint 容器号（量到 17 → {@code 11}）。 */
    public static void writeContainerClose(PacketBuffer body, int containerId) {
        body.writeVarInt(containerId);
    }

    /** {@code minecraft:container_button_click}：varint 容器号 + varint 按钮号（量到 17/1 → {@code 1101}）。 */
    public static void writeContainerButtonClick(PacketBuffer body, int containerId, int button) {
        body.writeVarInt(containerId);
        body.writeVarInt(button);
    }

    /**
     * {@code minecraft:container_click} 的<b>空改动</b>形态：改动表一条不报、光标报空。
     * 只在 MSC 还判不出改动（容器号没账、或改动格里有打不出哈希的组件）时用。
     */
    public static void writeContainerClickEmpty(PacketBuffer body, int containerId, int stateId, int slot,
                                                int button, int clickTypeOrdinal) {
        writeContainerClick(body, containerId, stateId, slot, button, clickTypeOrdinal,
                List.of(), HashedStack.EMPTY);
    }

    /**
     * 把 MSC 读到的一格状态换成 {@link HashedStack}（{@code container_click} 的改动表要的就是它）。
     *
     * 打不出哈希的组件进 {@code blocked}：调用方见到非空就别发这一项 —— 服务端
     * {@code HashedPatchMap.matches} 只比整数，少一项哈希等于对服务端宣称「这格没有那个组件」，
     * 之后每次同步它都会重发，比不发还糟。
     */
    public static HashedStack hashed(WireItem item) {
        if (item == null || item.isEmpty()) {
            return HashedStack.EMPTY;
        }
        List<HashedComponent> added = new ArrayList<>();
        List<String> blocked = new ArrayList<>();
        for (Component component : item.added()) {
            ItemComponents type = ItemComponents.of(component.typeId());
            if (type == null) {
                blocked.add("组件 #" + component.typeId() + " " + component.name()
                        + " MSC 没登记哈希规则");
                continue;
            }
            Integer hash = type.hash(component.value());
            if (hash == null) {
                blocked.add(type.unhashableReason());
                continue;
            }
            added.add(new HashedComponent(component.typeId(), hash));
        }
        if (!item.complete()) {
            blocked.add("补丁未读尽（停在组件 #" + item.stoppedAtComponent() + "，剩 "
                    + item.unparsedBytes() + " 字节）");
        }
        return new HashedStack(true, item.itemId(), item.count(), added, item.removed(), blocked);
    }

    /**
     * 写一枚 {@code HashedStack}。形状照 {@code build-out/hashops-probe.log} 第四段：
     * {@code HashedStack(stone x64) = 01 01 40 00 00}、
     * {@code HashedStack(diamond_sword) = 01 a807 01 02 03 e237f49d 04 c574b4c8 00}
     * —— 后两段就是 {@code damage=3}/{@code unbreakable} 的<b>大端</b>整数哈希。
     */
    public static void writeHashedStack(PacketBuffer body, HashedStack stack) {
        if (!stack.present()) {
            body.writeBoolean(false);
            return;
        }
        body.writeBoolean(true);
        body.writeVarInt(stack.itemId());
        body.writeVarInt(stack.count());
        body.writeVarInt(stack.added().size());
        for (HashedComponent component : stack.added()) {
            body.writeVarInt(component.typeId());
            body.writeInt(component.hash());
        }
        body.writeVarInt(stack.removed().size());
        for (int typeId : stack.removed()) {
            body.writeVarInt(typeId);
        }
    }

    /** 改动表里的一格：线上槽号 + MSC 认为这一格现在是什么。 */
    public record ChangedSlot(int slot, HashedStack stack) {
    }

    /**
     * {@code minecraft:container_click} 的<b>带改动表</b>形态。
     *
     * 字段宽度是从 {@code hashops-probe.log} 第五段那条 19 字节样例反解出来又用探针正解过的：
     * {@code 00 01 0005 00 00 01 0005 01010a0000 00 0101010000} =
     * 容器(byte) 状态号(varint) 槽号(short) 按钮(byte) 点击类型(varint) 改动条数(varint)
     * <b>改动槽号(short)</b> 那格的 HashedStack 光标 HashedStack。
     * 改动槽号是 short 不是 varint —— 样例总长 19 字节只在按 short 时对得上。
     */
    public static void writeContainerClick(PacketBuffer body, int containerId, int stateId, int slot,
                                           int button, int clickTypeOrdinal,
                                           List<ChangedSlot> changed, HashedStack carried) {
        body.writeByte(containerId);
        body.writeVarInt(stateId);
        body.writeShort(slot);
        body.writeByte(button);
        body.writeVarInt(clickTypeOrdinal);
        body.writeVarInt(changed.size());
        for (ChangedSlot entry : changed) {
            body.writeShort(entry.slot());
            writeHashedStack(body, entry.stack());
        }
        writeHashedStack(body, carried);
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
