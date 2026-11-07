package dev.msc.server;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 按版本从 Paper 的 fill API 取 bundle jar。
 *
 * 只用 JDK 的 HttpClient 与正则：API 回包是固定形状的 JSON 数组（我们只取第一个构建的
 * id/name/sha256/size/url 五个字段），为这五项引一个 JSON 库不值当。下载先写 .part，
 * 校验 sha256 与字节数都对了才改名落地 —— 半截 jar 开服比没下载更浪费时间。
 *
 * 版本号就是 server.properties 之外那个「条目版本」：1.21.8 会要 paper-1.21.8-<build>.jar，
 * 与 {@link ServerLayout#bundleForVersion(String)} 的命名规则一致。
 */
public final class PaperDownloads {
    private static final Pattern LATEST_BUILD = Pattern.compile(
            "\"id\"\\s*:\\s*(\\d+).*?\"name\"\\s*:\\s*\"([^\"]+)\".*?\"sha256\"\\s*:\\s*\"([0-9a-f]{64})\""
                    + ".*?\"size\"\\s*:\\s*(\\d+).*?\"url\"\\s*:\\s*\"([^\"]+)\"",
            Pattern.DOTALL);
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(20))
            .build();
    /** 低于这个大小的 jar 当没下载完（Paper bundle 是几十 MB）。 */
    private static final long MIN_PLAUSIBLE_SIZE = 1_000_000L;

    /**
     * 本地已有该版本的 jar 就直接用；没有才去问 API 并下载。
     *
     * @return 下载/找到的 jar；失败返回 null，原因已经写进 log
     */
    public static Path ensure(String version, Path downloadsDir, Consumer<String> log) {
        Path existing = newest(downloadsDir, version);
        if (existing != null) {
            return existing;
        }
        try {
            Files.createDirectories(downloadsDir);
            String body = get("https://fill.papermc.io/v3/projects/paper/versions/"
                    + version + "/builds");
            Matcher matcher = LATEST_BUILD.matcher(body);
            if (!matcher.find()) {
                log.accept("Paper " + version + " 没有可下载的构建（API 回包里没找到 downloads 字段）");
                return null;
            }
            String name = matcher.group(2);
            String sha256 = matcher.group(3);
            long size = Long.parseLong(matcher.group(4));
            String url = matcher.group(5);
            log.accept("下载 Paper " + version + "（" + size / (1024 * 1024) + "MB）: " + name);
            Path part = downloadsDir.resolve(name + ".part");
            download(url, part, size, sha256, log);
            Path target = downloadsDir.resolve(name);
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            log.accept("已下载 " + target.getFileName());
            return target;
        } catch (Throwable failure) {
            log.accept("下载 Paper " + version + " 失败: "
                    + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            return null;
        }
    }

    /** downloads/ 里已有的该版本 jar（大小像样、按修改时间取最新）。 */
    private static Path newest(Path downloadsDir, String version) {
        if (!Files.isDirectory(downloadsDir)) {
            return null;
        }
        String prefix = "paper-" + version + "-";
        try (Stream<Path> jars = Files.list(downloadsDir)) {
            return jars.filter(path -> path.getFileName().toString().startsWith(prefix))
                    .filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .filter(path -> {
                        try {
                            return Files.size(path) >= MIN_PLAUSIBLE_SIZE;
                        } catch (Exception absent) {
                            return false;
                        }
                    })
                    .max(Comparator.comparingLong(PaperDownloads::modified))
                    .orElse(null);
        } catch (Exception unreadable) {
            return null;
        }
    }

    private static String get(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(40))
                .header("User-Agent", "MSC (minecraft-server-client)")
                .GET()
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + response.statusCode() + " " + url);
        }
        return response.body();
    }

    /** 流式落盘 + 边下边算 sha256；每 8MB 报一行，下载卡住时能看出停在哪儿。 */
    private static void download(String url, Path part, long expectedSize, String expectedSha,
                                 Consumer<String> log) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(10))
                .header("User-Agent", "MSC (minecraft-server-client)")
                .GET()
                .build();
        HttpResponse<InputStream> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + response.statusCode() + " " + url);
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long total = 0;
        long nextReport = 8L * 1024 * 1024;
        try (InputStream in = response.body();
                OutputStream out = Files.newOutputStream(part)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                out.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                total += read;
                if (total >= nextReport) {
                    nextReport += 8L * 1024 * 1024;
                    log.accept("  已下载 " + total / (1024 * 1024) + "MB / "
                            + expectedSize / (1024 * 1024) + "MB");
                }
            }
        }
        if (expectedSize > 0 && total != expectedSize) {
            throw new IllegalStateException("字节数不对：收到 " + total + "，期望 " + expectedSize);
        }
        String actualSha = HexFormat.of().formatHex(digest.digest());
        if (!actualSha.equalsIgnoreCase(expectedSha)) {
            throw new IllegalStateException("sha256 不对：收到 " + actualSha);
        }
    }

    private static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (Exception absent) {
            return 0L;
        }
    }

    private PaperDownloads() {
    }
}
