package dev.msc.remote;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;

/**
 * 列表里的一条远程服务器：名字、地址、端口，就这三件事。
 *
 * 为什么不塞进 {@code ServerProfile}：焦点条目带着临时提权、接管与 ops.json 那套逻辑，
 * 两种条目共用一份结构，界面就分不清「这台是本机自己起的」还是「这台是别人的机器」。
 * 远程条目存在自己的目录 {@code <msc.home>/remote-servers/} 下，一条一个 .properties。
 */
public final class RemoteServerEntry {
    public static final int DEFAULT_PORT = 25565;

    private String id;
    private String name;
    private String host;
    private int port;

    public RemoteServerEntry() {
        this("", "", DEFAULT_PORT);
    }

    public RemoteServerEntry(String name, String host, int port) {
        this.id = null;
        this.name = name == null ? "" : name;
        this.host = host == null ? "" : host;
        this.port = port;
    }

    public String id() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String name() {
        return name;
    }

    public void setName(String name) {
        this.name = name == null ? "" : name;
    }

    public String host() {
        return host;
    }

    public void setHost(String host) {
        this.host = host == null ? "" : host;
    }

    public int port() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    /** 界面上那一行显示的地址；端口没填或填歪了也不猜，照写出来的数走。 */
    public String address() {
        return host + ":" + port;
    }

    /** 名字空着时界面拿地址当名字，别显示成一行空白。 */
    public String displayName() {
        return name.isBlank() ? address() : name;
    }

    /** 地址栏那一串拆不出来的原因；界面按这个枚举挑一句人话说，模型不认得语言 key。 */
    public enum AddressProblem {
        NONE, BAD_PORT, NO_HOST, SPACES
    }

    /**
     * 拆地址栏：{@code 主机[:端口]}，不带端口就按 {@value #DEFAULT_PORT}。
     *
     * 冒号按最后一个算，这样带端口的 IPv6（{@code [::1]:25565}）不会被从中间劈开。
     * 拆不出来只把原因带回界面，不猜一个「大概能连」的地址——猜出来的地址落进盘上，
     * 下次用户只会看见一台连不上的服务器，而且不知道是谁改的。
     */
    public static Address parseAddress(String written) {
        String text = written.trim();
        String host = text;
        int port = DEFAULT_PORT;
        int colon = text.lastIndexOf(':');
        if (colon >= 0) {
            host = text.substring(0, colon).trim();
            Integer parsed = portOf(text.substring(colon + 1).trim());
            if (parsed == null) {
                return new Address("", 0, AddressProblem.BAD_PORT);
            }
            port = parsed;
        }
        if (host.isBlank()) {
            return new Address("", 0, AddressProblem.NO_HOST);
        }
        if (host.chars().anyMatch(Character::isWhitespace)) {
            return new Address("", 0, AddressProblem.SPACES);
        }
        return new Address(host, port, AddressProblem.NONE);
    }

    private static Integer portOf(String raw) {
        try {
            int parsed = Integer.parseInt(raw);
            return parsed >= 1 && parsed <= 65535 ? parsed : null;
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    /**
     * 新建条目时给的名字：默认名被占了就依次试 {@code (1)}、{@code (2)}，取第一个没被占的。
     *
     * 比的是原样字符串，不忽略大小写：列表按这一串排序显示，只差大小写的两个名字在界面上就是两行。
     * 循环一定会停——目录里只有 {@code existing.size()} 个名字，而 {@code base} 加 {@code (1)}..{@code (n)}
     * 每一个都不相同，占不满。
     */
    public static String uniqueDisplayName(String base, List<String> existing) {
        String candidate = base;
        int suffix = 0;
        while (existing.contains(candidate)) {
            candidate = base + " (" + ++suffix + ")";
        }
        return candidate;
    }

    /** 拆开的地址与它为什么拆不开。 */
    public record Address(String host, int port, AddressProblem problem) {
        public boolean ok() {
            return problem == AddressProblem.NONE;
        }
    }

    public Properties toProperties() {
        Properties properties = new Properties();
        properties.setProperty("name", name);
        properties.setProperty("host", host);
        properties.setProperty("port", Integer.toString(port));
        return properties;
    }

    public static RemoteServerEntry from(Properties properties) {
        RemoteServerEntry entry = new RemoteServerEntry(properties.getProperty("name", ""),
                properties.getProperty("host", ""), readPort(properties.getProperty("port")));
        return entry;
    }

    /** 端口读不出来就当默认值：这一条只影响地址怎么写，不替用户猜一个别的端口。 */
    private static int readPort(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PORT;
        }
        try {
            int parsed = Integer.parseInt(raw.trim());
            return parsed > 0 && parsed <= 65535 ? parsed : DEFAULT_PORT;
        } catch (NumberFormatException notANumber) {
            return DEFAULT_PORT;
        }
    }

    /** 远程条目的盘上仓库：一个条目一个文件，和焦点服务端那套一样按名字排序。 */
    public static final class Store {
        private final Path directory;

        private Store(Path directory) {
            this.directory = directory;
        }

        public static Store open() {
            Path home = Path.of(System.getProperty("msc.home",
                    System.getProperty("user.home") + "/.msc"));
            Path directory = home.resolve("remote-servers");
            try {
                Files.createDirectories(directory);
            } catch (IOException unwritable) {
                throw new IllegalStateException("远程服务器配置目录无法创建：" + directory
                        + " —— " + unwritable.getMessage(), unwritable);
            }
            return new Store(directory);
        }

        public Path directory() {
            return directory;
        }

        public List<RemoteServerEntry> load() {
            List<RemoteServerEntry> entries = new ArrayList<>();
            try (var stream = Files.list(directory)) {
                for (Path file : stream.filter(path -> path.toString().endsWith(".properties")).toList()) {
                    if (file.getFileName().toString().equals("direct.properties")) {
                        continue;
                    }
                    Properties properties = new Properties();
                    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                        properties.load(reader);
                        RemoteServerEntry entry = RemoteServerEntry.from(properties);
                        entry.setId(file.getFileName().toString()
                                .substring(0, file.getFileName().toString().length() - ".properties".length()));
                        entries.add(entry);
                    } catch (IOException | RuntimeException unreadable) {
                        // Properties.load 对坏转义抛的是 RuntimeException，不接住的话一个手改坏的文件能拖垮整页
                        System.err.println("[MSC] 跳过无法读取的远程条目配置 " + file + ": " + unreadable);
                    }
                }
            } catch (IOException unlistable) {
                System.err.println("[MSC] 远程条目目录无法列出：" + unlistable);
            }
            entries.sort(Comparator.comparing(RemoteServerEntry::displayName));
            return entries;
        }

        public void save(RemoteServerEntry entry) {
            if (entry.id() == null || entry.id().isBlank()) {
                entry.setId(newId(entry));
            }
            Path file = directory.resolve(entry.id() + ".properties");
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                entry.toProperties().store(writer, "MSC 远程服务器条目");
            } catch (IOException unwritable) {
                throw new IllegalStateException("无法写入 " + file + " —— " + unwritable.getMessage(), unwritable);
            }
        }

        /** 直接连接只有一个固定槽位；改地址就是覆盖这一条。 */
        public RemoteServerEntry loadDirect() {
            Path file = directory.resolve("direct.properties");
            if (!Files.isRegularFile(file)) {
                return null;
            }
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                Properties properties = new Properties();
                properties.load(reader);
                RemoteServerEntry entry = RemoteServerEntry.from(properties);
                entry.setId("direct");
                return entry;
            } catch (IOException | RuntimeException unreadable) {
                System.err.println("[MSC] 直接连接槽位读不动: " + unreadable);
                return null;
            }
        }

        public void delete(RemoteServerEntry entry) {
            if (entry.id() == null) {
                return;
            }
            try {
                Files.deleteIfExists(directory.resolve(entry.id() + ".properties"));
            } catch (IOException stuck) {
                throw new IllegalStateException("无法删除 " + entry.id() + " —— " + stuck.getMessage(), stuck);
            }
        }

        /**
         * 新建的条目才走到这里（已经有 id 的一律沿用，改了地址也不换文件名）。
         *
         * 散列里带上地址：别名相同的两台远程服是两台不同的服务器，只按名字散列会让后存的那条把前一条顶掉。
         * 焦点条目那边名字本身就是身份，没有这个问题，所以那份 {@code newId} 不动。
         */
        private static String newId(RemoteServerEntry entry) {
            String display = entry.displayName();
            StringBuilder slug = new StringBuilder();
            for (char c : display.toCharArray()) {
                if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9') {
                    slug.append(Character.toLowerCase(c));
                }
            }
            String ascii = slug.isEmpty() ? "remote" : slug.substring(0, Math.min(24, slug.length()));
            return ascii + "-" + Integer.toHexString((display + " " + entry.address()).hashCode() & 0x7FFFFFFF);
        }
    }
}
