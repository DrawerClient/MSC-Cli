package dev.msc.protocol.crypto;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 加密原语对着**服务端自己的字节码**验，不对着 MSC 自己的注释验。
 *
 * {@code verificationHash} 那条最要紧：字段顺序拼错、把摘要按无符号 hex 出、或者补了前导零，
 * 服务端只会回一句 {@code Failed to verify username!}，看不出错在哪一步。所以只要本机下载过
 * 服务端 jar，就照它的 {@code net.minecraft.util.Crypt.digestData} 算一遍当对照 ——
 * 那是真会拿去问会话服务器的那份实现。jar 不在就明说跳过，不拿「我的代码等于我的代码」充数。
 */
class LoginCryptoTest {
    @Test
    void verificationHashMatchesTheServersOwnDigest() throws Exception {
        KeyPair keyPair = keyPair();
        byte[] secret = LoginCrypto.randomSecret();
        String serverId = "";
        String mine = LoginCrypto.verificationHash(serverId, secret, keyPair.getPublic().getEncoded());
        String theirs = serverDigestHash(serverId, secret, keyPair.getPublic());
        assumeTrue(theirs != null, "本机没下载 1.21.11 的服务端 jar，跳过与真实现对照这一条");
        assertEquals(theirs, mine, "会话服务器那枚 serverId 与服务端自己算的不是一个串");
    }

    /**
     * 摘要首字节高位为 1 时，原版出的是**带负号**的 hex（{@code new BigInteger(bytes)} 含有符号），
     * 首字节为 0 时又不补前导零 —— 这两条只照 JDK 原语现算比对，专挑符号与长度的处理。
     */
    @Test
    void verificationHashKeepsTheSignAndDropsLeadingZeros() throws Exception {
        byte[] keyDer = "一段固定的公钥 DER".getBytes(StandardCharsets.UTF_8);
        String negative = null;
        String shortHash = null;
        for (int probe = 0; probe < 200_000 && (negative == null || shortHash == null); probe++) {
            byte[] secret = counter(probe);
            String hash = LoginCrypto.verificationHash("example", secret, keyDer);
            byte[] digest = referenceDigest("example", secret, keyDer);
            assertEquals(new BigInteger(digest).toString(16), hash, "与「SHA-1 后有符号 BigInteger 出 hex」不一致");
            if ((digest[0] & 0x80) != 0) {
                negative = hash;
            }
            if (digest[0] == 0) {
                shortHash = hash;
            }
        }
        assertNotNull(negative, "二十万枚里没碰到一位高位为 1 的摘要，这条测试没跑起来");
        assertTrue(negative.startsWith("-"), "负摘要没带负号，服务端那句就是 Failed to verify username!：" + negative);
        assertNotNull(shortHash, "二十万枚里没碰到首字节为 0 的摘要，这条测试没跑起来");
        assertFalse(shortHash.startsWith("00"), "前导零被补回来了，原版不补：" + shortHash);
        assertTrue(shortHash.length() <= 40, "超过 40 位说明多补了字符：" + shortHash);
    }

    @Test
    void sharedSecretIsSixteenBytesAndFreshEveryCall() {
        byte[] first = LoginCrypto.randomSecret();
        byte[] second = LoginCrypto.randomSecret();
        assertEquals(16, first.length, "共享密钥长度不对，服务端解出来的 AES 密钥就对不上位数");
        assertFalse(Arrays.equals(first, second), "两次握手用同一把密钥，等于没有前向保密");
    }

    /**
     * 帧长 varint 是逐字节喂给加密器的（{@code PacketChannel.decryptByte}），帧体是整段喂的，
     * 这条断言两种喂法出同样的字节 —— CFB8 自同步、逐字节、不改长度，两种摆法才能混在同一条流上。
     */
    @Test
    void cfb8DoesNotCareHowTheBytesAreFed() throws Exception {
        byte[] secret = LoginCrypto.randomSecret();
        byte[] plain = new byte[300];
        new SecureRandom().nextBytes(plain);
        byte[] oneShot = LoginCrypto.encryptor(secret).doFinal(plain);

        ByteArrayOutputStream piecemeal = new ByteArrayOutputStream();
        Cipher stepper = LoginCrypto.encryptor(secret);
        for (byte value : plain) {
            piecemeal.write(stepper.update(new byte[] {value})[0]);
        }
        assertArrayEquals(oneShot, piecemeal.toByteArray(), "逐字节喂与整段喂不一致，帧长那一段就会解坏");
        assertEquals(plain.length, oneShot.length, "CFB8 不该改变长度");
        assertArrayEquals(plain, LoginCrypto.decryptor(secret).doFinal(oneShot));
    }

    @Test
    void rsaCarriesExactlyOneModulusBlockAndDecryptsBack() throws Exception {
        KeyPair keyPair = keyPair();
        byte[] secret = LoginCrypto.randomSecret();
        byte[] cipherText = LoginCrypto.rsaEncrypt(keyPair.getPublic(), secret);
        assertEquals(LoginCrypto.keyBits(keyPair.getPublic()) / 8, cipherText.length,
                "RSA 段长度不等于模数长度，服务端按 byteArray 读出来就歪了");
        Cipher decoder = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        decoder.init(Cipher.DECRYPT_MODE, keyPair.getPrivate());
        assertArrayEquals(secret, decoder.doFinal(cipherText));
    }

    @Test
    void unparsableDerSaysSoInsteadOfHandingBackAJunkKey() {
        IOException failure = assertThrows(IOException.class, () -> LoginCrypto.publicKey(new byte[] {1, 2, 3}));
        assertTrue(failure.getMessage().contains("服务端公钥解不出"), failure.getMessage());
    }

    @Test
    void fingerprintIsStablePerKeyAndHexOnly() throws Exception {
        byte[] der = keyPair().getPublic().getEncoded();
        assertEquals(LoginCrypto.fingerprint(der), LoginCrypto.fingerprint(der), "同一把钥匙两次指纹不一样");
        assertTrue(LoginCrypto.fingerprint(der).matches("[0-9a-f]{40}"), LoginCrypto.fingerprint(der));
        assertNotEquals(LoginCrypto.fingerprint(der), LoginCrypto.fingerprint(keyPair().getPublic().getEncoded()));
    }

    // ------------------------------------------------------------------ 对照真实现

    /** 用本机下载过的服务端 jar 里的 {@code Crypt.digestData} 算同一枚哈希；拿不到就返回 null。 */
    private static String serverDigestHash(String serverId, byte[] secret, PublicKey publicKey) {
        List<URL> urls = serverClasspath();
        if (urls.size() < 4) {
            return null;
        }
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), null)) {
            Class<?> crypt = Class.forName("net.minecraft.util.Crypt", true, loader);
            SecretKey key = new SecretKeySpec(secret, "AES");
            byte[] digest = (byte[]) crypt
                    .getMethod("digestData", String.class, PublicKey.class, SecretKey.class)
                    .invoke(null, serverId, publicKey, key);
            return new BigInteger(digest).toString(16);
        } catch (ReflectiveOperationException | IOException | RuntimeException failure) {
            return null;
        }
    }

    /** 服务端 jar 加它那两条依赖（{@code Crypt} 的静态初始化要碰 {@code Codec}，Codec 又要 fastutil）。 */
    private static List<URL> serverClasspath() {
        List<URL> urls = new ArrayList<>();
        add(urls, jarUnder(Path.of("server", "versions"), "paper-1.21.11"));
        add(urls, jarUnder(Path.of("server", "downloads"), "paper-1.21.11"));
        add(urls, jarUnder(Path.of("server", "libraries"), "datafixerupper-"));
        add(urls, jarUnder(Path.of("server", "libraries"), "fastutil-"));
        return urls;
    }

    private static void add(List<URL> urls, Path found) {
        if (found == null) {
            return;
        }
        try {
            urls.add(found.toUri().toURL());
        } catch (IOException unusable) {
            throw new IllegalStateException("对照用的 jar 读不出 URL：" + found, unusable);
        }
    }

    private static Path jarUnder(Path directory, String namePrefix) {
        if (!Files.isDirectory(directory)) {
            return null;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(path -> path.getFileName().toString().startsWith(namePrefix)
                            && path.getFileName().toString().endsWith(".jar"))
                    .findFirst().orElse(null);
        } catch (IOException unreadable) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 杂项

    private static byte[] referenceDigest(String serverId, byte[] secret, byte[] keyDer) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        digest.update(serverId.getBytes(StandardCharsets.ISO_8859_1));
        digest.update(secret);
        digest.update(keyDer);
        return digest.digest();
    }

    private static byte[] counter(int value) {
        byte[] secret = new byte[16];
        for (int index = 0; index < 16; index++) {
            secret[index] = (byte) ((value >>> (index % 4 * 8)) ^ (index * 31));
        }
        return secret;
    }

    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        return generator.generateKeyPair();
    }
}
