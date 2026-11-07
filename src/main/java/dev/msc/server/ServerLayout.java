package dev.msc.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 「焦点服务端」在磁盘上的落点。
 *
 * 只有一套目录是被承认的： MSC 进程内嵌的服务端共用同一个 serverDir，因为 paperclip
 * 已经解出的 libraries/ 与 versions/ 都在那儿，重解一遍要几分钟。插件目录也只有一个，
 * 所以界面显示路径时必须把「这个路径是怎么来的」一起说出来 —— 猜错目录比没插件更糟，
 * 用户会往另一个文件夹里丢 jar。
 */
public record ServerLayout(Path serverDir, Path bundleJar, String origin) {

    public static ServerLayout discover() {
        String configuredDir = System.getProperty("msc.server.dir");
        Path serverDir = Path.of(configuredDir != null ? configuredDir : defaultServerDir().toString())
                .toAbsolutePath().normalize();
        String origin;
        Path configuredJar = System.getProperty("msc.server.jar") == null
                ? null : Path.of(System.getProperty("msc.server.jar"));
        if (configuredJar != null) {
            origin = "-Dmsc.server.jar 指定";
            return new ServerLayout(serverDir,
                    configuredJar.isAbsolute() ? configuredJar : serverDir.resolve(configuredJar), origin);
        }
        origin = configuredDir == null ? "默认服务端目录（-Dmsc.server.dir 可改）" : "-Dmsc.server.dir 指定";
        return new ServerLayout(serverDir, newestBundle(serverDir),
                origin + "；bundle 按条目版本从 downloads/ 选 paper-<版本>-*.jar");
    }

    /**
     * 没给 -Dmsc.server.dir 时的猜法：进程工作目录已经像服务端目录（有 downloads/ 或 server.properties）
     * 就用它自己，否则才往里套一层 server/。Bukkit 是按工作目录找 server.properties 和 world/ 的，
     * 猜错地方就会得到一个「起了但读的是另一份配置」的服务端。
     */
    private static Path defaultServerDir() {
        Path working = Path.of("").toAbsolutePath().normalize();
        boolean looksLikeServer = Files.isDirectory(working.resolve("downloads"))
                || Files.isRegularFile(working.resolve("server.properties"));
        return looksLikeServer ? working : working.resolve("server");
    }

    /** downloads/ 里可能留着好几个版本的 bundle；按修改时间取最新，名字原样显示在界面上。 */
    private static Path newestBundle(Path serverDir) {
        Path downloads = serverDir.resolve("downloads");
        if (!Files.isDirectory(downloads)) {
            return null;
        }
        try (Stream<Path> jars = Files.list(downloads)) {
            List<Path> candidates = jars.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .sorted(Comparator.comparingLong(ServerLayout::lastModified).reversed())
                    .toList();
            return candidates.isEmpty() ? null : candidates.get(0);
        } catch (IOException unreadable) {
            System.err.println("[MSC] downloads/ 读不动: " + unreadable);
            return null;
        }
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException gone) {
            return 0L;
        }
    }

    /**
     * 条目写的那一版对应的 bundle：{@code downloads/paper-<version>-*.jar}，同版本多份取最新。
     * 找不到就返回 null —— 不拿别的版本硬顶，版本号必须和真正起的那份 jar 对得上。
     * {@code -Dmsc.server.jar} 显式指定时一律用指定那份（探针/调试需要绕过版本匹配）。
     */
    public Path bundleForVersion(String version) {
        if (System.getProperty("msc.server.jar") != null) {
            return bundleJar;
        }
        Path downloads = serverDir.resolve("downloads");
        if (version == null || version.isBlank() || !Files.isDirectory(downloads)) {
            return null;
        }
        String prefix = "paper-" + version + "-";
        try (Stream<Path> jars = Files.list(downloads)) {
            return jars.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .filter(path -> path.getFileName().toString().startsWith(prefix))
                    .max(Comparator.comparingLong(ServerLayout::lastModified))
                    .orElse(null);
        } catch (IOException unreadable) {
            System.err.println("[MSC] downloads/ 读不动: " + unreadable);
            return null;
        }
    }

    /** downloads/ 里现有哪些 bundle，开服失败时原样念给用户听。 */
    public List<String> availableBundles() {
        Path downloads = serverDir.resolve("downloads");
        if (!Files.isDirectory(downloads)) {
            return List.of();
        }
        try (Stream<Path> jars = Files.list(downloads)) {
            return jars.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException unreadable) {
            return List.of();
        }
    }

    public Path pluginsDir() {
        return serverDir.resolve("plugins");
    }

    /** paperclip 已经解出的成品服务端；有它就直连，没有才去驱动 paperclip。 */
    public boolean hasReadyServer() {
        return hasBundle() && Files.isDirectory(serverDir.resolve("versions"));
    }

    public boolean hasBundle() {
        return bundleJar != null && Files.isRegularFile(bundleJar);
    }

    /** 界面上要能一眼看出「为什么起不来」，所以这句话把每一项的真值都带上。 */
    public String describe() {
        StringBuilder text = new StringBuilder("运行目录 " + serverDir);
        text.append(bundleJar == null ? " | downloads/ 中无 bundle jar"
                : " | bundle " + bundleJar.getFileName() + (hasBundle() ? "" : "（不存在）"));
        text.append(" | plugins/ ").append(Files.isDirectory(pluginsDir()) ? "在" : "未创建");
        text.append(" | 来源: ").append(origin);
        return text.toString();
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return (bytes / 1024) + " KB";
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
