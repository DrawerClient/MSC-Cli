package dev.msc.block;

import dev.msc.protocol.packet.PacketBuffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 方块状态表的底线是「**没灌表也能用，但绝不猜名字**」：
 * 空表要报数字、协议号对不上要退回空表、灌进去的属性要按原顺序读回来。
 * 缓存目录一律指到临时目录，不碰本机真那份。
 */
class BlockStatesTest {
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

    /** 表里没这枚 id：照样给得出对象，只是 known() 为假、描述是数字。 */
    @Test
    void emptyTableReportsNumbers() {
        BlockStates states = new BlockStates();
        assertTrue(states.isEmpty());
        assertFalse(states.lookup(34).known());
        assertEquals("方块状态 #34（表里没有）", states.describe(34));
        assertEquals("方块状态表 0 条（blockstates-774.tsv）", states.summary(774));
    }

    /** 写盘再读回来：名字、属性、属性顺序都得在（顺序乱掉的话同一张表每次都不一样）。 */
    @Test
    void roundTripsNameAndProperties() throws Exception {
        List<String> log = new ArrayList<>();
        BlockStates written = new BlockStates();
        Map<String, String> stairs = new LinkedHashMap<>();
        stairs.put("facing", "east");
        stairs.put("half", "top");
        stairs.put("waterlogged", "false");
        written.put(0, "minecraft:air", Map.of());
        written.put(1, "minecraft:stone", Map.of());
        written.put(256, "minecraft:oak_stairs", stairs);
        assertTrue(BlockStates.save(774, written, log::add).startsWith("已写 blockstates-774.tsv（3 条，"), log.toString());

        BlockStates read = BlockStates.load(774, log::add);
        assertEquals(3, read.size());
        assertEquals("minecraft:air #0", read.describe(0));
        assertEquals("minecraft:oak_stairs #256[facing=east,half=top,waterlogged=false]", read.describe(256));
        assertTrue(log.get(log.size() - 1).contains("命中"), log.toString());
        String text = Files.readString(BlockStates.fileFor(774), StandardCharsets.UTF_8);
        assertTrue(text.startsWith("#msc-block-states protocol=774"), text.substring(0, 40));
        assertTrue(text.contains("total=3"), text);
    }

    /** 首行 protocol 与要读的对不上 → 空表，并说一句为什么。 */
    @Test
    void mismatchedProtocolFallsBackToAnEmptyTable() throws Exception {
        List<String> log = new ArrayList<>();
        Path file = BlockStates.fileFor(765);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#msc-block-states protocol=774 written=2026-12-02 00:00:00 total=1\n"
                + "1\tminecraft:stone\t\n", StandardCharsets.UTF_8);
        BlockStates other = BlockStates.load(765, log::add);
        assertTrue(other.isEmpty());
        assertTrue(log.get(log.size() - 1).contains("对不上"), log.toString());
    }

    /** 读不懂的行（id 不是数、只有两列）跳掉，别把整张表带崩，也不半路停下。 */
    @Test
    void unreadableRowsAreSkippedNotFatal() throws Exception {
        List<String> log = new ArrayList<>();
        Path file = BlockStates.fileFor(774);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#msc-block-states protocol=774 written=2026-12-02 00:00:00 total=2\n"
                + "1\tminecraft:stone\t\n"
                + "不是一行数\n"
                + "x\tminecraft:wrong\n"
                + "2\tminecraft:dirt\taxis=1\n", StandardCharsets.UTF_8);
        BlockStates states = BlockStates.load(774, log::add);
        assertEquals(2, states.size());
        assertEquals("minecraft:dirt #2[axis=1]", states.describe(2));
        assertTrue(log.get(log.size() - 1).contains("跳过 2 行"), log.toString());
    }

    /** 表里没有的文件：一句话说明「还没灌过表」，而不是抛异常。 */
    @Test
    void missingCacheFileIsReportedAsSuch() {
        List<String> log = new ArrayList<>();
        assertTrue(BlockStates.load(774, log::add).isEmpty());
        assertTrue(log.get(0).contains("不存在"), log.toString());
    }

    /** 属性段的写与读要互为逆运算，缺 {@code =} 的碎片不能变成键。 */
    @Test
    void propertyTextParsesBack() {
        Map<String, String> parsed = BlockState.parseProperties("facing=north, half=bottom ,坏行,");
        assertEquals(2, parsed.size(), "「坏行」没有 = 号，不算一项属性");
        assertEquals("north", parsed.get("facing"));
        assertEquals("bottom", parsed.get("half"), "键值两端的空格要削掉");
        assertEquals("facing=north,half=bottom",
                BlockState.named(9, "minecraft:wall", parsed).propertyText());
        assertEquals("minecraft:wall #9[facing=north,half=bottom]",
                BlockState.named(9, "minecraft:wall", parsed).describe());
        assertTrue(BlockState.unknown(9).describe().contains("表里没有"));
        assertTrue(BlockState.parseProperties("").isEmpty());
    }

    /** {@code block_update} 解出来的一行：坐标带括号，状态认不出就报数字。 */
    @Test
    void changeLineUsesTheTableItIsGiven() {
        BlockChange change = new BlockChange(new PacketBuffer.BlockPosition(100, 64, -200), 256);
        assertEquals("(100, 64, -200) -> 方块状态 #256（表里没有）", change.describe(new BlockStates()));
        BlockStates states = new BlockStates();
        states.put(256, "minecraft:oak_stairs", Map.of("facing", "east"));
        assertEquals("(100, 64, -200) -> minecraft:oak_stairs #256[facing=east]", change.describe(states));
        assertEquals("minecraft:oak_stairs #256[facing=east]",
                change.state(states).describe());
    }
}
