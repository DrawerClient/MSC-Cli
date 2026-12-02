package dev.msc.protocol.chat;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 聊天签名链的字节：签的到底是哪一串、签出来多长、链怎么往前走。
 *
 * 载荷的 hex 是**独立算出来的第二份**（用 node 按同一套字段各自转大端十六进制拼出来，
 * 见 README「正版协议」一节），不是拿 {@link ChatSigner} 的输出反过来当预期——
 * 那样只证明代码和自己一致，不证明和服务端一致。
 */
class ChatSignerTest {
    private static final UUID PLAYER = UUID.fromString("8a564f88-1234-5678-9abc-def012345678");
    private static final UUID SESSION = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

    /**
     * 定长前缀 60 字节 + 正文 10 字节 + 已阅清单一枚 4 字节 = 74 字节。
     * 逐段：{@code 00000001} | sender16 | session16 | index4 | salt8 | 秒8 | 正文长4 | 正文 | 清单条数4。
     */
    @Test
    void chatPayloadIsTheMeasuredLayout() {
        byte[] payload = ChatSigner.chatPayload(PLAYER, SESSION, 7, 0x1122334455667788L, 1_700_000_000L,
                "你好 MSC", List.of());
        assertEquals("00000001"
                + "8a564f88123456789abcdef012345678"
                + "00112233445566778899aabbccddeeff"
                + "00000007"
                + "1122334455667788"
                + "000000006553f100"
                + "0000000a"
                + toHex("你好 MSC".getBytes(StandardCharsets.UTF_8))
                + "00000000", toHex(payload));
        assertEquals(74, payload.length);
    }

    /** 摘要里的时间戳是**秒**（{@code SignedMessageBody.updateSignature} 用 {@code getEpochSecond}）。 */
    @Test
    void payloadUsesSecondsWhileThePacketUsesMillis() {
        byte[] payload = ChatSigner.chatPayload(PLAYER, SESSION, 0, 1L, 1_700_000_000L, "hi", List.of());
        // 秒那 8 字节从第 48 字节起（4 常量 + 16 sender + 16 session + 4 序号 + 8 salt）
        assertEquals("000000006553f100", toHex(payload).substring(96, 112));
        assertFalse(toHex(payload).contains("0000018c"), "写成毫秒就会带出这串（1_700_000_000_000 的大端十六进制）");
    }

    /** 已阅清单在摘要里：条数 4 字节 + 每条 256 字节。多一条，签的字节就全变了。 */
    @Test
    void lastSeenListJoinsTheDigest() {
        byte[] one = new byte[256];
        Arrays.fill(one, (byte) 0x5a);
        byte[] payload = ChatSigner.chatPayload(PLAYER, SESSION, 0, 1L, 2L, "hi", List.of(one));
        assertTrue(toHex(payload).endsWith("00000001" + "5a".repeat(256)));
        byte[] empty = ChatSigner.chatPayload(PLAYER, SESSION, 0, 1L, 2L, "hi", List.of());
        assertEquals(256, payload.length - empty.length, "条数那一格本来就在（0→1 不增长度），多的只有签名本身");
    }

    /**
     * 签出来的必须是 256 字节，而且用公钥按**同一串字节**能验过——
     * 这一步等价于服务端 {@code SignedMessageChain$Decoder} 做的事（重建载荷 → 验 RSA）。
     */
    @Test
    void signatureVerifiesAgainstTheSamePayload() throws Exception {
        KeyPair pair = rsa2048();
        ProfileKey key = profileKey(pair);
        ChatSigner signer = new ChatSigner(PLAYER, key);
        Instant stamp = Instant.ofEpochSecond(1_700_000_000L, 123_000_000);
        byte[] signature = signer.signChat("第一句", stamp, 0x0badf00dL);

        assertEquals(256, signature.length);
        byte[] expected = ChatSigner.chatPayload(PLAYER, key.sessionId(), 0, 0x0badf00dL,
                stamp.getEpochSecond(), "第一句", List.of());
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(pair.getPublic());
        verifier.update(expected);
        assertTrue(verifier.verify(signature), "服务端按同一串字节验不过，就是被拒的那一句 invalid_signature");
    }

    /** 链往前走：第 n 条用序号 n-1，三条三样签名（{@code SignedMessageLink.advance}）。 */
    @Test
    void chainIndexAdvancesPerMessage() throws Exception {
        KeyPair pair = rsa2048();
        ChatSigner signer = new ChatSigner(PLAYER, profileKey(pair));
        assertEquals(0, signer.nextIndex());
        byte[] first = signer.signChat("一", Instant.ofEpochSecond(1_700_000_000L), 1L);
        byte[] second = signer.signChat("二", Instant.ofEpochSecond(1_700_000_001L), 2L);
        byte[] third = signer.signChat("三", Instant.ofEpochSecond(1_700_000_002L), 3L);
        assertEquals(3, signer.nextIndex());
        assertFalse(Arrays.equals(first, second));
        assertFalse(Arrays.equals(second, third));
        // 序号是摘要的一部分：同一句话换一位序号，服务端就得按另一条链来验
        byte[] sameAtZero = ChatSigner.chatPayload(PLAYER, signer.sessionId(), 0, 1L, 1_700_000_000L, "一",
                List.of());
        byte[] sameAtOne = ChatSigner.chatPayload(PLAYER, signer.sessionId(), 1, 1L, 1_700_000_000L, "一",
                List.of());
        assertFalse(Arrays.equals(sameAtZero, sameAtOne));
    }

    /** {@code SignedMessageChain.lastTimeStamp}：时间戳不许往回走，回退的会被服务端当 out_of_order。 */
    @Test
    void timestampsNeverGoBackwards() throws Exception {
        KeyPair pair = rsa2048();
        ChatSigner signer = new ChatSigner(PLAYER, profileKey(pair));
        Instant late = Instant.ofEpochSecond(1_800_000_000L);
        signer.signChat("晚的", late, 1L);
        signer.signChat("早的", Instant.ofEpochSecond(1_000_000_000L), 2L);
        assertEquals(late, signer.lastTimeStamp(), "第二句被拿不到更早的时间，只能用上一句的");
    }

    /** 会话号是钥匙自带的那一枚，不是玩家 UUID：原版 {@code LocalChatSession.create} 用 randomUUID。 */
    @Test
    void sessionIsNotThePlayerUuid() throws Exception {
        KeyPair pair = rsa2048();
        ProfileKey key = profileKey(pair);
        ChatSigner signer = new ChatSigner(PLAYER, key);
        assertEquals(key.sessionId(), signer.sessionId());
        assertEquals(PLAYER, signer.player());
        assertFalse(key.sessionId().equals(PLAYER));
    }

    /** 钥匙长度不对就取不出来：服务端按 SHA256withRSA 读定长 256 字节，1024 位的钥匙公告了也白搭。 */
    @Test
    void rejectsAShortRsaKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        KeyPair small = generator.generateKeyPair();
        String publicPem = java.util.Base64.getEncoder().encodeToString(small.getPublic().getEncoded());
        String privatePem = java.util.Base64.getEncoder().encodeToString(small.getPrivate().getEncoded());
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> ProfileKey.fromPem(SESSION, privatePem, publicPem, "AA".repeat(256),
                        1L, 1L));
        assertTrue(failure.getMessage().contains("RSA-1024"), failure.getMessage());
    }

    /**
     * 签章不是 256 字节就直接拒绝，别把「肯定验不过的公告」发上线。
     *
     * 这条不是假想：本机那套 authlib-injector 1.2.7 的 {@code ProfileKeyFilter} 回的就是
     * {@code publicKeySignature = "AA=="}（1 字节的 dummy，{@code javap} 现量），
     * 而 {@code YggdrasilKeyTransformUnit} 又给服务端换上了一把 injector 自己的 services 公钥——
     * 那枚 1 字节的章按任何公钥都验不出 RSA-2048 签名。递上去的下场是
     * {@code multiplayer.disconnect.invalid_public_key_signature} 一句踢线，
     * 比不递（只是聊天退回无签名）更糟。
     */
    @Test
    void rejectsAWrongLengthKeySignature() throws Exception {
        KeyPair pair = rsa2048();
        String publicPem = java.util.Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String privatePem = java.util.Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> ProfileKey.fromPem(SESSION, privatePem, publicPem, "AA", 1L, 1L));
        assertTrue(failure.getMessage().contains("256"), failure.getMessage());
    }

    /** PEM 带不带 {@code -----} 头尾、base64 里有没有换行，都吃进去解成同一条 DER。 */
    @Test
    void acceptsPemAndBareBase64Alike() throws Exception {
        KeyPair pair = rsa2048();
        byte[] der = pair.getPublic().getEncoded();
        String bare = java.util.Base64.getEncoder().encodeToString(der);
        String wrapped = "-----BEGIN RSA PUBLIC KEY-----\n"
                + bare.replaceAll("(.{54})", "$1\n")
                + "\n-----END RSA PUBLIC KEY-----";
        String privateBare = java.util.Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        String signature = java.util.Base64.getEncoder().encodeToString(new byte[256]);

        ProfileKey plain = ProfileKey.fromPem(SESSION, privateBare, bare, signature, 9L, 8L);
        ProfileKey pem = ProfileKey.fromPem(SESSION, privateBare, wrapped, signature, 9L, 8L);
        assertEquals(plain.fingerprint(), pem.fingerprint());
        assertEquals(der.length, pem.publicKeyDer().length);
    }

    /** Mojang 签章盖的那一串：24 字节头（uuid16 + 到期毫秒8）再跟公钥 DER。 */
    @Test
    void mojangPayloadCoversuuiddExpiryAndKey() {
        byte[] der = {1, 2, 3, 4, 5};
        byte[] payload = ProfileKey.mojangPayload(PLAYER, 1_700_000_999_000L, der);
        assertEquals(24 + der.length, payload.length);
        assertEquals("8a564f88123456789abcdef012345678"
                + String.format("%016x", 1_700_000_999_000L)
                + "0102030405", toHex(payload));
    }

    /** 读数那行不能把私钥说出去：公钥只以指纹出现，私钥连长度都不提。 */
    @Test
    void describeLeaksNothingPrivate() throws Exception {
        ProfileKey key = profileKey(rsa2048());
        String line = key.describe();
        assertFalse(line.contains("MI"), line);
        assertTrue(line.contains("RSA-2048/SHA256withRSA"), line);
        assertTrue(line.contains("指纹"), line);
        assertEquals(8, key.fingerprint().length());
    }

    private static ProfileKey profileKey(KeyPair pair) throws Exception {
        String privatePem = java.util.Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
        String publicPem = java.util.Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        String signature = java.util.Base64.getEncoder().encodeToString(new byte[256]);
        return ProfileKey.fromPem(SESSION, privatePem, publicPem, signature,
                System.currentTimeMillis() + 600_000L, System.currentTimeMillis() + 300_000L);
    }

    private static KeyPair rsa2048() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String toHex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte value : bytes) {
            text.append(String.format("%02x", value & 0xFF));
        }
        return text.toString();
    }
}
