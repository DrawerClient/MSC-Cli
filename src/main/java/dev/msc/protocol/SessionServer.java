package dev.msc.protocol;

import com.google.gson.JsonObject;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * 会话服务器那一问：客户端把自己用的共享密钥算成 {@code serverId}，先向会话服务器报一句「我要以这个身份进这台服」，
 * 服务端随后拿同一个串来 {@code hasJoined} 核对。两边问的是同一家，才算得上对得上号。
 *
 * 载荷形状抄 authlib 的 {@code JoinMinecraftRequest}：{@code accessToken} + {@code selectedProfile}
 * + {@code serverId} + {@code requestUser}。成功是 **204 无正文**，所以判成功只看状态码，
 * 正文原样留着当失败时的话头 —— Mojang 与 Drawer 都是把原因写在正文里。
 *
 * 本类不读设置：去哪一家由 {@link ClientSession#sessionServerBase()} 递进来，
 * 正版是 Mojang，Drawer 身份是本机那台 Drawer API 的 {@code /sessionserver}。
 */
public final class SessionServer {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** 一次问答的原始结果：状态码与正文都不加工，失败原话由调用方照贴。 */
    public record Outcome(boolean ok, int status, String body, String error) {
    }

    private SessionServer() {
    }

    /**
     * @param base        会话服务器根地址，形如 {@code https://sessionserver.mojang.com}
     * @param serverId    服务端会拿去 {@code hasJoined} 的那串哈希，见
     *                    {@link dev.msc.protocol.crypto.LoginCrypto#verificationHash}
     */
    public static Outcome join(String base, String accessToken, UUID profile, String serverId) {
        if (base == null || base.isBlank()) {
            return new Outcome(false, 0, "", "没有会话服务器地址");
        }
        if (accessToken == null || accessToken.isBlank()) {
            return new Outcome(false, 0, "", "没有会话凭据，会话服务器无从验证");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("accessToken", accessToken);
        // authlib 的 UUIDTypeAdapter 出的是无连字符串，join 出去照它摆（hasJoined 那侧两种都认）
        payload.addProperty("selectedProfile", profile.toString().replace("-", ""));
        payload.addProperty("serverId", serverId);
        payload.addProperty("requestUser", true);
        return post(base + "/session/minecraft/join", payload.toString());
    }

    /**
     * 服务端侧那一句 {@code hasJoined}，客户端拿来自查「刚才那趟 join 会话服务器认不认」。
     * 认下来的话正文里带 id/name，不认是 204 空正文。
     */
    public static Outcome hasJoined(String base, String name, String serverId, String accessToken) {
        if (base == null || base.isBlank()) {
            return new Outcome(false, 0, "", "没有会话服务器地址");
        }
        String query = "?username=" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                + "&serverId=" + URLEncoder.encode(serverId, StandardCharsets.UTF_8)
                + "&accessToken=" + URLEncoder.encode(accessToken == null ? "" : accessToken, StandardCharsets.UTF_8);
        return get(base + "/session/minecraft/hasJoined" + query);
    }

    private static Outcome post(String url, String json) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            return send(request, url);
        } catch (Exception failure) {
            return new Outcome(false, 0, "", "POST " + url + " 失败：" + describe(failure));
        }
    }

    private static Outcome get(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            return send(request, url);
        } catch (Exception failure) {
            return new Outcome(false, 0, "", "GET " + url + " 失败：" + describe(failure));
        }
    }

    private static Outcome send(HttpRequest request, String url) {
        try {
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body() == null ? "" : response.body().trim();
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                return new Outcome(false, status, body, "HTTP " + status
                        + (body.isBlank() ? "" : " 正文 " + trim(body, 160)));
            }
            return new Outcome(true, status, body, null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Outcome(false, 0, "", url + " 的问答被中断");
        } catch (Exception failure) {
            return new Outcome(false, 0, "", url + " 读不出回话：" + describe(failure));
        }
    }

    private static String trim(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "…(共 " + value.length() + " 字)";
    }

    private static String describe(Exception failure) {
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
