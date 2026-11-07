package dev.msc.server;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/**
 * 按配置改写 server.properties。焦点玩家要能进服、自研客户端要能发聊天，靠的就是这里写下去的开关。
 *
 * 焦点玩家的权限不在这个文件里，也不在 ops.json 里 —— 那是焦点客户端连上之后往服务端内存里临时加的，
 * 这里只管服务端自己的开关。
 */
public final class ServerPropertiesTuner {
    public static Properties apply(MscServerConfig config) throws IOException {
        Path file = config.serverDir().resolve("server.properties");
        Properties props = new Properties();
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                props.load(reader);
            }
        }

        props.setProperty("server-port", Integer.toString(config.port()));
        props.setProperty("online-mode", Boolean.toString(config.onlineMode()));
        props.setProperty("enforce-secure-profile", Boolean.toString(config.enforceSecureProfile()));
        if (config.motd() != null) {
            props.setProperty("motd", config.motd());
        }
        // 服务端设置界面里那个「游戏模式」写的就是这一行；Paper 认的是 survival/creative/adventure/spectator
        if (config.gameMode() != null && !config.gameMode().isBlank()) {
            props.setProperty("gamemode", config.gameMode());
        }
        // 服务端设置页上其余那些项：键就是 server.properties 里的键名，值原样写。
        // 上面几个字段已经各自占了一行，这里不让它们越过去互相覆盖。
        for (Map.Entry<String, String> option : config.options().entrySet()) {
            if (config.ownedKeys().contains(option.getKey())) {
                continue;
            }
            if (option.getValue() == null || option.getValue().isBlank()) {
                props.remove(option.getKey());
                continue;
            }
            props.setProperty(option.getKey(), option.getValue());
        }

        Files.createDirectories(file.getParent());
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            props.store(writer, "由 MSC 服务器运行模式写入");
        }
        return props;
    }

    /**
     * eula.txt 的真值。服务端自己也会读这个文件，但 MSC 必须在开服前先看一眼：
     * 界面没勾过就不能替用户写 true，这是产品底线，不是防呆。
     */
    public static boolean eulaAccepted(Path serverDir) {
        Path file = serverDir.resolve("eula.txt");
        if (!Files.isRegularFile(file)) {
            return false;
        }
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException unreadable) {
            return false;
        }
        return Boolean.parseBoolean(props.getProperty("eula", "false").trim());
    }

    /** 只在用户已经于界面勾选过 EULA 之后调用；写的是用户自己的决定，不是 MSC 的决定。 */
    public static void acceptEula(Path serverDir) throws IOException {
        Path file = serverDir.resolve("eula.txt");
        Files.createDirectories(serverDir);
        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            writer.write("# 由 MSC 焦点服务端写入，来源是界面上的 EULA 勾选\n");
            writer.write("eula=true\n");
        }
    }

    private ServerPropertiesTuner() {
    }
}
