package dev.msc.auth;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * 正版登录：login.live.com 的授权码流程 → Xbox Live → Minecraft 档案。
 *
 * 没有用 microsoftonline 的设备码端点：官方启动器那个 client_id 在 consumers 租户下
 * 报 AADSTS700016（2026-11 实测），而 login.live.com 的 oauth20_authorize 仍然认它。
 * 所以流程是「打开登录页 → 用户登录 → 地址栏里带 code 的整段 URL 粘回来」，
 * 再换 token、走 XBL/XSTS/login_with_xbox、读 /minecraft/profile。
 *
 * 只负责拿到身份；协议加密握手与 sessionserver join 在 dev.msc.protocol 里接。
 */
public final class MicrosoftAuth {
    public static final String CLIENT_ID = "00000000402b5328";
    private static final String AUTHORIZE = "https://login.live.com/oauth20_authorize.srf";
    private static final String TOKEN = "https://login.live.com/oauth20_token.srf";
    private static final String DEVICE_CODE = "https://login.live.com/oauth20_connect.srf";
    private static final String REDIRECT = "https://login.live.com/oauth20_desktop.srf";
    private static final String DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code";
    /**
     * 档案钥匙的去处。路径不是照 wiki 猜的：{@code YggdrasilUserApiService} 的构造里
     * {@code routeKeyPair = servicesHost + "/player/certificates"}（javap 的 BootstrapMethods 配方），
     * 而 {@code YggdrasilEnvironment} 把 {@code servicesHost} 定为 {@code https://api.minecraftservices.com}。
     */
    private static final String CERTIFICATES = "https://api.minecraftservices.com/player/certificates";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .build();

    /** 正版档案：name/uuid 来自 /minecraft/profile，accessToken 用于后续 join。 */
    public record Profile(String name, String uuid, String accessToken, String refreshToken) {
    }

    /** 浏览器要打开的授权页；登录成功后地址栏会变成 oauth20_desktop.srf?code=…。 */
    public static String authorizationUrl() {
        return AUTHORIZE + "?client_id=" + CLIENT_ID
                + "&response_type=code&scope=" + encode("XboxLive.signin offline_access")
                + "&redirect_uri=" + encode(REDIRECT);
    }

    /**
     * 把用户粘回来的整段 URL（或裸 code）换成正版档案。阻塞调用，界面放在后台线程里跑。
     */
    public static Profile completeWithCode(String pasted, Consumer<String> status) throws Exception {
        String code = extractCode(pasted);
        if (code.isEmpty()) {
            throw new IllegalArgumentException("未找到 code=");
        }
        status.accept("正在使用授权码换取令牌…");
        String body = postForm(TOKEN, "client_id=" + CLIENT_ID + "&code=" + encode(code)
                + "&grant_type=authorization_code&redirect_uri=" + encode(REDIRECT));
        String accessToken = field(body, "access_token");
        String refreshToken = field(body, "refresh_token");
        if (accessToken == null) {
            throw new IllegalStateException("令牌交换失败：" + preview(body));
        }
        return exchange(accessToken, refreshToken, status);
    }

    /** 设备代码登录：浏览器不再依赖已下线的 oauth20_desktop 回调。 */
    public record DeviceCode(String deviceCode, String userCode, String verificationUri,
                             int interval, int expiresIn) {
    }

    public static DeviceCode startDeviceCode(Consumer<String> status) throws Exception {
        status.accept("正在向 Microsoft 申请设备代码…");
        String body = postForm(DEVICE_CODE, "client_id=" + CLIENT_ID
                + "&scope=" + encode("service::user.auth.xboxlive.com::MBI_SSL")
                + "&response_type=device_code");
        String device = field(body, "device_code");
        String code = field(body, "user_code");
        String uri = field(body, "verification_uri");
        if (device == null || code == null || uri == null) {
            throw new IllegalStateException("设备代码申请失败：" + preview(body));
        }
        int interval = Math.max(5, intField(body, "interval", 5));
        int expires = intField(body, "expires_in", 900);
        status.accept("请打开 " + uri + " 并输入代码 " + code);
        return new DeviceCode(device, code, uri, interval, expires);
    }

    public static Profile pollDeviceCode(DeviceCode code, Consumer<String> status)
            throws Exception {
        long deadline = System.currentTimeMillis() + code.expiresIn() * 1000L;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(code.interval() * 1000L);
            String body = postFormRaw(TOKEN, "client_id=" + CLIENT_ID
                    + "&device_code=" + encode(code.deviceCode())
                    + "&grant_type=" + encode(DEVICE_GRANT)
                    + "&redirect_uri=" + encode(REDIRECT));
            String accessToken = field(body, "access_token");
            if (accessToken != null) {
                String refresh = field(body, "refresh_token");
                return exchange(accessToken, refresh, status);
            }
            if (body.contains("authorization_pending")) {
                status.accept("等待在浏览器中确认…（代码 " + code.userCode() + "）");
                continue;
            }
            if (body.contains("slow_down")) {
                Thread.sleep(5_000);
                continue;
            }
            throw new IllegalStateException("设备代码登录失败：" + preview(body));
        }
        throw new IllegalStateException("设备代码已过期，请重新登录");
    }

    private static int intField(String json, String key, int fallback) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\"" + key + "\"\\s*:\\s*(\\d+)").matcher(json);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : fallback;
    }

    /** 用 refresh_token 续期，避免一小时后正版登录悄悄失效。 */
    public static Profile refresh(String refreshToken, Consumer<String> status) throws Exception {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalStateException("没有 refresh_token，无法刷新");
        }
        status.accept("正在刷新 Microsoft 登录令牌…");
        String body = postForm(TOKEN, "client_id=" + CLIENT_ID
                + "&refresh_token=" + encode(refreshToken)
                + "&grant_type=refresh_token&redirect_uri=" + encode(REDIRECT));
        String accessToken = field(body, "access_token");
        if (accessToken == null) {
            throw new IllegalStateException("刷新失败：" + preview(body));
        }
        String nextRefresh = field(body, "refresh_token");
        return exchange(accessToken, nextRefresh == null ? refreshToken : nextRefresh, status);
    }

    /**
     * 取档案钥匙（正版聊天签名用的那把）：{@code POST /player/certificates}，空体、带 Bearer。
     *
     * 请求形状照 authlib 的 {@code MinecraftClient.postInternal}（javap）：
     * {@code Content-Type: application/json; charset=utf-8} + {@code Authorization: Bearer <token>} + 零字节正文。
     * 回话字段名也从字节码里的 {@code @SerializedName} 抄的：{@code keyPair.privateKey} /
     * {@code keyPair.publicKey} / {@code publicKeySignatureV2} / {@code expiresAt} / {@code refreshedAfter}
     * —— 第三项带 {@code V2}，少了它读回来就是空，这是最容易看走眼的一处。
     *
     * 私钥只在这一步落地成内存对象，不进日志、不进存档；界面上摆的是指纹与到期。
     */
    public static dev.msc.protocol.chat.ProfileKey fetchProfileKey(String accessToken,
                                                                   Consumer<String> status) throws Exception {
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalStateException("没有 access token，取不了档案钥匙");
        }
        status.accept("正在取档案钥匙（正版聊天签名用）…");
        String body = postJson(CERTIFICATES, "", accessToken);
        java.util.Map<String, Object> root;
        try {
            root = dev.msc.protocol.Json.readObject(body);
        } catch (RuntimeException unreadable) {
            throw new IllegalStateException("档案钥匙回话读不懂：" + unreadable.getMessage()
                    + " 原文=" + preview(body));
        }
        Object pair = root.get("keyPair");
        if (!(pair instanceof java.util.Map<?, ?> keys)) {
            throw new IllegalStateException("档案钥匙回话里没有 keyPair 这一项：" + preview(body));
        }
        String privateKey = text(keys.get("privateKey"));
        String publicKey = text(keys.get("publicKey"));
        String signature = text(root.get("publicKeySignatureV2"));
        if (signature.isEmpty()) {
            signature = text(root.get("publicKeySignature"));
        }
        if (privateKey.isEmpty() || publicKey.isEmpty() || signature.isEmpty()) {
            throw new IllegalStateException("档案钥匙回话缺项（私钥" + (privateKey.isEmpty() ? "无" : "有")
                    + " 公钥" + (publicKey.isEmpty() ? "无" : "有")
                    + " 签章" + (signature.isEmpty() ? "无" : "有") + "）：" + preview(body));
        }
        long expiry = instant(text(root.get("expiresAt")));
        long refresh = instant(text(root.get("refreshedAfter")));
        dev.msc.protocol.chat.ProfileKey key = dev.msc.protocol.chat.ProfileKey.fromPem(
                java.util.UUID.randomUUID(), privateKey, publicKey, signature, expiry,
                refresh == 0L ? expiry : refresh);
        status.accept("档案钥匙已取得：" + key.describe());
        return key;
    }

    /** 回话里那一格可能是 null，也可能不是字符串；不是字符串就当没这一项，不拿 {@code toString()} 凑。 */
    private static String text(Object value) {
        return value instanceof String found ? found : "";
    }

    /** Mojang 给的是 ISO-8601（带 Z 或带偏移）；读不出来当 0，让调用方自己决定拿什么兜底。 */
    private static long instant(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        String value = raw.trim();
        try {
            return java.time.Instant.parse(value).toEpochMilli();
        } catch (java.time.format.DateTimeParseException notInstant) {
            try {
                return java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli();
            } catch (java.time.format.DateTimeParseException stillBad) {
                return 0L;
            }
        }
    }

    /** 走 XBL → XSTS → Minecraft → 档案。 */
    private static Profile exchange(String accessToken, String refreshToken, Consumer<String> status)
            throws Exception {
        status.accept("Microsoft 令牌已取得，正在换取 Xbox Live 令牌…");
        String xbl = postJson("https://user.auth.xboxlive.com/user/authenticate",
                "{\"Properties\":{\"AuthMethod\":\"RPS\",\"SiteName\":\"user.auth.xboxlive.com\","
                        + "\"RpsTicket\":\"d=" + accessToken + "\"},"
                        + "\"RelyingParty\":\"http://auth.xboxlive.com\",\"TokenType\":\"JWT\"}");
        String xblToken = field(xbl, "Token");
        String uhs = field(xbl, "uhs");
        if (xblToken == null || uhs == null) {
            throw new IllegalStateException("XBL 认证失败: " + preview(xbl));
        }
        status.accept("Xbox Live 认证通过，正在换取 XSTS…");

        String xsts = postJson("https://xsts.auth.xboxlive.com/xsts/authorize",
                "{\"Properties\":{\"SandboxId\":\"RETAIL\",\"UserTokens\":[\"" + xblToken + "\"]},"
                        + "\"RelyingParty\":\"rp://api.minecraftservices.com/\","
                        + "\"TokenType\":\"JWT\"}");
        String xstsToken = field(xsts, "Token");
        String xstsUhs = field(xsts, "uhs");
        if (xstsToken == null || xstsUhs == null) {
            throw new IllegalStateException("XSTS 认证失败：" + preview(xsts));
        }
        status.accept("XSTS 认证通过，正在换取 Minecraft 令牌…");

        String minecraft = postJson("https://api.minecraftservices.com/authentication/login_with_xbox",
                "{\"identityToken\":\"XBL3.0 x=" + xstsUhs + ";" + xstsToken + "\"}");
        String minecraftToken = field(minecraft, "access_token");
        if (minecraftToken == null) {
            throw new IllegalStateException("Minecraft 登录失败: " + preview(minecraft));
        }
        status.accept("Minecraft 令牌已取得，正在读取账号档案…");

        String profile = get("https://api.minecraftservices.com/minecraft/profile", minecraftToken);
        String uuid = field(profile, "id");
        String name = field(profile, "name");
        if (uuid == null || name == null) {
            throw new IllegalStateException("账号档案读取失败（该账号可能未购买 Java 版）：" + preview(profile));
        }
        status.accept("已登录: " + name);
        return new Profile(name, uuid, minecraftToken, refreshToken);
    }

    /** 从整段 URL 或裸 code 里取 code；粘的是别的就原样当 code 试。 */
    public static String extractCode(String pasted) {
        if (pasted == null) {
            return "";
        }
        String value = pasted.trim();
        int index = value.indexOf("code=");
        if (index < 0) {
            return value;
        }
        value = value.substring(index + 5);
        int end = value.indexOf('&');
        if (end >= 0) {
            value = value.substring(0, end);
        }
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ HTTP

    private static String postForm(String url, String form) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(40))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "MSC (minecraft-server-client)")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        return send(request);
    }

    private static String postFormRaw(String url, String form) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(40))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "MSC (minecraft-server-client)")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    private static String postJson(String url, String json) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(40))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("User-Agent", "MSC (minecraft-server-client)")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        return send(request);
    }

    /**
     * 带 Bearer 的 POST，请求头照 authlib {@code MinecraftClient.postInternal}：
     * {@code application/json; charset=utf-8} + {@code Authorization: Bearer <token>}。
     * XBL/XSTS 那两步不吃 Bearer，所以单独开这一条，不动已经跑通的老路。
     */
    private static String postJson(String url, String json, String bearer) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(40))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + bearer)
                .header("User-Agent", "MSC (minecraft-server-client)")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        return send(request);
    }

    private static String get(String url, String bearer) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(40))
                .header("Authorization", "Bearer " + bearer)
                .header("User-Agent", "MSC (minecraft-server-client)")
                .GET()
                .build();
        return send(request);
    }

    private static String send(HttpRequest request) throws Exception {
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + response.statusCode() + ": " + preview(response.body()));
        }
        return response.body();
    }

    // ------------------------------------------------------------------ JSON

    private static String field(String json, String key) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\"" + key + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String preview(String body) {
        if (body == null) {
            return "null";
        }
        return body.length() <= 300 ? body : body.substring(0, 300) + "…";
    }

    private MicrosoftAuth() {
    }
}
