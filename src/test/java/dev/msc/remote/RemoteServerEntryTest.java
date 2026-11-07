package dev.msc.remote;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 远程条目的盘上往返：一条一个文件、按显示名排序、坏文件跳过而不带走旁边那条。
 *
 * 排序和命名规则要和焦点条目那套一致，否则用户在两个列表里看到的顺序不一样，会以为 MSC 记错了。
 */
class RemoteServerEntryTest {
    @TempDir
    Path home;

    private String realHome;

    /** 仓库目录跟着 msc.home 走，测试把它指到临时目录；跑完复原，不留给别的用例。 */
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
    void roundTripsNameHostAndPort() {
        RemoteServerEntry.Store store = RemoteServerEntry.Store.open();
        store.save(new RemoteServerEntry("测试服", "play.example.test", 25610));

        List<RemoteServerEntry> read = store.load();
        assertEquals(1, read.size(), read.toString());
        assertEquals("测试服", read.get(0).name());
        assertEquals("play.example.test", read.get(0).host());
        assertEquals(25610, read.get(0).port());
        assertEquals("play.example.test:25610", read.get(0).address());
        assertFalse(read.get(0).id().isBlank(), "落盘必须带上 id，不然下次改不了这一条");
    }

    /**
     * 中文名条目落盘时文件名只留 ASCII，散列顶位；**别名相同的两台服是两台服务器**，
     * 各占一个文件——只按别名散列的话后存的那条会把前一条静悄悄顶掉。
     */
    @Test
    void givesSameNamedEntriesSeparateFiles() throws Exception {
        RemoteServerEntry.Store store = RemoteServerEntry.Store.open();
        RemoteServerEntry first = new RemoteServerEntry("测试服", "a.example.test", 25565);
        RemoteServerEntry second = new RemoteServerEntry("测试服", "b.example.test", 25566);
        store.save(first);
        store.save(second);
        assertFalse(first.id().equals(second.id()), first.id() + " / " + second.id());

        try (var files = Files.list(store.directory())) {
            List<String> names = files.map(path -> path.getFileName().toString()).toList();
            assertEquals(2, names.size(), names.toString());
            // 中文别名进不了文件名，这一段只能看见 ASCII 前缀 + 散列
            assertTrue(names.stream().allMatch(name -> name.startsWith("remote-") && name.endsWith(".properties")),
                    names.toString());
        }
        List<String> hosts = store.load().stream().map(RemoteServerEntry::host).sorted().toList();
        assertEquals(List.of("a.example.test", "b.example.test"), hosts);
    }

    @Test
    void sortsByDisplayNameAndKeepsSeparateFiles() {
        RemoteServerEntry.Store store = RemoteServerEntry.Store.open();
        store.save(new RemoteServerEntry("Zeta", "z.example.test", 25565));
        store.save(new RemoteServerEntry("", "a.example.test", 25565));
        store.save(new RemoteServerEntry("Alpha", "b.example.test", 25565));

        List<String> shown = store.load().stream().map(RemoteServerEntry::displayName).toList();
        // 名字空着的那条用地址当显示名，不显示成一行空白；排序按字符串本义，大写在前
        assertEquals(List.of("Alpha", "Zeta", "a.example.test:25565"), shown);
    }

    /** 一条坏了不该带走整页：手改坏的文件跳掉，其余照旧列出来。 */
    @Test
    void skipsAnUnreadableFileButKeepsTheRest() throws Exception {
        RemoteServerEntry.Store store = RemoteServerEntry.Store.open();
        store.save(new RemoteServerEntry("好的那条", "ok.example.test", 25565));
        // Properties.load 认不出这个转义，抛的是 RuntimeException
        Files.writeString(store.directory().resolve("broken.properties"), "name=\\uZZZZ\n");

        List<RemoteServerEntry> read = store.load();
        assertEquals(1, read.size(), read.toString());
        assertEquals("好的那条", read.get(0).name());
    }

    @Test
    void deletesOneEntryWithoutTouchingTheOthers() {
        RemoteServerEntry.Store store = RemoteServerEntry.Store.open();
        RemoteServerEntry keep = new RemoteServerEntry("留下", "keep.example.test", 25565);
        RemoteServerEntry gone = new RemoteServerEntry("删掉", "gone.example.test", 25565);
        store.save(keep);
        store.save(gone);
        store.delete(gone);

        List<RemoteServerEntry> read = store.load();
        assertEquals(1, read.size(), read.toString());
        assertEquals("留下", read.get(0).name());
    }

    /** 端口那格读不懂就回默认端口：这一条只影响地址怎么写，不替用户猜一个别的号。 */
    @Test
    void fallsBackToTheDefaultPortOnJunkPortValues() {
        assertEquals(25565, RemoteServerEntry.from(properties("port", "abc")).port());
        assertEquals(25565, RemoteServerEntry.from(properties("port", "")).port());
        assertEquals(25565, RemoteServerEntry.from(properties("port", "0")).port());
        assertEquals(25565, RemoteServerEntry.from(properties("port", "70000")).port());
        assertEquals(25566, RemoteServerEntry.from(properties("port", " 25566 ")).port());
        assertEquals(25565, RemoteServerEntry.from(new java.util.Properties()).port());
    }

    private static java.util.Properties properties(String key, String value) {
        java.util.Properties properties = new java.util.Properties();
        properties.setProperty(key, value);
        return properties;
    }

    /** 名字空着时界面拿地址当名字，别显示成一行空白。 */
    @Test
    void showsTheAddressWhenTheNameIsEmpty() {
        assertEquals("h:1", new RemoteServerEntry(null, "h", 1).displayName());
        assertEquals("n", new RemoteServerEntry("n", "h", 1).displayName());
    }

    /**
     * 地址栏那一串的拆法：不带端口按默认端口，带端口只认最后一个冒号（这样 {@code [::1]:25565} 不会被劈开），
     * 三种写歪的各自说一句为什么，一律不落到「猜一个能连的」。
     */
    @Test
    void parsesTheAddressField() {
        assertEquals(new RemoteServerEntry.Address("mc.example.org", 25565, RemoteServerEntry.AddressProblem.NONE),
                RemoteServerEntry.parseAddress(" mc.example.org "));
        assertEquals(new RemoteServerEntry.Address("mc.example.org", 25600, RemoteServerEntry.AddressProblem.NONE),
                RemoteServerEntry.parseAddress("mc.example.org:25600"));
        assertEquals(new RemoteServerEntry.Address("[::1]", 25565, RemoteServerEntry.AddressProblem.NONE),
                RemoteServerEntry.parseAddress("[::1]:25565"));
        assertEquals(RemoteServerEntry.AddressProblem.BAD_PORT,
                RemoteServerEntry.parseAddress("mc.example.org:abc").problem());
        assertEquals(RemoteServerEntry.AddressProblem.BAD_PORT,
                RemoteServerEntry.parseAddress("mc.example.org:70000").problem());
        assertEquals(RemoteServerEntry.AddressProblem.BAD_PORT,
                RemoteServerEntry.parseAddress("mc.example.org:").problem());
        assertEquals(RemoteServerEntry.AddressProblem.NO_HOST, RemoteServerEntry.parseAddress("").problem());
        assertEquals(RemoteServerEntry.AddressProblem.NO_HOST, RemoteServerEntry.parseAddress(":25565").problem());
        assertEquals(RemoteServerEntry.AddressProblem.SPACES, RemoteServerEntry.parseAddress("a b:25565").problem());
    }

    /** 拆出来的地址要能一路存进盘再读回来，端口不能被「顺手」改成别的数。 */
    @Test
    void savesWhatTheAddressFieldSaid() {
        RemoteServerEntry.Store store = RemoteServerEntry.Store.open();
        RemoteServerEntry entry = new RemoteServerEntry();
        RemoteServerEntry.Address parsed = RemoteServerEntry.parseAddress("127.0.0.1:25610");
        entry.setHost(parsed.host());
        entry.setPort(parsed.port());
        store.save(entry);

        RemoteServerEntry read = store.load().get(0);
        assertEquals("127.0.0.1", read.host());
        assertEquals(25610, read.port());
        assertEquals("127.0.0.1:25610", read.displayName(), "没起别名时列表那一行就是地址本身");
    }

    /** 新建条目预填的默认名：没被占就原样给，占了就依次加 (1)、(2)，取第一个没被占的。 */
    @Test
    void numbersTheDefaultNamePastTheOnesAlreadyTaken() {
        assertEquals("Minecraft Server",
                RemoteServerEntry.uniqueDisplayName("Minecraft Server", List.of()));
        assertEquals("Minecraft Server (1)",
                RemoteServerEntry.uniqueDisplayName("Minecraft Server", List.of("Minecraft Server")));
        assertEquals("Minecraft Server (2)", RemoteServerEntry.uniqueDisplayName("Minecraft Server",
                List.of("Minecraft Server", "Minecraft Server (1)")));
        assertEquals("Minecraft Server (2)", RemoteServerEntry.uniqueDisplayName("Minecraft Server",
                List.of("Minecraft Server", "别的服", "Minecraft Server (1)")),
                "中间夹着别人的名字也要接着往后数");
        assertEquals("minecraft server",
                RemoteServerEntry.uniqueDisplayName("minecraft server", List.of("Minecraft Server")),
                "只差大小写就算两个名字：列表按这一串排序显示，界面上确实是两行");
    }

    /** 默认名一路走一遍：目录里存了一条 Minecraft Server，下一条就该是 (1)，而且真能各占一个文件。 */
    @Test
    void defaultNameSurvivesARealStore() {
        RemoteServerEntry.Store store = RemoteServerEntry.Store.open();
        List<String> taken = store.load().stream().map(RemoteServerEntry::name)
                .filter(existing -> !existing.isBlank()).toList();
        String first = RemoteServerEntry.uniqueDisplayName("Minecraft Server", taken);
        assertEquals("Minecraft Server", first);
        store.save(new RemoteServerEntry(first, "a.example.test", 25565));

        taken = store.load().stream().map(RemoteServerEntry::name)
                .filter(existing -> !existing.isBlank()).toList();
        String second = RemoteServerEntry.uniqueDisplayName("Minecraft Server", taken);
        assertEquals("Minecraft Server (1)", second);
        store.save(new RemoteServerEntry(second, "b.example.test", 25565));

        List<RemoteServerEntry> after = store.load();
        assertEquals(2, after.size(), "两条同名相近的条目不该互相顶掉");
        assertEquals(List.of("Minecraft Server", "Minecraft Server (1)"),
                after.stream().map(RemoteServerEntry::name).toList());
    }
}
