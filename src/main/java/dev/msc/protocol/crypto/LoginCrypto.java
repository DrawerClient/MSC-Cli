package dev.msc.protocol.crypto;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;

/**
 * 登录加密握手要用的那几样原语，全部照 {@code net.minecraft.util.Crypt} 的实测常数摆：
 * AES 128 位、RSA 走 JCE 默认的 {@code RSA/ECB/PKCS1Padding}、流加密是
 * {@code AES/CFB8/NoPadding} 且 **key 与 IV 都是同一个共享密钥**（1.21.11 jar 里 javap 读到的串）。
 *
 * 单摆成静态方法、不碰 socket，只为两件事：
 * <ul>
 *   <li>握手那一步的错要分得清 —— 公钥解不出、RSA 装不下、AES 上不了，各自是各自的原话，
 *       混在连接流程里就只剩一句「失败了」；</li>
 *   <li>这几条能在单测里喂现成字节核对，不必先有一台真会回加密请求的服务端。</li>
 * </ul>
 *
 * CFB8 自同步、逐字节、不改变长度，所以帧长 varint 与帧体能整段一起过加密器 ——
 * 原版也是把整条流（含帧长）交给加密器的，这一点在
 * {@link dev.msc.protocol.packet.PacketChannel} 里成立。
 */
public final class LoginCrypto {
    /** 共享密钥位数：服务端 {@code Crypt.generateSecretKey()} 用的是同一句。 */
    private static final int SECRET_BITS = 128;
    private static final String SYMMETRIC = "AES";
    private static final String SYMMETRIC_TRANSFORM = "AES/CFB8/NoPadding";
    private static final String ASYMMETRIC_TRANSFORM = "RSA/ECB/PKCS1Padding";
    private static final SecureRandom RANDOM = new SecureRandom();

    private LoginCrypto() {
    }

    /** 一记 16 字节的共享密钥，同时当 AES key 和 IV 用。 */
    public static byte[] randomSecret() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance(SYMMETRIC);
            generator.init(SECRET_BITS, RANDOM);
            return generator.generateKey().getEncoded();
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("本机没有 AES 密钥生成器：" + missing.getMessage(), missing);
        }
    }

    /**
     * 把 {@code hello} 里那段 DER（X.509 SubjectPublicKeyInfo）解成 RSA 公钥。
     *
     * @throws IOException 不是能读的 RSA 公钥 —— 服务端给的东西坏了，这句话说得出口
     */
    public static PublicKey publicKey(byte[] der) throws IOException {
        try {
            PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
            if (!(key instanceof RSAPublicKey)) {
                throw new IOException("服务端给的公钥不是 RSA（" + key.getAlgorithm()
                        + "/" + key.getFormat() + "），不拿来加密");
            }
            return key;
        } catch (GeneralSecurityException unreadable) {
            throw new IOException("服务端公钥解不出：" + unreadable.getClass().getSimpleName()
                    + ": " + unreadable.getMessage(), unreadable);
        }
    }

    /** 公钥模数位数；界面那一行要说「RSA 1024 位」，拿它比从字符串里猜靠谱。 */
    public static int keyBits(PublicKey key) {
        return key instanceof RSAPublicKey rsa ? rsa.getModulus().bitLength() : 0;
    }

    /**
     * RSA 加填一段字节。明文超过模数能装的长度（1024 位 = 117 字节）会抛 ——
     * 共享密钥只有 16 字节，真撞上限就是服务端给的钥匙太小，不是 MSC 摆错了。
     */
    public static byte[] rsaEncrypt(PublicKey key, byte[] plain) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance(ASYMMETRIC_TRANSFORM);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            return cipher.doFinal(plain);
        } catch (GeneralSecurityException failure) {
            throw new IOException("RSA 加密失败：" + failure.getClass().getSimpleName()
                    + ": " + failure.getMessage(), failure);
        }
    }

    /** 装到通道上的发送加密器（明文 -&gt; 密文）；与 {@link #decryptor} 是两条独立状态，不能合用一把。 */
    public static Cipher encryptor(byte[] secret) throws IOException {
        return cipher(Cipher.ENCRYPT_MODE, secret);
    }

    /** 装到通道上的接收解密器（密文 -&gt; 明文）。 */
    public static Cipher decryptor(byte[] secret) throws IOException {
        return cipher(Cipher.DECRYPT_MODE, secret);
    }

    /** 那把密钥的 hex，只为把「装上的是哪一把」打在日志里核对；短，且只在内存里活着。 */
    public static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        for (byte value : bytes) {
            text.append(String.format("%02x", value));
        }
        return text.toString();
    }

    /** 服务端公布的这段 DER 的 SHA-1 指纹，界面与日志拿它认脸（同一台两次连接应当一致）。 */
    public static String fingerprint(byte[] der) {
        try {
            return hex(MessageDigest.getInstance("SHA-1").digest(der));
        } catch (NoSuchAlgorithmException missing) {
            return "本机无 SHA-1";
        }
    }

    /**
     * 会话服务器那枚 {@code serverId}：SHA-1 摘要过一遍，按**有符号** BigInteger 出 hex（负数带 "-"）。
     *
     * 摆法逐条抄自 1.21.11 的 {@code net.minecraft.util.Crypt.digestData}：
     * {@code serverId 的 ISO-8859-1 字节 ++ 共享密钥 ++ 服务端公钥 DER}，
     * 服务端在 {@code handleKey} 里用同样的输入算同一个串拿去 {@code hasJoined} ——
     * 这里少算一步或符号处理不同，服务端就报「Failed to verify username!」，而且只会报那一句。
     *
     * 1.19 起 {@code serverId} 恒为空串，摘要照旧要算：它不上线（不进 {@code minecraft:key}），
     * 只进会话服务器的 join 请求。
     */
    public static String verificationHash(String serverId, byte[] secret, byte[] serverKeyDer) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            digest.update(serverId.getBytes(StandardCharsets.ISO_8859_1));
            digest.update(secret);
            digest.update(serverKeyDer);
            return new BigInteger(digest.digest()).toString(16);
        } catch (NoSuchAlgorithmException missing) {
            throw new IOException("本机没有 SHA-1，算不出会话服务器要的 serverId：" + missing.getMessage(), missing);
        }
    }

    private static Cipher cipher(int mode, byte[] secret) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance(SYMMETRIC_TRANSFORM);
            cipher.init(mode, new SecretKeySpec(secret, SYMMETRIC), new IvParameterSpec(secret));
            return cipher;
        } catch (GeneralSecurityException failure) {
            throw new IOException("AES/CFB8 装载失败：" + failure.getClass().getSimpleName()
                    + ": " + failure.getMessage(), failure);
        }
    }
}
