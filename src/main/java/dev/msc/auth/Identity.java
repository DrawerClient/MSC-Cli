package dev.msc.auth;

import dev.msc.config.GlobalSettings;
import dev.msc.protocol.ClientSession;

import java.util.UUID;

/**
 * 「这一趟以谁的身份进服」：把设置页那一档与本机存着的账号拼成一条 {@link ClientSession}。
 *
 * 认设置只发生在这一处 —— 协议层与连接层都不读 {@link GlobalSettings}，单测才能直接喂一条身份进来。
 * 选定那档却没登过录（或凭据被注销清掉了），退回离线身份：界面那一行会照实显示「离线身份（无会话凭据）」，
 * 在线服会在加密握手那儿停下并说清原因，而不是拿一个空 token 去敲会话服务器的门。
 */
public final class Identity {
    private Identity() {
    }

    public static ClientSession fromSettings() {
        GlobalSettings settings = GlobalSettings.shared();
        return switch (settings.loginMode()) {
            case "verify" -> microsoft(settings.offlineName());
            case "drawer" -> drawer(settings.offlineName());
            default -> ClientSession.offline(settings.offlineName());
        };
    }

    /** 房间连接固定用 Drawer 账号：房间是 Drawer 自己的东西，不跟着设置页那一档飘。 */
    public static ClientSession drawerRoom() {
        return drawer("MSC");
    }

    /** 微软正版：会话服务器只有 Mojang 那一家。 */
    private static ClientSession microsoft(String fallbackName) {
        MicrosoftAuth.Profile profile = Account.current();
        if (profile == null || profile.accessToken() == null || profile.accessToken().isBlank()) {
            return ClientSession.offline(blank(profile == null ? null : profile.name(), fallbackName));
        }
        UUID uuid = parsed(profile.uuid());
        if (uuid == null) {
            return ClientSession.offline(blank(profile.name(), fallbackName));
        }
        return ClientSession.microsoft(blank(profile.name(), fallbackName), uuid, profile.accessToken());
    }

    /** Drawer：会话服务器是这台 Drawer API 的 {@code /sessionserver}，服务端那侧靠 authlib-injector 指过来。 */
    private static ClientSession drawer(String fallbackName) {
        DrawerAccountStore.Account account = DrawerAccountStore.current();
        String token = DrawerAccountStore.token();
        if (account == null || token == null || token.isBlank()) {
            return ClientSession.offline(fallbackName);
        }
        UUID uuid = parsed(account.uuid());
        // 进服报的名字用 username：Drawer 的 Yggdrasil 回给服务端的 profile.name 也是这一列
        if (uuid == null || account.username().isBlank()) {
            return ClientSession.offline(fallbackName);
        }
        return ClientSession.drawer(account.username(), uuid, token,
                GlobalSettings.shared().drawerApiUrl());
    }

    /** 存盘里的 uuid 两种写法都出现过（带连字符与 compact），坏值按「没有身份」处理。 */
    private static UUID parsed(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        try {
            if (text.length() == 32) {
                return UUID.fromString(text.substring(0, 8) + "-" + text.substring(8, 12) + "-"
                        + text.substring(12, 16) + "-" + text.substring(16, 20) + "-" + text.substring(20));
            }
            return UUID.fromString(text);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static String blank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
