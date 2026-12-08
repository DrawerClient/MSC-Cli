package dev.msc.protocol.play;

import dev.msc.block.BlockStates;
import dev.msc.entity.ClientEntities;
import dev.msc.entity.Entity;
import dev.msc.entity.EntityTypeNames;
import dev.msc.protocol.PacketTables;
import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.packet.PacketChannel;

import java.io.EOFException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/**
 * play 状态的会话：进世界之后 MSC 该做的那几件事 —— 回心跳、认传送、收发聊天与命令、报位置与视角。
 *
 * 它是**单线程、由调用方驱动**的：{@link #pumpOne(int)} 读一个包并处理掉，没包就返回。
 * 不自己起线程、不做重连、不猜包号（号一律问 {@link PacketTables}），因为调用方有两种：
 * 探针要在一个循环里把证据按顺序打出来，界面以后要把它挂在自己的 tick 上。
 *
 * 每条结论都走 {@code log}：收到的包先打原始帧与 hex，再打解出来的字段；
 * 发出的包打号、名字和载荷。解不了的字段一律照实说「没解」，不拿半截字节凑成结论。
 *
 * 走动与转视角只在收到过 {@code minecraft:player_position} 之后才发：坐标基准是服务端给的，
 * 没给过就报数等于凭空造一个位置，服务端只会把它纠回来，读数没法解释。
 */
public final class PlaySession implements AutoCloseable {
    private static final String STATE = "game";
    /** {@code ServerboundPlayerCommandPacket$Action} 里 START_FALL_FLYING 的序号（枚举第 7 个）。 */
    private static final int ACTION_START_FALL_FLYING = 6;
    /**
     * 世界流式包：一进世界就每秒几百个，内容是一整段区块或实体位移。
     * 这些包**每一包都记账**（{@link ClientEntities} 攒绝对坐标），但日志只报第一次——
     * 否则一次探针两万行，把心跳和聊天那几条关键证据埋掉。
     * 数量不丢：结束时的 {@link #seenByName()} 仍然逐个计数，实体侧的累计数在 {@link #entities()} 里。
     * 名单来自 2026-11-04 那一轮实测的计数排行（{@code build/protocol-probe.log}），不是照 wiki 猜的。
     */
    private static final Set<String> STREAMING = Set.of("minecraft:level_chunk_with_light",
            "minecraft:section_blocks_update", "minecraft:block_update", "minecraft:light_update",
            "minecraft:move_entity_pos", "minecraft:move_entity_rot", "minecraft:move_entity_pos_rot",
            "minecraft:set_entity_motion", "minecraft:rotate_head", "minecraft:entity_position_sync",
            "minecraft:add_entity", "minecraft:remove_entities", "minecraft:set_entity_data",
            "minecraft:update_attributes", "minecraft:entity_event", "minecraft:set_equipment",
            "minecraft:bundle_delimiter", "minecraft:set_time");

    private final PacketChannel channel;
    private final PacketTables tables;
    private final int protocol;
    private final Consumer<String> log;
    private volatile Consumer<String> roomMessages = message -> {
    };
    private final Map<String, Integer> seen = new TreeMap<>();
    private final List<String> chatLines = new ArrayList<>();
    /**
     * 本次连接见过的实体。服务端的实体号只在连接内有效，所以这张表跟着会话走，不跨连接复用。
     */
    private final ClientEntities entities = new ClientEntities();
    /** 方块状态号 → 名字、实体类型号 → 名字：都从盘上按协议号读，读不到就只报数字（不猜名字）。 */
    private final BlockStates blockStates;
    private final EntityTypeNames entityTypes;

    private PlayWire.Login login;
    private PlayWire.Teleport position;
    /**
     * 服务端最后一次钉给本客户端的位置与视角（{@code minecraft:player_position} 里读的）。
     * 走动包得照着它写：报一个服务端没给过的坐标，等于凭空造一个位置。
     */
    private double serverX;
    private double serverY;
    private double serverZ;
    private float serverYRot;
    private float serverXRot;
    private boolean anchored;
    /** 客户端这一侧报过的坐标：走动之后画面要显示的是「我报到哪儿了」，和服务端那份分开记。 */
    private double claimedX;
    private double claimedY;
    private double claimedZ;
    private float claimedYRot;
    private float claimedXRot;
    private String disconnectReason;
    private int keepAliveSeen;
    private int keepAliveReplied;
    private int teleportsSeen;
    private int teleportsAcked;
    private int chatSent;
    private int commandsSent;
    private int movesSent;
    private int looksSent;
    private int blockChanges;
    /**
     * 开着的容器（容器号 → 内容）。服务端可以在一次会话里开多个（比如同时开着箱子和背包），
     * 但 {@code open_screen} 一旦来了旧的那个就作废，所以这里只留最新一个也够用 —— 表按号存是为了
     * {@code container_set_slot} 带着别的号来时不串台。
     */
    private final Map<Integer, dev.msc.menu.OpenMenu> openMenus = new java.util.concurrent.ConcurrentHashMap<>();
    private int containerEvents;
    private int equipmentSeen;
    private int swingSeen;
    private int damageEvents;
    /**
     * 交互包的序号（{@code player_action}/{@code use_item}/{@code use_item_on} 末尾那个 varint）。
     * 服务端用它挡重放，要求**单调不减**，所以这里只加不减；从 0 起。
     */
    private int interactionSequence;
    /**
     * 本次会话的档案钥匙与签名链。没挂钥匙（离线身份、Drawer 身份、或取钥匙失败）就是 null，
     * 聊天退回无签名那一条路 —— 服务端收不收由它的 {@code enforce-secure-profile} 说，不由这里说。
     */
    private dev.msc.protocol.chat.ProfileKey profileKey;
    private dev.msc.protocol.chat.ChatSigner signer;
    /** {@code chat_session_update} 发出去几次（正常一次；0 表示挂了钥匙但没公告）。 */
    private int sessionAnnouncements;
    /** 中途换过几次钥匙（每次换都另起一条链、另公告一次）。 */
    private int keyRotations;
    /** 发出去的聊天里带签名 / 不带签名各几条。 */
    private int chatSigned;
    private int chatUnsigned;
    /** 服务端回播的 {@code player_chat} 里带签名的条数，以及其中「发送者是我们自己」的最大链上序号。 */
    private int signedEchoes;
    private int ownLinkHigh;
    /** 钥匙挂不上时的原话（网络错误、身份没凭据都记在这里，界面上看得见是哪种）。 */
    private String keyNote = "未挂档案钥匙（聊天走无签名）";
    /** 服务端用 {@code entity_position_sync} 把本客户端钉回坐标的次数（基准每次跟着换）。 */
    private int selfSyncs;
    private dev.msc.block.BlockChange lastBlockChange;
    private long bytesSent;
    private boolean eof;
    /**
     * 客户端主动问的延迟：{@code minecraft:ping_request} 的号 → 发出时刻（纳秒）。
     * 服务端答回来的是 {@code minecraft:pong_response}，两边同号才算一次往返；号对不上的答不计。
     */
    private final Map<Integer, Long> latencyProbes = new HashMap<>();
    private int latencySent;
    private int latencyResponses;
    private long latencyMicros;

    public PlaySession(PacketChannel channel, PacketTables tables, int protocol, Consumer<String> log) {
        this.channel = channel;
        this.tables = tables;
        this.protocol = protocol;
        this.log = log;
        this.blockStates = BlockStates.load(protocol, log);
        this.entityTypes = EntityTypeNames.load(protocol, log);
    }

    // ------------------------------------------------------------------ 驱动

    /**
     * 读并处理一个包。{@code waitMs} 之内没包就返回 false（连接还活着，只是安静）。
     * 对面关掉连接返回 false 并把 {@link #isConnected()} 变成假。
     */
    public boolean pumpOne(int waitMs) throws IOException {
        channel.setReadTimeout(waitMs);
        PacketChannel.Received packet;
        try {
            packet = channel.receive();
        } catch (SocketTimeoutException quiet) {
            if (channel.midFrame()) {
                eof = true;
                log.accept("读超时发生在一帧中间（已吃掉 " + channel.frameBytesInProgress()
                        + " 字节），流对齐已丢失，本连接不再继续读取");
            }
            return false;
        } catch (EOFException ended) {
            eof = true;
            log.accept("连接被服务端结束（读到 EOF）");
            return false;
        }
        if (packet == null) {
            eof = true;
            log.accept("连接被服务端结束");
            return false;
        }
        String name = tables.clientboundName(STATE, packet.id());
        boolean streaming = STREAMING.contains(name);
        boolean firstOfKind = seen.merge(name, 1, Integer::sum) == 1;
        if (!streaming || firstOfKind) {
            log.accept("<< state=" + STATE + " id=0x" + Integer.toHexString(packet.id()) + " = " + name
                    + " 载荷 " + packet.body().readableBytes() + " 字节 hex=" + packet.body().remainingHex(32)
                    + (streaming ? "（流式包：之后同类只计数，见结束时的计数表）" : ""));
            log.accept("   原始帧（阈值 " + channel.compressionThreshold() + "）= " + channel.lastFrameHex());
        }
        handle(name, packet.body());
        return true;
    }

    /** 一直读到 {@code deadlineMillis}（绝对时间），返回这段时间里处理掉的包数。 */
    public int pumpUntil(long deadlineMillis, int waitMs) throws IOException {
        int handled = 0;
        while (System.currentTimeMillis() < deadlineMillis && isConnected()) {
            if (pumpOne(waitMs)) {
                handled++;
            }
        }
        return handled;
    }

    private void handle(String name, PacketBuffer body) throws IOException {
        switch (name) {
            case "minecraft:login" -> {
                login = PlayWire.readLogin(body);
                entities.selfId(login.playerId());
                log.accept("   login：playerId=" + login.playerId() + " 维度=" + login.dimension()
                        + " 模式=" + PlayWire.gameTypeName(login.gameType())
                        + " 视距=" + login.chunkRadius() + " 种子=0x" + Long.toHexString(login.seed())
                        + " 世界清单=" + login.levels() + " 剩余未解字节=" + body.readableBytes());
                send("player_loaded", new PacketBuffer(8), "空体（本客户端无需加载地形）");
            }
            case "minecraft:player_position" -> {
                position = PlayWire.readTeleport(body);
                teleportsSeen++;
                log.accept("   " + PlayWire.describe(position) + " 剩余未解字节=" + body.readableBytes()
                        + "（相对位之后还有一枚 onGround，MSC 用不上不解）");
                anchor(position);
                PacketBuffer ack = new PacketBuffer(8);
                PlayWire.writeAcceptTeleport(ack, position.id());
                if (send("accept_teleportation", ack, "认 id=" + position.id())) {
                    teleportsAcked++;
                }
            }
            case "minecraft:keep_alive" -> {
                long id = PlayWire.readKeepAliveId(body);
                keepAliveSeen++;
                PacketBuffer echo = new PacketBuffer(16);
                PlayWire.writeKeepAlive(echo, id);
                log.accept("   心跳 id=0x" + Long.toHexString(id) + "（不按时回服务端会踢人）");
                if (send("keep_alive", echo, "同 id 0x" + Long.toHexString(id))) {
                    keepAliveReplied++;
                }
            }
            case "minecraft:ping" -> {
                int id = PlayWire.readPingId(body);
                PacketBuffer echo = new PacketBuffer(8);
                PlayWire.writePong(echo, id);
                send("pong", echo, "同 id=" + id);
            }
            case "minecraft:system_chat" -> {
                PlayWire.Chat chat = PlayWire.readSystemChat(body);
                record(chat.overlay() ? "actionbar " : "", chat.text());
            }
            case "minecraft:disguised_chat" -> record("", PlayWire.readDisguisedChat(body));
            case "minecraft:player_chat" -> {
                PlayWire.SignedChat chat = PlayWire.readPlayerChat(body);
                if (chat.signed()) {
                    signedEchoes++;
                }
                if (signer != null && chat.sender().equals(signer.player())) {
                    ownLinkHigh = Math.max(ownLinkHigh, chat.linkIndex());
                }
                record(chat.sender() + " ", chat.message());
                log.accept("   聊天 globalIndex=" + chat.globalIndex() + " 链上序号=" + chat.linkIndex()
                        + (chat.signed() ? " 带签名" : " 无签名（服务端 enforce-secure-profile=false）")
                        + "，正文之后还有 " + chat.unparsedBytes()
                        + " 字节（时间戳/salt/已阅清单/未签名副本/过滤器/聊天类型）未解析");
                PacketBuffer ack = new PacketBuffer(8);
                PlayWire.writeChatAck(ack, chat.globalIndex());
                send("chat_ack", ack, "认 offset=" + chat.globalIndex());
            }
            case "minecraft:player_abilities" -> log.accept("   可飞行 = " + PlayWire.readAbilityCanFly(body)
                    + " 剩余字节=" + body.readableBytes());
            case "minecraft:add_entity" -> {
                PlayWire.AddEntity spawned = PlayWire.readAddEntity(body);
                Entity entity = entities.spawn(spawned);
                if (first(name)) {
                    log.accept("   add_entity：" + entity.positionLine() + " 类型="
                            + entityTypes.describe(spawned.typeId()) + " uuid=" + spawned.uuid()
                            + " data 字段=" + spawned.data() + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:move_entity_pos", "minecraft:move_entity_rot", "minecraft:move_entity_pos_rot" -> {
                PlayWire.Move move = switch (name) {
                    case "minecraft:move_entity_pos" -> PlayWire.readMovePos(body);
                    case "minecraft:move_entity_rot" -> PlayWire.readMoveRot(body);
                    default -> PlayWire.readMovePosRot(body);
                };
                Entity entity = entities.applyMove(move);
                if (first(name)) {
                    log.accept("   " + name.substring("minecraft:".length()) + "：实体 " + move.id()
                            + (move.hasPosition() ? " 增量=(" + move.deltaX() + ", " + move.deltaY() + ", "
                            + move.deltaZ() + ")（1/4096 格）" : " 本包不带位置")
                            + (move.hasRotation() ? String.format(Locale.ROOT, " 字节角=%d/%d → %.1f/%.1f°",
                            move.yRot(), move.xRot(), Entity.unpackDegrees(move.yRot()),
                            Entity.unpackDegrees(move.xRot())) : " 本包不带视角")
                            + " 着地=" + move.onGround()
                            + (entity == null ? " —— 这个号不在场（没收到过它的 add_entity），只计数不建条目"
                            : " → " + entity.positionLine())
                            + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:entity_position_sync" -> {
                PlayWire.PositionSync sync = PlayWire.readEntityPositionSync(body);
                Entity entity = entities.applyPositionSync(sync);
                boolean self = entities.isSelf(sync.id());
                if (first(name)) {
                    log.accept("   entity_position_sync：实体 " + sync.id() + (self ? "（自己）" : "")
                            + " 绝对位=("
                            + sync.position()[0] + ", " + sync.position()[1] + ", " + sync.position()[2]
                            + ") 速度=(" + sync.movement()[0] + ", " + sync.movement()[1] + ", "
                            + sync.movement()[2] + ") 视角=" + sync.yRot() + "/" + sync.xRot()
                            + " 着地=" + sync.onGround()
                            + (entity == null
                            ? (self ? " —— 自己那号不在实体表里（服务端不给自己 add_entity），基准走 reanchor"
                            : " —— 这个号不在场，只报读数不建条目")
                            : " → 基准换到 " + entity.positionLine())
                            + " 剩余未解字节=" + body.readableBytes());
                }
                if (self) {
                    reanchor(sync);
                }
            }
            case "minecraft:rotate_head" -> {
                PlayWire.HeadYaw head = PlayWire.readRotateHead(body);
                entities.applyHeadYaw(head.id(), head.yHeadRot());
                if (first(name)) {
                    log.accept("   rotate_head：实体 " + head.id() + " 字节=" + head.yHeadRot()
                            + String.format(Locale.ROOT, " → 头向=%.1f°", Entity.unpackDegrees(head.yHeadRot()))
                            + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:set_entity_motion" -> {
                PlayWire.Motion motion = PlayWire.readSetEntityMotion(body);
                entities.applyMotion(motion.id(), motion.movement());
                if (first(name)) {
                    log.accept("   set_entity_motion：实体 " + motion.id() + " 速度=" + motion.movement()[0]
                            + ", " + motion.movement()[1] + ", " + motion.movement()[2]
                            + "（LpVec3 还原值）剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:remove_entities" -> {
                List<Integer> ids = PlayWire.readRemoveEntities(body);
                List<Integer> gone = entities.remove(ids);
                if (first(name)) {
                    log.accept("   remove_entities：报来 " + ids + "（" + ids.size() + " 个）在场被摘 " + gone
                            + "，表里本来就没有的累计 " + entities.unknownRemovals()
                            + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:set_entity_data" -> {
                PlayWire.EntityData data = PlayWire.readSetEntityData(body);
                entities.applyData(data);
                if (first(name)) {
                    log.accept("   " + describeEntityData(data) + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:block_update" -> {
                dev.msc.block.BlockChange change = PlayWire.readBlockUpdate(body);
                blockChanges++;
                lastBlockChange = change;
                if (first(name)) {
                    log.accept("   block_update：" + change.describe(blockStates) + " 状态号=" + change.stateId()
                            + " 名字来自" + (blockStates.lookup(change.stateId()).known()
                            ? "表（" + blockStates.size() + " 条）" : "不了，只能报数字")
                            + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:open_screen" -> {
                PlayWire.OpenScreen screen = PlayWire.readOpenScreen(body);
                openMenus.values().forEach(dev.msc.menu.OpenMenu::markClosed);
                dev.msc.menu.OpenMenu menu = new dev.msc.menu.OpenMenu(screen.containerId(),
                        screen.menuTypeId(), screen.title());
                openMenus.put(screen.containerId(), menu);
                containerEvents++;
                log.accept("   open_screen：" + menu.describe() + " 剩余未解字节=" + body.readableBytes());
            }
            case "minecraft:container_set_content" -> {
                PlayWire.SetContent content = PlayWire.readContainerSetContent(body);
                dev.msc.menu.OpenMenu menu = menuFor(content.containerId());
                menu.apply(content);
                containerEvents++;
                log.accept("   container_set_content：" + menu.describe()
                        + " 剩余未解字节=" + body.readableBytes());
                List<String> rows = slotLines(menu);
                if (!rows.isEmpty()) {
                    log.accept("   内容 = " + rows);
                }
            }
            case "minecraft:container_set_slot" -> {
                PlayWire.SetSlot slot = PlayWire.readContainerSetSlot(body);
                dev.msc.menu.OpenMenu menu = menuFor(slot.containerId());
                menu.apply(slot);
                containerEvents++;
                if (first(name)) {
                    log.accept("   container_set_slot：容器 " + slot.containerId() + " 状态号=" + slot.stateId()
                            + " 槽 " + slot.slot() + " = " + dev.msc.menu.OpenMenu.summary(slot.item())
                            + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:container_data" -> {
                PlayWire.ContainerData data = PlayWire.readContainerData(body);
                menuFor(data.containerId()).apply(data);
                containerEvents++;
                if (first(name)) {
                    log.accept("   container_data：容器 " + data.containerId() + " 属性 " + data.property()
                            + " = " + data.value() + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:close_container" -> {
                int containerId = body.readUnsignedByte();
                dev.msc.menu.OpenMenu menu = openMenus.remove(containerId);
                containerEvents++;
                if (menu == null) {
                    log.accept("   close_container：容器号 " + containerId + " MSC 这边没开着过（服务端单方面关的？）");
                } else {
                    menu.markClosed();
                    log.accept("   close_container：" + menu.describe());
                }
            }
            case "minecraft:set_equipment" -> {
                PlayWire.SetEquipment equipment = PlayWire.readSetEquipment(body);
                equipmentSeen++;
                if (entities.isSelf(equipment.entityId())) {
                    rememberHeld(equipment);
                }
                if (first(name)) {
                    StringBuilder items = new StringBuilder();
                    for (PlayWire.Equipment entry : equipment.slots()) {
                        if (!items.isEmpty()) {
                            items.append("，");
                        }
                        items.append(entry.slotCode()).append('=').append(dev.msc.menu.OpenMenu.summary(entry.item()));
                    }
                    log.accept("   set_equipment：实体 " + equipment.entityId() + " 件数=" + equipment.slots().size()
                            + " " + (items.isEmpty() ? "（空手，服务端发了个零项列表）" : items)
                            + " 剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:animate" -> {
                int entityId = body.readVarInt();
                int animation = body.readUnsignedByte();
                swingSeen++;
                if (first(name)) {
                    log.accept("   animate：实体 " + entityId + " 动作号=" + animation
                            + "（1=挥主手 3=挥副手，服务端不发消息表，只有数字）剩余未解字节=" + body.readableBytes());
                }
            }
            case "minecraft:take_item_entity" -> {
                int source = body.readVarInt();
                int target = body.readVarInt();
                log.accept("   take_item_entity：实体 " + target + " 从 " + source + " 拿走了东西"
                        + " 剩余未解字节=" + body.readableBytes());
            }
            case "minecraft:damage_event" -> {
                // ClientboundDamageEventPacket = varint 伤害类型 + varint 源头 + varint 起因 + float 伤害
                // + optional(BlockPos)；后两枚可空，所以按剩余字节决定读不读，不猜
                int damageType = body.readVarInt();
                int sourceId = body.readVarInt();
                int causeId = body.readVarInt();
                float damage = body.readFloat();
                long position = body.readableBytes() >= 8 ? body.readLong() : 0L;
                damageEvents++;
                log.accept("   damage_event：伤害类型 #" + damageType + " 实体 " + (sourceId - 1) + " 打成 "
                        + damage + (position == 0L ? "" : "（带着位置）")
                        + " 剩余未解字节=" + body.readableBytes());
            }
            case "minecraft:respawn" -> {
                // 服务端从这一包起重发整套实体，旧号一律作废（留着会把上一维度的人摆到当前坐标旁边）
                int stale = entities.size();
                entities.clear();
                log.accept("   respawn：实体表清空 " + stale + " 条，剩余字节 " + body.readableBytes() + " 本轮不读字段");
            }
            case "minecraft:chunk_batch_finished" -> {
                PacketBuffer ack = new PacketBuffer(8);
                PlayWire.writeChunkBatchReceived(ack, 1.0F);
                send("chunk_batch_received", ack, "每秒 1 个批（本客户端不渲染，慢一点无妨）");
            }
            case "minecraft:custom_payload" -> {
                String channel = body.readString();
                if ("msc:room".equals(channel)) {
                    byte[] payload = body.readBytes(body.readableBytes());
                    roomMessages.accept(new String(payload, StandardCharsets.UTF_8));
                }
            }
            case "minecraft:disconnect" -> {
                disconnectReason = PlayWire.readDisconnectReason(body);
                eof = true;
                log.accept("   被踢，理由 = " + disconnectReason + "（剩余字节 " + body.readableBytes() + "）");
            }
            case "minecraft:pong_response" -> {
                // 1.21.11 里客户端主动问的是 minecraft:ping_request，服务端答的是 minecraft:pong_response；
                // 和上面那枚服务端先发起的 minecraft:ping（客户端回 pong）是两个方向，包号表里也是两行
                int id = body.readInt();
                Long sentAt = latencyProbes.remove(id);
                if (sentAt == null) {
                    log.accept("   pong_response id=" + id + " 对不上 MSC 问出去的任何一个号，不计入延迟");
                } else {
                    latencyMicros = Math.max(0, (System.nanoTime() - sentAt) / 1_000);
                    latencyResponses++;
                    log.accept("   往返延迟 = " + latencyMicros + " 微秒（id=" + id + "，从发出到收到）");
                }
            }
            default -> {
                // 命令表、计分板这些本轮用不上；第一遍把名字报出来，别把号猜成别的
                if (first(name) && !STREAMING.contains(name)) {
                    log.accept("   " + name + " 本轮不处理（不回应，只计数）");
                }
            }
        }
    }

    /** 这一类包的第一个（{@link #pumpOne} 已经把它计过数了）：只有它值得占一行日志。 */
    private boolean first(String name) {
        Integer count = seen.get(name);
        return count != null && count == 1;
    }

    /**
     * 容器号 → 记录。服务端有时会先发 {@code container_set_slot} 再补 {@code open_screen}
     * （重登/换维度那几幕），没开过就按「未知类型 -1」建一条空账，**不猜它是箱子**。
     */
    private dev.msc.menu.OpenMenu menuFor(int containerId) {
        return openMenus.computeIfAbsent(containerId,
                unused -> new dev.msc.menu.OpenMenu(containerId, -1, ""));
    }

    /** 有东西的槽逐个写成「槽号=栈」，最多报 12 格；空槽不占行。 */
    private List<String> slotLines(dev.msc.menu.OpenMenu menu) {
        List<String> rows = new ArrayList<>();
        List<PlayWire.WireItem> slots = menu.slots();
        for (int index = 0; index < slots.size() && rows.size() < 12; index++) {
            PlayWire.WireItem item = slots.get(index);
            if (!item.isEmpty()) {
                rows.add(index + "=" + dev.msc.menu.OpenMenu.summary(item));
            }
        }
        return rows;
    }

    // ------------------------------------------------ 交互：MSC 发出去的那几包

    /** 下一次交互包要带的序号（服务端要求单调不减）。 */
    private int nextSequence() {
        return interactionSequence++;
    }

    /** {@code minecraft:swing}：挥一下手，服务端会把它广播成别人的 {@code animate}。 */
    public boolean sendSwing(int handOrdinal) throws IOException {
        PacketBuffer body = new PacketBuffer(8);
        PlayWire.writeSwing(body, handOrdinal);
        return send("swing", body, (handOrdinal == PlayWire.HAND_OFF ? "副手" : "主手"));
    }

    /** {@code minecraft:block_dig}：开始/中断/停止挖某个方块面。 */
    public boolean sendPlayerAction(int actionOrdinal, long blockPosition, int directionOrdinal) throws IOException {
        PacketBuffer body = new PacketBuffer(16);
        PlayWire.writePlayerAction(body, actionOrdinal, blockPosition, directionOrdinal, nextSequence());
        return send("player_action", body, "动作 " + actionOrdinal + " 方块 0x"
                + Long.toHexString(blockPosition) + " 面 " + directionOrdinal);
    }

    /** {@code minecraft:change_player_action}（快捷栏换手）：槽号写的是 short。 */
    public boolean sendSetCarriedItem(int slot) throws IOException {
        PacketBuffer body = new PacketBuffer(8);
        PlayWire.writeSetCarriedItem(body, slot);
        boolean ok = send("set_carried_item", body, "切到快捷栏第 " + slot + " 格");
        if (ok) {
            carriedSlot = slot;
        }
        return ok;
    }

    /** 当前快捷栏选中格（MSC 自己报出去的最后一个号，服务端没纠正过就一直是它）。 */
    public int carriedSlot() {
        return carriedSlot;
    }

    private int carriedSlot;

    /** {@code minecraft:use_item}：按住右键（吃东西、拉弓、放方块前的手持动作）。 */
    public boolean sendUseItem(int handOrdinal) throws IOException {
        PacketBuffer body = new PacketBuffer(16);
        PlayWire.writeUseItem(body, handOrdinal, nextSequence(),
                anchored ? serverYRot : 0F, anchored ? serverXRot : 0F);
        return send("use_item", body, (handOrdinal == PlayWire.HAND_OFF ? "副手" : "主手") + " 手持使用");
    }

    /** {@code minecraft:release_use_item}：松开右键那一下（服务端靠它结算吃/拉弓）。 */
    public boolean sendReleaseUseItem() throws IOException {
        return sendPlayerAction(PlayWire.ACTION_RELEASE_USE, 0L, PlayWire.HAND_MAIN);
    }

    /** {@code minecraft:use_item_on}：对手里的东西对着某个方块的某个面某个点用出去。 */
    public boolean sendUseItemOn(int handOrdinal, long blockPosition, int directionOrdinal,
                                 float hitX, float hitY, float hitZ) throws IOException {
        PacketBuffer body = new PacketBuffer(32);
        PlayWire.writeUseItemOn(body, handOrdinal, blockPosition, directionOrdinal, hitX, hitY, hitZ,
                false, false, nextSequence());
        return send("use_item_on", body, "对着 0x" + Long.toHexString(blockPosition) + " 面 " + directionOrdinal);
    }

    // ------------------------------------------- 按住消耗 / 丢弃（#30，全靠普查表说话）

    /**
     * 一次「按住」的账。
     *
     * 计时走<b>墙钟</b>而不是循环圈数：{@link #pumpOne(int)} 那一轮是 200ms 一停，不是 50ms 一 tick，
     * 拿圈数当 tick 会把 32 tick 的苹果按成六倍长。
     *
     * 两档模式来自服务端字节码（{@code build-out/use-living.txt} 的 {@code updateUsingItem}）：
     * {@code useItemRemaining} 数尽时，只有 {@code ItemStack.useOnRelease()} 为 false 才
     * {@code completeUsingItem()} —— 所以消耗类是「服务端自己结算，MSC 到点补一发松手」，
     * 蓄力类是「松手那包才是结算点」。提前松手<b>等于取消</b>（{@code releaseUsingItem} 走
     * {@code ItemStack.releaseUsing} + {@code stopUsingItem}，消耗品那条会打到 cancel 分支），
     * 所以界面上「松手」在没到点时报的是取消，不是结算。
     */
    private volatile long holdDeadlineMs;
    private volatile int holdTicks;
    private volatile boolean holdUntilRelease;
    private volatile String holdItem = "";
    private int heldSettled;
    private int heldCancelled;

    /** 丢弃节流：服务端那本账是「同一 tick 内 dropCount 到 20 就踢线」，MSC 这边按 2 tick 一枚限。 */
    private long lastDropMs;
    private int dropsSent;
    private int dropsThrottled;

    /** 服务端最近一次给的「我的主手那件」（{@code set_equipment} 槽 0）；没见过就 null，不拿猜的顶上。 */
    private volatile PlayWire.WireItem heldMain;

    public PlayWire.WireItem heldMain() {
        return heldMain;
    }

    /**
     * {@code set_equipment} 里挑主手。
     *
     * 服务端这一包<b>只带它认为变了的那几件</b>（{@code ServerEntity} 的差量广播），所以列表里没有槽 0
     * 只能理解为「这次没说」，保持上一次的值 —— 当成空手会把「手里有东西」抹成假状态。
     */
    private void rememberHeld(PlayWire.SetEquipment equipment) {
        for (PlayWire.Equipment entry : equipment.slots()) {
            if (entry.slotCode() == PlayWire.HAND_MAIN) {
                heldMain = entry.item();
            }
        }
    }

    /** 手里那件按住会怎样：把线上组件与普查表两处读数拼成一句。 */
    public String heldLine() {
        PlayWire.WireItem held = heldMain;
        if (held == null) {
            return "手里：还没收到过自己的 set_equipment（主手未知）";
        }
        if (held.isEmpty()) {
            return "手里：空手（服务端给的装备里主手是空栈）";
        }
        String name = held.id() + " x" + held.count()
                + (held.complete() ? "" : "（补丁停在组件 #" + held.stoppedAtComponent() + "）");
        if (held.holdTicks() > 0) {
            return "手里：" + name + " 线上消耗品前缀 " + held.holdTicks() + " tick";
        }
        return "手里：" + name + " 按住查表 " + dev.msc.item.ItemUseTable.describe(held.itemId());
    }

    /**
     * 按住右键：发 {@code use_item}，并把「什么时候松手」记进 {@link #holdDeadlineMs}。
     *
     * 时长有两个来源，线上组件优先：服务端真发的 {@code consumable} 前缀是这一件的现在时，
     * 普查表是这一类物品的通用值 —— 服务端给的东西被改过（插件改了秒数）时只有前者跟得上。
     *
     * @return 一句话说明（发出去了 / 为什么没发），界面原样摆出来
     */
    public String startHeldUse(int handOrdinal) throws IOException {
        PlayWire.WireItem held = heldMain;
        if (held == null) {
            return "没收到过自己的 set_equipment（主手），不知道手里是什么，不发 use_item";
        }
        if (held.isEmpty()) {
            return "主手是空手，按住不会结算，不发 use_item";
        }
        int ticks = held.holdTicks();
        boolean untilRelease = false;
        String source = "线上 consumable 前缀";
        if (ticks <= 0) {
            ticks = dev.msc.item.ItemUseTable.holdTicks(held.itemId());
            source = "普查表";
            dev.msc.item.ItemUseTable.Entry entry = dev.msc.item.ItemUseTable.byId(held.itemId());
            untilRelease = entry != null && entry.settlesOnRelease();
        }
        if (ticks == dev.msc.item.ItemUseTable.UNKNOWN_DURATION) {
            return "按住时长问不出（" + held.id() + "：普查表读不到或这件量到过），不发 use_item";
        }
        boolean ok = sendUseItem(handOrdinal);
        if (!ok) {
            return "use_item 没发出去（包号不在表里，见上一行）";
        }
        if (ticks == 0) {
            return held.id() + " 按住不结算（" + source + "说 0 tick），已发一次 use_item，不做松手";
        }
        holdItem = held.id();
        holdTicks = ticks;
        holdUntilRelease = untilRelease || ticks >= dev.msc.item.ItemUseTable.HOLD_UNTIL_RELEASE;
        holdDeadlineMs = System.currentTimeMillis() + ticks * 50L;
        return "已按住：" + holdItem + " " + (holdUntilRelease
                ? "蓄力类（松手才结算，上限 " + ticks + " tick）"
                : "目标 " + ticks + " tick（" + source + "）");
    }

    /** 泵每圈调一次：消耗类到点自动补松手；蓄力类一直按着，等界面点「松手」。 */
    public void advanceHeldUse() throws IOException {
        if (holdTicks <= 0 || holdUntilRelease || System.currentTimeMillis() < holdDeadlineMs) {
            return;
        }
        long startedAt = holdDeadlineMs - holdTicks * 50L;
        String item = holdItem;
        int target = holdTicks;
        stopHeldUse(true);
        log.accept("<< 按住到点自动松手：" + item + " 实际 " + (System.currentTimeMillis() - startedAt) / 50L
                + " tick（目标 " + target + "）");
    }

    /**
     * 松手。到点之后松 = 正常收手（消耗类这时服务端早已结算，这包是空转）；
     * 没到点就松 = <b>取消</b>，服务端不会结算这一件。
     */
    public String stopHeldUse(boolean autoSettled) throws IOException {
        if (holdTicks <= 0) {
            return "没有按住中的物品";
        }
        int ticks = holdTicks;
        String item = holdItem;
        boolean early = !autoSettled && System.currentTimeMillis() < holdDeadlineMs;
        holdTicks = 0;
        holdDeadlineMs = 0L;
        holdItem = "";
        boolean ok = sendReleaseUseItem();
        if (!ok) {
            return "release_use_item 没发出去（包号不在表里）";
        }
        if (early) {
            heldCancelled++;
            return "提前松手（" + item + " 目标 " + ticks + " tick）：服务端这一下算取消，不结算";
        }
        heldSettled++;
        return "已松手：" + item;
    }

    public boolean isHolding() {
        return holdTicks > 0;
    }

    /**
     * 丢弃：{@code DROP_ITEM}(4) 丢一个、{@code DROP_ALL_ITEMS}(3) 丢整叠，都走 {@code player_action}。
     *
     * 节流只针对丢一个：服务端 {@code handlePlayerAction} 的 385 段（{@code build-out/sgpli.txt}）里，
     * {@code DROP_ITEM} 每来一枚就把 {@code dropCount} 加一，同一 {@code currentTick} 内攒到 20 就
     * 踢线「You dropped your items too quickly (Hacking?)」；{@code DROP_ALL_ITEMS}（502 段）没有这本账。
     * MSC 按 100ms（2 tick）一枚限，连点撞不上阈值，被拦下的次数进读数而不是静默丢掉。
     */
    public String sendDropItem(boolean wholeStack) throws IOException {
        long now = System.currentTimeMillis();
        if (!wholeStack && lastDropMs != 0 && now - lastDropMs < DROP_INTERVAL_MS) {
            dropsThrottled++;
            return "丢弃太快（本端限 " + DROP_INTERVAL_MS + "ms 一枚），这一下没发";
        }
        lastDropMs = now;
        boolean ok = sendPlayerAction(wholeStack ? PlayWire.ACTION_DROP_STACK : PlayWire.ACTION_DROP_ITEM,
                0L, PlayWire.HAND_MAIN);
        if (!ok) {
            return "丢弃包没发出去（包号不在表里）";
        }
        dropsSent++;
        return wholeStack ? "已丢整叠（主手）" : "已丢一个（主手）";
    }

    /** 丢弃节流阈值：服务端是「同一 tick 20 枚」，本端取 2 tick 一枚，留足余量。 */
    private static final long DROP_INTERVAL_MS = 100L;

    /** {@code minecraft:interact}：右点或攻击一个实体。 */
    public boolean sendInteract(int entityId, boolean attack, int handOrdinal) throws IOException {        PacketBuffer body = new PacketBuffer(16);
        if (attack) {
            PlayWire.writeInteract(body, entityId, PlayWire.INTERACT_ATTACK, handOrdinal, false);
        } else {
            PlayWire.writeInteract(body, entityId, 0, handOrdinal, handOrdinal == PlayWire.HAND_OFF);
        }
        return send("interact", body, (attack ? "攻击" : "右点") + " 实体 " + entityId);
    }

    /** {@code minecraft:close_container}：关掉一个容器，同时丢掉本地那份账。 */
    public boolean sendContainerClose(int containerId) throws IOException {
        PacketBuffer body = new PacketBuffer(8);
        PlayWire.writeContainerClose(body, containerId);
        dev.msc.menu.OpenMenu menu = openMenus.remove(containerId);
        if (menu != null) {
            menu.markClosed();
        }
        return send("container_close", body, "关容器 " + containerId);
    }

    /**
     * {@code minecraft:container_click}：把「我点了哪一格、按的哪个键」连同 <b>MSC 算得出的改动表</b>报上去。
     *
     * 改动表与光标是<b>声明</b>，不是请求。服务端把它们喂给自己的 {@code RemoteSlot}
     * （{@code RemoteSlot$Synchronized.receive}：只留一份 {@code HashedStack}，之后 {@code matches}
     * 命中就把它升级成真的 {@code ItemStack} 副本），{@code broadcastChanges} 只在 {@code matches}
     * 不成立时才补发 {@code container_set_slot}。所以<b>猜错顶多多一包回正，猜对省掉那一包，两种都不会踢线</b>：
     * {@code handleContainerClick} 全程没有 disconnect 分支，状态号不符走的是 {@code broadcastFullState}
     * （{@code build-out/sgpli.txt} 偏移 187–209 与 2544–2569）。
     *
     * 两类东西<b>不进</b>改动表，各留一句原因给日志：
     * {@link OpenMenu.Prediction} 算不出的点击（shift 连投那种要知道菜单布局），
     * 以及 MSC 打不出哈希的格子（组件哈希未量 / 补丁未读尽）—— 后者填个假的等于对服务端宣称
     * 「这格是空的」，会让它把本该补的那包省掉。光标没法不声明（字段必带），只能按空报并注明会被回正。
     */
    public boolean sendContainerClick(int containerId, int slot, int button, int clickTypeOrdinal) throws IOException {
        dev.msc.menu.OpenMenu menu = openMenus.get(containerId);
        boolean creative = login != null && login.gameType() == 1;
        dev.msc.menu.OpenMenu.Prediction prediction = menu == null
                ? new dev.msc.menu.OpenMenu.Prediction(List.of(), null,
                        "容器 " + containerId + " 不在 MSC 的账上（没收到 open_screen）")
                : menu.predict(slot, button, clickTypeOrdinal, creative);
        List<PlayWire.ChangedSlot> changed = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (menu != null) {
            for (dev.msc.menu.OpenMenu.Claim claim : prediction.claims()) {
                PlayWire.HashedStack hashed = PlayWire.hashed(claim.after());
                if (!hashed.sendable()) {
                    notes.add("槽 " + claim.slot() + " 不申报（" + String.join("、", hashed.blocked()) + "）");
                    continue;
                }
                changed.add(new PlayWire.ChangedSlot(claim.slot(), hashed));
            }
        }
        PlayWire.WireItem carried = menu == null ? null
                : prediction.cursor() != null ? prediction.cursor() : menu.cursor();
        PlayWire.HashedStack carriedHash = PlayWire.hashed(carried);
        if (!carriedHash.sendable()) {
            notes.add("光标哈希未量（" + String.join("、", carriedHash.blocked())
                    + "）→ 本包声明为空光标，服务端会补发 set_slot -1");
            carriedHash = PlayWire.HashedStack.EMPTY;
        }
        int stateId = menu == null ? 0 : menu.stateId();
        PacketBuffer body = new PacketBuffer(64);
        PlayWire.writeContainerClick(body, containerId, stateId, slot, button, clickTypeOrdinal,
                changed, carriedHash);
        if (menu != null) {
            menu.applyPrediction(prediction);
        }
        StringBuilder detail = new StringBuilder();
        detail.append("容器 ").append(containerId)
                .append(' ').append(PlayWire.clickTypeName(clickTypeOrdinal))
                .append(" 槽 ").append(slot).append(" 键 ").append(button)
                .append(" 状态 ").append(stateId)
                .append(" 改动 ").append(changed.size()).append(" 格 光标声明=")
                .append(carriedHash.present() ? carriedHash.count() + " 个加 "
                        + carriedHash.added().size() + " 项哈希" : "空")
                .append(" ｜ ").append(prediction.describe());
        if (!notes.isEmpty()) {
            detail.append(" ｜ ").append(String.join("；", notes));
        }
        return send("container_click", body, detail.toString());
    }

    /** {@code minecraft:container_button_click}：按钮类容器（附魔台、村民交易、配方书）。 */
    public boolean sendContainerButton(int containerId, int button) throws IOException {
        PacketBuffer body = new PacketBuffer(8);
        PlayWire.writeContainerButtonClick(body, containerId, button);
        return send("container_button_click", body, "容器 " + containerId + " 按钮 " + button);
    }

    /** 当前开着的容器（按容器号升序），界面与探针读的是这一份。 */
    public List<dev.msc.menu.OpenMenu> openMenus() {
        List<dev.msc.menu.OpenMenu> menus = new ArrayList<>(openMenus.values());
        menus.sort(java.util.Comparator.comparingInt(dev.msc.menu.OpenMenu::containerId));
        return menus;
    }

    /** 最新打开的那个容器；没开着任何容器返回 null。 */
    public dev.msc.menu.OpenMenu currentMenu() {
        List<dev.msc.menu.OpenMenu> menus = openMenus();
        return menus.isEmpty() ? null : menus.get(menus.size() - 1);
    }

    public int containerEvents() {
        return containerEvents;
    }

    public int equipmentSeen() {
        return equipmentSeen;
    }

    public int swingSeen() {
        return swingSeen;
    }

    public int damageEvents() {
        return damageEvents;
    }

    /** 按住中的读数：没按着、按到第几 tick（共几）、是不是蓄力类等松手。 */
    public String heldUseLine() {
        if (holdTicks <= 0) {
            return "按住中：没有（自动结算 " + heldSettled + " 次，提前取消 " + heldCancelled + " 次）";
        }
        long elapsed = Math.max(0L, (System.currentTimeMillis() - (holdDeadlineMs - holdTicks * 50L)) / 50L);
        return "按住中：" + holdItem + " 已 " + elapsed + " tick / 目标 " + holdTicks
                + (holdUntilRelease ? "（蓄力类，等松手）" : "（到点自动松手）")
                + " 自动结算 " + heldSettled + " 次，提前取消 " + heldCancelled + " 次";
    }

    public int heldSettled() {
        return heldSettled;
    }

    public int heldCancelled() {
        return heldCancelled;
    }

    /** 丢弃读数：发出几枚、本端拦下几枚（服务端「同 tick 20 枚踢线」，见 {@link #sendDropItem}）。 */
    public String dropLine() {
        return "丢弃：发出 " + dropsSent + " 枚，本端节流拦下 " + dropsThrottled + " 枚（限 "
                + DROP_INTERVAL_MS + "ms 一枚）";
    }

    /**
     * 界面那一行容器读数：开着几个容器、最新那个是什么，外加交互包各自的计数。
     * 没收到 {@code open_screen} 就照说没开 —— 不拿「附近有个箱子」凑数。
     */
    public String menuLine() {
        List<dev.msc.menu.OpenMenu> menus = openMenus();
        if (menus.isEmpty()) {
            return "无开启容器 - 容器事件 " + containerEvents + " 挥臂 " + swingSeen
                    + " 装备 " + equipmentSeen + " 受伤 " + damageEvents;
        }
        dev.msc.menu.OpenMenu latest = menus.get(menus.size() - 1);
        return "开启容器 " + menus.size() + " 个 - 最新 " + latest.describe()
                + " - 容器事件 " + containerEvents + " 挥臂 " + swingSeen
                + " 装备 " + equipmentSeen + " 受伤 " + damageEvents;
    }

    /** 容器账逐行：每个容器一行头，再逐行列出有物的槽位（含「停在组件 #N」那种没读尽的）。 */
    public List<String> containerLines(int limit) {
        List<String> rows = new ArrayList<>();
        for (dev.msc.menu.OpenMenu menu : openMenus()) {
            if (rows.size() >= limit) {
                return rows;
            }
            rows.add(menu.describe());
            rows.addAll(slotLines(menu));
        }
        if (rows.isEmpty()) {
            rows.add("没有开着的容器：服务端没发过 open_screen");
        }
        return rows;
    }

    /**
     * {@code set_entity_data} 的一行读数：解出的项逐个写「索引=序列化器(值)」，
     * 再说清为什么停 —— 停在没量过宽度的序列化器上时，把剩余字节数原样报出来，
     * 这一句就是「MSC 只解到这里」的证据，不拿半截字节凑成结论。
     */
    private String describeEntityData(PlayWire.EntityData data) {
        StringBuilder text = new StringBuilder("   set_entity_data：实体 ").append(data.id())
                .append(" 解出 ").append(data.entries().size()).append(" 项");
        for (PlayWire.EntityDataEntry entry : data.entries()) {
            text.append('[').append(entry.index()).append('=').append(entry.serializerName())
                    .append(' ').append(entry.value()).append(']');
        }
        return text.append(switch (data.stoppedAtSerializer()) {
            case PlayWire.STOPPED_CLEAN -> "，读到索引 0xFF 正常收尾";
            case PlayWire.STOPPED_TRUNCATED -> "，帧在 0xFF 之前就读完了（要么服务端发的确是截断包，要么 MSC 把某项读长了）";
            default -> "，停在没量过宽度的 " + EntityDataSerializers.describe(data.stoppedAtSerializer())
                    + "，后面 " + data.unparsedBytes() + " 字节一律不猜";
        }).toString();
    }

    private void record(String prefix, String text) {
        String line = prefix + text;
        chatLines.add(line);
        log.accept("   聊天[" + chatLines.size() + "] " + line);
    }

    /**
     * 把服务端钉的坐标记成走动包的基准。
     * {@code minecraft:player_position} 尾部那枚 int 是 {@code Relative.SET_STREAM_CODEC}
     * （{@code ByteBufCodecs.INT} 映射，位值见 {@code Relative}：1=X、2=Y、4=Z、8=Y_ROT、16=X_ROT），
     * 位被置起时前面那几个数是**相对量**，得加在现值上；没现值就只能照绝对值收，并把这件事喊出来。
     */
    private void anchor(PlayWire.Teleport teleport) {
        int relatives = teleport.relatives();
        if (!anchored && relatives != 0) {
            log.accept("   相对位=0x" + Integer.toHexString(relatives)
                    + "，但 MSC 这侧还没有任何绝对锚点，只能把这几个数当绝对值收下来");
        }
        serverX = anchored && (relatives & 1) != 0 ? serverX + teleport.x() : teleport.x();
        serverY = anchored && (relatives & 2) != 0 ? serverY + teleport.y() : teleport.y();
        serverZ = anchored && (relatives & 4) != 0 ? serverZ + teleport.z() : teleport.z();
        serverYRot = anchored && (relatives & 8) != 0 ? serverYRot + teleport.yRot() : teleport.yRot();
        serverXRot = anchored && (relatives & 16) != 0 ? serverXRot + teleport.xRot() : teleport.xRot();
        anchored = true;
        // 服务端刚钉完，客户端上一轮报的位置已经不作数了：跟着新锚点走
        claimedX = serverX;
        claimedY = serverY;
        claimedZ = serverZ;
        claimedYRot = serverYRot;
        claimedXRot = serverXRot;
        log.accept(String.format("   锚点 = (%.3f, %.3f, %.3f) 视角=%.1f/%.1f",
                serverX, serverY, serverZ, serverYRot, serverXRot));
    }

    /**
     * 服务端用 {@code entity_position_sync} 把**本客户端**钉到某个绝对坐标：走动包的基准跟着换。
     * 不换的话之后每一枚 {@code move_player_*} 都拿旧锚点当参照，读数会一路偏到别处。
     * 日志只在第一次说，次数进 {@link #describeState()} —— 这一包属于流式包，逐包喊会把别的证据埋掉。
     *
     * 两轮现场探针（{@code build-out/probe-entity.log} 448 包、{@code build-out/probe-sync.log} 371 包）
     * 里这个分支**一次都没进**：自己的位姿服务端是用 {@code player_position} 给的，
     * {@code entity_position_sync} 只发给场上别的实体。所以这条按兜底留着 —— 传送类插件
     * 拿它挪玩家时基准要跟得上，但别把它当成已现场验证过的路径。
     */
    private void reanchor(PlayWire.PositionSync sync) {
        selfSyncs++;
        serverX = sync.position()[0];
        serverY = sync.position()[1];
        serverZ = sync.position()[2];
        serverYRot = sync.yRot();
        serverXRot = sync.xRot();
        anchored = true;
        claim(serverX, serverY, serverZ, serverYRot, serverXRot);
        if (selfSyncs == 1) {
            log.accept(String.format("   自己的位置被服务端钉回 (%.3f, %.3f, %.3f) 视角=%.1f/%.1f"
                    + " - 走动基准跟着换（同类之后只计数）", serverX, serverY, serverZ, serverYRot, serverXRot));
        }
    }

    // ------------------------------------------------------------------ 发

    /** 一进 play 就报客户端信息：语言、视距、皮肤位、配色。原版也是这个顺序。 */
    public boolean sendClientInformation(String locale) throws IOException {
        PacketBuffer body = new PacketBuffer(64);
        PlayWire.writeClientInformation(body, locale, 8, 0x0F | 0x10 | 0x20 | 0x40, true);
        return send("client_information", body, "语言=" + locale + " 视距=8");
    }

    /**
     * 挂上档案钥匙，并从这里起开一条签名链。
     *
     * 链的会话号是钥匙自带的那一枚随机 UUID（原版 {@code LocalChatSession.create} 也是
     * {@code UUID.randomUUID()}，不是玩家 UUID）；玩家 UUID 由服务端从这条连接认出来的身份补上，
     * 所以挂钥匙时必须告诉它是谁 —— 用 MSC 自己那枚，不能拿服务端 login 包里的实体号凑。
     */
    public void profileKey(dev.msc.protocol.chat.ProfileKey key, java.util.UUID player) {
        this.profileKey = key;
        this.signer = key == null ? null : new dev.msc.protocol.chat.ChatSigner(player, key);
        this.keyNote = key == null ? "未挂档案钥匙（聊天走无签名）"
                : "档案钥匙已挂，未公告（进 play 后调 announceChatSession）";
    }

    /** 挂钥匙时那句原话：取钥匙失败的原因由连接层写进来。 */
    public void keyNote(String note) {
        if (note != null && !note.isBlank()) {
            this.keyNote = note;
        }
    }

    public boolean hasChatKey() {
        return signer != null;
    }

    /** 钥匙真发出去了没（挂了钥匙但一条都没公告成功，也是「进不了强制签名的服」）。 */
    public boolean chatSessionAnnounced() {
        return sessionAnnouncements > 0;
    }

    /**
     * 公告档案钥匙：{@code minecraft:chat_session_update}。服务端拿 Mojang 的 services 公钥验那枚
     * 钥匙签章，验不过直接踢（{@code multiplayer.disconnect.invalid_public_key_signature}），
     * 所以签章必须是接口原样回的那 256 字节，MSC 不重签、不改动。
     *
     * 原版是「进 play 就发一次，钥匙到 refreshedAfter 再换一把重发」。这里也只在挂了钥匙时发一次。
     */
    public boolean announceChatSession() throws IOException {
        if (signer == null || profileKey == null) {
            log.accept("   没挂档案钥匙，chat_session_update 不发（" + keyNote + "）");
            return false;
        }
        PacketBuffer body = new PacketBuffer(64 + profileKey.publicKeyDer().length);
        PlayWire.writeChatSessionUpdate(body, profileKey.sessionId(), profileKey.expiryMillis(),
                profileKey.publicKeyDer(), profileKey.keySignature());
        boolean sent = send("chat_session_update", body, "会话 " + profileKey.sessionId()
                + " 公钥 " + profileKey.publicKeyDer().length + " 字节 签章 "
                + profileKey.keySignature().length + " 字节 到期 "
                + java.time.Instant.ofEpochMilli(profileKey.expiryMillis()));
        if (sent) {
            sessionAnnouncements++;
            keyNote = "档案钥匙已公告 - " + profileKey.describe();
        }
        return sent;
    }

    /**
     * 换一把档案钥匙并立刻重新公告 —— {@code ProfileKey.dueRefresh()} 到点时由连接层叫。
     *
     * 换钥匙在协议上是**另起一条链**，不是「接着旧链往下签」：服务端 {@code handleChatSessionUpdate}
     * 验过签章就调 {@code resetPlayerChatState}，那里把 {@code signedMessageDecoder} 整个换成
     * {@code session.createMessageDecoder(playerUUID)}；客户端侧原版是 {@code LocalChatSession.create}
     * 拿 {@code UUID.randomUUID()} 当会话号，{@code SignedMessageChain} 的 {@code nextLink} 回到
     * {@code SignedMessageLink.root}（序号 0）、{@code lastTimeStamp} 回到 {@code Instant.EPOCH}。
     * 所以这里必须新建 signer，不能把旧 signer 换个钥匙接着用。
     *
     * 新钥匙的到期时间若早于手上这把，服务端直接踢（字节码是
     * {@code newData.expiresAt().isBefore(old.expiresAt())} → {@code expired_public_key}）：
     * 这种轮换 MSC 不做，照实报一句。
     */
    public boolean rotateChatKey(dev.msc.protocol.chat.ProfileKey next) throws IOException {
        if (next == null) {
            return false;
        }
        if (signer == null) {
            log.accept("   手上没有签名链：轮换钥匙得先 profileKey(钥匙, 玩家号) 挂一把，此包不发");
            return false;
        }
        java.util.UUID player = signer.player();
        if (profileKey != null && next.expiryMillis() < profileKey.expiryMillis()) {
            String refused = "新钥匙到期时间（" + java.time.Instant.ofEpochMilli(next.expiryMillis())
                    + "）早于现用的这把（" + java.time.Instant.ofEpochMilli(profileKey.expiryMillis())
                    + "），服务端按 expired_public_key 踢线 - 不换";
            log.accept("   " + refused);
            keyNote = refused;
            return false;
        }
        keyRotations++;
        profileKey(next, player);
        return announceChatSession();
    }

    /** 手上这把钥匙（没挂是 null），连接层用它判断「到点该重新取一把」。 */
    public dev.msc.protocol.chat.ProfileKey currentProfileKey() {
        return profileKey;
    }

    /** 钥匙公告过且没过期 —— 界面上那行绿不绿看这个，不看文案。 */
    public boolean chatKeyValid() {
        return profileKey != null && sessionAnnouncements > 0 && !profileKey.expired();
    }

    /** 换过几次钥匙。 */
    public int chatKeyRotations() {
        return keyRotations;
    }

    /**
     * 发一条聊天。挂了钥匙就签（{@code signature} 那一档写 true + 256 字节），没挂就走无签名。
     * 服务端接不接无签名由它的 {@code enforce-secure-profile} 说了算：接的话只当你是「没档案钥匙的玩家」，
     * 不接的话回一句 {@code chat.disabled.missingProfileKey} 系统消息，**连接不断**。
     */
    public boolean sendChat(String message) throws IOException {
        long timestampMillis = System.currentTimeMillis();
        long salt = ThreadLocalRandom.current().nextLong();
        PacketBuffer body = new PacketBuffer(96 + message.length() * 4);
        boolean sent;
        if (signer == null) {
            PlayWire.writeUnsignedChat(body, message, timestampMillis, salt);
            sent = send("chat", body, "无签名 \"" + message + '"');
            if (sent) {
                chatUnsigned++;
            }
        } else {
            byte[] signature = signer.signChat(message, java.time.Instant.ofEpochMilli(timestampMillis), salt);
            PlayWire.writeSignedChat(body, message, timestampMillis, salt, signature);
            sent = send("chat", body, "签名（链上序号 " + (signer.nextIndex() - 1) + "） \"" + message + '"');
            if (sent) {
                chatSigned++;
            }
        }
        if (sent) {
            chatSent++;
        }
        return sent;
    }

    /** 发一条命令：前导斜杠是界面写法，线上那串不带它。 */
    public boolean sendCommand(String command) throws IOException {
        String bare = command.startsWith("/") ? command.substring(1) : command;
        PacketBuffer body = new PacketBuffer(16 + bare.length() * 4);
        PlayWire.writeChatCommand(body, bare);
        boolean sent = send("chat_command", body, "无签名 /" + bare);
        if (sent) {
            commandsSent++;
        }
        return sent;
    }

    /**
     * 走动：{@code minecraft:move_player_pos}。坐标是绝对的，基准是服务端最后一次钉下来的那一份，
     * 所以没收到过 {@code player_position} 时不发 —— 凭空报一个坐标等于猜服务端把玩家放在哪儿。
     *
     * {@code onGround} 写死 true：MSC 不跑物理，报 false 会让服务端按「在空中」算重力与坠落，
     * 走动实验的第一现场就变成坠落判定，读数没法看。着地与否本该由客户端的物理决定，
     * 这一项要等到 MSC 自己有预测物理那天再改成真值。
     */
    public boolean moveTo(double x, double y, double z) throws IOException {
        if (!anchored) {
            log.accept("   未收到过 player_position，没有服务端给的坐标基准，走动包不发");
            return false;
        }
        PacketBuffer body = new PacketBuffer(32);
        PlayWire.writeMovePos(body, x, y, z, true, false);
        boolean sent = send("move_player_pos", body, String.format("(%.3f, %.3f, %.3f)", x, y, z));
        if (sent) {
            claim(x, y, z, claimedYRot, claimedXRot);
            movesSent++;
        }
        return sent;
    }

    /** 挥手臂：其他客户端看到的交互动作；只发主手，空体一个 VarInt。 */
    public boolean swingArm() throws IOException {
        if (login == null) {
            return false;
        }
        PacketBuffer body = new PacketBuffer(4);
        body.writeVarInt(0);
        return send("swing_arm", body, "主手");
    }

    /** 边走边转：{@code minecraft:move_player_pos_rot}，一次把位置与视角都报上去。 */
    public boolean moveToAndLook(double x, double y, double z, float yRot, float xRot) throws IOException {
        if (!anchored) {
            log.accept("   未收到过 player_position，没有服务端给的坐标基准，移动包不发");
            return false;
        }
        PacketBuffer body = new PacketBuffer(40);
        PlayWire.writeMovePosRot(body, x, y, z, yRot, xRot, true, false);
        boolean sent = send("move_player_pos_rot", body, String.format("(%.3f, %.3f, %.3f) 视角=%.1f/%.1f",
                x, y, z, yRot, xRot));
        if (sent) {
            claim(x, y, z, yRot, xRot);
            movesSent++;
            looksSent++;
        }
        return sent;
    }

    /** 只转视角：{@code minecraft:move_player_rot}，位置一个字都不报，服务端沿用上一次的位置。 */
    public boolean look(float yRot, float xRot) throws IOException {
        if (!anchored) {
            log.accept("   未收到过 player_position，没有服务端给的视角基准，转头包不发");
            return false;
        }
        PacketBuffer body = new PacketBuffer(16);
        PlayWire.writeMoveRot(body, yRot, xRot, true, false);
        boolean sent = send("move_player_rot", body, String.format("视角=%.1f/%.1f", yRot, xRot));
        if (sent) {
            claim(claimedX, claimedY, claimedZ, yRot, xRot);
            looksSent++;
        }
        return sent;
    }

    /**
     * 起飞标志：{@code minecraft:player_command} = varint(实体号) + varint(动作序号) + varint(data)。
     * 序号 6 = {@code ServerboundPlayerCommandPacket$Action.START_FALL_FLYING}（javap 该枚举确认，
     * 1.21.11 只有这一个「开始飞」的动作，没有独立的停止飞行项）。
     * 服务端要先在 {@code player_abilities} 里给过 can-fly，这一包才有意义。
     */
    public boolean startFlying() throws IOException {
        if (login == null) {
            log.accept("   未读到 login 包，不知道自己的实体号，player_command 不发");
            return false;
        }
        PacketBuffer body = new PacketBuffer(16);
        PlayWire.writePlayerCommand(body, login.playerId(), ACTION_START_FALL_FLYING, 0);
        return send("player_command", body, "实体 " + login.playerId() + " 动作 "
                + ACTION_START_FALL_FLYING + "(START_FALL_FLYING)");
    }

    /**
     * 主动量一次往返延迟：发 {@code minecraft:ping_request}（自造一个 int），
     * 服务端用 {@code minecraft:pong_response} 原号答回来，两个时刻之差就是延迟。
     *
     * 这一包只有 MSC 自己按了界面上的按钮才发 —— 远程机器不该被每帧问一次，
     * 而且「不自行碰陌生主机」这条规矩对所有出站包都成立，不只 status。
     */
    public boolean sendLatencyProbe() throws IOException {
        if (latencyProbes.size() >= 32) {
            log.accept("   已有 " + latencyProbes.size() + " 个 ping_request 没等到答，清掉这批重问");
            latencyProbes.clear();
        }
        int id = ThreadLocalRandom.current().nextInt();
        PacketBuffer body = new PacketBuffer(8);
        body.writeInt(id);
        latencyProbes.put(id, System.nanoTime());
        if (!send("ping_request", body, "id=" + id)) {
            latencyProbes.remove(id);
            return false;
        }
        latencySent++;
        return true;
    }

    private void claim(double x, double y, double z, float yRot, float xRot) {
        claimedX = x;
        claimedY = y;
        claimedZ = z;
        claimedYRot = yRot;
        claimedXRot = xRot;
    }


    public void setRoomMessageListener(Consumer<String> listener) {
        roomMessages = listener == null ? message -> {
        } : listener;
    }

    public boolean requestRoomList() {
        return sendRoomMessage("LIST");
    }

    public boolean sendRoomMessage(String message) {
        try {
            PacketBuffer body = new PacketBuffer(64);
            body.writeString("msc:room");
            body.writeBytes(message.getBytes(StandardCharsets.UTF_8));
            return send("custom_payload", body, "MSC 房间消息 " + message);
        } catch (IOException failure) {
            log.accept("房间消息发送失败：" + failure.getMessage());
            return false;
        }
    }

    private boolean send(String name, PacketBuffer body, String note) throws IOException {
        Integer id = tables.serverboundId(STATE, "minecraft:" + name);
        if (id == null) {
            log.accept(">> " + STATE + " 表中无 minecraft:" + name + "，此包不发送（不猜号）");
            return false;
        }
        byte[] content = body.toArray();
        channel.send(id, body);
        bytesSent += content.length;
        log.accept(">> state=" + STATE + " id=0x" + Integer.toHexString(id) + " minecraft:" + name + " "
                + note + " 载荷 hex=" + hex(content));
        return true;
    }

    // ------------------------------------------------------------------ 读数

    public boolean isConnected() {
        return !eof;
    }

    public String disconnectReason() {
        return disconnectReason;
    }

    public List<String> chatLines() {
        return List.copyOf(chatLines);
    }

    public PlayWire.Login login() {
        return login;
    }

    public PlayWire.Teleport position() {
        return position;
    }

    public int keepAliveSeen() {
        return keepAliveSeen;
    }

    public int keepAliveReplied() {
        return keepAliveReplied;
    }

    public int teleportsSeen() {
        return teleportsSeen;
    }

    public int teleportsAcked() {
        return teleportsAcked;
    }

    public int chatSent() {
        return chatSent;
    }

    public int commandsSent() {
        return commandsSent;
    }

    /** 每个名字的收到次数（含没处理的），用来证明循环真在跑。 */
    public Map<String, Integer> seenByName() {
        return Map.copyOf(seen);
    }

    public int packetsSeen() {
        return seen.values().stream().mapToInt(Integer::intValue).sum();
    }

    /** 本端端口：服务端记的是「对端地址」，同一个数字 —— 焦点玩家靠它认出是哪条连接。 */
    public int localPort() {
        return channel.localPort();
    }

    /** 服务端最后一次钉下来的坐标（走动包的基准）。没收到过就是没基准，不拿 0,0,0 凑。 */
    public boolean hasAnchor() {
        return anchored;
    }

    /** 服务端给的锚点 + 客户端报到的位置，一行说完；界面显示的是这一句，不是猜的坐标。 */
    public String positionLine() {
        if (!anchored) {
            return "未收到 player_position，无坐标基准";
        }
        return String.format("服务端锚点 (%.3f, %.3f, %.3f) 视角=%.1f/%.1f - 本客户端报到 (%.3f, %.3f, %.3f)"
                        + " 视角=%.1f/%.1f",
                serverX, serverY, serverZ, serverYRot, serverXRot,
                claimedX, claimedY, claimedZ, claimedYRot, claimedXRot);
    }

    public double anchoredX() {
        return serverX;
    }

    public double anchoredY() {
        return serverY;
    }

    public double anchoredZ() {
        return serverZ;
    }

    public float anchoredYRot() {
        return serverYRot;
    }

    public float anchoredXRot() {
        return serverXRot;
    }

    public double claimedX() {
        return claimedX;
    }

    public double claimedY() {
        return claimedY;
    }

    public double claimedZ() {
        return claimedZ;
    }

    public float claimedYRot() {
        return claimedYRot;
    }

    public float claimedXRot() {
        return claimedXRot;
    }

    public int movesSent() {
        return movesSent;
    }

    public int looksSent() {
        return looksSent;
    }

    /** 本次连接见过的实体（条目 + 计数）：界面直接读它，不在会话里另攒一份摘要。 */
    public ClientEntities entities() {
        return entities;
    }

    /** 实体侧一行读数：在场几个、各包多少、有没有对不上号的。 */
    public String entitySummary() {
        return entities.summary();
    }

    /** 方块状态表与实体类型表各有多少条 —— 「表是空的」本身就是要摆出来的读数。 */
    public String tableSummary() {
        return blockStates.summary(protocol) + " - " + entityTypes.summary(protocol);
    }

    /**
     * 正版聊天这一侧一行说完：钥匙、公告次数、签名/无签名各发了几条、服务端回播了几条带签名的。
     * 私钥与公钥正文都不出现（公钥只报指纹），这一行是可以截图外传的。
     */
    public String chatKeyLine() {
        String chain = signer == null ? "" : " 链上到第 " + signer.nextIndex() + " 条"
                + " 服务端回播带签名 " + signedEchoes + " 条"
                + (ownLinkHigh == 0 ? "" : "（自己的消息链号见到 " + ownLinkHigh + "）");
        return keyNote + " - 公告 " + sessionAnnouncements + " 次"
                + (keyRotations == 0 ? "" : "（换钥匙 " + keyRotations + " 次）")
                + (profileKey == null || !profileKey.expired() ? "" : " 已过期")
                + " - 发签名聊天 " + chatSigned
                + " 无签名 " + chatUnsigned + chain;
    }

    /** 签名链走到第几条（没挂钥匙是 -1）。 */
    public int chatChainIndex() {
        return signer == null ? -1 : signer.nextIndex();
    }

    /** {@code block_update} 收到并解出坐标与状态号的次数。 */
    public int blockChanges() {
        return blockChanges;
    }

    /** 最后一次方块变更原话一行；没收到过就说没收到，不报 (0,0,0)。 */
    public String lastBlockChangeLine() {
        return lastBlockChange == null
                ? "未收到 block_update"
                : "方块变更 " + blockChanges + " 次，最近一次 " + lastBlockChange.describe(blockStates);
    }

    /**
     * 延迟读数只有「按了按钮之后」才存在：没发过就说没测，发过没答就说到答为止，
     * 绝不拿 status 那一趟的往返时间冒充 play 里的延迟。
     */
    public String latencyLine() {
        if (latencyResponses == 0) {
            return latencySent == 0
                    ? "未测量 - 按「延迟探测」才发 ping_request"
                    : "已发 " + latencySent + " 次探测，未等到 pong_response";
        }
        return String.format(Locale.ROOT, "最近一次往返 %d 微秒（%.1f 毫秒）- 探测 见%d/回%d",
                latencyMicros, latencyMicros / 1000.0, latencySent, latencyResponses);
    }

    /** 一行把状态说完，探针和界面的状态行都用它。 */
    public String describeState() {
        return "收到 " + packetsSeen() + " 个包 - 心跳 见" + keepAliveSeen + "/回" + keepAliveReplied
                + " - 传送 见" + teleportsSeen + "/认" + teleportsAcked
                + " - 发聊天 " + chatSent + "（签名 " + chatSigned + "） - 发命令 " + commandsSent
                + " - 走动 " + movesSent + " - 转头 " + looksSent
                + " - 实体 在场" + entities.size() + "/见" + entities.spawns()
                + " - 方块变更 " + blockChanges
                + (selfSyncs == 0 ? "" : " - 自身钉回 " + selfSyncs)
                + " - 收聊天 " + chatLines.size() + " 条 - 发出字节 " + bytesSent
                + (disconnectReason == null ? "" : " - 被踢：" + disconnectReason);
    }

    @Override
    public void close() {
        channel.close();
    }

    private static String hex(byte[] value) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < Math.min(value.length, 32); index++) {
            text.append(String.format("%02x", value[index]));
        }
        if (value.length > 32) {
            text.append("…(共 ").append(value.length).append(" 字节)");
        }
        return text.toString();
    }
}
