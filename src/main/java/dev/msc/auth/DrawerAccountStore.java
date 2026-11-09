package dev.msc.auth;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Properties;
import java.util.UUID;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * MSC Drawer 账号的本地前端存储。服务端接入前先把注册/登录界面跑通；
 * 正式版把这里的 register/login 换成 Drawer API 调用即可。
 */
public final class DrawerAccountStore {
    public record Account(String username, String displayName, String uuid, String email,
                          String msaUuid) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static Account current;

    public static Account current() {
        if (current == null) {
            current = load();
        }
        return current;
    }

    public static String register(String username, String password, String email) {
        String name = username == null ? "" : username.trim();
        if (!name.matches("[A-Za-z0-9_]{3,16}")) {
            return "用户名需为 3–16 位字母、数字或下划线";
        }
        if (password == null || password.length() < 8) {
            return "密码至少 8 位";
        }
        if (current() != null) {
            return "已有已登录的 Drawer 账号，请先注销";
        }
        String uuid = UUID.nameUUIDFromBytes(("MSCDrawer:" + name)
                .getBytes(StandardCharsets.UTF_8)).toString();
        current = new Account(name, name, uuid, email == null ? "" : email.trim(), "");
        save(name, password, current);
        return "";
    }

    public static String login(String username, String password) {
        Account saved = load();
        if (saved == null || !saved.username().equalsIgnoreCase(username == null ? "" : username.trim())) {
            return "账号不存在或密码错误";
        }
        if (!verify(password, saved.username())) {
            return "账号不存在或密码错误";
        }
        current = saved;
        return "";
    }

    public static void loginMicrosoft(String name, String msaUuid) {
        String username = name == null || name.isBlank() ? "Player" : name;
        String uuid = UUID.nameUUIDFromBytes(("MSCDrawer:" + username)
                .getBytes(StandardCharsets.UTF_8)).toString();
        current = new Account(username, username, uuid, "", msaUuid == null ? "" : msaUuid);
        save(null, null, current);
    }

    public static void logout() {
        current = null;
        try {
            Path file = file();
            if (Files.isRegularFile(file)) {
                Properties p = new Properties();
                try (var in = Files.newInputStream(file)) {
                    p.load(in);
                }
                p.setProperty("loggedIn", "false");
                try (var out = Files.newOutputStream(file)) {
                    p.store(out, "MSC Drawer local account (UI scaffold)");
                }
            }
        } catch (Exception ignored) {
            // 注销仍在本进程生效
        }
    }

    private static Account load() {
        try {
            Path file = file();
            if (!Files.isRegularFile(file)) {
                return null;
            }
            Properties p = new Properties();
            try (var in = Files.newInputStream(file)) {
                p.load(in);
            }
            if (!Boolean.parseBoolean(p.getProperty("loggedIn", "false"))) {
                return null;
            }
            return new Account(p.getProperty("username", ""),
                    p.getProperty("displayName", p.getProperty("username", "")),
                    p.getProperty("uuid", ""), p.getProperty("email", ""),
                    p.getProperty("msaUuid", ""));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void save(String username, String password, Account account) {
        try {
            Path file = file();
            Files.createDirectories(file.getParent());
            Properties p = new Properties();
            p.setProperty("loggedIn", "true");
            p.setProperty("username", account.username());
            p.setProperty("displayName", account.displayName());
            p.setProperty("uuid", account.uuid());
            p.setProperty("email", account.email());
            p.setProperty("msaUuid", account.msaUuid());
            if (username != null && password != null) {
                byte[] salt = new byte[16];
                RANDOM.nextBytes(salt);
                p.setProperty("salt", Base64.getEncoder().encodeToString(salt));
                p.setProperty("hash", hash(password, salt));
            }
            try (var out = Files.newOutputStream(file)) {
                p.store(out, "MSC Drawer local account (UI scaffold)");
            }
        } catch (Exception ignored) {
            // 本地草稿写入失败不阻断界面
        }
    }

    private static boolean verify(String password, String username) {
        try {
            Properties p = new Properties();
            try (var in = Files.newInputStream(file())) {
                p.load(in);
            }
            byte[] salt = Base64.getDecoder().decode(p.getProperty("salt", ""));
            return hash(password, salt).equals(p.getProperty("hash", ""));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String hash(String password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 65536, 256);
        return Base64.getEncoder().encodeToString(
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(spec).getEncoded());
    }

    private static Path file() {
        return Path.of(System.getProperty("msc.home",
                System.getProperty("user.home") + "/.msc"), "drawer", "account.properties");
    }
}
