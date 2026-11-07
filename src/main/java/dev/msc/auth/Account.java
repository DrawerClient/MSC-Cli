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
    private static volatile long issuedAt;
    private static volatile boolean refreshing;
    /** access token 一般一小时；提前 5 分钟刷新。 */
    private static final long REFRESH_AFTER_MS = 55L * 60L * 1000L;

    public static MicrosoftAuth.Profile current() {
        return profile;
    }

    public static synchronized void set(MicrosoftAuth.Profile value) {
        profile = value;
        issuedAt = System.currentTimeMillis();
        save(value);
    }

    public static synchronized void clear() {
        profile = null;
        issuedAt = 0;
        refreshing = false;
        try {
            Files.deleteIfExists(FILE);
        } catch (IOException ignored) {
            // 删不掉只是下次还能读回来；注销在内存里已经生效
        }
    }

    public static boolean needsRefresh() {
        return profile != null && profile.refreshToken() != null
                && !profile.refreshToken().isBlank()
                && System.currentTimeMillis() - issuedAt > REFRESH_AFTER_MS;
    }

    public static boolean refreshing() {
        return refreshing;
    }

    public static void refreshNow(java.util.function.Consumer<String> status,
                                  Runnable finished) {
        if (profile == null || profile.refreshToken() == null
                || profile.refreshToken().isBlank() || refreshing) {
            return;
        }
        String token = profile.refreshToken();
        refreshing = true;
        Thread worker = new Thread(() -> {
            try {
                MicrosoftAuth.Profile fresh = MicrosoftAuth.refresh(token, status);
                set(fresh);
                status.accept("正版登录已刷新：" + fresh.name());
            } catch (Throwable failure) {
                status.accept("刷新正版登录失败：" + failure.getMessage());
            } finally {
                refreshing = false;
                if (finished != null) {
                    finished.run();
                }
            }
        }, "MSC 正版刷新");
        worker.setDaemon(true);
        worker.start();
    }

    /** 后台刷新；网络异常只回报，不清掉本地账号，用户还能手动重试。 */
    public static void refreshIfNeeded(java.util.function.Consumer<String> status,
                                       Runnable finished) {
        if (!needsRefresh() || refreshing) {
            return;
        }
        String token = profile.refreshToken();
        refreshing = true;
        Thread worker = new Thread(() -> {
            try {
                MicrosoftAuth.Profile fresh = MicrosoftAuth.refresh(token, status);
                set(fresh);
                status.accept("正版登录已刷新：" + fresh.name());
            } catch (Throwable failure) {
                status.accept("刷新正版登录失败：" + failure.getMessage());
            } finally {
                refreshing = false;
                if (finished != null) {
                    finished.run();
                }
            }
        }, "MSC 正版刷新");
        worker.setDaemon(true);
        worker.start();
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
        issuedAt = readLong(properties.getProperty("issuedAt"));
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
        properties.setProperty("issuedAt", Long.toString(issuedAt));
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

    private static long readLong(String raw) {
        try {
            return raw == null ? 0L : Long.parseLong(raw.trim());
        } catch (NumberFormatException malformed) {
            return 0L;
        }
    }
}
