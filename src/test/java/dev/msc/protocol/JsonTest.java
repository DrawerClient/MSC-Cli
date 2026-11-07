package dev.msc.protocol;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * status 回包与以后的会话回话都靠这一个读手，外面没有第三方 JSON 库兜着。
 *
 * 所以断言的方向是「读不懂要抛，不许返回半截结构」：半截结构会一路传到界面上，
 * 变成一条看不出是服务端没写、还是 MSC 读丢了的字。
 */
class JsonTest {
    @Test
    void readsNestedObjectsArraysAndEscapes() {
        Map<String, Object> root = Json.readObject("""
                {"description":"a\\nb\\u00e9\\t\\"q\\"","players":{"online":3,"sample":["x",{"y":1.5}]},\
                "enforcesSecureChat":false,"mods":null}""");
        assertEquals("a\nb\u00e9\t\"q\"", root.get("description"));
        assertTrue(root.get("players") instanceof Map && root.get("version") == null, root.toString());
        Map<?, ?> players = (Map<?, ?>) root.get("players");
        assertEquals(3L, players.get("online"));
        List<?> sample = (List<?>) players.get("sample");
        assertEquals("x", sample.get(0));
        assertEquals(1.5, ((Map<?, ?>) sample.get(1)).get("y"));
        assertEquals(Boolean.FALSE, root.get("enforcesSecureChat"));
        assertTrue(root.containsKey("mods"));
        assertNull(root.get("mods"));
    }

    /** 空对象与空数组是服务端会真写出来的东西，不能读成 null。 */
    @Test
    void readsEmptyContainers() {
        assertEquals(Map.of(), Json.readObject("{}"));
        assertEquals(List.of(), Json.read("[ ]"));
        assertEquals(List.of(1L, 2L), Json.read("[1, 2]"));
    }

    @Test
    void rejectsMalformedInput() {
        assertThrows(IllegalArgumentException.class, () -> Json.readObject("{"));
        assertThrows(IllegalArgumentException.class, () -> Json.read("{\"a\":"));
        assertThrows(IllegalArgumentException.class, () -> Json.read("{\"a\":tru}"));
        assertThrows(IllegalArgumentException.class, () -> Json.read("{} trailing"));
        assertThrows(IllegalArgumentException.class, () -> Json.read("[1,]"));
        assertThrows(IllegalArgumentException.class, () -> Json.read("{'a':1}"));
    }

    /** 抛出来的那句要带字符位置，否则对着几百字节的原始 JSON 无从下手。 */
    @Test
    void failureSaysWhere() {
        IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> Json.readObject("{\"a\": # }"));
        assertTrue(failure.getMessage().contains("第"), failure.getMessage());
    }

    /** describe 是报错时用的形状名，不是把值再拼一遍：原值本来就在日志里，拼一遍只会拼错。 */
    @Test
    void describesTheShapeOfAValue() {
        assertEquals("空值", Json.describe(null));
        assertEquals("数或布尔", Json.describe(12L));
        assertEquals("数或布尔", Json.describe(Boolean.TRUE));
        assertEquals("字符串", Json.describe("a\nb"));
        assertEquals("数组", Json.describe(List.of(1L, "x")));
        assertEquals("对象", Json.describe(Map.of("k", 1L)));
    }

    /** 顶层是数组/字符串时 readObject 的这句话要能看出服务端回了个什么。 */
    @Test
    void saysWhenTopLevelIsNotAnObject() {
        IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> Json.readObject("\"just a motd\""));
        assertEquals("顶层不是对象，是字符串", failure.getMessage());
    }
}
