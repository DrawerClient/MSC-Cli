package dev.msc.bridge;

import dev.msc.server.FocusGateway;
import dev.msc.server.FocusTarget;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 焦点客户端在**连不出去**的时候必须说什么。
 *
 * 这些分支不需要起 Paper：在线验证要加密握手、版本没登记协议号、既没服务端又没缓存表、
 * 根本没接入 —— 每一种都得当场拒掉并把原因说清，而不是发一半字节然后装作玩家在里面。
 * 包号缓存在 {@code <msc.home>/protocol/} 下，所以每个用例都把它指到临时目录，
 * 免得碰到本机真导过的那张表。
 */
class LocalPlayerGatewayTest {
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

    private FocusTarget target(boolean onlineMode, ClassLoader loader, String serverVersion) {
        return new FocusTarget("127.0.0.1", deadPort, "MscFocusPlayer", "creative", onlineMode, false, true,
                serverVersion, loader, null);
    }

    @Test
    void refusesOnlineModeBecauseThereIsNoMojangSession() {
        LocalPlayerGateway gateway = new LocalPlayerGateway(line -> {
        });

        String result = gateway.attach(target(true, LocalPlayerGatewayTest.class.getClassLoader(),
                "1.21.11-132-c5eb079 (MC: 1.21.11)"));

        assertTrue(result.contains("在线验证"), result);
        assertTrue(result.contains("未实现"), result);
        assertFalse(gateway.attached(), "拒绝就是没连上，不能把 attached 留成 true");
        assertEquals("焦点客户端未接入", gateway.detach());
    }

    /** 协议号跟着真跑起来的那个版本；登记过的版本对不上就拒，不拿 774 去握 1.9 的手。 */
    @Test
    void refusesUnregisteredBootedVersionAndListsWhatItKnows() {
        LocalPlayerGateway gateway = new LocalPlayerGateway(line -> {
        });

        String result = gateway.attach(target(false, LocalPlayerGatewayTest.class.getClassLoader(),
                "paper-1.9-1000 (MC: 1.9)"));

        assertTrue(result.contains("协议号 MSC 未登记"), result);
        assertTrue(result.contains("1.21.11"), result);
        assertFalse(gateway.attached());
    }

    /**
     * 服务端没在跑（loader 为 null）而且盘上也没导过表：这才是拒连的理由。
     * 拒的原因是「一张表都没有」，不是「拿不到 loader」—— 有了缓存，loader 不在也能查号。
     */
    @Test
    void refusesWhenNeitherTheServerNorACachedTableIsThere() {
        LocalPlayerGateway gateway = new LocalPlayerGateway(line -> {
        });

        String result = gateway.attach(target(false, null, "1.21.11-132-c5eb079 (MC: 1.21.11)"));

        assertTrue(result.contains("一张包号表都没有"), result);
        assertTrue(result.contains("不猜"), result);
        assertFalse(gateway.attached());
    }

    /**
     * 服务端没在跑、但盘上有一张手写的表：焦点客户端照旧往下走，走到「连不上这个端口」为止。
     * 这条是 M0 的关键行为变化 —— 拒连的话从「取不到 loader」变成「表真不在」，
     * 而且那句日志要把来源是缓存说出来。
     */
    @Test
    void usesTheCachedTableWhenTheServerIsNotRunning() throws Exception {
        java.nio.file.Files.createDirectories(dev.msc.protocol.PacketTableStore.dir());
        java.nio.file.Files.writeString(dev.msc.protocol.PacketTableStore.fileFor(774),
                "#msc-packet-tables protocol=774 version=1.21.11 手写\n"
                        + "login\tSERVERBOUND\t0x00\t0\tminecraft:hello\n"
                        + "game\tSERVERBOUND\t0x1d\t29\tminecraft:move_player_pos\n",
                java.nio.charset.StandardCharsets.UTF_8);
        List<String> log = new ArrayList<>();
        LocalPlayerGateway gateway = new LocalPlayerGateway(log::add);

        String result = gateway.attach(target(false, null, "1.21.11-132-c5eb079 (MC: 1.21.11)"));

        assertFalse(result.contains("一张包号表都没有"), result);
        assertTrue(result.contains("未连上 127.0.0.1:" + deadPort), result + " 日志=" + log);
        assertTrue(log.stream().anyMatch(line -> line.contains("包号表来源 = 缓存 ")
                && line.contains("tables-774.tsv")), log.toString());
        assertFalse(gateway.attached());
    }

    @Test
    void refusesWhenThereIsNoTargetYet() {
        LocalPlayerGateway gateway = new LocalPlayerGateway(line -> {
        });

        assertTrue(gateway.attach(null).contains("尚未算出焦点目标"));
    }

    /** 没连着的时候发东西：要说发不出去，不能把这句话当成「服务端收到了」。 */
    @Test
    void sendingWithoutAConnectionSaysSo() {
        LocalPlayerGateway gateway = new LocalPlayerGateway(line -> {
        });

        assertTrue(gateway.sendCommand("list").contains("未连接"), gateway.sendCommand("list"));
        assertTrue(gateway.sendChat("你好").contains("未连接"));
        assertEquals("未接入", gateway.describe());
        assertTrue(gateway.recentLog().isEmpty());
    }

    /**
     * 走动、转视角、起飞同理：没接入就一句「发不出去」，位置读数也不能编一个数出来。
     * 焦点视角那几个按钮点了必须有回话，否则界面上看着像能走，实际什么包都没出。
     */
    @Test
    void movementWithoutAConnectionSaysSo() {
        LocalPlayerGateway gateway = new LocalPlayerGateway(line -> {
        });

        assertTrue(gateway.moveForward(1).contains("未连接"), gateway.moveForward(1));
        assertTrue(gateway.strafe(1).contains("未连接"));
        assertTrue(gateway.rise(1).contains("未连接"));
        assertTrue(gateway.turn(15, 0).contains("未连接"));
        assertTrue(gateway.startFlying().contains("未连接"));
        assertTrue(gateway.serverPosition().contains("无服务端读数"), gateway.serverPosition());
    }

    /**
     * 罗盘钉子：yaw=0 面朝南（+Z），yaw=90 面朝西（-X），这是原版 {@code getLookAngle} 的水平分量。
     * 「右移」必须是视线方向再 +90°（yaw 增大就是向右转），符号反了界面上点右人往左走。
     * 数学在 {@link PlayerMovement} 里，焦点与远程两半共用，所以钉子也只钉这一份。
     */
    @Test
    void movementFollowsTheVanillaCompass() {
        assertNear(PlayerMovement.forwardOffset(0, 1), 0.0, 1.0);
        assertNear(PlayerMovement.forwardOffset(90, 1), -1.0, 0.0);
        assertNear(PlayerMovement.forwardOffset(180, 1), 0.0, -1.0);
        assertNear(PlayerMovement.forwardOffset(270, 1), 1.0, 0.0);
        // 面朝南（yaw 0）时右手边是西 = -X
        assertNear(PlayerMovement.rightOffset(0, 1), -1.0, 0.0);
        // 面朝西（yaw 90）时右手边是北 = -Z
        assertNear(PlayerMovement.rightOffset(90, 1), 0.0, -1.0);
        // 负数就是反方向
        assertNear(PlayerMovement.forwardOffset(0, -2.5), 0.0, -2.5);
    }

    /** 界面上连点十次「右转」会累到 150° 以上：线上发的是折回 (-180, 180] 的角，俯仰则要夹在 ±90。 */
    @Test
    void anglesWrapAndClamp() {
        assertEquals(-170.0F, PlayerMovement.wrapYaw(190.0F), 1.0E-6);
        assertEquals(170.0F, PlayerMovement.wrapYaw(-190.0F), 1.0E-6);
        assertEquals(90.0F, PlayerMovement.clampPitch(400.0F), 1.0E-6);
        assertEquals(-90.0F, PlayerMovement.clampPitch(-400.0F), 1.0E-6);
    }

    private static void assertNear(double[] offset, double x, double z) {
        assertEquals(x, offset[0], 1.0E-9, "x 分量");
        assertEquals(z, offset[1], 1.0E-9, "z 分量");
    }

    /** 没注册焦点客户端时的占位也得指出缝在哪儿，界面上那句话不能是一句空话。 */
    @Test
    void unattachedPlaceholderPointsAtTheSeam() {
        FocusGateway gateway = FocusGateway.unattached();

        assertTrue(gateway.attach(target(false, null, "1.21.11 (MC: 1.21.11)")).contains("setFocusGateway"));
        assertTrue(gateway.sendCommand("list").contains("setFocusGateway"));
        assertTrue(gateway.sendChat("你好").contains("setFocusGateway"));
        assertTrue(gateway.moveForward(1).contains("setFocusGateway"));
        assertTrue(gateway.turn(15, 0).contains("setFocusGateway"));
        assertTrue(gateway.serverPosition().contains("无服务端读数"));
        assertEquals("未接入", gateway.describe());
        assertTrue(gateway.recentLog().isEmpty());
    }
}
