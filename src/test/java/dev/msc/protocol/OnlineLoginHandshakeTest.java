package dev.msc.protocol;

import com.sun.net.httpserver.HttpServer;
import dev.msc.protocol.chat.ChatSigner;
import dev.msc.protocol.chat.ProfileKey;
import dev.msc.protocol.crypto.LoginCrypto;
import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.play.PlaySession;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 加密握手对着**另一侧手写实现**验：测试里的服务端自己生成 RSA 密钥对、自己拼帧、自己装 AES，
 * 不调用 MSC 的 {@code PacketChannel} —— 过的因此不是「MSC 等于 MSC」，而是
 * 「MSC 发的字节能被按协议写的服务端解开、服务端按协议回的字节 MSC 能解开」。
 *
 * 包号用 1.21.11（协议 774）实测过的那一套：login 收侧 hello=0x1 / login_finished=0x2 /
 * login_compression=0x3 / cookie_request=0x5，发侧 hello=0x0 / key=0x1 /
 * login_acknowledged=0x3 / cookie_response=0x4；configuration 收侧 cookie_request=0x0 /
 * finish_configuration=0x3，发侧 client_information=0x0 / cookie_response=0x1 /
 * finish_configuration=0x3 —— 0x3 在 login 收侧是 login_compression、发侧是 login_acknowledged，
 * 在 configuration 两侧才都是 finish_configuration，所以查号必须状态+方向一起给。
 *
 * 会话服务器换成回环上的假 Yggdrasil，断言的是「客户端拿去 join 的那串 serverId」与
 * 服务端用同一份输入算出来的一致 —— 差一个字符，真服上就只有 Failed to verify username! 那句。
 *
 * 最后一趟接着走 play（发侧 chat=0x8、chat_session_update=0x9）：验的是「服务端按协议解出帧、
 * 拿公告里的公钥对重建载荷验签能过」，不是 MSC 自己的写法和读法互相对称。
 */
class OnlineLoginHandshakeTest {
    private static final int CB_DISCONNECT = 0x0;
    private static final int CB_HELLO = 0x1;
    private static final int CB_LOGIN_FINISHED = 0x2;
    private static final int CB_COMPRESSION = 0x3;
    private static final int CB_COOKIE_REQUEST = 0x5;
    private static final int SB_HELLO = 0x0;
    private static final int SB_KEY = 0x1;
    private static final int SB_LOGIN_ACK = 0x3;
    private static final int SB_COOKIE_RESPONSE = 0x4;
    /** configuration 阶段：cookie_request=0x0，收侧 finish_configuration=0x3；发侧 client_information=0x0、cookie_response=0x1、finish_configuration=0x3。 */
    private static final int CB_CONFIGURATION_COOKIE_REQUEST = 0x0;
    private static final int CB_FINISH_CONFIGURATION = 0x3;
    private static final int SB_CLIENT_INFORMATION = 0x0;
    private static final int SB_CONFIGURATION_COOKIE_RESPONSE = 0x1;
    private static final int SB_FINISH_CONFIGURATION = 0x3;
    /** play 阶段发侧：chat_session_update=0x9、chat=0x8（协议 774 实测表 build-out/protocol-ids.txt）。 */
    private static final int SB_CHAT_SESSION_UPDATE = 0x9;
    private static final int SB_CHAT = 0x8;
    /** 故意填非空，好验客户端确实把 challenge 原样 RSA 了回去。 */
    private static final byte[] CHALLENGE = new byte[] {(byte) 0x9f, 0x01, 0x7e, (byte) 0xc3};
    /** 阈值压到很小，让握手后半程同时背上压缩与加密两层。 */
    private static final int COMPRESSION_THRESHOLD = 8;

    @Test
    void completesEncryptionHandshakeAndReachesConfiguration() throws Exception {
        UUID profile = UUID.randomUUID();
        AtomicReference<String> joinBody = new AtomicReference<>();
        HttpServer yggdrasil = startFakeSessionServer(joinBody);
        KeyPair keyPair = keyPair();
        Facts facts = new Facts();
        ServerSocket listener = openListener();
        Thread server = new Thread(() -> serve(listener, keyPair, profile, facts, false));
        server.setDaemon(true);
        server.start();

        ClientSession session = ClientSession.drawer("MSC 测试员", profile, "token-abcdef",
                "http://127.0.0.1:" + yggdrasil.getAddress().getPort());
        List<String> lines = new ArrayList<>();
        ProtocolClient client = ProtocolClient.connect("127.0.0.1", listener.getLocalPort(), 774, session,
                "MSC", tables(), lines::add);
        try {
            assertTrue(client.inPlay(), "没进 play，原话：" + client.stopReason() + " 日志 " + lines);
            assertTrue(client.encrypted(), "通道没装上加密，日志 " + lines);
            assertTrue(client.encryptionNote().contains("AES/CFB8"), client.encryptionNote());
            assertEquals(profile, client.serverUuid());

            server.join(5_000);
            assertNull(facts.failure.get(), "假服务端那侧就错了：" + facts.failure.get());
            assertEquals("MSC 测试员", facts.name.get());
            assertEquals(profile, facts.uuid.get(), "login start 里报的 uuid 不是身份那一条");
            assertNotNull(facts.secret.get(), "服务端没能从 RSA 段里解出共享密钥");
            assertEquals(16, facts.secret.get().length);
            assertArrayEquals(CHALLENGE, facts.challenge.get(),
                    "challenge 没原样 RSA 回来，真服上那句是 Protocol error");
            assertEquals(Boolean.TRUE, facts.sawLoginAck, "装上加密后服务端读不到 login_acknowledged");
            assertNotNull(facts.locale.get(), "configuration 的头一个包该是 client_information，服务端没能按自己的读法解出");
            assertTrue(facts.locale.get().length() <= 16, "语言串超出服务端的 MAX_LANGUAGE_LENGTH：" + facts.locale.get());
            assertNotNull(facts.viewDistance, "视距那一位没读到，日志 " + lines);
            assertTrue(facts.viewDistance >= 1 && facts.viewDistance <= 32, "视距 = " + facts.viewDistance);
            assertEquals(Boolean.TRUE, facts.sawClientInformation,
                    "client_information 里语言+视距之后还剩 7 个单字节位段，多出来或少了都是字段序错了");
            assertEquals(Boolean.TRUE, facts.sawConfigurationAck, "configuration 的收尾包读不到");

            String joined = joinBody.get();
            assertNotNull(joined, "会话服务器没收到 join，日志 " + lines);
            assertTrue(joined.contains("token-abcdef"), joined);
            assertTrue(joined.contains(profile.toString().replace("-", "")),
                    "join 里没带 MSC 报的那条 uuid（无连字符串）：" + joined);
            String expectedHash = LoginCrypto.verificationHash("", facts.secret.get(),
                    keyPair.getPublic().getEncoded());
            assertTrue(joined.contains(expectedHash),
                    "客户端拿去 join 的 serverId 与服务端自己算的不是一个串：期望 " + expectedHash + " 实发 " + joined);
            assertTrue(client.session().online(), "Drawer 身份应当算有凭据");
        } finally {
            client.close();
            yggdrasil.stop(0);
            listener.close();
        }
    }

    /**
     * 服务端在加密之后要 cookie：login 与 configuration 两个状态各问一次，客户端都得回
     * {@code cookie_response} —— 不回，服务端一直等，登录挂在那儿，界面上只剩一句「连接断了」。
     */
    @Test
    void answersLoginCookieRequestOverEncryptedChannel() throws Exception {
        UUID profile = UUID.randomUUID();
        AtomicReference<String> joinBody = new AtomicReference<>();
        HttpServer yggdrasil = startFakeSessionServer(joinBody);
        KeyPair keyPair = keyPair();
        Facts facts = new Facts();
        ServerSocket listener = openListener();
        Thread server = new Thread(() -> serve(listener, keyPair, profile, facts, true));
        server.setDaemon(true);
        server.start();

        // 正版身份的会话服务器本应是 Mojang，测试里换成回环假服务器：只挪根地址，身份种类照旧
        ClientSession session = new ClientSession(ClientSession.MICROSOFT, "MSC 测试员", profile,
                "token-abcdef", "http://127.0.0.1:" + yggdrasil.getAddress().getPort() + "/sessionserver");
        List<String> lines = new ArrayList<>();
        ProtocolClient client = ProtocolClient.connect("127.0.0.1", listener.getLocalPort(), 774, session,
                "MSC", tables(), lines::add);
        try {
            assertTrue(client.inPlay(), "没进 play，原话：" + client.stopReason() + " 日志 " + lines);
            server.join(5_000);
            assertEquals(Boolean.TRUE, facts.sawCookieResponse,
                    "login 阶段服务端发了 cookie_request，客户端没回 cookie_response，日志 " + lines);
            assertEquals(Boolean.TRUE, facts.sawConfigurationCookieResponse,
                    "configuration 阶段服务端又问一次 cookie，客户端没回，日志 " + lines);
            assertNotNull(joinBody.get(), "正版身份这一趟也该问一次会话服务器");
        } finally {
            client.close();
            yggdrasil.stop(0);
            listener.close();
        }
    }

    /** 离线身份 + 在线服：要说清「服务端要会话验证而 MSC 没凭据」，而不是假装连上了。 */
    @Test
    void stopsHonestlyWhenServerWantsSessionButClientHasNoToken() throws Exception {
        UUID profile = UUID.randomUUID();
        AtomicReference<String> joinBody = new AtomicReference<>();
        HttpServer yggdrasil = startFakeSessionServer(joinBody);
        KeyPair keyPair = keyPair();
        Facts facts = new Facts();
        ServerSocket listener = openListener();
        Thread server = new Thread(() -> serve(listener, keyPair, profile, facts, false));
        server.setDaemon(true);
        server.start();

        ClientSession session = ClientSession.offline("MSC 测试员");
        List<String> lines = new ArrayList<>();
        ProtocolClient client = ProtocolClient.connect("127.0.0.1", listener.getLocalPort(), 774, session,
                "MSC", tables(), lines::add);
        try {
            assertTrue(!client.inPlay(), "离线身份不该进得了要会话验证的服");
            assertTrue(client.stopReason().contains("要求正版会话验证"), client.stopReason());
            assertTrue(client.stopReason().contains("登录选项"), client.stopReason());
            assertTrue(!client.encrypted(), "没交密钥就不该装 AES");
            assertNull(joinBody.get(), "没凭据就不该去问会话服务器");
        } finally {
            client.close();
            yggdrasil.stop(0);
            listener.close();
        }
    }

    /**
     * 端到端跑一遍「档案钥匙 + 消息签名 + 换钥匙」：走真的加密握手进 play，挂一把 MSC 自造的 RSA-2048
     * 钥匙，发 {@code chat_session_update} 和两条签名聊天，再换一把到期更晚的重公告、发第三条；
     * 测试这侧的服务端按协议的读法解帧，再拿公告里带出去的公钥对**重建的载荷**验签
     * —— 这正是 enforce-secure-profile 服务端做的三步。
     *
     * 换钥匙那一段盯的是语义而不是「能跑」：新链的序号必须回到 0（服务端
     * {@code resetPlayerChatState} 会整个换掉 decoder），到期时间更早的那把必须被拒且**一帧都不发**。
     *
     * 假服务端不验钥匙签章：那枚章本应由 Mojang 的 services 私钥盖，MSC 拿不到，测试里用档案钥匙自己
     * 顶一下，只为凑出 256 字节。签章盖在哪一串上由 {@code ChatSignerTest} 单独盯。
     *
     * 这一趟最要紧的是时间戳：线上写**毫秒**，签进摘要的是**秒**。写反了服务端不报错，只会验签不过，
     * 所以由测试自己按协议算一遍，而不是信 MSC 的写法和读法一对称就对。
     */
    @Test
    void announcesProfileKeyAndSignsChatOnTheEncryptedChannel() throws Exception {
        UUID profile = UUID.randomUUID();
        AtomicReference<String> joinBody = new AtomicReference<>();
        HttpServer yggdrasil = startFakeSessionServer(joinBody);
        Facts facts = new Facts();
        facts.capturePlay = true;
        facts.expectSessionUpdates = 2;
        facts.expectChats = 3;
        ServerSocket listener = openListener();
        KeyPair loginKeyPair = keyPair();
        Thread server = new Thread(() -> serve(listener, loginKeyPair, profile, facts, false));
        server.setDaemon(true);
        server.start();

        long hour = 60 * 60 * 1000L;
        long firstExpiry = System.currentTimeMillis() + hour;
        ProfileKey first = profileKey(profile, firstExpiry);
        /** 到期时间比现用的还早：服务端会按 {@code expired_public_key} 踢线，MSC 不该换。 */
        ProfileKey expiredSooner = profileKey(profile, firstExpiry - hour / 2);
        ProfileKey second = profileKey(profile, firstExpiry + hour);

        ClientSession session = ClientSession.drawer("MSC 测试员", profile, "token-abcdef",
                "http://127.0.0.1:" + yggdrasil.getAddress().getPort());
        List<String> lines = new ArrayList<>();
        ProtocolClient client = ProtocolClient.connect("127.0.0.1", listener.getLocalPort(), 774, session,
                "MSC", tables(), lines::add);
        try {
            assertTrue(client.inPlay(), "没进 play，原话：" + client.stopReason() + " 日志 " + lines);
            assertTrue(client.encrypted(), "聊天要走的这一趟必须是密文通道");

            PlaySession play = client.toPlay(lines::add);
            play.profileKey(first, profile);
            assertTrue(play.hasChatKey());
            assertTrue(play.announceChatSession(), "chat_session_update 没发出去，日志 " + lines);
            assertTrue(play.sendChat("第一条"), "第一条聊天没发出去，日志 " + lines);
            assertTrue(play.sendChat("第二条"), "第二条聊天没发出去，日志 " + lines);
            assertTrue(play.chatSessionAnnounced());
            assertEquals(2, play.chatChainIndex(), "链上序号该走到 2（发出去 0、1 两枚）");
            assertTrue(play.chatKeyValid(), "公告过又没到期，这把该算可用");

            // 到期时间往前的那把必须拒：服务端 handleChatSessionUpdate 里
            // newData.expiresAt().isBefore(old.expiresAt()) 就是 expired_public_key 一句踢线；
            // 拒掉的同时一帧都不能多发
            assertTrue(!play.rotateChatKey(expiredSooner), "到期更早的钥匙不该换进来");
            assertEquals(0, play.chatKeyRotations(), "被拒的轮换不该计数");
            assertTrue(play.rotateChatKey(second), "换成到期更晚的钥匙应当成功并重新公告，日志 " + lines);
            assertTrue(play.sendChat("换钥匙后第三条"), "换钥匙后第三条没发出去，日志 " + lines);
            assertEquals(1, play.chatChainIndex(),
                    "换钥匙是另起一条链：SignedMessageChain 的 nextLink 回到 root，第一条用序号 0");
            assertEquals(1, play.chatKeyRotations());

            server.join(5_000);
            assertNull(facts.failure.get(), "假服务端那侧就错了：" + facts.failure.get() + " 日志 " + lines);
            assertEquals(3, facts.chatBodies.size(), "没读到三帧 chat");
            assertNotNull(joinBody.get());

            assertSessionUpdate(facts.sessionUpdates.get(0), first, firstExpiry);
            assertSessionUpdate(facts.sessionUpdates.get(1), second, firstExpiry + hour);
            assertSignedChat(facts.chatBodies.get(0), first, profile, 0, "第一条");
            assertSignedChat(facts.chatBodies.get(1), first, profile, 1, "第二条");
            assertSignedChat(facts.chatBodies.get(2), second, profile, 0, "换钥匙后第三条");
        } finally {
            client.close();
            yggdrasil.stop(0);
            listener.close();
        }
    }

    /** 造一把像 {@code /player/certificates} 回话那样的钥匙：RSA-2048、会话号随机、签章 256 字节。 */
    private static ProfileKey profileKey(UUID player, long expiryMillis) throws Exception {
        KeyPair pair = profileKeyPair();
        byte[] der = pair.getPublic().getEncoded();
        return new ProfileKey(UUID.randomUUID(), pair.getPrivate(), der,
                servicesKeySignature(pair, player, expiryMillis, der), expiryMillis, expiryMillis);
    }

    /** 按服务端的读法解一枚 {@code chat_session_update}：多一字节少一字节都算错。 */
    private static void assertSessionUpdate(byte[] frame, ProfileKey key, long expectedExpiryMillis) {
        PacketBuffer update = PacketBuffer.wrap(frame);
        assertEquals(key.sessionId(), update.readUuid(),
                "公告的会话号不是钥匙自带的那一枚随机 UUID（原版 LocalChatSession 用 randomUUID，不是玩家号）");
        assertEquals(expectedExpiryMillis, update.readLong(), "到期时间线上是毫秒");
        byte[] announced = update.readBytes(update.readVarInt());
        assertArrayEquals(key.publicKeyDer(), announced, "公告出去的公钥 DER 和挂上的不是一份");
        assertEquals(ProfileKey.SIGNATURE_BYTES, update.readBytes(update.readVarInt()).length,
                "钥匙签章按 256 字节原样带出去");
        assertEquals(0, update.readableBytes(), "公告帧还剩字节，字段序多半多写了");
    }

    /**
     * 服务端那侧的验签：解帧 → 按协议重建载荷（摘要里是**秒**，帧上是毫秒）→ 拿这把钥匙的公钥验
     * 帧上那 256 字节。{@code linkIndex} 由调用方给，用来盯「换钥匙等于另起一条链」。
     */
    private static void assertSignedChat(byte[] frame, ProfileKey key, UUID sender, int linkIndex,
                                         String expectedMessage) throws Exception {
        PacketBuffer chat = PacketBuffer.wrap(frame);
        String message = chat.readString();
        long timestampMillis = chat.readLong();
        long salt = chat.readLong();
        assertEquals(expectedMessage, message);
        assertTrue(chat.readBoolean(), "「" + message + "」这一帧的 signature 档该是 true");
        byte[] signature = chat.readBytes(ProfileKey.SIGNATURE_BYTES);
        assertEquals(5, chat.readableBytes(), "正文之后该剩 varint 条数 + 3 字节位图 + 1 字节校验");
        assertEquals(0, chat.readVarInt(), "已阅条数");
        assertArrayEquals(new byte[3], chat.readBytes(3), "已阅位图全 0：MSC 这一版不跟踪已阅");
        assertArrayEquals(new byte[] {0}, chat.readBytes(1), "校验位填 0，服务端按 IGNORE_CHECKSUM 放过");
        assertEquals(0, chat.readableBytes());

        PublicKey publicSide = KeyFactory.getInstance("RSA").generatePublic(
                new X509EncodedKeySpec(key.publicKeyDer()));
        byte[] payload = ChatSigner.chatPayload(sender, key.sessionId(), linkIndex, salt,
                Math.floorDiv(timestampMillis, 1000L), message, List.of());
        Signature verifier = Signature.getInstance(ProfileKey.SIGNING_ALGORITHM);
        verifier.initVerify(publicSide);
        verifier.update(payload);
        assertTrue(verifier.verify(signature), "序号 " + linkIndex + " 的「" + message + "」重建后验签不过——"
                + "会话 " + key.sessionId() + " 时间戳 " + timestampMillis + "；"
                + "真服上收到的那句是 chat.disabled.invalid_signature（系统消息，连接不断）");
    }

    // ------------------------------------------------------------------ 假服务端
    private static final class Facts {
        final AtomicReference<String> name = new AtomicReference<>();
        final AtomicReference<UUID> uuid = new AtomicReference<>();
        final AtomicReference<byte[]> secret = new AtomicReference<>();
        final AtomicReference<byte[]> challenge = new AtomicReference<>();
        final AtomicReference<String> locale = new AtomicReference<>();
        final AtomicReference<String> failure = new AtomicReference<>();
        volatile Boolean sawLoginAck;
        volatile Boolean sawCookieResponse;
        volatile Boolean sawClientInformation;
        volatile Integer viewDistance;
        volatile Boolean sawConfigurationCookieResponse;
        volatile Boolean sawConfigurationAck;
        /** 打开后服务端在 configuration 收尾之后继续读 play 的钥匙公告与聊天帧。 */
        volatile boolean capturePlay;
        volatile int expectSessionUpdates = 1;
        volatile int expectChats = 2;
        final List<byte[]> sessionUpdates = new ArrayList<>();
        final List<byte[]> chatBodies = new ArrayList<>();
    }

    private ServerSocket openListener() throws IOException {
        return new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
    }

    /**
     * 按协议手写的一台在线模式服务端：hello 要加密 → 收 key → 两侧装 AES → 开压缩 →
     * （可选在 login 阶段要一枚 cookie）→ login_finished → 读 login_acknowledged →
     * 读 client_information →（可选在 configuration 阶段再要一枚）→ finish_configuration。
     * cookie 问在 login_finished 之前、两个状态各问一次，这是真服的摆法。
     */
    private void serve(ServerSocket listener, KeyPair keyPair, UUID profile, Facts facts, boolean askCookie) {
        try (Socket socket = listener.accept();
             InputStream raw = socket.getInputStream();
             OutputStream out = socket.getOutputStream()) {
            Wire wire = new Wire(raw, out, null, null, -1);

            PacketBuffer handshake = PacketBuffer.wrap(wire.read().body());
            assertEquals(774, handshake.readVarInt(), "handshake 里的协议号");
            handshake.readString();
            handshake.readShort();
            assertEquals(2, handshake.readVarInt(), "handshake 说的下一个状态应是 login");

            PacketBuffer start = PacketBuffer.wrap(wire.expect(SB_HELLO).body());
            facts.name.set(start.readString());
            facts.uuid.set(start.readUuid());

            PacketBuffer hello = new PacketBuffer(1024);
            hello.writeVarInt(CB_HELLO);
            hello.writeVarInt(0);
            hello.writeVarInt(keyPair.getPublic().getEncoded().length);
            hello.writeBytes(keyPair.getPublic().getEncoded());
            hello.writeVarInt(CHALLENGE.length);
            hello.writeBytes(CHALLENGE);
            hello.writeBoolean(true);
            wire.send(hello.toArray());

            PacketBuffer shared = PacketBuffer.wrap(wire.expect(SB_KEY).body());
            byte[] secret = rsa(keyPair, Cipher.DECRYPT_MODE, shared.readBytes(shared.readVarInt()));
            facts.secret.set(secret);
            facts.challenge.set(rsa(keyPair, Cipher.DECRYPT_MODE, shared.readBytes(shared.readVarInt())));

            Cipher decrypting = cipher(secret, Cipher.DECRYPT_MODE);
            Cipher encrypting = cipher(secret, Cipher.ENCRYPT_MODE);
            // 装上加密，但「开压缩」那一包本身得裸发：客户端是读完那包才把压缩打开的
            wire = new Wire(raw, out, decrypting, encrypting, -1);

            PacketBuffer compression = new PacketBuffer(16);
            compression.writeVarInt(CB_COMPRESSION);
            compression.writeVarInt(COMPRESSION_THRESHOLD);
            wire.send(compression.toArray());

            wire = new Wire(raw, out, decrypting, encrypting, COMPRESSION_THRESHOLD);

            if (askCookie) {
                // 真服问 cookie 的位置在 login_finished 之前，且这时压缩与加密两层都上了
                wire.send(cookieRequest(CB_COOKIE_REQUEST));
                facts.sawCookieResponse = wire.expect(SB_COOKIE_RESPONSE).id() == SB_COOKIE_RESPONSE;
            }

            PacketBuffer finished = new PacketBuffer(64);
            finished.writeVarInt(CB_LOGIN_FINISHED);
            finished.writeUuid(profile);
            byte[] name = "MSC 测试员".getBytes(StandardCharsets.UTF_8);
            finished.writeVarInt(name.length);
            finished.writeBytes(name);
            finished.writeVarInt(0);
            wire.send(finished.toArray());

            facts.sawLoginAck = wire.expect(SB_LOGIN_ACK).id() == SB_LOGIN_ACK;

            // 进 configuration 的头一个包该是 client_information，字段序抄服务端自己的读法
            PacketBuffer information = PacketBuffer.wrap(wire.expect(SB_CLIENT_INFORMATION).body());
            facts.locale.set(information.readString());
            facts.viewDistance = information.readUnsignedByte();
            facts.sawClientInformation = information.readableBytes() == 7;

            if (askCookie) {
                wire.send(cookieRequest(CB_CONFIGURATION_COOKIE_REQUEST));
                facts.sawConfigurationCookieResponse =
                        wire.expect(SB_CONFIGURATION_COOKIE_RESPONSE).id() == SB_CONFIGURATION_COOKIE_RESPONSE;
            }

            PacketBuffer finish = new PacketBuffer(16);
            finish.writeVarInt(CB_FINISH_CONFIGURATION);
            wire.send(finish.toArray());

            facts.sawConfigurationAck = wire.expect(SB_FINISH_CONFIGURATION).id() == SB_FINISH_CONFIGURATION;

            if (facts.capturePlay) {
                // 这一趟的 play 帧由测试自己触发（不跑 pump），服务端照协议把每一帧分门别类收走；
                // 按包号分拣而不是按顺序 expect，是因为换钥匙时公告与聊天本来就是交错着发的
                while (facts.sessionUpdates.size() < facts.expectSessionUpdates
                        || facts.chatBodies.size() < facts.expectChats) {
                    Wire.Payload frame = wire.read();
                    if (frame.id() == SB_CHAT_SESSION_UPDATE) {
                        facts.sessionUpdates.add(frame.body());
                    } else if (frame.id() == SB_CHAT) {
                        facts.chatBodies.add(frame.body());
                    } else {
                        throw new IOException("play 侧收到意外的包号 0x" + Integer.toHexString(frame.id()));
                    }
                }
            }
        } catch (Throwable failure) {
            facts.failure.set(failure.getClass().getSimpleName() + ": " + failure.getMessage());
        }
    }

    /** 要一枚 cookie：载荷只有 {@code utf key}，两个状态字段一样、包号不同。 */
    private static byte[] cookieRequest(int id) {
        PacketBuffer cookie = new PacketBuffer(64);
        cookie.writeVarInt(id);
        byte[] key = "msc:test-cookie".getBytes(StandardCharsets.UTF_8);
        cookie.writeVarInt(key.length);
        cookie.writeBytes(key);
        return cookie.toArray();
    }

    /**
     * 自己拼帧：{@code varint 帧长 + [varint 解压后长度 + zlib | 裸内容]}，装了加密就把整段
     * （含帧长 varint）过一遍流加密器 —— 与 MSC 的 {@code PacketChannel} 各写一遍，
     * 正是为了两边不一致时测试会红。
     */
    private static final class Wire {
        private final InputStream in;
        private final OutputStream out;
        private final Cipher decrypt;
        private final Cipher encrypt;
        private final int threshold;

        Wire(InputStream in, OutputStream out, Cipher decrypt, Cipher encrypt, int threshold) {
            this.in = in;
            this.out = out;
            this.decrypt = decrypt;
            this.encrypt = encrypt;
            this.threshold = threshold;
        }

        record Payload(int id, byte[] body) {
        }

        Payload expect(int id) throws IOException {
            Payload payload = read();
            if (payload.id() != id) {
                throw new IOException("该收到包号 0x" + Integer.toHexString(id) + "，收到的是 0x"
                        + Integer.toHexString(payload.id()));
            }
            return payload;
        }

        void send(byte[] content) throws IOException {
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            if (threshold >= 0 && content.length >= threshold) {
                byte[] deflated = deflate(content);
                writeVarInt(frame, sizeOfVarInt(content.length) + deflated.length);
                writeVarInt(frame, content.length);
                frame.write(deflated);
            } else if (threshold >= 0) {
                writeVarInt(frame, 1 + content.length);
                frame.write(0);
                frame.write(content);
            } else {
                writeVarInt(frame, content.length);
                frame.write(content);
            }
            byte[] bytes = frame.toByteArray();
            out.write(encrypt == null ? bytes : encrypt.update(bytes));
            out.flush();
        }

        Payload read() throws IOException {
            int length = readVarInt();
            byte[] bytes = new byte[length];
            int filled = 0;
            while (filled < length) {
                int read = in.read(bytes, filled, length - filled);
                if (read < 0) {
                    throw new IOException("帧只读到 " + filled + "/" + length);
                }
                filled += read;
            }
            byte[] plain = decrypt == null ? bytes : decrypt.update(bytes);
            PacketBuffer buffer = PacketBuffer.wrap(plain);
            if (threshold >= 0) {
                int uncompressed = buffer.readVarInt();
                byte[] rest = buffer.readBytes(buffer.readableBytes());
                buffer = PacketBuffer.wrap(uncompressed == 0 ? rest : inflate(rest, uncompressed));
            }
            return new Payload(buffer.readVarInt(), buffer.readBytes(buffer.readableBytes()));
        }

        private int readVarInt() throws IOException {
            int value = 0;
            for (int seen = 0; seen < 5; seen++) {
                int current = in.read();
                if (current < 0) {
                    throw new IOException("读帧长时连接结束");
                }
                current = decrypt == null ? current : (decrypt.update(new byte[] {(byte) current})[0] & 0xFF);
                value |= (current & 0x7F) << (seen * 7);
                if ((current & 0x80) == 0) {
                    return value;
                }
            }
            throw new IOException("帧长 VarInt 超 5 字节");
        }
    }

    /** 本次测试要用的几条号，按 774 的表摆；MSC 查不到号就不发。 */
    private static PacketTables tables() {
        PacketTables tables = new PacketTables();
        tables.put("login", "CLIENTBOUND", CB_DISCONNECT, "minecraft:login_disconnect");
        tables.put("login", "CLIENTBOUND", CB_HELLO, "minecraft:hello");
        tables.put("login", "CLIENTBOUND", CB_LOGIN_FINISHED, "minecraft:login_finished");
        tables.put("login", "CLIENTBOUND", CB_COMPRESSION, "minecraft:login_compression");
        tables.put("login", "CLIENTBOUND", CB_COOKIE_REQUEST, "minecraft:cookie_request");
        tables.put("login", "SERVERBOUND", SB_HELLO, "minecraft:hello");
        tables.put("login", "SERVERBOUND", SB_KEY, "minecraft:key");
        tables.put("login", "SERVERBOUND", SB_COOKIE_RESPONSE, "minecraft:cookie_response");
        tables.put("login", "SERVERBOUND", SB_LOGIN_ACK, "minecraft:login_acknowledged");
        tables.put("configuration", "CLIENTBOUND", CB_CONFIGURATION_COOKIE_REQUEST, "minecraft:cookie_request");
        tables.put("configuration", "CLIENTBOUND", CB_FINISH_CONFIGURATION, "minecraft:finish_configuration");
        tables.put("configuration", "SERVERBOUND", SB_CLIENT_INFORMATION, "minecraft:client_information");
        tables.put("configuration", "SERVERBOUND", SB_CONFIGURATION_COOKIE_RESPONSE, "minecraft:cookie_response");
        tables.put("configuration", "SERVERBOUND", SB_FINISH_CONFIGURATION, "minecraft:finish_configuration");
        tables.put("game", "SERVERBOUND", SB_CHAT, "minecraft:chat");
        tables.put("game", "SERVERBOUND", SB_CHAT_SESSION_UPDATE, "minecraft:chat_session_update");
        return tables;
    }

    // ------------------------------------------------------------------ 杂项

    private static HttpServer startFakeSessionServer(AtomicReference<String> joinBody) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sessionserver/session/minecraft/join", exchange -> {
            joinBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        return generator.generateKeyPair();
    }

    /** 档案钥匙是 RSA-2048（{@code Crypt.SIGNING_ALGORITHM} = SHA256withRSA），握手那把 1024 位的不通用。 */
    private static KeyPair profileKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** 顶一下 Mojang 的 services 私钥：章盖在 {@code uuid16 + 到期毫秒 + 公钥 DER} 上，出来正好 256 字节。 */
    private static byte[] servicesKeySignature(KeyPair pair, UUID player, long expiryMillis, byte[] publicDer)
            throws Exception {
        Signature signer = Signature.getInstance(ProfileKey.SIGNING_ALGORITHM);
        signer.initSign(pair.getPrivate());
        signer.update(ProfileKey.mojangPayload(player, expiryMillis, publicDer));
        return signer.sign();
    }

    private static byte[] rsa(KeyPair keyPair, int mode, byte[] data) throws Exception {
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(mode, mode == Cipher.ENCRYPT_MODE ? keyPair.getPublic() : keyPair.getPrivate());
        return cipher.doFinal(data);
    }

    private static Cipher cipher(byte[] secret, int mode) throws Exception {
        SecretKey key = new SecretKeySpec(secret, "AES");
        Cipher cipher = Cipher.getInstance("AES/CFB8/NoPadding");
        cipher.init(mode, key, new IvParameterSpec(secret));
        return cipher;
    }

    private static void writeVarInt(OutputStream out, int value) throws IOException {
        for (int seen = 0; seen < 5; seen++) {
            int chunk = value & 0x7F;
            value >>>= 7;
            if (value == 0) {
                out.write(chunk);
                return;
            }
            out.write(chunk | 0x80);
        }
        throw new IOException("VarInt 超 5 字节");
    }

    private static int sizeOfVarInt(int value) {
        PacketBuffer probe = new PacketBuffer(8);
        probe.writeVarInt(value);
        return probe.toArray().length;
    }

    private static byte[] deflate(byte[] raw) {
        Deflater deflater = new Deflater();
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream sink = new ByteArrayOutputStream(raw.length);
            byte[] window = new byte[4096];
            while (!deflater.finished()) {
                sink.write(window, 0, deflater.deflate(window));
            }
            return sink.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] inflate(byte[] compressed, int expected) throws IOException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed);
            byte[] restored = new byte[expected];
            int filled = 0;
            while (filled < expected) {
                int produced = inflater.inflate(restored, filled, expected - filled);
                if (produced == 0) {
                    throw new IOException("zlib 数据不够：解出 " + filled + "，包说该有 " + expected);
                }
                filled += produced;
            }
            return restored;
        } catch (java.util.zip.DataFormatException broken) {
            throw new IOException("zlib 数据坏了：" + broken.getMessage(), broken);
        } finally {
            inflater.end();
        }
    }
}
