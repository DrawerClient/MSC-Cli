package dev.msc.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 包号表缓存的往返：写进去、读回来、逐包对得上；坏文件要落回「无表」而不是半张表。
 * 每一步都把日志原话留在列表里，断言失败时能看见是哪一句没说出来。
 */
class PacketTableStoreTest {
    @TempDir
    Path home;

    private String realHome;

    /** 缓存目录跟着 msc.home 走，测试把它指到临时目录；跑完复原，不留给别的用例。 */
    @org.junit.jupiter.api.BeforeEach
    void redirectHome() {
        realHome = System.getProperty("msc.home");
        System.setProperty("msc.home", home.toString());
    }

    @org.junit.jupiter.api.AfterEach
    void restoreHome() {
        if (realHome == null) {
            System.clearProperty("msc.home");
        } else {
            System.setProperty("msc.home", realHome);
        }
    }

    @Test
    void roundTripsEveryPacket() {
        List<String> log = new ArrayList<>();
        PacketTables written = new PacketTables();
        written.put("login", "CLIENTBOUND", 0x00, "minecraft:disconnect");
        written.put("login", "CLIENTBOUND", 0x02, "minecraft:game_type");
        written.put("login", "SERVERBOUND", 0x00, "minecraft:hello");
        written.put("game", "CLIENTBOUND", 0x30, "minecraft:login");
        written.put("game", "SERVERBOUND", 0x1d, "minecraft:move_player_pos");
        // 收侧与发侧同号不同名，缓存必须把两侧分开存
        written.put("game", "SERVERBOUND", 0x30, "minecraft:resource_pack");

        String saved = PacketTableStore.save(774, "1.21.11", written, log::add);
        assertTrue(saved.startsWith("缓存已写"), saved);

        PacketTables read = PacketTableStore.load(774, log::add);
        assertEquals(written.total(), read.total(), log.toString());
        assertEquals(Integer.valueOf(0x00), read.serverboundId("login", "minecraft:hello"));
        assertEquals(Integer.valueOf(0x30), read.serverboundId("game", "minecraft:resource_pack"));
        assertEquals(Integer.valueOf(0x1d), read.serverboundId("game", "minecraft:move_player_pos"));
        assertEquals("minecraft:login", read.clientboundName("game", 0x30));
        assertEquals("minecraft:disconnect", read.clientboundName("login", 0x00));
        assertEquals("minecraft:game_type", read.clientboundName("login", 0x02));
        assertTrue(log.stream().anyMatch(line -> line.contains("缓存命中")), log.toString());
    }

    @Test
    void missingCacheIsSaidPlainly() {
        List<String> log = new ArrayList<>();
        assertEquals(0, PacketTableStore.load(775, log::add).total());
        assertTrue(log.stream().anyMatch(line -> line.contains("不存在")), log.toString());

        PacketTableStore.Outcome outcome = PacketTableStore.tablesFor(775, "1.21.11", null, log::add);
        assertEquals(0, outcome.tables().total());
        assertTrue(outcome.source().contains("无表"), outcome.source());
    }

    @Test
    void headerThatDisagreesWithFileNameIsRefused() throws Exception {
        List<String> log = new ArrayList<>();
        Files.createDirectories(PacketTableStore.dir());
        Files.writeString(PacketTableStore.fileFor(774),
                "#msc-packet-tables protocol=777 version=假表\nlogin\tCLIENTBOUND\t0x00\t0\tminecraft:hello\n");
        assertEquals(0, PacketTableStore.load(774, log::add).total(), log.toString());
        assertTrue(log.stream().anyMatch(line -> line.contains("文件名与内容对不上")), log.toString());
    }

    @Test
    void unreadableRowsAreSkippedAndCounted() throws Exception {
        List<String> log = new ArrayList<>();
        Files.createDirectories(PacketTableStore.dir());
        Files.writeString(PacketTableStore.fileFor(774), "#msc-packet-tables protocol=774 version=1.21.11\n"
                + "只有三个字段\t啊\t哈\n"
                + "login\tCLIENTBOUND\t0x00\t不是数字\tminecraft:x\n"
                + "login\t随便什么\t0x01\t1\tminecraft:x\n"
                + "login\tCLIENTBOUND\t0x02\t2\tminecraft:good\n", java.nio.charset.StandardCharsets.UTF_8);
        PacketTables tables = PacketTableStore.load(774, log::add);
        assertEquals(1, tables.total(), log.toString());
        assertEquals("minecraft:good", tables.clientboundName("login", 2));
        assertTrue(log.stream().anyMatch(line -> line.contains("跳过 3 行读不懂的")), log.toString());
    }

    @Test
    void noLoaderFallsBackToCache() {
        List<String> log = new ArrayList<>();
        PacketTables written = new PacketTables();
        written.put("game", "SERVERBOUND", 0x1d, "minecraft:move_player_pos");
        PacketTableStore.save(774, "1.21.11", written, log::add);
        log.clear();

        PacketTableStore.Outcome outcome = PacketTableStore.tablesFor(774, "1.21.11", null, log::add);
        assertTrue(outcome.fromCache(), log.toString());
        assertEquals(Integer.valueOf(0x1d), outcome.tables().serverboundId("game", "minecraft:move_player_pos"));
        assertTrue(outcome.source().contains("缓存 "), outcome.source());
    }
}
