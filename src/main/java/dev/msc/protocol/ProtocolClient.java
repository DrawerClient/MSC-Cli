package dev.msc.protocol;

import dev.msc.protocol.crypto.LoginCrypto;
import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.packet.PacketChannel;
import dev.msc.protocol.play.PlaySession;

import java.io.IOException;
import java.security.PublicKey;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 把「一个玩家从裸 socket 一路走到 play」这段路抽出来，探针和焦点客户端走的是同一条码。
 *
 * 四条规矩：
 * <ul>
 *   <li>包号一律问 {@link PacketTables}（服务端自己报的那张表），查不到就停在这儿并把停的原因说清楚，
 *       绝不猜号 —— 猜中了也是假的。</li>
 *   <li>每一步把原始帧与 hex 交给调用方给的 {@code log}。前缀由调用方加（探针加「[协议探针][连服]」，
 *       焦点客户端加「[焦点]」），所以两边看到的是同一串字节。</li>
 *   <li>服务端要加密（{@code hello}）就照协议走一遍加密握手：身份从 {@link ClientSession} 来，
 *       没凭据就明说没凭据，不拿离线身份冒充正版去连在线服。</li>
 *   <li>进 play 之后本类就撒手：会话交回调用方，由它决定是像探针那样跑一轮证据，
 *       还是挂在后台线程里一直回心跳。</li>
 * </ul>
 *
 * {@link #connect} 不抛异常地走完能走的路：没进 play 时 {@link #stopReason()} 里是实话
 * （被踢的原文、要加密但无会话、会话服务器怎么回的、读到 EOF、表里没这个号），调用方照着说就行。
 */
public final class ProtocolClient implements AutoCloseable {
    /** 连接与登录阶段的 socket 超时：localhost 上 5 秒足够，超了就是服务端真没在听。 */
    private static final int IO_TIMEOUT_MS = 5_000;
    /** 进 play 之前最多读这么多包、最多等这么久，别让一个不放行的服务端把调用方挂死。 */
    private static final int MAX_JOIN_PACKETS = 40;
    private static final long JOIN_DEADLINE_MS = 15_000;
    /**
     * 进 configuration 第一件要报的事，字段摆法抄服务端自己的 {@code ClientInformation}
     * （1.21.11 的 {@code write()} javap 结果）：{@code utf 语言 + byte 视距 + byte 聊天可见性 +
     * bool 彩色聊天 + ubyte 披风/斗篷位 + byte 主手 + bool 聊天过滤 + bool 允许列表 + byte 粒子状态}。
     * 服务端解不出这一包就会以 {@code multiplayer.disconnect.invalid_player_data} 收尾。
     */
    private static final String LOCALE = System.getProperty("msc.protocol.locale", "zh_cn");
    private static final int VIEW_DISTANCE = Integer.getInteger("msc.protocol.viewDistance", 12);
    /** {@code ChatVisiblity} 的枚举序号：0=显示全部，1=只显命令与系统，2=隐藏。 */
    private static final int CHAT_VISIBILITY = Integer.getInteger("msc.protocol.chatVisibility", 0);
    /** {@code HumanoidArm}：0=左，1=右。 */
    private static final int MAIN_HAND = Integer.getInteger("msc.protocol.mainHand", 1);
    /** {@code ParticleStatus}：0=全部，1=减少，2=极简。 */
    private static final int PARTICLE_STATUS = Integer.getInteger("msc.protocol.particleStatus", 0);

    private final PacketChannel channel;
    private final PacketTables tables;
    private final Consumer<String> log;
    private final ClientSession session;

    private UUID serverUuid;
    private boolean inPlay;
    /** handshake 报上去的那个协议号 —— play 之后方块状态表、实体类型表都按它取文件。 */
    private int protocol;
    private String stopReason = "未开始连接";
    /** 加密握手那一趟的读数（哪一步做了什么），界面那一行「加密 =」读它。 */
    private String encryptionNote = "未加密";

    private ProtocolClient(PacketChannel channel, ClientSession session, PacketTables tables, int protocol,
                           Consumer<String> log) {
        this.channel = channel;
        this.session = session;
        this.tables = tables;
        this.protocol = protocol;
        this.log = log;
    }

    /**
     * 离线模式的 UUID 是服务端算的，MSC 只是提前算出同一个：
     * 种子必须和 vanilla 一致（{@code "OfflinePlayer:" + 名字} 的 MD5），否则两边永远对不上。
     */
    public static UUID offlineUuid(String name) {
        return ClientSession.offlineUuid(name);
    }

    /**
     * 连上并把 login + configuration 走完。进了 play 就停在那儿等调用方驱动；
     * 没进去的话 {@link #stopReason()} 会说明卡在哪一步。
     *
     * @param brand 回答 configuration 的 {@code minecraft:brand} 查询时报的品牌
     */
    public static ProtocolClient connect(String host, int port, int protocolId, String playerName, String brand,
                                         PacketTables tables, Consumer<String> log) throws IOException {
        return connect(host, port, protocolId, ClientSession.offline(playerName), brand, tables, log);
    }

    /**
     * 带身份的那一条：{@link ClientSession} 决定 login start 里报的 UUID，
     * 也决定服务端要加密时 MSC 手上有没有东西可交。
     */
    public static ProtocolClient connect(String host, int port, int protocolId, ClientSession session, String brand,
                                         PacketTables tables, Consumer<String> log) throws IOException {
        ProtocolClient client = new ProtocolClient(PacketChannel.open(host, port, IO_TIMEOUT_MS),
                session, tables, protocolId, log);
        client.join(host, port, protocolId, brand);
        return client;
    }

    /** 已经进 play，可以取会话了。 */
    public boolean inPlay() {
        return inPlay;
    }

    /** 通道现在是不是密文（AES/CFB8 已装）。没走过加密握手就是 false。 */
    public boolean encrypted() {
        return channel.encrypted();
    }

    /** 加密握手那一步做了什么，一句话原话。 */
    public String encryptionNote() {
        return encryptionNote;
    }

    /** 本次登录用的身份，界面把「谁在连」摆在读数上。 */
    public ClientSession session() {
        return session;
    }

    /** 服务端在 {@code login_finished} 里回写的 UUID —— 和 MSC 自己算的对不对，界面要能一眼看见。 */
    public UUID serverUuid() {
        return serverUuid;
    }

    /** 没进 play 的话，这里是原因；进了 play 就是「已进 play」。 */
    public String stopReason() {
        return inPlay ? "已进 play" : stopReason;
    }

    /** 本次连接实际报上去的协议号（查缓存表按它取文件）。 */
    public int protocol() {
        return protocol;
    }

    /** 进 play 之后的会话；日志器由调用方给，play 的证据不该顶着连服的前缀。 */
    public PlaySession toPlay(Consumer<String> playLog) {
        if (!inPlay) {
            throw new IllegalStateException("未进入 play：" + stopReason);
        }
        return new PlaySession(channel, tables, protocol, playLog);
    }

    private void join(String host, int port, int protocolId, String brand) {
        UUID uuid = session.uuid();
        Integer helloId = tables.serverboundId("login", "minecraft:hello");
        log.accept("login_start 玩家名 = " + session.name() + " uuid = " + uuid
                + " 身份 = " + session.describe()
                + " 包号按服务端表 = "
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
            loginStartBody.writeString(session.name());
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
                log.accept("   原始帧（阈值 " + channel.compressionThreshold()
                        + (channel.encrypted() ? " 加密 AES/CFB8" : "") + "）= " + channel.lastFrameHex()
                        + (channel.encrypted() ? " 解密后 = " + channel.lastPlainFrameHex() : ""));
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
                    if (!sendClientInformation()) {
                        return;
                    }
                } else if (state.equals("login") && kind.contains("custom_query")) {
                    answerLoginQuery(packet.body());
                } else if (kind.contains("disconnect")) {
                    stop("被踢，原文 = " + safeReadString(packet.body()));
                    return;
                } else if (state.equals("login") && kind.contains("hello")) {
                    if (!encryptionHandshake(packet.body())) {
                        return;
                    }
                } else if (state.equals("login") && kind.contains("cookie_request")) {
                    answerCookie("login", packet.body());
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

    /**
     * 加密握手，字段摆法抄服务端自己的包类（1.21.11 的 {@code ClientboundHelloPacket} javap 结果）：
     * {@code utf serverId + byteArray publicKey + byteArray challenge + bool shouldAuthenticate}；
     * 1.20.2~1.21.1 没有 challenge 那一段，所以按「还剩几个字节」判，不硬当 1.21.11 摆。
     *
     * 回去的 {@code minecraft:key} 是 {@code byteArray RSA(共享密钥) + byteArray RSA(challenge)}；
     * challenge 为空就发空数组。服务端 {@code handleKey} 拿私钥解出这两段，
     * challenge 不对直接 {@code Protocol error} —— 这一包摆错，界面上只剩「连接断了」那句。
     *
     * 返回 false = 这条路走到头了，原因已经写进 {@link #stopReason()}。
     */
    private boolean encryptionHandshake(PacketBuffer body) throws IOException {
        String serverId = body.readString();
        byte[] publicKey = body.readBytes(body.readVarInt());
        byte[] challenge = new byte[0];
        if (body.readableBytes() > 1) {
            challenge = body.readBytes(body.readVarInt());
        }
        boolean shouldAuthenticate = body.readableBytes() >= 1 && body.readBoolean();
        log.accept("服务端要求加密：serverId = \"" + serverId + "\"（1.19 起恒为空） 公布公钥 "
                + publicKey.length + " 字节 DER SHA-1 指纹 = " + LoginCrypto.fingerprint(publicKey)
                + " challenge " + challenge.length + " 字节 shouldAuthenticate = " + shouldAuthenticate
                + " 剩余未读 " + body.readableBytes() + " 字节");

        PublicKey key;
        try {
            key = LoginCrypto.publicKey(publicKey);
        } catch (IOException unreadable) {
            encryptionNote = "公钥读不出";
            stop(unreadable.getMessage() + " —— 没有可用的公钥，密钥不加密往外发");
            return false;
        }
        log.accept("公钥按 RSA 解出，模数 " + LoginCrypto.keyBits(key) + " 位");

        byte[] secret = LoginCrypto.randomSecret();
        String hash;
        try {
            hash = LoginCrypto.verificationHash(serverId, secret, publicKey);
        } catch (IOException unsupported) {
            encryptionNote = "本机算不出验证哈希";
            stop(unsupported.getMessage());
            return false;
        }
        log.accept("共享密钥 = " + LoginCrypto.hex(secret) + "（本次连接一次性，只用来装 AES）"
                + " 拿去会话服务器的 serverId = " + hash + "（服务端 handleKey 算的是同一个串）");

        if (shouldAuthenticate) {
            if (!session.online()) {
                encryptionNote = "要会话验证，MSC 手上没有凭据";
                stop("服务端要求正版会话验证（online-mode），而本次身份是" + session.describe()
                        + " —— 没有会话凭据就不去会话服务器问，也不拿离线身份冒充正版；"
                        + "换正版身份在「登录选项」那一页，或让服务端关掉 online-mode");
                return false;
            }
            SessionServer.Outcome joined = SessionServer.join(session.sessionServerBase(), session.accessToken(),
                    session.uuid(), hash);
            log.accept("会话服务器 join " + session.sessionServerBase() + " = "
                    + (joined.ok() ? "认了（HTTP " + joined.status() + "）" : "不认（" + joined.error() + "）"));
            if (!joined.ok()) {
                encryptionNote = "会话服务器不认这次 join";
                stop("会话服务器不认这次 join：" + joined.error()
                        + " —— 密钥没往外发，连接停在这儿；凭据过期就回「登录选项」重新登录");
                return false;
            }
        } else {
            log.accept("服务端只要加密、不要会话验证（shouldAuthenticate=false）：不问会话服务器，只装 AES");
        }

        PacketBuffer shared = new PacketBuffer(512);
        byte[] encryptedSecret = LoginCrypto.rsaEncrypt(key, secret);
        byte[] encryptedChallenge = challenge.length == 0 ? new byte[0] : LoginCrypto.rsaEncrypt(key, challenge);
        shared.writeVarInt(encryptedSecret.length);
        shared.writeBytes(encryptedSecret);
        shared.writeVarInt(encryptedChallenge.length);
        shared.writeBytes(encryptedChallenge);
        if (!send("login", "key", shared, "RSA(密钥) " + encryptedSecret.length + " 字节 + RSA(challenge) "
                + encryptedChallenge.length + " 字节")) {
            return false;
        }
        channel.enableEncryption(secret);
        encryptionNote = "AES/CFB8 已装（key=IV=本次共享密钥）" + (shouldAuthenticate ? " + 正版会话" : " + 免会话验证");
        log.accept("AES/CFB8 已装上通道：此后帧长与帧体全走密文（原始帧是密文，日志另附解密后原文）");
        return true;
    }

    /**
     * configuration 一进去就把「我这台客户端长什么样」报过去（1.20.5 起服务端拿它定视距、语言、
     * 主手，play 阶段的 {@code PlayerCommandHandler} 也读这一份）。
     * 表里没这个号（1.20.4 及以前）就当没这回事，不猜号。
     */
    private boolean sendClientInformation() throws IOException {
        if (tables.serverboundId("configuration", "minecraft:client_information") == null) {
            log.accept("表里没有 minecraft:client_information，这一包不发（老版本服务端不认）");
            return true;
        }
        PacketBuffer body = new PacketBuffer(64);
        body.writeString(LOCALE);
        body.writeByte(VIEW_DISTANCE);
        body.writeByte(CHAT_VISIBILITY);
        body.writeBoolean(true);
        body.writeByte(0);
        body.writeByte(MAIN_HAND);
        body.writeBoolean(false);
        body.writeBoolean(true);
        body.writeByte(PARTICLE_STATUS);
        return send("configuration", "client_information", body, "语言 " + LOCALE + " 视距 " + VIEW_DISTANCE
                + " 聊天可见性 " + CHAT_VISIBILITY + " 主手 " + MAIN_HAND + " 粒子 " + PARTICLE_STATUS);
    }

    /**
     * 服务端要 cookie（login 1.20.5 起、configuration 1.20.5 起都有这一问）：MSC 不保存 cookie，
     * 但必须回一句「没有」—— 不回，服务端就一直等，登录卡死在那儿，界面上只剩「连接断了」那句。
     * 两个状态的包号各查各的表，所以带上 state。
     */
    private void answerCookie(String state, PacketBuffer body) throws IOException {
        String cookieKey = body.readString();
        log.accept(state + " 阶段服务端要 cookie " + cookieKey + " 剩余未读 " + body.readableBytes()
                + " 字节：MSC 不保存 cookie，回 null 载荷");
        PacketBuffer answer = new PacketBuffer(128);
        answer.writeString(cookieKey);
        answer.writeBoolean(false);
        send(state, "cookie_response", answer, "key=" + cookieKey + " 载荷=无");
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
        if (kind.contains("cookie_request")) {
            answerCookie("configuration", body);
            return true;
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
