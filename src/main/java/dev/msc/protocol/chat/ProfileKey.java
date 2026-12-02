package dev.msc.protocol.chat;

import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.UUID;

/**
 * 一把档案钥匙（profile key）：本次会话用来签聊天的 RSA 私钥，以及要公告给服务端的公钥 + Mojang 的签章。
 *
 * 形状照 {@code ProfilePublicKey$Data}（javap，1.21.11）：{@code Instant expiresAt} +
 * {@code PublicKey key}（X.509 DER，读侧上限 512 字节）+ {@code byte[] keySignature}（读侧上限 4096）。
 * 服务端会用 Mojang 的 services 公钥验那枚签章，验的就是
 * {@link #mojangPayload(UUID, long, byte[])} 这一串 —— 这里把它算出来只为**自检**（能算出来说明
 * 三样东西齐全），真正的验签是服务端的事，MSC 不冒充。
 *
 * 本类不联网、不读设置：钥匙是 {@code dev.msc.auth.ProfileKeyClient} 从
 * {@code POST /player/certificates} 取回来的，取回后装进这里；单测直接喂一把自造的钥匙核对线上字节。
 * 私钥只在签名那一刻用，**任何 {@code describe()} 与日志都不含它**，公钥也只报指纹。
 */
public final class ProfileKey {
    /** {@code Crypt.SIGNING_ALGORITHM}（javap：{@code = "SHA256withRSA"}）。 */
    public static final String SIGNING_ALGORITHM = "SHA256withRSA";
    /** {@code Crypt.SIGNATURE_BYTES}（javap：{@code = 256}）—— RSA-2048 的签名长度。 */
    public static final int SIGNATURE_BYTES = 256;
    /** {@code FriendlyByteBuf.readPublicKey} 里 {@code readByteArray(512)} 的那个上限。 */
    public static final int MAX_PUBLIC_KEY_BYTES = 512;
    /** {@code ProfilePublicKey$Data} 构造里 {@code readByteArray(4096)} 的那个上限。 */
    public static final int MAX_KEY_SIGNATURE_BYTES = 4096;

    private final UUID sessionId;
    private final java.security.PrivateKey privateKey;
    private final byte[] publicKeyDer;
    private final byte[] keySignature;
    private final long expiryMillis;
    private final long refreshAfterMillis;

    public ProfileKey(UUID sessionId, java.security.PrivateKey privateKey, byte[] publicKeyDer,
                      byte[] keySignature, long expiryMillis, long refreshAfterMillis) {
        if (privateKey == null) {
            throw new IllegalArgumentException("没有私钥，签不了聊天");
        }
        if (publicKeyDer.length > MAX_PUBLIC_KEY_BYTES) {
            throw new IllegalArgumentException("公钥 " + publicKeyDer.length + " 字节，超过服务端读的 "
                    + MAX_PUBLIC_KEY_BYTES + " 上限");
        }
        if (keySignature.length > MAX_KEY_SIGNATURE_BYTES) {
            throw new IllegalArgumentException("钥匙签章 " + keySignature.length + " 字节，超过服务端读的 "
                    + MAX_KEY_SIGNATURE_BYTES + " 上限");
        }
        this.sessionId = sessionId;
        this.privateKey = privateKey;
        this.publicKeyDer = publicKeyDer.clone();
        this.keySignature = keySignature.clone();
        this.expiryMillis = expiryMillis;
        this.refreshAfterMillis = refreshAfterMillis;
    }

    /** Mojang 的签章盖在哪一串上：{@code uuid16 + 到期毫秒8 + 公钥 DER}（大端）。 */
    public static byte[] mojangPayload(UUID player, long expiryMillis, byte[] publicKeyDer) {
        byte[] out = new byte[24 + publicKeyDer.length];
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(out)
                .order(java.nio.ByteOrder.BIG_ENDIAN);
        buffer.putLong(player.getMostSignificantBits());
        buffer.putLong(player.getLeastSignificantBits());
        buffer.putLong(expiryMillis);
        buffer.put(publicKeyDer);
        return out;
    }

    /**
     * 从接口回话里那三段文本拼一把钥匙。
     *
     * 私钥 PKCS#8、公钥 X.509（{@code Crypt.byteToPrivateKey} 用 {@code PKCS8EncodedKeySpec}、
     * {@code byteToPublicKey} 用 {@code X509EncodedKeySpec}，算法都是 RSA），
     * 两边都可能是「带 PEM 头尾的 base64」也可能是一整行裸 base64 —— 这里先把非 base64 字符剔掉再解，
     * 两种写法都能吃。签章是裸 base64。
     */
    public static ProfileKey fromPem(UUID sessionId, String privateKeyPem, String publicKeyPem,
                                     String keySignatureBase64, long expiryMillis, long refreshAfterMillis)
            throws Exception {
        java.security.KeyFactory factory = java.security.KeyFactory.getInstance("RSA");
        java.security.PrivateKey privateKey = factory.generatePrivate(
                new java.security.spec.PKCS8EncodedKeySpec(der(privateKeyPem)));
        byte[] publicDer = der(publicKeyPem);
        RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                new java.security.spec.X509EncodedKeySpec(publicDer));
        int bits = publicKey.getModulus().bitLength();
        if (bits != 2048) {
            throw new IllegalArgumentException("公钥是 RSA-" + bits + "，服务端按 SHA256withRSA 验 256 字节签名；"
                    + "非 2048 位的钥匙 MSC 不公告");
        }
        byte[] signature = java.util.Base64.getMimeDecoder().decode(strip(keySignatureBase64));
        if (signature.length != SIGNATURE_BYTES) {
            throw new IllegalArgumentException("Mojang 的钥匙签章 " + signature.length + " 字节，"
                    + "SHA256withRSA 该是 " + SIGNATURE_BYTES + " 字节");
        }
        return new ProfileKey(sessionId, privateKey, publicDer, signature, expiryMillis, refreshAfterMillis);
    }

    /**
     * 吃掉 PEM：整行以 {@code -} 开头的是头尾标记（{@code -----BEGIN RSA PUBLIC KEY-----}），
     * 连它带行内空白一起丢；剩下的行拼成一整串裸 base64。
     * 只按字符剔 {@code -} 会把 {@code BEGIN}/{@code END} 这几个词留在 base64 里，解出来必是坏 DER。
     */
    private static String strip(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder kept = new StringBuilder(text.length());
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("-")) {
                continue;
            }
            kept.append(trimmed.replaceAll("\\s", ""));
        }
        return kept.toString();
    }

    private static byte[] der(String text) {
        String body = strip(text);
        if (body.isEmpty()) {
            throw new IllegalArgumentException("钥匙正文是空的");
        }
        try {
            return Base64.getMimeDecoder().decode(body);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException("钥匙正文不是 base64（长度 " + body.length() + "）："
                    + malformed.getMessage());
        }
    }

    public UUID sessionId() {
        return sessionId;
    }

    public java.security.PrivateKey privateKey() {
        return privateKey;
    }

    public byte[] publicKeyDer() {
        return publicKeyDer.clone();
    }

    public byte[] keySignature() {
        return keySignature.clone();
    }

    public long expiryMillis() {
        return expiryMillis;
    }

    /** {@code ProfileKeyPair.dueRefresh()} 的那个数：到点前就该重新取一把（服务端按 8 小时宽限期容忍旧钥匙）。 */
    public boolean dueRefresh() {
        return System.currentTimeMillis() >= refreshAfterMillis;
    }

    public boolean expired() {
        return System.currentTimeMillis() >= expiryMillis;
    }

    /** 公钥指纹：SHA-256(DER) 前 8 位十六进制。界面上认钥匙靠它，不靠公钥正文。 */
    public String fingerprint() {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(publicKeyDer);
            StringBuilder text = new StringBuilder();
            for (int index = 0; index < 4; index++) {
                text.append(String.format("%02x", digest[index]));
            }
            return text.toString();
        } catch (java.security.NoSuchAlgorithmException absent) {
            return "指纹不可用";
        }
    }

    /** 一行读数：只报算法、指纹、签章长度与到期，私钥与公钥正文都不出现。 */
    public String describe() {
        return "RSA-2048/" + SIGNING_ALGORITHM + " 指纹 " + fingerprint()
                + " 签章 " + keySignature.length + " 字节 会话 " + sessionId
                + " 到期 " + java.time.Instant.ofEpochMilli(expiryMillis)
                + (expired() ? "（已过期）" : "");
    }
}
