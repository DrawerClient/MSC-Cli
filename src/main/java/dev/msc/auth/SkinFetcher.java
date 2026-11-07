package dev.msc.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 从 Mojang 会话服务读取正版皮肤/披风纹理字节；只读公开档案，不需要 access token。 */
public final class SkinFetcher {
    public record Assets(byte[] skin, byte[] cape, boolean slim) {
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .build();

    public static Assets fetch(String uuid) throws Exception {
        String profile = get("https://sessionserver.mojang.com/session/minecraft/profile/" + uuid);
        boolean slim = Pattern.compile("\"model\"\\s*:\\s*\"slim\"").matcher(profile).find();
        Matcher value = Pattern.compile("\"value\"\\s*:\\s*\"([^\"]+)\"").matcher(profile);
        if (!value.find()) {
            throw new IllegalStateException("档案里没有 textures 属性");
        }
        String decoded = new String(Base64.getDecoder().decode(value.group(1)),
                StandardCharsets.UTF_8);
        byte[] skin = download(urlFor(decoded, "SKIN"));
        byte[] cape = null;
        try {
            cape = download(urlFor(decoded, "CAPE"));
        } catch (RuntimeException noCape) {
            // 很多账号没有披风，这不是失败
        }
        return new Assets(skin, cape, slim);
    }

    private static String urlFor(String json, String kind) {
        Matcher matcher = Pattern.compile("\"" + kind + "\"\\s*:\\s*\\{[^}]*?\"url\"\\s*:\\s*\"([^\"]+)\"",
                Pattern.DOTALL).matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("没有 " + kind);
        }
        return matcher.group(1).replace("\\/", "/");
    }

    private static byte[] download(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "MSC (minecraft-server-client)")
                    .GET().build();
            HttpResponse<byte[]> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("纹理 HTTP " + response.statusCode());
            }
            return response.body();
        } catch (Exception failure) {
            throw new IllegalStateException("下载纹理失败：" + failure.getMessage(), failure);
        }
    }

    private static String get(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", "MSC (minecraft-server-client)")
                .GET().build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("档案 HTTP " + response.statusCode());
        }
        return response.body();
    }

    private SkinFetcher() {
    }
}
