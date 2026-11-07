package dev.msc.bridge;

import dev.msc.server.ServerInstance;
import dev.msc.server.ServerProfile;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 焦点客户端的端到端探针：不起界面，走**生产路径**（{@code ServerInstance.start} → 就绪 →
 * 条目勾了「自动加入」→ {@code focusGateway.attach}），然后把命令与聊天从「界面」这一侧
 * 交给网关，看服务端那边到底认不认。
 *
 * 打的每一行都是原话，不替结论总结：attach 的返回值、网关状态、发送结果、最近的原始日志、
 * 服务端日志尾部（真正能证明命令执行的是那几行 {@code issued server command} 与回话）。
 * 跑法：{@code ./gradlew runLocalPlayerProbe}（界面开着时加 {@code -x jar}）。
 */
public final class LocalPlayerProbe {
    private static final long BOOT_TIMEOUT_MS = 240_000;
    /** 开服之后 System.out 已经是服务端的 tee，探针的话走这根开服前抓住的管子。 */
    private static final PrintStream OUT = System.out;

    private LocalPlayerProbe() {
    }

    public static void main(String[] args) throws Exception {
        ServerInstance instance = new ServerInstance();
        LocalPlayerGateway gateway = new LocalPlayerGateway(line -> OUT.println("[焦点探针] " + line));
        instance.setFocusGateway(gateway);

        ServerProfile profile = probeProfile();
        // 要演「名字被别人占着」这一出，就不能让开服线程抢先把焦点玩家放进去：那一趟把自动加入关掉，
        // 占位和接入都由下面这两段按顺序手动做。
        boolean rivalOn = Boolean.parseBoolean(System.getProperty("msc.probe.rival", "false"));
        if (rivalOn) {
            profile.setAutoJoinFocusPlayer(false);
        }
        OUT.println("[焦点探针] 条目 = " + profile.summary());
        OUT.println("[焦点探针] 布局 = " + instance.layout().describe());
        String opsBefore = opsSnapshot(instance.layout().serverDir().resolve("ops.json"));
        OUT.println("[焦点探针] start() -> " + instance.start(profile));

        ServerInstance.Status status = awaitPhase(instance, List.of(ServerInstance.Phase.READY,
                ServerInstance.Phase.FAILED), BOOT_TIMEOUT_MS);
        OUT.println("[焦点探针] 服务器启动结束 phase = " + status.phase().label() + " - " + status.headline());
        if (status.phase() != ServerInstance.Phase.READY) {
            OUT.println("[焦点探针] 服务端未就绪，attach 的返回值见上面那行「焦点玩家:」");
            instance.stopAndWait(60_000);
            opsEvidence(instance, opsBefore);
            finish(1);
        }
        // READY 现在含「自动加入也跑完了」这一步，所以这里读到的就是终态，不用等
        if (rivalOn) {
            rivalEvidence(instance, gateway);
        }
        OUT.println("[焦点探针] 自动加入之后 attached() = " + gateway.attached());
        OUT.println("[焦点探针] describe() = " + gateway.describe());
        // 三点取样的中间那点：开服前 -> 就绪后 -> 停服后。勾了「不临时提权」这一趟里 MSC 一次都不碰
        // ops 表，所以这三行若已有变化，那就是服务端自己的例行落盘，不是 MSC 写的。
        OUT.println("[焦点探针] ops.json 就绪后 = "
                + opsSnapshot(instance.layout().serverDir().resolve("ops.json")));
        OUT.println("[焦点探针] 服务端日志里关于 attach 的原话：");
        for (String line : instance.tail(120)) {
            if (line.contains("焦点玩家")) {
                OUT.println("[焦点探针]   ‖ " + line);
            }
        }

        sleep(3_000);
        String afterIdle = gateway.describe();
        OUT.println("[焦点探针] 站 3 秒之后 describe() = " + afterIdle);

        OUT.println("[焦点探针] sendCommand(\"me 焦点客户端举了举手\") -> "
                + gateway.sendCommand("me 焦点客户端举了举手"));
        sleep(900);
        OUT.println("[焦点探针] sendCommand(\"list\") -> " + gateway.sendCommand("list"));
        sleep(900);
        OUT.println("[焦点探针] sendCommand(\"这条命令不存在\") -> " + gateway.sendCommand("这条命令不存在"));
        sleep(900);
        OUT.println("[焦点探针] sendChat(\"焦点客户端说话\") -> " + gateway.sendChat("焦点客户端说话"));
        sleep(900);
        // 空的一律不发，界面把这句话当返回值显示
        OUT.println("[焦点探针] sendChat(\"   \") -> " + gateway.sendChat("   "));

        List<String> log = gateway.recentLog();
        OUT.println("[焦点探针] 网关日志共 " + log.size() + " 行，最后 40 行原样：");
        for (String line : log.subList(Math.max(0, log.size() - 40), log.size())) {
            OUT.println("[焦点探针]   │ " + line);
        }

        OUT.println("[焦点探针] 接管/提权那几条的原话（焦点玩家只由本程序产生，权限只在内存里）：");
        for (String line : log) {
            if (line.contains("焦点-接管") || line.contains("焦点-提权") || line.contains("焦点-收回")
                    || line.contains("走动")) {
                OUT.println("[焦点探针]   ‖ " + line);
            }
        }

        moveEvidence(gateway);

        OUT.println("[焦点探针] 服务端日志尾部（能证明命令真执行了的是这几行）：");
        for (String line : instance.tail(60)) {
            if (line.contains("MscFocusPlayer") || line.contains("焦点客户端")) {
                OUT.println("[焦点探针]   ‖ " + line);
            }
        }

        OUT.println("[焦点探针] stop() -> " + instance.stop());
        awaitPhase(instance, List.of(ServerInstance.Phase.STOPPED, ServerInstance.Phase.FAILED), 180_000);
        OUT.println("[焦点探针] 服务器停止后 attached() = " + gateway.attached() + " - describe() = "
                + gateway.describe());
        OUT.println("[焦点探针] detach() 再调一次 -> " + gateway.detach());
        opsEvidence(instance, opsBefore);
        finish(0);
    }

    /**
     * 用户立的规矩：焦点玩家的权限只在内存里，盘上那份 ops.json 的内容不许出现这一条。
     * 「没出现」不能靠说 —— 开服前、就绪后、停服后各取一次指纹，逐字节比内容。
     * 修改时间另算：1.21.11 的 StoredUserList.add/remove 自己会落盘，MSC 每次都按改动前那份写回，
     * 所以时间会走、内容不动，这两件事得分开讲。
     */
    private static void opsEvidence(ServerInstance instance, String opsBefore) {
        Path ops = instance.layout().serverDir().resolve("ops.json");
        String opsAfter = opsSnapshot(ops);
        OUT.println("[焦点探针] ops.json 开服前 = " + opsBefore);
        OUT.println("[焦点探针] ops.json 停服后 = " + opsAfter);
        boolean same = contentOf(opsAfter).equals(contentOf(opsBefore));
        OUT.println("[焦点探针] 这一趟盘上的内容变了吗 = " + (same
                ? "没变 - 焦点玩家那条只在服务端内存里，服务端 add/remove 时各落一次盘，MSC 都按改动前那份写回"
                : "变了 —— 对比上面两行"));
        OUT.println("[焦点探针] 修改时间 = " + (mtimeOf(opsAfter).equals(mtimeOf(opsBefore))
                ? "也没动" : "动了（写回的就是同一份字节，见上一行）"));
    }

    /** 指纹里去掉时间戳的那一份：字节数 + 内容。 */
    private static String contentOf(String fingerprint) {
        return fingerprint.replaceFirst(" mtime=\\S*", "");
    }

    private static String mtimeOf(String fingerprint) {
        int start = fingerprint.indexOf(" mtime=");
        if (start < 0) {
            return "";
        }
        int end = fingerprint.indexOf(' ', start + 7);
        return end < 0 ? fingerprint.substring(start) : fingerprint.substring(start, end);
    }

    /** 一个文件的指纹：存在与否、字节数、内容、修改时间 —— 用来证明「MSC 全程没碰它」。 */
    private static String opsSnapshot(Path ops) {
        if (!Files.isRegularFile(ops)) {
            return "不存在 " + ops;
        }
        try {
            return "字节 " + Files.size(ops) + " mtime=" + Files.getLastModifiedTime(ops)
                    + " 内容=" + Files.readString(ops, StandardCharsets.UTF_8).trim().replaceAll("\\s+", " ");
        } catch (IOException failure) {
            return "读不动：" + failure;
        }
    }

    /**
     * 接管那一段的真数据：先用第二个网关以同一个焦点玩家名连进服务端，把名字占住，
     * 再让焦点网关 attach。要看的就两件事 —— 接管有没有认出那条占名连接并把它请下线，
     * 以及焦点玩家随后自己进得去吗。
     *
     * 占位这条也是 MSC 开的连接（本程序没有别的造连接的路子）。接管那段代码只认
     * 「同名 + 远端端口不是本端端口」，不关心连接是谁开的，所以这一出对第三方客户端同样成立。
     */
    private static void rivalEvidence(ServerInstance instance, LocalPlayerGateway gateway)
            throws InterruptedException {
        LocalPlayerGateway rival = new LocalPlayerGateway(line -> OUT.println("[对手网关] " + line));
        OUT.println("[焦点探针] 对手 attach() -> " + rival.attach(instance.focusTarget()));
        sleep(2_000);
        OUT.println("[焦点探针] 对手 describe() = " + rival.describe());
        OUT.println("[焦点探针] 占名时服务端里的原话：");
        serverLines(instance, "joined the game", "logged in with entity id");
        OUT.println("[焦点探针] 焦点 attach() -> " + gateway.attach(instance.focusTarget()));
        sleep(2_000);
        OUT.println("[焦点探针] 焦点 describe() = " + gateway.describe());
        OUT.println("[焦点探针] 对手 describe() = " + rival.describe());
        OUT.println("[焦点探针] 焦点网关日志里带「接管」的原话：");
        for (String line : gateway.recentLog()) {
            if (line.contains("接管")) {
                OUT.println("[焦点探针]   │ " + line);
            }
        }
        OUT.println("[焦点探针] 接管之后服务端里的原话：");
        serverLines(instance, "lost connection", "left the game", "joined the game",
                "logged in with entity id");
        OUT.println("[焦点探针] 对手 detach() -> " + rival.detach());
    }

    private static void serverLines(ServerInstance instance, String... needles) {
        for (String line : instance.tail(150)) {
            for (String needle : needles) {
                if (line.contains(needle)) {
                    OUT.println("[焦点探针]   ‖ " + line);
                    break;
                }
            }
        }
    }

    /**
     * 走动与转视角的原始证据：每发一次就把「服务端记的位置」打一遍，前一行是客户端报的、
     * 后一行是服务端认的，两行对不上就是服务端把包纠回来了 —— 这里不替它总结成「走好了」。
     * 步距与转角可用 -Dmsc.probe.step / -Dmsc.probe.turn 改，默认 1 格与 15 度。
     */
    private static void moveEvidence(LocalPlayerGateway gateway) throws InterruptedException {
        double step = Double.parseDouble(System.getProperty("msc.probe.step", "1.0"));
        double turn = Double.parseDouble(System.getProperty("msc.probe.turn", "15.0"));
        OUT.println("[焦点探针] 走动前 serverPosition() = " + gateway.serverPosition());
        OUT.println("[焦点探针] moveForward(" + step + ") -> " + gateway.moveForward(step));
        sleep(700);
        OUT.println("[焦点探针]   → serverPosition() = " + gateway.serverPosition());
        OUT.println("[焦点探针] strafe(" + step + ") -> " + gateway.strafe(step));
        sleep(700);
        OUT.println("[焦点探针]   → serverPosition() = " + gateway.serverPosition());
        OUT.println("[焦点探针] rise(" + step + ") -> " + gateway.rise(step));
        sleep(700);
        OUT.println("[焦点探针]   → serverPosition() = " + gateway.serverPosition());
        OUT.println("[焦点探针] turn(" + turn + ", 0) -> " + gateway.turn(turn, 0));
        sleep(700);
        OUT.println("[焦点探针]   → serverPosition() = " + gateway.serverPosition());
        OUT.println("[焦点探针] turn(0, -" + turn + ") -> " + gateway.turn(0, -turn));
        sleep(700);
        OUT.println("[焦点探针]   → serverPosition() = " + gateway.serverPosition());
        OUT.println("[焦点探针] startFlying() -> " + gateway.startFlying());
        sleep(700);
        OUT.println("[焦点探针]   → serverPosition() = " + gateway.serverPosition());
    }

    /**
     * 内存里的探针条目：端口、玩家名都是自己钉的，不碰用户已有条目。
     * 关键区别是 {@code autoJoinFocusPlayer=true} —— 这条走的是生产路径，attach 由开服线程做，
     * 探针自己不碰协议层。EULA 是探针条目里的勾选，等价于用户在界面上点过。
     */
    private static ServerProfile probeProfile() {
        ServerProfile profile = new ServerProfile();
        profile.setId("local-player-probe");
        profile.setName("焦点客户端探针服务端");
        profile.setPort(Integer.getInteger("msc.probe.port", 25578));
        profile.setHeapMb(1024);
        profile.setFocusPlayer("MscFocusPlayer");
        profile.setAutoJoinFocusPlayer(true);
        // 临时提权这一项也能关：关掉之后服务端里这个人就不是 OP，用来对照 ops.json 到底是谁在写
        profile.setFocusPlayerOp(Boolean.parseBoolean(System.getProperty("msc.probe.op", "true")));
        profile.setOnlineMode(false);
        profile.setEnforceSecureProfile(false);
        profile.setEulaAccepted(true);
        return profile;
    }

    private static ServerInstance.Status awaitPhase(ServerInstance instance, List<ServerInstance.Phase> wanted,
                                                    long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        ServerInstance.Status status = instance.status();
        while (System.currentTimeMillis() < deadline && !wanted.contains(status.phase())) {
            sleep(500);
            status = instance.status();
        }
        return status;
    }

    private static void sleep(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void finish(int code) {
        System.exit(code);
    }
}
