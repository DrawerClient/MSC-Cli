package dev.msc.server;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 服务端 + 插件模块的端到端探针：不画界面，只把 {@link ServerInstance} 每一步的原话打出来。
 *
 * 存在的理由是「界面说能起，得有人不带界面也能复现」。跑法：
 * {@code ./gradlew runFocusProbe}（工作目录与服务端一致，JVM 参数同 runServer）。
 */
public final class ServerModuleProbe {
    private static final long BOOT_TIMEOUT_MS = 240_000;
    /** 开服之后 System.out 已经是服务端的 tee，探针的话得走开服前就抓住的那根管子，不然会绕回日志环形缓冲。 */
    private static final PrintStream OUT = System.out;

    public static void main(String[] args) throws Exception {
        ServerInstance instance = new ServerInstance();
        ServerProfile profile = pickProfile(instance);
        OUT.println("[探针] 条目 = " + profile.name() + " / " + profile.summary());
        OUT.println("[探针] 布局 = " + instance.layout().describe());
        OUT.println("[探针] start() -> " + instance.start(profile));

        ServerInstance.Status status = awaitPhase(instance, List.of(ServerInstance.Phase.READY,
                ServerInstance.Phase.FAILED), BOOT_TIMEOUT_MS);
        OUT.println("[探针] 结束等待时 phase = " + status.phase().label() + " - " + status.headline());
        dumpTail(instance, 12);
        if (status.phase() != ServerInstance.Phase.READY) {
            OUT.println("[探针] 服务器启动未成功，探针到此为止（不假装能测插件）");
            instance.stopAndWait(60_000);
            finish(1);
        }

        OUT.println("[探针] 运行读数 = " + instance.describeRunning());
        OUT.println("[探针] tick 线程 = " + instance.tickThreadState());
        reportPlugins(instance, "启动后");

        PluginJar sample = instance.diskPlugins().stream()
                .filter(jar -> jar.file().getFileName().toString().equals("MscProbe.jar"))
                .findFirst().orElse(null);
        if (sample == null) {
            OUT.println("[探针] 无 server/plugins/MscProbe.jar，跳过载入/启停这一段");
        } else {
            OUT.println("[探针] 磁盘描述符 = " + sample.name() + " " + sample.version()
                    + " main=" + sample.main() + " api=" + sample.apiVersion()
                    + " depend=" + sample.depend() + " 命令数=" + sample.commands()
                    + " 权限数=" + sample.permissions() + " 问题=" + sample.problem());
            step(instance, "载入已自动装载的 jar", () -> PluginControl.load(instance.serverLoader(),
                    instance.nmsServer(), sample.file(), sample.name()));
            step(instance, "停用", () -> PluginControl.disable(instance.serverLoader(), instance.nmsServer(),
                    sample.name()));
            reportPlugins(instance, "停用后");
            step(instance, "启用", () -> PluginControl.enable(instance.serverLoader(), instance.nmsServer(),
                    sample.name()));
            step(instance, "重启", () -> PluginControl.restart(instance.serverLoader(), instance.nmsServer(),
                    sample.name()));
            reportPlugins(instance, "重启后");
        }

        // 这个 jar 不在 plugins/ 里，开服时没人扫过它 —— 「载入并启用」是唯一能让它跑起来的路
        String hotJar = System.getProperty("msc.probe.hotjar");
        if (hotJar == null || hotJar.isBlank()) {
            OUT.println("[探针] 未给 -Dmsc.probe.hotjar，热载入那一段跳过");
        } else {
            Path jar = Path.of(hotJar);
            PluginJar hot = PluginJar.index(jar.getParent()).scan().stream()
                    .filter(entry -> entry.file().equals(jar))
                    .findFirst().orElse(null);
            if (hot == null) {
                OUT.println("[探针] 热载入靶子读不出描述符: " + jar);
            } else {
                OUT.println("[探针] 热载入靶子 = " + hot.name() + " " + hot.version()
                        + " main=" + hot.main() + " 命令数=" + hot.commands() + " 权限数=" + hot.permissions());
                step(instance, "热载入", () -> PluginControl.load(instance.serverLoader(), instance.nmsServer(),
                        hot.file(), hot.name()));
                reportPlugins(instance, "热载入后");
                step(instance, "停用热载入插件", () -> PluginControl.disable(instance.serverLoader(),
                        instance.nmsServer(), hot.name()));
            }
        }

        OUT.println("[探针] 控制台转发 -> " + instance.console("list"));
        TimeUnit.SECONDS.sleep(3);
        dumpTail(instance, 10);

        OUT.println("[探针] 焦点客户端缝 = " + instance.focusGatewayName());
        OUT.println("[探针] stop() -> " + instance.stop());
        ServerInstance.Status stopped = awaitPhase(instance, List.of(ServerInstance.Phase.STOPPED,
                ServerInstance.Phase.FAILED), 180_000);
        OUT.println("[探针] 服务器停止后 phase = " + stopped.phase().label() + " - " + stopped.headline());
        dumpTail(instance, 14);
        finish(0);
    }

    /** 队列动作没有返回值可读，靠 lastAction 的前缀判断跑完了没 —— 探针也要等真结果。 */
    private static void step(ServerInstance instance, String verb, java.util.function.Supplier<String> action)
            throws InterruptedException {
        String before = instance.status().lastAction();
        OUT.println("[探针] " + verb + " 排队 -> " + instance.act(verb, action));
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            String now = instance.status().lastAction();
            if (!now.equals(before) && now.startsWith(verb)) {
                OUT.println("[探针] " + now);
                return;
            }
            TimeUnit.MILLISECONDS.sleep(200);
        }
        OUT.println("[探针] " + verb + " 30 秒内未回结果，当前 lastAction = "
                + instance.status().lastAction());
    }

    private static void reportPlugins(ServerInstance instance, String label) {
        PluginControl.View view = instance.runtimePlugins();
        OUT.println("[探针] 插件(" + label + "): " + view.note());
        for (PluginControl.LivePlugin plugin : view.plugins()) {
            OUT.println("[探针]   " + plugin.name() + " " + plugin.version()
                    + " enabled=" + plugin.enabled() + " jar=" + plugin.file()
                    + (plugin.note() == null ? "" : " 备注=" + plugin.note()));
        }
    }

    private static ServerProfile pickProfile(ServerInstance instance) {
        ServerProfile.Store store = ServerProfile.Store.open();
        List<ServerProfile> stored = store.load();
        if (!stored.isEmpty()) {
            return stored.get(0);
        }
        // 没有条目就现造一个：探针要能在一台干净机器上跑起来，但不写盘，免得留下没人认领的配置
        ServerProfile profile = new ServerProfile();
        profile.setId("probe");
        profile.setName("探针服务端");
        profile.setPort(25577);
        profile.setEulaAccepted(true);
        OUT.println("[探针] 配置目录中无条目，改用内存里的探针条目（不落盘）");
        return profile;
    }

    private static ServerInstance.Status awaitPhase(ServerInstance instance,
                                                    List<ServerInstance.Phase> wanted,
                                                    long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        ServerInstance.Status status = instance.status();
        while (System.currentTimeMillis() < deadline && !wanted.contains(status.phase())) {
            TimeUnit.SECONDS.sleep(5);
            status = instance.status();
            OUT.println("[探针] 等待中: " + status.phase().label() + " " + status.headline()
                    + " - " + status.elapsedMs() + "ms");
        }
        return status;
    }

    private static void dumpTail(ServerInstance instance, int lines) {
        OUT.println("[探针] 日志尾部 " + lines + " 行：");
        for (String line : instance.tail(lines)) {
            OUT.println("[探针]   " + line);
        }
    }

    /** 和内嵌服务端共处一个进程，收尾只能 halt：残留的服务端线程会赖着 System.exit 不放。 */
    private static void finish(int code) {
        OUT.flush();
        Runtime.getRuntime().halt(code);
    }
}
