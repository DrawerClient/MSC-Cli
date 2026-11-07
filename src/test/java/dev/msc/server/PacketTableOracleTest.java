package dev.msc.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「不为导表去下载制品，也不为导表替用户同意 EULA」这两道门。
 *
 * 判错一次的代价是 MSC 替用户做了一个他没说过的决定，所以每条分支都断言两句：
 * 一句话说到点上，而且**该不动的文件一个字节都不许动**（尤其是 eula.txt）。
 */
class PacketTableOracleTest {
    @TempDir
    Path serverDir;

    /** bundle 的选法受 {@code -Dmsc.server.jar} 影响（设了就一律认那一串）；测试要把这道门测真，先清掉。 */
    @org.junit.jupiter.api.BeforeEach
    void unpinServerJar() {
        realJar = System.getProperty("msc.server.jar");
        System.clearProperty("msc.server.jar");
    }

    @org.junit.jupiter.api.AfterEach
    void restoreServerJar() {
        if (realJar == null) {
            System.clearProperty("msc.server.jar");
        } else {
            System.setProperty("msc.server.jar", realJar);
        }
    }

    private String realJar;

    @Test
    void refusesWhenTheBundleIsNotOnDiskYet() throws Exception {
        Files.writeString(serverDir.resolve("eula.txt"), "eula=true\n", StandardCharsets.UTF_8);

        String blocker = PacketTableOracle.autoBootBlocker(
                new ServerLayout(serverDir, null, "测试合成"), profile());

        assertNotNull(blocker, "downloads/ 里没有这一版，必须拦下来");
        assertTrue(blocker.contains("不为了导表去下载"), blocker);
    }

    @Test
    void refusesWhenEulaIsNotAlreadyTrueAndDoesNotWriteIt() throws Exception {
        Path bundle = fakeBundle();

        String blocker = PacketTableOracle.autoBootBlocker(
                new ServerLayout(serverDir, bundle, "测试合成"), profile());

        assertNotNull(blocker, "eula.txt 还没 true，必须拦下来");
        assertTrue(blocker.contains("不代用户同意"), blocker);
        assertFalse(Files.exists(serverDir.resolve("eula.txt")),
                "拦下来的那一步不能顺手把 eula.txt 写出来");
    }

    @Test
    void allowsWhenBothFactsAreAlreadyOnDisk() throws Exception {
        Path bundle = fakeBundle();
        Files.writeString(serverDir.resolve("eula.txt"), "eula=true\n", StandardCharsets.UTF_8);

        assertNull(PacketTableOracle.autoBootBlocker(new ServerLayout(serverDir, bundle, "测试合成"), profile()),
                "制品已在盘上、eula.txt 已 true，门该过（过不过只由盘上现状说话，不由 MSC 的意愿说话）");
    }

    /** 「eula=false」和「文件不存在」是同一道门：都不能开服。 */
    @Test
    void refusesOnExplicitFalse() throws Exception {
        Path bundle = fakeBundle();
        Files.writeString(serverDir.resolve("eula.txt"), "# 用户还没看过\neula=false\n", StandardCharsets.UTF_8);

        assertNotNull(PacketTableOracle.autoBootBlocker(new ServerLayout(serverDir, bundle, "测试合成"), profile()));
    }

    private Path fakeBundle() throws Exception {
        Path downloads = Files.createDirectories(serverDir.resolve("downloads"));
        Path bundle = downloads.resolve("paper-" + profile().version() + "-999-测试假制品.jar");
        Files.writeString(bundle, "不是真 jar，只为让「已有制品」这道门认它存在", StandardCharsets.UTF_8);
        return bundle;
    }

    private static ServerProfile profile() {
        ServerProfile profile = new ServerProfile();
        profile.setVersion("1.21.11");
        return profile;
    }
}
