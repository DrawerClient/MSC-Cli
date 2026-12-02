package dev.msc.protocol;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 一次登录要用的身份：名字、UUID、会话凭据，以及**该问哪台会话服务器**。
 *
 * 抽成一条记录的理由是登录那一步现在有三种真话可说，之前只有一种：
 * <ul>
 *   <li>{@link #OFFLINE 离线} —— 服务端 {@code online-mode=false} 才认，UUID 由「OfflinePlayer: + 名字」的
 *       MD5 算出来，没有 token，也就永远走不进加密握手之后的那条路；</li>
 *   <li>{@link #MICROSOFT 正版} —— 微软设备码换来的 Minecraft access token，会话服务器固定是 Mojang；</li>
 *   <li>{@link #DRAWER Drawer} —— MSC 自己的账号体系，会话服务器是 {@code <drawerApiUrl>/sessionserver}，
 *       服务端那侧要靠 authlib-injector 指过去才认得它。</li>
 * </ul>
 *
 * 本类不读设置、不联网，只装数据：谁决定用哪条身份由界面与连接层去做，
 * 这样单测能直接喂一条进来核对登录流程。
 */
public record ClientSession(String kind, String name, UUID uuid, String accessToken, String sessionServerBase) {
    /** 离线身份：不加密也能连，在线服进不去。 */
    public static final String OFFLINE = "offline";
    /** 微软正版身份，会话服务器是 Mojang。 */
    public static final String MICROSOFT = "microsoft";
    /** MSC Drawer 身份，会话服务器是本机那台 Drawer API。 */
    public static final String DRAWER = "drawer";

    /** Mojang 的会话服务器；正版身份只有这一个去处。 */
    public static final String MOJANG_SESSION_SERVER = "https://sessionserver.mojang.com";

    /** 离线身份的 UUID 种子必须和 vanilla 一致，否则服务端算出来的和 MSC 算的永远对不上。 */
    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    public static ClientSession offline(String name) {
        return new ClientSession(OFFLINE, name, offlineUuid(name), "", "");
    }

    public static ClientSession microsoft(String name, UUID uuid, String accessToken) {
        return new ClientSession(MICROSOFT, name, uuid, accessToken, MOJANG_SESSION_SERVER);
    }

    /**
     * Drawer 身份。会话服务器地址是从 Drawer API 根地址拼出来的
     * （{@code DrawerServerMain} 把 Yggdrasil 挂在 {@code /sessionserver} 前缀下，与 authlib-injector 的口径一致）。
     */
    public static ClientSession drawer(String name, UUID uuid, String accessToken, String drawerApiUrl) {
        String root = drawerApiUrl == null ? "" : drawerApiUrl.trim();
        while (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        return new ClientSession(DRAWER, name, uuid, accessToken, root + "/sessionserver");
    }

    /** 有没有能拿去会话服务器验证的凭据。没有就进不了在线服，这句话要说得出口。 */
    public boolean online() {
        return accessToken != null && !accessToken.isBlank();
    }

    /** 原话一行，进日志；没凭据时说清是没凭据，不含糊成「连接失败」。 */
    public String describe() {
        if (OFFLINE.equals(kind)) {
            return "离线身份（无会话凭据）";
        }
        return ("microsoft".equals(kind) ? "正版 Microsoft" : "Drawer") + " 身份 " + name
                + " uuid=" + uuid + " 凭据=" + (online() ? "有" : "无")
                + " 会话服务器=" + sessionServerBase;
    }

    /**
     * 遥测页那一行用的短写法：只报哪一种身份 + 名字。
     * uuid 与会话服务器地址留在日志里的 {@link #describe()} —— 那一行要的是对账，这一行要的是扫一眼。
     */
    public String shortLine() {
        return switch (kind) {
            case MICROSOFT -> "正版 Microsoft 身份 " + name;
            case DRAWER -> "Drawer 身份 " + name;
            default -> "离线身份 " + name + "（无会话凭据）";
        };
    }
}
