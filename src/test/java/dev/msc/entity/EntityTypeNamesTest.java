package dev.msc.entity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 实体类型表的底线与方块状态表一样：**认不出就报数字**。
 * 类型号是服务端注册表的下标，随版本变，所以跨版本的表必须整张作废，不能凑着用。
 */
class EntityTypeNamesTest {
    @TempDir
    Path home;

    private String realHome;

    @BeforeEach
    void redirectHome() {
        realHome = System.getProperty("msc.home");
        System.setProperty("msc.home", home.toString());
    }

    @AfterEach
    void restoreHome() {
        if (realHome == null) {
            System.clearProperty("msc.home");
        } else {
            System.setProperty("msc.home", realHome);
        }
    }

    /** 空表也要能用：{@code describe} 给出数字并说明表里没有。 */
    @Test
    void emptyTableReportsNumbers() {
        EntityTypeNames names = new EntityTypeNames();
        assertTrue(names.isEmpty());
        assertNull(names.name(12));
        assertEquals("实体类型 #12（表里没有）", names.describe(12));
        assertEquals("实体类型表 0 条（entity-types-774.tsv）", names.summary(774));
    }

    /** 空白的名字不算「查到了」——它一旦流进界面就是一个哑巴标签。 */
    @Test
    void blankNamesAreIgnored() {
        EntityTypeNames names = new EntityTypeNames();
        names.put(1, null);
        names.put(2, "   ");
        assertEquals(0, names.size());
        names.put(3, "  minecraft:cow  ");
        assertEquals("minecraft:cow", names.name(3));
        assertEquals("minecraft:cow #3", names.describe(3));
    }

    /** 写盘读回来，条目一个不少。 */
    @Test
    void roundTripsThroughTheCacheFile() throws Exception {
        List<String> log = new ArrayList<>();
        EntityTypeNames written = new EntityTypeNames();
        written.put(0, "minecraft:area_effect_cloud");
        written.put(42, "minecraft:cow");
        written.put(300, "minecraft:player");
        assertTrue(EntityTypeNames.save(774, written, log::add).startsWith("已写 entity-types-774.tsv（3 条，"),
                log.toString());
        EntityTypeNames read = EntityTypeNames.load(774, log::add);
        assertEquals(3, read.size());
        assertEquals("minecraft:cow #42", read.describe(42));
        assertTrue(Files.readString(EntityTypeNames.fileFor(774), StandardCharsets.UTF_8)
                .startsWith("#msc-entity-types protocol=774"));
    }

    /** 首行的协议号对不上 → 整张表作废并说明原因；读不懂的行只跳掉。 */
    @Test
    void mismatchedProtocolAndBadRows() throws Exception {
        List<String> log = new ArrayList<>();
        Path other = EntityTypeNames.fileFor(765);
        Files.createDirectories(other.getParent());
        Files.writeString(other, "#msc-entity-types protocol=774 total=1\n1\tminecraft:cow\n",
                StandardCharsets.UTF_8);
        assertTrue(EntityTypeNames.load(765, log::add).isEmpty());
        assertTrue(log.get(log.size() - 1).contains("对不上"), log.toString());

        Path file = EntityTypeNames.fileFor(774);
        Files.writeString(file, "#msc-entity-types protocol=774 total=2\n"
                + "1\tminecraft:cow\n"
                + "x\tminecraft:nope\n"
                + "只有一列\n", StandardCharsets.UTF_8);
        EntityTypeNames read = EntityTypeNames.load(774, log::add);
        assertEquals(1, read.size());
        assertFalse(read.isEmpty());
        assertTrue(log.get(log.size() - 1).contains("跳过 2 行"), log.toString());
    }
}
