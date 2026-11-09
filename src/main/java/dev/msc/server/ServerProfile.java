package dev.msc.server;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 一个「焦点服务端」条目：主界面列表里的一行，等价原版多人游戏列表里的一个服务器，
 * 只是它描述的是**本机要起的那个**服务端。落盘用 .properties 一行一条，
 * 出问题直接打开文件就能看见真实值，不用猜界面把哪个开关写到了哪儿。
 */
public final class ServerProfile {
    private String id;
    private String name = "新的焦点服务端";
    private String version = "1.21.11";
    private int port = 25565;
    private int heapMb = 2048;
    private String gameMode = "creative";
    private String focusPlayer = "MSC";
    private boolean autoJoinFocusPlayer = true;
    /**
     * 焦点客户端连上后要不要向服务端内存申请临时提权（比普通 OP 高，断线即没）。
     * 焦点服务端是给插件当试验台的，默认给；这一项只往服务端内存加条目；服务端落的那一次盘，MSC 按改动前原样写回。
     */
    private boolean focusPlayerOp = true;
    private boolean onlineMode;
    private boolean enforceSecureProfile;
    private boolean eulaAccepted;
    private boolean isolated;
    /**
     * server.properties 的附加项：键就是文件里那一行的键名（level-seed、view-distance 这些），
     * 值原样写下去。服务端设置页摆的那些项全存在这里，不用加一个选项就改一次条目结构。
     * 空值等于「这一行不写」，让服务端用自己的默认，比留一个假数字诚实。
     */
    private final Map<String, String> options = new LinkedHashMap<>();

    /** 附加项在条目文件里的前缀：和条目自己的字段隔开，手改文件时看得出哪些是选项。 */
    private static final String OPTION_PREFIX = "option.";

    public Properties toProperties() {
        Properties properties = new Properties();
        properties.setProperty("id", id);
        properties.setProperty("name", name);
        properties.setProperty("version", version);
        properties.setProperty("port", Integer.toString(port));
        properties.setProperty("heapMb", Integer.toString(heapMb));
        properties.setProperty("gameMode", gameMode);
        properties.setProperty("focusPlayer", focusPlayer);
        properties.setProperty("autoJoinFocusPlayer", Boolean.toString(autoJoinFocusPlayer));
        properties.setProperty("focusPlayerOp", Boolean.toString(focusPlayerOp));
        properties.setProperty("onlineMode", Boolean.toString(onlineMode));
        properties.setProperty("enforceSecureProfile", Boolean.toString(enforceSecureProfile));
        // EULA 只记用户勾没勾，绝不替他勾
        properties.setProperty("eulaAccepted", Boolean.toString(eulaAccepted));
        properties.setProperty("isolated", Boolean.toString(isolated));
        for (Map.Entry<String, String> option : options.entrySet()) {
            properties.setProperty(OPTION_PREFIX + option.getKey(), option.getValue());
        }
        return properties;
    }

    public static ServerProfile from(Properties properties) {
        ServerProfile profile = new ServerProfile();
        profile.id = properties.getProperty("id", "legacy");
        profile.name = properties.getProperty("name", profile.name);
        profile.version = properties.getProperty("version", profile.version);
        profile.port = readInt(properties.getProperty("port"), profile.port);
        profile.heapMb = readInt(properties.getProperty("heapMb"), profile.heapMb);
        profile.gameMode = properties.getProperty("gameMode", profile.gameMode);
        profile.focusPlayer = properties.getProperty("focusPlayer", profile.focusPlayer);
        profile.autoJoinFocusPlayer = Boolean.parseBoolean(
                properties.getProperty("autoJoinFocusPlayer", "true"));
        profile.focusPlayerOp = Boolean.parseBoolean(properties.getProperty("focusPlayerOp", "true"));
        profile.onlineMode = Boolean.parseBoolean(properties.getProperty("onlineMode", "false"));
        profile.enforceSecureProfile = Boolean.parseBoolean(
                properties.getProperty("enforceSecureProfile", "false"));
        profile.eulaAccepted = Boolean.parseBoolean(properties.getProperty("eulaAccepted", "false"));
        profile.isolated = Boolean.parseBoolean(properties.getProperty("isolated", "false"));
        for (String name : properties.stringPropertyNames()) {
            if (name.startsWith(OPTION_PREFIX)) {
                String value = properties.getProperty(name);
                if (value != null && !value.isBlank()) {
                    profile.options.put(name.substring(OPTION_PREFIX.length()), value);
                }
            }
        }
        return profile;
    }

    private static int readInt(String raw, int fallback) {
        try {
            return raw == null ? fallback : Integer.parseInt(raw.trim());
        } catch (NumberFormatException malformed) {
            return fallback;
        }
    }

    /**
     * 列表副标题：一眼看清版本、端口和这台机器现在到底放不放本地玩家进去。
     *
     * 这一条给日志和探针用（ServerModuleProbe 打的条目行就是它）；界面上的同一串走语言文件，
     * 见 ServerListScreen#summaryLine —— 日志跟着界面语言变会让自己看不懂自己记过什么。
     */
    public String summary() {
        return version + " - 端口 " + port + " - " + heapMb + "MB - " + gameMode
                + " - 焦点玩家 " + (autoJoinFocusPlayer ? focusPlayer + " 自动加入" : "不自动加入")
                + (onlineMode ? " - 在线验证开" : " - 离线模式");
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
        this.name = name;
    }

    public String version() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public int port() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public int heapMb() {
        return heapMb;
    }

    public void setHeapMb(int heapMb) {
        this.heapMb = heapMb;
    }

    public String gameMode() {
        return gameMode;
    }

    public void setGameMode(String gameMode) {
        this.gameMode = gameMode;
    }

    public String focusPlayer() {
        return focusPlayer;
    }

    public void setFocusPlayer(String focusPlayer) {
        this.focusPlayer = focusPlayer;
    }

    public boolean autoJoinFocusPlayer() {
        return autoJoinFocusPlayer;
    }

    public void setAutoJoinFocusPlayer(boolean value) {
        this.autoJoinFocusPlayer = value;
    }

    public boolean focusPlayerOp() {
        return focusPlayerOp;
    }

    public void setFocusPlayerOp(boolean value) {
        this.focusPlayerOp = value;
    }

    public boolean onlineMode() {
        return onlineMode;
    }

    public void setOnlineMode(boolean onlineMode) {
        this.onlineMode = onlineMode;
    }

    public boolean enforceSecureProfile() {
        return enforceSecureProfile;
    }

    public void setEnforceSecureProfile(boolean value) {
        this.enforceSecureProfile = value;
    }

    public boolean eulaAccepted() {
        return eulaAccepted;
    }

    public void setEulaAccepted(boolean eulaAccepted) {
        this.eulaAccepted = eulaAccepted;
    }

    public boolean isolated() {
        return isolated;
    }

    public void setIsolated(boolean value) {
        isolated = value;
    }

    /** 现在挂在这条目上的 server.properties 附加项（键就是文件里那一行的键名）。 */
    public Map<String, String> options() {
        return Map.copyOf(options);
    }

    /** 读附加项：没设过或设成空就交回调用方给的默认字，界面显示的就是服务端真正会用的值。 */
    public String option(String key, String fallback) {
        String value = options.get(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    public void setOption(String key, String value) {
        if (value == null || value.isBlank()) {
            options.remove(key);
        } else {
            options.put(key, value);
        }
    }

    /** 焦点服务端条目的家目录：跟 MSC 自己的其它状态放一起，方便手工核对。 */
    public static final class Store {
        private final Path directory;

        private Store(Path directory) {
            this.directory = directory;
        }

        public static Store open() {
            Path home = Path.of(System.getProperty("msc.home",
                    System.getProperty("user.home") + "/.msc"));
            Path directory = home.resolve("servers");
            try {
                Files.createDirectories(directory);
            } catch (IOException unwritable) {
                throw new IllegalStateException("服务端配置目录建不出来: " + directory
                        + " —— " + unwritable.getMessage(), unwritable);
            }
            return new Store(directory);
        }

        public Path directory() {
            return directory;
        }

        public List<ServerProfile> load() {
            List<ServerProfile> profiles = new ArrayList<>();
            try (var stream = Files.list(directory)) {
                for (Path file : stream.filter(path -> path.toString().endsWith(".properties")).toList()) {
                    Properties properties = new Properties();
                    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                        properties.load(reader);
                        profiles.add(ServerProfile.from(properties));
                    } catch (IOException unreadable) {
                        System.err.println("[MSC] 跳过读不动的服务端配置 " + file + ": " + unreadable);
                    }
                }
            } catch (IOException unlistable) {
                System.err.println("[MSC] 配置目录列不出来: " + unlistable);
            }
            profiles.sort(Comparator.comparing(ServerProfile::name));
            return profiles;
        }

        public void save(ServerProfile profile) {
            if (profile.id() == null || profile.id().isBlank()) {
                profile.setId(newId(profile.name()));
            }
            Path file = directory.resolve(profile.id() + ".properties");
            Properties properties = profile.toProperties();
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                properties.store(writer, "MSC 焦点服务端配置");
            } catch (IOException unwritable) {
                throw new IllegalStateException("写不进 " + file + " —— " + unwritable.getMessage(), unwritable);
            }
        }

        public void delete(ServerProfile profile) {
            try {
                Files.deleteIfExists(directory.resolve(profile.id() + ".properties"));
            } catch (IOException stuck) {
                throw new IllegalStateException("删不掉 " + profile.id() + " —— " + stuck.getMessage(), stuck);
            }
        }

        /** 文件名要能在任何系统上落得住，所以只留 ASCII，中文名进 id 的哈希里。 */
        private static String newId(String name) {
            StringBuilder slug = new StringBuilder();
            for (char c : name.toCharArray()) {
                if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9') {
                    slug.append(Character.toLowerCase(c));
                }
            }
            String ascii = slug.isEmpty() ? "server" : slug.substring(0, Math.min(24, slug.length()));
            return ascii + "-" + Integer.toHexString(name.hashCode() & 0x7FFFFFFF);
        }
    }
}
