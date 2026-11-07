package dev.msc.auth;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 已登录的正版账号：name/uuid/access token 落在 &lt;msc.home&gt;/account.properties。
 *
 * 这里先落明文 —— 与 settings.properties 同一个家目录，出问题能直接打开看；
 * 但它是一个可直接连服务器的凭据，不该外传。注销会把这个文件删掉。
 */
public final class Account {
    private static final Path FILE = Path.of(System.getProperty("msc.home",
            System.getProperty("user.home") + "/.msc"), "account.properties");
    private static volatile MicrosoftAuth.Profile profile = load();

    public static MicrosoftAuth.Profile current() {
        return profile;
    }

    public static synchronized void set(MicrosoftAuth.Profile value) {
        profile = value;
        save(value);
    }

    public static synchronized void clear() {
        profile = null;
        try {
            Files.deleteIfExists(FILE);
        } catch (IOException ignored) {
            // 删不掉只是下次还能读回来；注销在内存里已经生效
        }
    }

    private static MicrosoftAuth.Profile load() {
        if (!Files.isRegularFile(FILE)) {
            return null;
        }
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException unreadable) {
            return null;
        }
        String name = properties.getProperty("name");
        String uuid = properties.getProperty("uuid");
        if (name == null || uuid == null) {
            return null;
        }
        return new MicrosoftAuth.Profile(name, uuid, properties.getProperty("accessToken"),
                properties.getProperty("refreshToken"));
    }

    private static void save(MicrosoftAuth.Profile value) {
        Properties properties = new Properties();
        properties.setProperty("name", value.name());
        properties.setProperty("uuid", value.uuid());
        if (value.accessToken() != null) {
            properties.setProperty("accessToken", value.accessToken());
        }
        if (value.refreshToken() != null) {
            properties.setProperty("refreshToken", value.refreshToken());
        }
        try {
            Files.createDirectories(FILE.getParent());
            try (Writer writer = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
                properties.store(writer, "MSC 正版账号（含 access token，勿外传）");
            }
        } catch (IOException unwritable) {
            System.err.println("[MSC] 账号保存失败: " + unwritable);
        }
    }

    private Account() {
    }
}
