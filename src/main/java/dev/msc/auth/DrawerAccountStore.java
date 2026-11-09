package dev.msc.auth;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** MSC Drawer 账号会话：账号与 token 由 Drawer API 签发，客户端只负责保存会话。 */
public final class DrawerAccountStore {
    public record Account(String username, String displayName, String uuid, String email,
                          String msaUuid) {
    }

    private static Account current;
    private static String token;

    public static Account current() {
        if (current == null) {
            load();
        }
        return current;
    }

    public static String token() {
        if (current == null) {
            load();
        }
        return token == null ? "" : token;
    }

    public static String register(String username, String password, String email) {
        DrawerApiClient.Result result = DrawerApiClient.register(username, password, email);
        if (!result.ok()) {
            return result.error();
        }
        accept(result);
        return "";
    }

    public static String login(String username, String password) {
        DrawerApiClient.Result result = DrawerApiClient.login(username, password);
        if (!result.ok()) {
            return result.error();
        }
        accept(result);
        return "";
    }

    public static String loginMicrosoft(String accessToken, String username) {
        DrawerApiClient.Result result = DrawerApiClient.registerMsa(accessToken, username);
        if (!result.ok()) {
            return result.error();
        }
        accept(result);
        return "";
    }

    private static void accept(DrawerApiClient.Result result) {
        current = result.account();
        token = result.token();
        save();
    }

    public static String equipSkin(byte[] png, boolean slim) {
        if (current() == null || token == null || token.isBlank()) {
            return "请先登录 MSC Drawer 账号";
        }
        DrawerApiClient.Result result = DrawerApiClient.uploadSkin(token, png, slim);
        return result.ok() ? "" : result.error();
    }

    public static void refresh() {
        if (current() == null || token == null || token.isBlank()) {
            return;
        }
        DrawerApiClient.Result result = DrawerApiClient.refresh(token);
        if (result.ok() && result.token() != null && !result.token().isBlank()) {
            token = result.token();
            if (result.account() != null) {
                current = result.account();
            }
            save();
        }
    }

    public static String equipCape(byte[] png) {
        if (current() == null || token == null || token.isBlank()) {
            return "请先登录 MSC Drawer 账号";
        }
        DrawerApiClient.Result result = DrawerApiClient.uploadCape(token, png);
        if (!result.ok()) {
            return result.error();
        }
        SkinFetcher.setCape(png);
        return "";
    }

    public static void logout() {
        current = null;
        token = null;
        try {
            Files.deleteIfExists(file());
        } catch (Exception ignored) {
            // 本进程已注销
        }
    }

    private static void load() {
        try {
            Path file = file();
            if (!Files.isRegularFile(file)) {
                return;
            }
            Properties p = new Properties();
            try (var in = Files.newInputStream(file)) {
                p.load(in);
            }
            if (!Boolean.parseBoolean(p.getProperty("loggedIn", "false"))) {
                return;
            }
            token = p.getProperty("token", "");
            if (token.isBlank()) {
                return;
            }
            current = new Account(p.getProperty("username", ""),
                    p.getProperty("displayName", p.getProperty("username", "")),
                    p.getProperty("uuid", ""), p.getProperty("email", ""),
                    p.getProperty("msaUuid", ""));
        } catch (Exception ignored) {
            current = null;
            token = null;
        }
    }

    private static void save() {
        try {
            Path file = file();
            Files.createDirectories(file.getParent());
            Properties p = new Properties();
            p.setProperty("loggedIn", "true");
            p.setProperty("token", token == null ? "" : token);
            p.setProperty("username", current.username());
            p.setProperty("displayName", current.displayName());
            p.setProperty("uuid", current.uuid());
            p.setProperty("email", current.email());
            p.setProperty("msaUuid", current.msaUuid());
            try (var out = Files.newOutputStream(file)) {
                p.store(out, "MSC Drawer session");
            }
        } catch (Exception ignored) {
            // 会话保存失败只影响下次启动
        }
    }

    private static Path file() {
        return Path.of(System.getProperty("msc.home",
                System.getProperty("user.home") + "/.msc"), "drawer", "session.properties");
    }
}
