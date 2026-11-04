package dev.msc.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * server.properties 与 eula.txt 的写侧。
 * 焦点玩家的权限不在这里 —— 那是焦点客户端连上之后往服务端内存里临时加的，ops.json 全程不写，
 * 所以这里也要盯着：起服流程不许凭空造出一个 ops.json 来。
 */
class ServerPropertiesTunerTest {
    @TempDir
    Path dir;

    private MscServerConfig config(int port, boolean onlineMode, boolean secureProfile,
                                   String motd, String gameMode, Map<String, String> options) {
        return new MscServerConfig(dir, dir.resolve("paper.jar"), port, onlineMode, secureProfile,
                motd, gameMode, options);
    }

    /** 界面那三个开关落到具体键名上，一个都不能拼错 —— 拼错了服务端只会默默用默认值。 */
    @Test
    void writesTheThreeSwitchesThatDecideWhoCanJoin() throws IOException {
        Properties props = ServerPropertiesTuner.apply(config(25601, false, false, null, null, Map.of()));

        assertEquals("25601", props.getProperty("server-port"));
        assertEquals("false", props.getProperty("online-mode"));
        assertEquals("false", props.getProperty("enforce-secure-profile"));
        String raw = Files.readString(dir.resolve("server.properties"), StandardCharsets.UTF_8);
        assertTrue(raw.contains("server-port=25601"), raw);
    }

    /** motd 和游戏模式为 null 时是「不改」，不是「清空」：上一轮写下去的值要留着。 */
    @Test
    void nullMeansLeaveTheExistingLineAlone() throws IOException {
        ServerPropertiesTuner.apply(config(25565, false, true, "焦点试验台", "creative", Map.of()));
        Properties props = ServerPropertiesTuner.apply(config(25565, false, true, null, null, Map.of()));

        assertEquals("焦点试验台", props.getProperty("motd"));
        assertEquals("creative", props.getProperty("gamemode"));
    }

    /**
     * 服务端设置页上那些直写项：空白值等于「交回服务端默认」，所以要把这一行删掉；
     * 已经被上面几个字段占下的键则越不过去，免得界面和日志对不上。
     */
    @Test
    void extraOptionsWriteAndClearButNeverHijackOwnedKeys() throws IOException {
        Map<String, String> options = new LinkedHashMap<>();
        options.put("view-distance", "12");
        options.put("max-players", "");
        options.put("server-port", "12345");
        ServerPropertiesTuner.apply(config(25599, false, false, null, null, options));

        Properties props = new Properties();
        try (var reader = Files.newBufferedReader(dir.resolve("server.properties"), StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        assertEquals("12", props.getProperty("view-distance"));
        assertFalse(props.stringPropertyNames().contains("max-players"), "空白项该删掉而不是写个空值");
        assertEquals("25599", props.getProperty("server-port"), "附加项不许越过界面字段那一行");
    }

    /** 焦点玩家权限走内存，不该有人在这儿造 ops.json。 */
    @Test
    void startingTheServerNeverTouchesTheOperatorsFile() throws IOException {
        ServerPropertiesTuner.apply(config(25565, false, false, null, "survival",
                Map.of("level-type", "minecraft\\flat")));

        assertFalse(Files.exists(dir.resolve("ops.json")), "临时提权不该落下磁盘文件");
    }

    /** 没这个文件、文件读坏、写的是 false，三种都算没同意 —— 起服前 MSC 只看真值。 */
    @Test
    void eulaIsOnlyTrueWhenTheFileSaysSo() throws IOException {
        assertFalse(ServerPropertiesTuner.eulaAccepted(dir));

        Files.writeString(dir.resolve("eula.txt"), "eula=false\n", StandardCharsets.UTF_8);
        assertFalse(ServerPropertiesTuner.eulaAccepted(dir));

        Files.writeString(dir.resolve("eula.txt"), "# 注释\neula = true \n", StandardCharsets.UTF_8);
        assertTrue(ServerPropertiesTuner.eulaAccepted(dir));
    }

    /** 勾了才写：这一行代表的是用户的决定，MSC 只在被明确要求时代笔。 */
    @Test
    void acceptEulaWritesTrueAndNothingElse() throws IOException {
        assertFalse(ServerPropertiesTuner.eulaAccepted(dir));
        ServerPropertiesTuner.acceptEula(dir);

        assertTrue(ServerPropertiesTuner.eulaAccepted(dir));
        assertTrue(Files.readString(dir.resolve("eula.txt"), StandardCharsets.UTF_8).contains("eula=true"));
    }

    /** 目录还没建（第一次起服就是这样）时也要能写下去，且只写 properties 这一个文件。 */
    @Test
    void createsTheServerDirectoryWhenItIsMissing() throws IOException {
        Path deeper = dir.resolve("profiles/deep/server");
        Properties props = ServerPropertiesTuner.apply(new MscServerConfig(deeper,
                deeper.resolve("paper.jar"), 25566, false, false, null, null, Map.of()));

        assertTrue(Files.isRegularFile(deeper.resolve("server.properties")));
        assertEquals("25566", props.getProperty("server-port"));
        assertFalse(Files.exists(deeper.resolve("eula.txt")), "eula 不该被顺手写");
    }
}
