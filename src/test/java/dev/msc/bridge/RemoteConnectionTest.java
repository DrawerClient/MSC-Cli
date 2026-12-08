package dev.msc.bridge;

import dev.msc.protocol.PacketTableStore;
import dev.msc.remote.RemotePing;
import dev.msc.remote.RemoteServerEntry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 万用客户端在**连不出去**的时候必须说什么。
 *
 * 和 {@code LocalPlayerGatewayTest} 管的是同一类事，但分支不一样：远程这边没有进程内的服务端对象，
 * 协议号只能从 {@code status} 回包里拿，包号表只能从盘上缓存读 —— 所以「问不到 status」
 * 「版本没登记」「这版没有 configuration 阶段」「盘上没导过表」都得当场拒掉并把原因说全，
 * 而不是发一半字节然后装作玩家已经在里面了。
 *
 * 全部用例都不起服务端：{@code msc.home} 指到临时目录，所以永远碰不到本机真导过的那张表；
 * 需要走到 socket 那一层时用的是 127.0.0.1 上一个没开的端口，拒得很快，也不碰任何真实机器。
 */
class RemoteConnectionTest {
    @TempDir
    java.nio.file.Path home;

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

    /** 没开服的本地端口，向系统要一个临时号：钉死在固定号上会被本机真开着的服顶掉。 */
    private final int deadPort = dev.msc.util.DeadPort.free();

    /** 走到 socket 那一层的用例只会拿到「拒绝连接」，不会碰到任何真实机器。 */
    private RemoteServerEntry deadEntry() {
        return new RemoteServerEntry("测试用远程条目", "127.0.0.1", deadPort);
    }

    /**
     * 手造的 status 读数，只填这条分支要看的那几个字：版本自报、牌子、协议号。
     * 其余字段留空 —— 界面读它们的时候会当成「服务端没公布」，正是手造数据该有的样子。
     */
    private static RemotePing status(String versionName, String software, int protocol) {
        return new RemotePing(null, versionName, software, protocol, null, null, List.of(), null, null,
                0, "", "status");
    }

    @Test
    void refusesWithoutAnAddressAndSaysNothingWasAsked() {
        List<String> log = new ArrayList<>();
        RemoteConnection connection = new RemoteConnection(log::add);

        String result = connection.join(new RemoteServerEntry("空的", "", 25565), null, "Tester");

        assertTrue(result.contains("条目未填写地址"), result);
        assertEquals("未指定条目", connection.targetLine(), "没问过任何机器，就不能摆出一台的目标行");
        assertEquals("未连接", connection.describe());
        assertTrue(log.isEmpty(), "地址都没填，不该已经动手连接：" + log);
    }

    /** 列表页没查过：先自己问一次 status，问不到就把「哪台机器、协议号没取到」留在目标行上。 */
    @Test
    void asksStatusItselfAndReportsWhatItHeard() {
        RemoteConnection connection = new RemoteConnection(line -> {
        });

        String result = connection.join(deadEntry(), null, "Tester");

        assertTrue(result.startsWith("远程客户端未连接："), result);
        assertTrue(result.contains("刷新"), "该指回「刷新」按钮看清这台机器的回话：" + result);
        assertTrue(connection.targetLine().contains("协议号未取到"), connection.targetLine());
        assertFalse(connection.connected());
    }

    /** 协议号没登记就是握手不了的号，不拿 774 的表去握另一版的手；把知道的版本一并说出去。 */
    @Test
    void refusesUnregisteredProtocolAndListsWhatItKnows() {
        RemoteConnection connection = new RemoteConnection(line -> {
        });

        String result = connection.join(deadEntry(), status("1.9", "Paper", 999), "Tester");

        assertTrue(result.contains("协议号 MSC 未登记"), result);
        assertTrue(result.contains("已登记"), result);
        assertTrue(result.contains("1.21.11=774"), result);
        assertTrue(connection.targetLine().contains("未登记"), connection.targetLine());
        assertEquals("未连接", connection.describe());
    }

    /** 1.20.2 才有 configuration 阶段；更早的版本是另一条状态机，MSC 没覆盖，说清楚而不硬上。 */
    @Test
    void refusesVersionsWithoutAConfigurationPhase() {
        RemoteConnection connection = new RemoteConnection(line -> {
        });

        String result = connection.join(deadEntry(), status("1.20.1", "Paper", 763), "Tester");

        assertTrue(result.contains("没有 configuration 阶段"), result);
        assertTrue(result.contains("1.20.1（协议 763）"), result);
        assertFalse(connection.connected());
    }

    /**
     * 登记过但 play 布局还没逐包核对的版本：先照实警告，再因为盘上没表而拒。
     * 两条都要在场 —— 少了前一句，用户会以为拒的原因是「这版完全没支持」。
     */
    @Test
    void warnsBeforeTheTableRefusalWhenThePlayLayoutIsUnverified() {
        List<String> log = new ArrayList<>();
        RemoteConnection connection = new RemoteConnection(log::add);

        String result = connection.join(deadEntry(), status("1.21", "Paper", 767), "Tester");

        assertTrue(log.stream().anyMatch(line -> line.contains("尚未逐包核对")), log.toString());
        assertTrue(result.contains("没有包号表"), result);
        assertTrue(result.contains("不猜"), result);
        assertTrue(result.contains("导出包号表"), "该指出在哪一页导表：" + result);
        assertEquals("未连接", connection.describe());
    }

    /** 拒连的理由是「一张表都没有」，不是「拿不到实时注册表」—— 有缓存就查得下去。 */
    @Test
    void usesTheCachedTableAndReachesTheSocketWhenItIsThere() throws Exception {
        Files.createDirectories(PacketTableStore.dir());
        Files.writeString(PacketTableStore.fileFor(774),
                "#msc-packet-tables protocol=774 version=1.21.11 手写\n"
                        + "login\tSERVERBOUND\t0x00\t0\tminecraft:hello\n"
                        + "game\tSERVERBOUND\t0x1d\t29\tminecraft:move_player_pos\n",
                StandardCharsets.UTF_8);
        List<String> log = new ArrayList<>();
        RemoteConnection connection = new RemoteConnection(log::add);

        String result = connection.join(deadEntry(), status("1.21.11", "Paper", 774), "Tester");

        assertFalse(result.contains("没有包号表"), result);
        assertTrue(result.contains("未连上 127.0.0.1:" + deadPort), result + " 日志=" + log);
        assertEquals("未连上", connection.describe());
        assertTrue(log.stream().anyMatch(line -> line.contains("包号表来源 = 缓存 ")
                && line.contains("tables-774.tsv")), log.toString());
    }

    /** 动手之前先把「这一趟以谁的身份进」说清楚：离线身份就直说没有会话凭据，不含糊成连接失败。 */
    @Test
    void logsWhichIdentityTheRunUsesBeforeItTriesAnything() {
        List<String> log = new ArrayList<>();
        RemoteConnection connection = new RemoteConnection(log::add);

        connection.join(deadEntry(), status("1.21.11", "Paper", 774), "Tester");

        assertTrue(log.stream().anyMatch(line -> line.contains("身份 = 离线身份")
                && line.contains("无会话凭据")), log.toString());
        assertEquals("离线身份 Tester（无会话凭据）", connection.identityLine(), log.toString());
        assertTrue(connection.encryptionLine().startsWith("未加密"), connection.encryptionLine());
        assertTrue(log.stream().anyMatch(line -> line.contains("目标 ")
                && line.contains("昵称 Tester")), log.toString());
    }

    /** 没连上的时候每一项读数都是「无读数」，不摆 0,0,0，也不报 0 微秒。 */
    @Test
    void readoutsAdmitThereIsNothingToRead() {
        RemoteConnection connection = new RemoteConnection(line -> {
        });

        assertTrue(connection.positionLine().contains("未连接，无坐标读数"), connection.positionLine());
        assertTrue(connection.latencyLine().contains("未连接，无延迟读数"), connection.latencyLine());
        assertTrue(connection.sessionLine().contains("未连接，无会话计数"), connection.sessionLine());
        assertTrue(connection.entityLine().contains("未连接，无实体读数"), connection.entityLine());
        assertTrue(connection.blockLine().contains("未连接，无方块读数"), connection.blockLine());
        assertEquals(List.of("未连接，无包计数"), connection.packetCountLines(6));
        assertTrue(connection.recentLog().isEmpty());
    }

    /** 没连上的时候动作只说「发不了」，不把活儿塞进队列让泵线程之后凭空冒出来。 */
    @Test
    void actionsRefuseToQueueAnythingWhileDisconnected() {
        RemoteConnection connection = new RemoteConnection(line -> {
        });

        for (String result : List.of(connection.sendChat("hello"), connection.sendCommand("tp 1 2 3"),
                connection.moveForward(1), connection.strafe(1), connection.rise(1),
                connection.turn(10, 5), connection.startFlying(), connection.pingLatency())) {
            assertTrue(result.contains("远程客户端未连接"), result);
        }
        assertEquals("远程客户端未连接", connection.disconnect(), "没连上过也要能安全返回");
    }

    /**
     * 交互页每一枚钮在未连接时都要报出发不出去的原话：手里没账、没连上，都不能静默。
     * 按住消耗与丢弃（#30）尤其如此 —— 它们的时长来自服务端给的 {@code consumable} 前缀或普查表，
     * 两者都不在的时候发出去只会是一发没有依据的 {@code use_item}。
     */
    @Test
    void everyInteractionButtonNamesItselfWhenNothingIsConnected() {
        RemoteConnection connection = new RemoteConnection(line -> {
        });

        for (String result : List.of(
                connection.swing(false), connection.swing(true),
                connection.dig(0, 1, 2, 3, 1), connection.place(1, 2, 3, 1, false),
                connection.interactEntity(61, false), connection.interactEntity(61, true),
                connection.useItem(false), connection.releaseUseItem(),
                connection.setCarried(3), connection.swapOffhand(3),
                connection.closeContainer(0), connection.clickSlot(0, 1, 0, 0),
                connection.containerButton(0, 1),
                connection.heldUse(false), connection.heldUse(true), connection.releaseHeldUse(),
                connection.dropOne(), connection.dropStack())) {
            assertTrue(result.contains("远程客户端未连接"), result);
        }
    }

    /** 手持、按住、丢弃三行读数没连上时说的是「未连接」，不摆「空手」「0/0」那种假数。 */
    @Test
    void heldDropAndMenuReadoutsAdmitThereIsNothingToRead() {
        RemoteConnection connection = new RemoteConnection(line -> {
        });

        assertTrue(connection.heldLine().contains("未连接，无手持读数"), connection.heldLine());
        assertTrue(connection.heldUseLine().contains("未连接，无按住读数"), connection.heldUseLine());
        assertTrue(connection.dropLine().contains("未连接，无丢弃读数"), connection.dropLine());
        assertTrue(connection.menuLine().contains("未连接，无容器读数"), connection.menuLine());
        assertEquals(List.of("未连接，无容器清单"), connection.containerLines(20));
    }
}
