package dev.msc.remote;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * status 读数这一层的底线：**「没这个字段」落成 null，界面上写「未解析」，绝不落成 0**。
 * 拿默认值顶上去，列表里就会凭空多出一台「0 人在线」的服务器，那是界面在撒谎。
 *
 * 单测打的是 {@link RemotePing#parseJson} —— 喂进去的就是原版服务端会回的那几串，不需要真连一台机器。
 */
class RemotePingTest {
    /**
     * 原版 1.21 一带的回包形状：字符串 description + players + version + favicon。
     * 这里用普通串接而不是文本块，是为了让 {@code \\u00a7} 这种转义留在 JSON 里、由 JSON 读手去解，
     * 而不是被 Java 编译器提前换成一个真字符。
     */
    @Test
    void readsAFullVanillaStylePayload() {
        byte[] png = {1, 2, 3, 4, 5};
        RemotePing reading = RemotePing.parseJson("{"
                + "\"version\":{\"name\":\"Paper 1.21.11\",\"protocol\":774},"
                + "\"players\":{\"max\":300,\"online\":2,\"sample\":[]},"
                + "\"description\":\"A\\u00a7bBungee\\nr\\nMotd\","
                + "\"favicon\":\"data:image/png;base64," + Base64.getEncoder().encodeToString(png) + "\"}",
                1234, "loopback");

        assertTrue(reading.ok(), reading.error());
        assertEquals("Paper 1.21.11", reading.versionName());
        assertEquals(774, reading.protocol());
        assertEquals(2, reading.online());
        assertEquals(300, reading.max());
        // 列表一行只有一格高：MOTD 里的换行摊成空格，别把行高顶歪
        assertEquals("A§bBungee r Motd", reading.motd());
        assertArrayEquals(png, reading.faviconPng());
        assertEquals(1234, reading.pingMicros());
        assertEquals("loopback", reading.channelLabel());
        // 原始 JSON 全量留着：界面上每一个解析出来的字，都要能回到这句原话上核对
        assertTrue(reading.json().contains("\"protocol\":774"), reading.json());
    }

    /** 组件树（新版字段叫 contents）摊成一行；MSC 翻不出人话的那段照实带 key 出场，不编文案。 */
    @Test
    void flattensComponentDescriptionsAndKeepsUntranslatableOnes() {
        assertEquals("红石，服务器", RemotePing.parseJson(
                "{\"description\":{\"text\":\"红\",\"extra\":[{\"text\":\"石\"},{\"text\":\"，服务器\"}]}}",
                0, "c").motd());
        assertEquals("ab", RemotePing.parseJson(
                "{\"description\":{\"text\":\"a\",\"contents\":[{\"text\":\"b\"}]}}", 0, "c").motd());
        assertEquals("[translate:multiplayer.player.joined|Steve]", RemotePing.parseJson(
                "{\"description\":{\"translate\":\"multiplayer.player.joined\",\"with\":[{\"text\":\"Steve\"}]}}",
                0, "c").motd());
    }

    /** 缺字段就是缺：字段是 null 但这条读数是成功的（服务端确实回了话）。 */
    @Test
    void leavesMissingFieldsNullInsteadOfGuessing() {
        RemotePing bare = RemotePing.parseJson("{}", 500, "b");
        assertTrue(bare.ok());
        assertNull(bare.versionName());
        assertNull(bare.protocol());
        assertNull(bare.online());
        assertNull(bare.max());
        assertNull(bare.motd());
        assertNull(bare.faviconPng());

        RemotePing odd = RemotePing.parseJson("{\"players\":{\"max\":20},\"version\":\"1.20.1\"}", 1, "p");
        assertNull(odd.online(), "没回 online 不能读成 0");
        assertEquals(20, odd.max());
        // 把 version 写成纯字符串的回包：名字和号一起「未解析」。
        // 从这串文字里抠出个版本名再配一个协议号，等于 MSC 自己编一台服务器的身份。
        assertNull(odd.versionName());
        assertNull(odd.protocol());
    }

    /** 数字字段只认数。服务端把人数写成字符串时不替它解读，那一格照样「未解析」。 */
    @Test
    void refusesNumbersWrittenAsStrings() {
        RemotePing reading = RemotePing.parseJson(
                "{\"version\":{\"name\":\"x\",\"protocol\":\"774\"},\"players\":{\"online\":\"3\",\"max\":20}}",
                1, "s");
        assertNull(reading.protocol());
        assertNull(reading.online());
        assertEquals(20, reading.max());
    }

    /** 图标脱不干净前缀、base64 认不出、解码后是空的 —— 三种都当「没有图标」，界面不许画假图。 */
    @Test
    void dropsUnusableFavicons() {
        assertNull(RemotePing.parseJson("{\"favicon\":\"not base64 ***\"}", 1, "f").faviconPng());
        assertNull(RemotePing.parseJson("{\"favicon\":\"\"}", 1, "f").faviconPng());
        assertNull(RemotePing.parseJson("{\"favicon\":\"data:image/png;base64,\"}", 1, "f").faviconPng());
        assertNull(RemotePing.parseJson("{\"favicon\":123}", 1, "f").faviconPng());
        // 没有 data: 前缀但整串是合法 base64 的老写法，照原样收
        assertArrayEquals("hi".getBytes(StandardCharsets.UTF_8),
                RemotePing.parseJson("{\"favicon\":\"aGk=\"}", 1, "f").faviconPng());
    }

    /** 空白组件与真没回 description 是同一格：界面上不该出现一行看不见的空字。 */
    @Test
    void treatsBlankDescriptionAsMissing() {
        assertNull(RemotePing.parseJson("{\"description\":\"\"}", 1, "d").motd());
        assertNull(RemotePing.parseJson("{\"description\":{\"text\":\"  \"}}", 1, "d").motd());
    }

    /** 回包读不懂时这一层直接抛，由 fetch 换成 error 那句话——半截结构不许往下走到界面。 */
    @Test
    void throwsOnHalfWrittenJson() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> RemotePing.parseJson("{\"players\":{\"online\"", 7, "u"));
        assertTrue(failure.getMessage().contains("读不懂"), failure.getMessage());
    }

    /** 地址空着的条目没东西可问：一句话说明为什么没有读数，而且一个包都不发。 */
    @Test
    void refusesToAskAboutAnEntryWithoutAHost() {
        RemotePing reading = RemotePing.fetch(new RemoteServerEntry("空条目", "", 25565), 774, 50);
        assertFalse(reading.ok());
        assertEquals("条目未填写地址，无可查询内容", reading.error());
        assertEquals(0, reading.pingMicros());
    }

    /** 端口上没人听（刚释放的本机临时端口，不碰任何外部主机）：error 是「连不上」或「超时」这一句，字段一律 null。 */
    @Test
    void reportsAPortThatIsNotListening() {
        RemotePing reading = RemotePing.fetch(
                new RemoteServerEntry("没人听", "127.0.0.1", dev.msc.util.DeadPort.free()), 774, 1500);
        assertFalse(reading.ok());
        assertTrue(reading.error().startsWith("无法连接（端口未监听或连接被拒）")
                || reading.error().startsWith("等待回包超时"), reading.error());
        assertNull(reading.versionName());
        assertNull(reading.faviconPng());
    }

    /** 服务端牌子只认它自己报出来的字：字段、版本名前缀、纯版本号三种来源，认不出就留 null。 */
    @Test
    void readsOnlyTheSoftwareTheServerPublished() {
        assertEquals("Paper", RemotePing.parseJson(
                "{\"version\":{\"name\":\"1.21.4\"},\"software\":\"Paper\"}", 1, "s").software());
        assertEquals("Purpur", RemotePing.parseJson(
                "{\"version\":{\"name\":\"Purpur 1.21.4-2000\"}}", 1, "s").software());
        assertEquals("Vanilla", RemotePing.parseJson(
                "{\"version\":{\"name\":\"1.21.4\"}}", 1, "s").software());
        assertEquals("Paper", RemotePing.parseJson(
                "{\"version\":{\"name\":\"1.21.4\"},\"brand\":{\"name\":\"Paper\"}}", 1, "s").software());
        // 焦点服务端报的是 PaperFocus，不能被前缀匹配吃掉退化成 Paper
        assertEquals("PaperFocus", RemotePing.parseJson(
                "{\"version\":{\"name\":\"PaperFocus 1.21.11\"}}", 1, "s").software());
        assertEquals("Paper", RemotePing.parseJson(
                "{\"version\":{\"name\":\"Paper 1.21.11\"}}", 1, "s").software());
        assertEquals("Leaves", RemotePing.parseJson(
                "{\"version\":{\"name\":\"Leaves 1.21.4\"}}", 1, "s").software());
        assertNull(RemotePing.parseJson("{\"version\":{\"name\":\"RedStone 1.21\"}}", 1, "s").software(),
                "没在 KNOWN_BRANDS 里的自造牌子不该被猜成某个已知的服务端");
        assertNull(RemotePing.parseJson("{}", 1, "s").software());
    }

    /** 公布的玩家名照回包顺序原样列出；没有 sample 就是空表，不拿 online 那个数编出几个名字。 */
    @Test
    void listsThePublishedPlayerNames() {
        assertEquals(List.of("Steve", "Alex"), RemotePing.parseJson(
                "{\"players\":{\"online\":2,\"max\":20,\"sample\":[{\"name\":\"Steve\"},{\"name\":\"Alex\"}]}}",
                1, "p").playerNames());
        assertEquals(List.of(), RemotePing.parseJson("{\"players\":{\"online\":2,\"max\":20}}", 1, "p")
                .playerNames());
        assertEquals(List.of(), RemotePing.parseJson("{\"players\":{\"sample\":\"Steve\"}}", 1, "p")
                .playerNames());
        assertEquals(List.of("Steve"), RemotePing.parseJson(
                "{\"players\":{\"sample\":[{\"name\":\"Steve\"},{\"name\":\"  \"}]}}", 1, "p").playerNames());
    }

    /** players 整个缺失时 online/max 都是 null，但这条读数仍然是成功的——服务端确实回了话。 */
    @Test
    void countsAMissingPlayersObjectAsAnsweredButUnread() {
        RemotePing reading = RemotePing.parseJson("{\"version\":{\"name\":\"1.21\",\"protocol\":774}}", 3, "v");
        assertTrue(reading.ok());
        assertNull(reading.online());
        assertNotNull(reading.json());
    }
}
