package dev.msc.server;

import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 「服务器运行」模式的尖峰：内嵌起 Paper、跨 classloader 拿到服务端实例、
 * 停服后把退出语义与类加载器卸载的读数原样打出来。不隐藏任何一步。
 */
public final class ServerRunMain {
    private static final AtomicBoolean mscInitiatedExit = new AtomicBoolean();
    private static final PrintStream OUT = System.out;
    /** 故意钉住、永不释放的对照加载器，用来证明探针能测出"钉住"。 */
    private static ClassLoader pinnedDecoy;

    public static void main(String[] args) throws Exception {
        Path serverDir = Path.of(System.getProperty("msc.server.dir", ".")).toAbsolutePath().normalize();
        Path bundle = Path.of(System.getProperty("msc.server.jar", "downloads/paper-1.21.11-132.jar"));
        if (!bundle.isAbsolute()) {
            bundle = serverDir.resolve(bundle);
        }

        OUT.println("[MSC] 服务端目录 = " + serverDir);
        OUT.println("[MSC] bundle     = " + bundle + " 存在=" + Files.isRegularFile(bundle));
        if (!Files.isRegularFile(bundle)) {
            OUT.println("[MSC] bundle 不存在，尖峰终止");
            return;
        }

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            String reason = mscInitiatedExit.get() ? "MSC 主动结束" : "不是 MSC 结束的 —— 内嵌服务端调用了 System.exit";
            OUT.println("[MSC] JVM 正在退出：" + reason);
            OUT.flush();
        }, "msc-exit-witness"));

        // 焦点玩家要能进服、自研客户端要能发聊天，全靠这两项关掉
        int port = Integer.getInteger("msc.server.port", 25565);
        MscServerConfig config = new MscServerConfig(serverDir, bundle, port, false, false,
                "MSC 服务器运行模式", null, java.util.Map.of());
        Properties properties = ServerPropertiesTuner.apply(config);
        OUT.println("[MSC] server.properties: online-mode=" + properties.getProperty("online-mode")
                + " enforce-secure-profile=" + properties.getProperty("enforce-secure-profile"));

        LeakProbe probe = new LeakProbe();
        probe.report("启动前");
        addDecoys(probe);

        EmbeddedPaperHost host = new EmbeddedPaperHost(config, probe);
        long bootStart = System.currentTimeMillis();
        host.start();
        OUT.println("[MSC] 驱动方式 = " + host.mode());

        ClassLoader serverLoader = host.awaitServerLoader(180_000);
        OUT.println("[MSC] 服务端就绪耗时 = " + (System.currentTimeMillis() - bootStart) + "ms");
        OUT.println("[MSC] 服务端 loader = " + serverLoader);
        String serverFacts = host.describeServer();
        OUT.println("[MSC] " + serverFacts);
        probe.report("服务端就绪");
        if (serverLoader == null || !serverFacts.startsWith("跨 loader")) {
            OUT.println("[MSC] 无运行中的服务端可测，中止");
            abort(host, probe, 1);
        }

        // 焦点服务端对外公布的牌子：改掉之后 status 回包里 version.name 以 PaperFocus 开头，
        // 远程列表 ping 到本机时能认出这是 MSC 自己起的这台，不是又一台普通 Paper。
        OUT.println("[MSC] " + host.publishFocusBrand());
        // 这一行跟 ServerInstance 开服时打的那句同格式：MSC 自己这一版 + 服务端报的构建 + 协议号
        OUT.println("[MSC] MSCFocus 版本 " + dev.msc.util.BuildInfo.VERSION + " - 内嵌服务端 "
                + (host.publishedBuild() == null ? "未取到" : host.publishedBuild())
                + " - 协议 " + dev.msc.protocol.MinecraftVersions.DEFAULT.protocol());
        dev.msc.remote.RemotePing pinged = dev.msc.remote.RemotePing.fetch(
                new dev.msc.remote.RemoteServerEntry("MSC 焦点服务端", "127.0.0.1", port),
                dev.msc.protocol.MinecraftVersions.DEFAULT.protocol(), 5000);
        OUT.println("[MSC] status 回包原话 = " + pinged.json());
        OUT.println("[MSC] 读出来的牌子 = " + pinged.software()
                + " | version.name = " + pinged.versionName()
                + " | 人数 = " + pinged.online() + "/" + pinged.max()
                + " | 失败 = " + pinged.error());

        host.sendConsoleCommand("version");
        Thread.sleep(3000);
        OUT.println("[MSC] 控制台转发正常，现在改走 API 停止服务器");

        // 先摘 hook 再停服：Paper 的 ServerShutdownThread 既钉着 loader，
        // 又只会睡循环等服务器停 —— 留着它连退出都退不掉（实测卡了 13 分钟）
        OUT.println("[MSC] 服务器停止前摘掉 shutdown hook = " + host.dropHooksOwnedByServer());
        int patched = dev.msc.agent.ExitPatch.patchedCount();
        OUT.println("[MSC] ExitPatch 生效 = " + (patched > 0
                ? "是，已替换 " + patched + " 处 System.exit"
                : "否（未带 -javaagent，或该类不再叫 onServerExit）—— 停止服务器会带走本进程"));

        long stopStart = System.currentTimeMillis();
        OUT.println("[MSC] " + host.stopViaApi());
        OUT.println("[MSC] " + host.awaitTermination(90_000));
        OUT.println("[MSC] 服务器停止耗时 = " + (System.currentTimeMillis() - stopStart)
                + "ms，此刻进程还活着 = " + (dev.msc.agent.ExitPatch.patchedCount() > 0 ? "靠 ExitPatch" : "???"));
        OUT.println("[MSC] " + host.closeLoggingBackend());
        probe.report("停止后");

        ClassLoader paperclipLoader = host.paperclipLoader();
        ThreadCensus.take(serverLoader, paperclipLoader).print(OUT);

        int reaped = ThreadCensus.reapServerThreads(serverLoader, paperclipLoader, 3000);
        OUT.println("[MSC] 定点收线程 = " + reaped + " 条");
        probe.report("收线程后");
        OUT.println("[MSC] 收完之后还钉着服务端的线程与 hook：");
        ThreadCensus.take(serverLoader, paperclipLoader).print(OUT);

        host.release();
        List<String> retained = probe.awaitUnload(20_000);
        probe.report("强制 GC 后");
        OUT.println("[MSC] 仍被钉住的 loader = " + (retained.isEmpty() ? "无，全部真卸载" : retained));

        host.restoreConsole();
        OUT.println("[MSC] 尖峰结束");
        OUT.flush();
        finish(0);
    }

    /**
     * 阳性对照：探针报"仍被钉住"时，要能区分"服务端真的没卸载"和"探针本身永远报钉住"。
     * 两个对照加载器同源同尺寸，各自独立定义了一份 dev.msc 类：一个丢掉引用（预期卸载），
     * 一个钉在静态字段上（预期钉住）。三个结果一起看，"server" 的读数才有意义。
     */
    private static void addDecoys(LeakProbe probe) throws Exception {
        URL ownCode = LeakProbe.class.getProtectionDomain().getCodeSource().getLocation();
        probe.track("对照-应卸载", defineCopy(ownCode));
        pinnedDecoy = defineCopy(ownCode);
        probe.track("对照-应钉住", pinnedDecoy);
        OUT.println("[MSC] 对照加载器已登记：一个丢引用、一个钉静态字段");
    }

    private static ClassLoader defineCopy(URL ownCode) throws Exception {
        URLClassLoader decoy = new URLClassLoader("msc-decoy", new URL[] {ownCode},
                ClassLoader.getPlatformClassLoader());
        decoy.loadClass("dev.msc.server.LeakProbe");
        return decoy;
    }

    /** 中止也要把可能半起的服务端收拾干净，并且活到能把读数打出来。 */
    private static void abort(EmbeddedPaperHost host, LeakProbe probe, int code) throws InterruptedException {
        OUT.println("[MSC] 中止：摘 hook = " + host.dropHooksOwnedByServer());
        OUT.println("[MSC] 中止前尝试 API 停止服务器: " + host.stopViaApi());
        OUT.println("[MSC] " + host.awaitTermination(30_000));
        host.release();
        probe.report("中止时");
        host.restoreConsole();
        OUT.flush();
        finish(code);
    }

    /**
     * 收尾一律用 halt 而不是 System.exit：实测 System.exit 会 join 服务端自己的
     * ServerShutdownThread，那个线程只会睡循环等服务器停，等不到就永久卡住退出（上一次卡了 13 分钟，只能 taskkill）。
     * halt 跳过全部 hook —— 前提是我们已经确认服务端真的停干净、世界数据落盘。
     */
    private static void finish(int code) {
        mscInitiatedExit.set(true);
        OUT.println("[MSC] Runtime.halt(" + code + ") —— 不走 System.exit，避免被服务端 hook 拖住");
        OUT.flush();
        Runtime.getRuntime().halt(code);
    }

    private ServerRunMain() {
    }
}
