package dev.msc.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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

    /** 用正版昵称换 UUID；找不到返回 null。 */
    public static String lookupUuid(String name) throws Exception {
        String raw = get("https://api.mojang.com/users/profiles/minecraft/"
                + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8));
        Matcher matcher = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-fA-F]{32})\"").matcher(raw);
        return matcher.find() ? matcher.group(1) : null;
    }

    /** 把查询到的皮肤写入本地缓存，主界面会直接复用。 */
    public static void cache(String uuid, Assets assets) {
        saveCache(uuid, assets);
    }

    public static Assets fetch(String uuid) throws Exception {        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Assets assets = fetchOnce(uuid);
                saveCache(uuid, assets);
                return assets;
            } catch (Exception failure) {
                last = failure;
                Thread.sleep(400L * (attempt + 1));
            }
        }
        throw last == null ? new IllegalStateException("皮肤加载失败") : last;
    }

    /** 本地缓存：网络抖一下时模型不消失。 */
    public static Assets loadCached(String uuid) {
        try {
            Path skin = cacheDir().resolve(uuid + ".png");
            if (!Files.isRegularFile(skin)) {
                return null;
            }
            Path cape = cacheDir().resolve(uuid + ".cape.png");
            boolean slim = Files.isRegularFile(cacheDir().resolve(uuid + ".slim"));
            return new Assets(Files.readAllBytes(skin),
                    Files.isRegularFile(cape) ? Files.readAllBytes(cape) : null, slim);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void saveCache(String uuid, Assets assets) {
        try {
            Path dir = cacheDir();
            Files.createDirectories(dir);
            Files.write(dir.resolve(uuid + ".png"), assets.skin());
            if (assets.cape() != null) {
                Files.write(dir.resolve(uuid + ".cape.png"), assets.cape());
            }
            if (assets.slim()) {
                Files.writeString(dir.resolve(uuid + ".slim"), "1");
            }
        } catch (Exception ignored) {
            // 缓存只是加速/兜底，写不进去不影响登录
        }
    }

    private static Path cacheDir() {
        return Path.of(System.getProperty("msc.home",
                System.getProperty("user.home") + "/.msc"), "skin-cache");
    }

    private static Assets fetchOnce(String uuid) throws Exception {
        String profile = get("https://sessionserver.mojang.com/session/minecraft/profile/" + uuid);
        Matcher value = Pattern.compile("\"value\"\\s*:\\s*\"([^\"]+)\"").matcher(profile);
        if (!value.find()) {
            throw new IllegalStateException("档案里没有 textures 属性");
        }
        String decoded = new String(Base64.getDecoder().decode(value.group(1)),
                StandardCharsets.UTF_8);
        boolean slim = Pattern.compile("\"model\"\\s*:\\s*\"slim\"").matcher(decoded).find();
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
        String url = matcher.group(1).replace("\\/", "/");
        return url.replace("http://textures.minecraft.net", "https://textures.minecraft.net");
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
