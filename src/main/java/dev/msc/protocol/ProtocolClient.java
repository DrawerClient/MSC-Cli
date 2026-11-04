package dev.msc.protocol;

import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.packet.PacketChannel;
import dev.msc.protocol.play.PlaySession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 把「一个玩家从裸 socket 一路走到 play」这段路抽出来，探针和焦点客户端走的是同一条码。
 *
 * 三条规矩：
 * <ul>
 *   <li>包号一律问 {@link PacketTables}（服务端自己报的那张表），查不到就停在这儿并把停的原因说清楚，
 *       绝不猜号 —— 猜中了也是假的。</li>
 *   <li>每一步把原始帧与 hex 交给调用方给的 {@code log}。前缀由调用方加（探针加「[协议探针][连服]」，
 *       焦点客户端加「[焦点]」），所以两边看到的是同一串字节。</li>
 *   <li>进 play 之后本类就撒手：会话交回调用方，由它决定是像探针那样跑一轮证据，
 *       还是挂在后台线程里一直回心跳。</li>
 * </ul>
 *
 * {@link #connect} 不抛异常地走完能走的路：没进 play 时 {@link #stopReason()} 里是实话
 * （被踢的原文、服务端要加密、读到 EOF、表里没这个号），调用方照着说就行。
 */
public final class ProtocolClient implements AutoCloseable {
    /** 连接与登录阶段的 socket 超时：localhost 上 5 秒足够，超了就是服务端真没在听。 */
    private static final int IO_TIMEOUT_MS = 5_000;
    /** 进 play 之前最多读这么多包、最多等这么久，别让一个不放行的服务端把调用方挂死。 */
    private static final int MAX_JOIN_PACKETS = 40;
    private static final long JOIN_DEADLINE_MS = 15_000;

    private final PacketChannel channel;
    private final PacketTables tables;
    private final Consumer<String> log;

    private UUID serverUuid;
    private boolean inPlay;
    private String stopReason = "未开始连接";

    private ProtocolClient(PacketChannel channel, PacketTables tables, Consumer<String> log) {
        this.channel = channel;
        this.tables = tables;
        this.log = log;
    }

    /**
     * 离线模式的 UUID 是服务端算的，MSC 只是提前算出同一个：
     * 种子必须和 vanilla 一致（{@code "OfflinePlayer:" + 名字} 的 MD5），否则两边永远对不上。
     */
    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 连上并把 login + configuration 走完。进了 play 就停在那儿等调用方驱动；
     * 没进去的话 {@link #stopReason()} 会说明卡在哪一步。
     *
     * @param brand 回答 configuration 的 {@code minecraft:brand} 查询时报的品牌
     */
    public static ProtocolClient connect(String host, int port, int protocolId, String playerName, String brand,
                                         PacketTables tables, Consumer<String> log) throws IOException {
        ProtocolClient client = new ProtocolClient(PacketChannel.open(host, port, IO_TIMEOUT_MS), tables, log);
        client.join(host, port, protocolId, playerName, brand);
        return client;
    }

    /** 已经进 play，可以取会话了。 */
    public boolean inPlay() {
        return inPlay;
    }

    /** 服务端在 {@code login_finished} 里回写的 UUID —— 和 MSC 自己算的对不对，界面要能一眼看见。 */
    public UUID serverUuid() {
        return serverUuid;
    }

    /** 没进 play 的话，这里是原因；进了 play 就是「已进 play」。 */
    public String stopReason() {
        return inPlay ? "已进 play" : stopReason;
    }

    /** 进 play 之后的会话；日志器由调用方给，play 的证据不该顶着连服的前缀。 */
    public PlaySession toPlay(Consumer<String> playLog) {
        if (!inPlay) {
            throw new IllegalStateException("未进入 play：" + stopReason);
        }
        return new PlaySession(channel, tables, playLog);
    }

    private void join(String host, int port, int protocolId, String playerName, String brand) {
        UUID uuid = offlineUuid(playerName);
        Integer helloId = tables.serverboundId("login", "minecraft:hello");
        log.accept("login_start 玩家名 = " + playerName + " uuid = " + uuid
                + "（种子 OfflinePlayer: + 名字） 包号按服务端表 = "
                + (helloId == null ? "表中无 minecraft:hello，按实测 0x00 发送" : "0x"
                        + Integer.toHexString(helloId)));
        int loginStart = helloId == null ? 0x00 : helloId;
        try {
            PacketBuffer handshake = new PacketBuffer(64);
            handshake.writeVarInt(protocolId);
            handshake.writeString(host);
            handshake.writeShort(port);
            handshake.writeVarInt(2);
            channel.send(0x00, handshake);

            PacketBuffer loginStartBody = new PacketBuffer(64);
            loginStartBody.writeString(playerName);
            loginStartBody.writeUuid(uuid);
            channel.send(loginStart, loginStartBody);

            String state = "login";
            long deadline = System.currentTimeMillis() + JOIN_DEADLINE_MS;
            for (int seen = 0; seen < MAX_JOIN_PACKETS && System.currentTimeMillis() < deadline; seen++) {
                PacketChannel.Received packet = channel.receive();
                if (packet == null) {
                    stop("连接被服务端结束，读到第 " + seen + " 个包");
                    return;
                }
                String kind = tables.clientboundName(state, packet.id());
                log.accept("<< state=" + state + " id=0x" + Integer.toHexString(packet.id())
                        + " = " + kind + " 载荷 " + packet.body().readableBytes() + " 字节 hex="
                        + packet.body().remainingHex(48));
                log.accept("   原始帧（阈值 " + channel.compressionThreshold() + "）= " + channel.lastFrameHex());
                if (kind.contains("compression")) {
                    int threshold = packet.body().readVarInt();
                    channel.enableCompression(threshold);
                    log.accept("压缩已开，阈值 = " + threshold);
                } else if (kind.contains("login_finished")) {
                    PacketBuffer body = packet.body();
                    serverUuid = body.readUuid();
                    log.accept("login_finished：服务端算出的 uuid = " + serverUuid + " 名字 = "
                            + body.readString() + "（和 MSC 发的 " + uuid + " "
                            + (serverUuid.equals(uuid) ? "一致" : "不一致") + "）属性段 hex="
                            + body.remainingHex(16));
                    if (!send("login", "login_acknowledged", new PacketBuffer(8), "空体")) {
                        return;
                    }
                    state = "configuration";
                } else if (state.equals("login") && kind.contains("custom_query")) {
                    answerLoginQuery(packet.body());
                } else if (kind.contains("disconnect")) {
                    stop("被踢，原文 = " + safeReadString(packet.body()));
                    return;
                } else if (state.equals("login") && kind.contains("hello")) {
                    stop("服务端要求加密（在线模式？），MSC 无会话，此路径未实现");
                    return;
                } else if (state.equals("configuration")) {
                    if (!answerInConfiguration(kind, packet.body(), brand)) {
                        return;
                    }
                } else {
                    inPlay = true;
                    log.accept("已经进 play（第一个 play 包 = " + kind + "），会话交回调用方");
                    return;
                }
            }
            stop("读满 " + MAX_JOIN_PACKETS + " 个包或 " + JOIN_DEADLINE_MS + "ms 仍未等到 finish_configuration");
        } catch (Exception failure) {
            stop("失败 = " + failure.getClass().getName() + ": " + failure.getMessage());
        }
    }

    /** configuration 状态里的回包：该回的回，不该回的照实说「本轮不回应」。返回 false = 这条路走完了。 */
    private boolean answerInConfiguration(String kind, PacketBuffer body, String brand) throws IOException {
        if (kind.contains("keep_alive")) {
            long id = body.readLong();
            PacketBuffer echo = new PacketBuffer(16);
            echo.writeLong(id);
            return send("configuration", "keep_alive", echo, "同 id 0x" + id);
        }
        if (kind.contains("ping")) {
            PacketBuffer echo = new PacketBuffer(8);
            echo.writeInt(body.readInt());
            return send("configuration", "pong", echo, "同 id");
        }
        if (kind.contains("custom_payload")) {
            String payloadChannel = body.readString();
            byte[] data = body.readBytes(body.readableBytes());
            log.accept("查询通道=" + payloadChannel + " 载荷 hex=" + PacketBuffer.wrap(data).remainingHex(32));
            if (payloadChannel.equals("minecraft:brand")) {
                PacketBuffer answer = new PacketBuffer(64);
                answer.writeString(payloadChannel);
                answer.writeString(brand);
                return send("configuration", "custom_payload", answer, "品牌 " + brand);
            }
            return true;
        }
        if (kind.contains("select_known_packs")) {
            byte[] packs = body.readBytes(body.readableBytes());
            return send("configuration", "select_known_packs", PacketBuffer.wrap(packs), "原样回清单");
        }
        if (kind.contains("finish_configuration")) {
            if (!send("configuration", "finish_configuration", new PacketBuffer(8), "空体")) {
                return false;
            }
            inPlay = true;
            log.accept("回完 finish_configuration，连接已换成 game 状态");
            return false;
        }
        log.accept("configuration 包本轮不回应，原样保留");
        return true;
    }

    /**
     * 回一个包，包号一律从服务端自己的注册表里查；查不到就不发，不猜。
     * 发出去的原始内容也打出来，错了能一眼看出是字段顺序错还是号错。
     */
    private boolean send(String state, String name, PacketBuffer body, String note) throws IOException {
        Integer id = tables.serverboundId(state, "minecraft:" + name);
        if (id == null) {
            stop(state + " 表中无 minecraft:" + name + "，此回包不发送（不猜号）");
            return false;
        }
        byte[] content = body.toArray();
        channel.send(id, body);
        log.accept(">> state=" + state + " id=0x" + Integer.toHexString(id) + " minecraft:" + name
                + " " + note + " 载荷 hex=" + PacketBuffer.wrap(content).remainingHex(32));
        return true;
    }

    /** login 的自定义查询（1.21.11 的 brand 走的是 configuration，这条留给真发查询的服务端）。 */
    private void answerLoginQuery(PacketBuffer body) throws IOException {
        int txId = body.readVarInt();
        String channelName = body.readString();
        byte[] payload = body.readBytes(body.readableBytes());
        log.accept("login 查询 txId=" + txId + " 通道=" + channelName + " 载荷 hex="
                + PacketBuffer.wrap(payload).remainingHex(32));
        PacketBuffer answer = new PacketBuffer(64);
        answer.writeVarInt(txId);
        answer.writeBoolean(true);
        answer.writeString("MSC");
        send("login", "custom_query_answer", answer, "txId=" + txId + " 接受=true");
    }

    /** 只为「先看一眼原文」服务：解不出来就报解不出来，不拿半截字节硬凑成结论。 */
    private static String safeReadString(PacketBuffer body) {
        try {
            return body.readString();
        } catch (RuntimeException malformed) {
            return "读不出字符串（" + malformed.getMessage() + "），hex=" + body.remainingHex(64);
        }
    }

    private void stop(String reason) {
        stopReason = reason;
        log.accept(reason);
    }

    @Override
    public void close() {
        channel.close();
    }
}
