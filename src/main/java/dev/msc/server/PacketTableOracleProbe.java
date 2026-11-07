package dev.msc.server;

import dev.msc.protocol.MinecraftVersions;
import dev.msc.protocol.PacketTableStore;
import dev.msc.protocol.PacketTables;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 导表这一件事的端到端探针：门框的三条分支各来一次，然后**真启动一次服务器**把表抄进缓存。
 *
 * 前三分支都不开服，用的是临时目录里合成的布局，为的是把「MSC 不当旁观者」那两条门
 * （制品已在盘上、eula.txt 已 true）的拒绝原话打出来 —— 这两条一旦写错，代价是 MSC 替用户
 * 下载制品或替他同意 EULA，界面看不出来，只有这种假目录能逼出来。
 * 第四条走真目录：门过了，于是真的开服、真的读注册表、真的落缓存、真的停服。
 *
 * 跑法：{@code ./gradlew runPacketTableOracleProbe}（界面开着时加 {@code -x jar}）。
 * 这条任务**不设** {@code -Dmsc.server.jar}：设了的话 bundle 一律认那一串，
 * 「downloads/ 里有没有这一版」这道门就永远测不到。
 */
public final class PacketTableOracleProbe {
    /** 开服之后 System.out 已经是服务端的 tee，探针的话走这根开服前抓住的管子。 */
    private static final PrintStream OUT = System.out;

    private PacketTableOracleProbe() {
    }

    public static void main(String[] args) throws Exception {
        OUT.println("[导表探针] msc.home = " + System.getProperty("msc.home")
                + " → 缓存目录 = " + PacketTableStore.dir().toAbsolutePath().normalize());
        OUT.println("[导表探针] 缓存目录现有 = " + listing(PacketTableStore.dir()));
        ServerInstance instance = new ServerInstance();
        OUT.println("[导表探针] 布局 = " + instance.layout().describe());

        gateEvidence(instance.layout());
        // 先把这一版的缓存删掉：留着的话分不清是这次导出来的，还是上一次跑到半路落下的
        Path cacheFile = PacketTableStore.fileFor(MinecraftVersions.DEFAULT.protocol());
        OUT.println("[导表探针] 导表前先删掉缓存 " + cacheFile.getFileName() + " -> "
                + (Files.deleteIfExists(cacheFile) ? "删了" : "本来就没有")
                + "；删完缓存目录 = " + listing(PacketTableStore.dir()));

        ServerProfile profile = oracleProfile();
        OUT.println("[导表探针] 条目 = " + profile.summary());
        long startedAt = System.currentTimeMillis();
        String verdict = PacketTableOracle.export(instance, profile,
                line -> OUT.println("[导表探针] " + line));
        OUT.println("[导表探针] export() -> " + verdict);
        OUT.println("[导表探针] export() 耗时 = " + (System.currentTimeMillis() - startedAt) + " 毫秒"
                + "；结束后 phase = " + instance.status().phase().label() + " - "
                + instance.status().headline());
        OUT.println("[导表探针] 导表后缓存目录 = " + listing(PacketTableStore.dir()));

        // 表落盘之后按「手上没有 loader」那条路读回来，查 MSC 要发的包 —— 缓存的用处就在这一步
        PacketTables backFromCache = PacketTableStore.tablesFor(MinecraftVersions.DEFAULT.protocol(),
                MinecraftVersions.DEFAULT.id(), null,
                line -> OUT.println("[导表探针] " + line)).tables();
        OUT.println("[导表探针] 无 loader 读回来 " + backFromCache.total() + " 个；game:move_player_pos = "
                + hexId(backFromCache, "game", "minecraft:move_player_pos")
                + " - game:player_command = " + hexId(backFromCache, "game", "minecraft:player_command")
                + " - login:hello = " + hexId(backFromCache, "login", "minecraft:hello"));
        finish(0);
    }

    /** 查号结果按十六进制念，和日志里那些帧一个写法。 */
    private static String hexId(PacketTables tables, String state, String name) {
        Integer id = tables.serverboundId(state, name);
        return id == null ? "表中无" : "0x" + Integer.toHexString(id);
    }

    /**
     * 门框的三条分支：缺制品、有制品但 eula 没勾、两条都过。
     * 第三条只验「门过了」，不拿假 jar 去开服 —— 那条会炸在 paperclip 上，炸出来的结论和门无关。
     */
    private static void gateEvidence(ServerLayout real) throws Exception {
        // 工作目录是 server/，所以合成目录的位置由构建脚本给绝对路径，别在这儿拼相对路径
        Path scratch = Path.of(System.getProperty("msc.probe.scratch", "build/msc-oracle-probe"));
        deleteTree(scratch);
        ServerProfile profile = oracleProfile();

        Path bare = scratch.resolve("bare");
        Files.createDirectories(bare);
        OUT.println("[导表探针] 门框一（downloads/ 空的目录）autoBootBlocker = "
                + PacketTableOracle.autoBootBlocker(new ServerLayout(bare, null, "探针合成：空目录"), profile));

        Path noEula = scratch.resolve("no-eula");
        Path jars = Files.createDirectories(noEula.resolve("downloads"));
        Path fake = jars.resolve("paper-" + profile.version() + "-999-探针假制品.jar");
        Files.writeString(fake, "不是真 jar，只为让「已有制品」这道门认它存在", StandardCharsets.UTF_8);
        OUT.println("[导表探针] 门框二（有 " + fake.getFileName() + "，盘上没 eula.txt）autoBootBlocker = "
                + PacketTableOracle.autoBootBlocker(new ServerLayout(noEula, fake, "探针合成：有制品没同意"),
                profile));
        OUT.println("[导表探针]   这一条 MSC 有没有替用户写 eula.txt = "
                + (Files.exists(noEula.resolve("eula.txt")) ? "写了（错）" : "没写（对）"));

        Files.writeString(noEula.resolve("eula.txt"), "eula=true\n", StandardCharsets.UTF_8);
        OUT.println("[导表探针] 门框三（同一目录，把 eula.txt 改成 true 之后）autoBootBlocker = "
                + PacketTableOracle.autoBootBlocker(new ServerLayout(noEula, fake, "探针合成：两条都过"), profile)
                + "（null=门过了；不拿假 jar 去开服，真开服走下面那条）");

        OUT.println("[导表探针] 真目录的 autoBootBlocker = " + PacketTableOracle.autoBootBlocker(real, profile)
                + "（null=门过了，下面真起一次服）");
    }

    /** 探针条目：自己的端口与名字，不碰用户已有条目；EULA 这一勾等价于用户在界面上点过。 */
    private static ServerProfile oracleProfile() {
        ServerProfile profile = new ServerProfile();
        profile.setId("packet-table-oracle-probe");
        profile.setName("导表探针服务端");
        profile.setPort(Integer.getInteger("msc.probe.port", 25587));
        profile.setHeapMb(1024);
        profile.setFocusPlayer("MscOraclePlayer");
        profile.setAutoJoinFocusPlayer(false);
        profile.setFocusPlayerOp(false);
        profile.setOnlineMode(false);
        profile.setEnforceSecureProfile(false);
        profile.setEulaAccepted(true);
        return profile;
    }

    private static String listing(Path dir) {
        if (!Files.isDirectory(dir)) {
            return "目录还不存在";
        }
        List<String> names = new ArrayList<>();
        try (var files = Files.list(dir)) {
            files.forEach(path -> names.add(path.getFileName() + "(" + path.toFile().length() + " 字节)"));
        } catch (Exception unreadable) {
            return "列不出来：" + unreadable;
        }
        names.sort(String::compareTo);
        return names.toString();
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void finish(int code) {
        System.exit(code);
    }
}
