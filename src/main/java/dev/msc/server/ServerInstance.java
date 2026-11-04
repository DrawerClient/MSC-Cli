package dev.msc.server;

import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import dev.msc.util.Times;

/**
 * 「焦点服务端」的运行门面：把 {@link EmbeddedPaperHost} 那套一次性尖峰脚本，
 * 变成界面能反复驱动的状态机。
 *
 * 三条设计约束，都是前面实测换来的：
 * <ul>
 *   <li>起停服一律丢给单线程 worker，UI 线程绝不阻塞 —— 光「等就绪」就是几十秒。</li>
 *   <li>每一步都把原话写进日志环（含失败原因），界面上读到的永远是真读数，不是猜的进度。</li>
 *   <li>一个进程只跑一个内嵌服务端：loader、System.out、stdin 都是全局的，多起一个就是互相踩。</li>
 * </ul>
 */
public final class ServerInstance {
    private static final int LOG_LIMIT = 800;
    /** 就绪等待的硬上限：paperclip 现解补丁 + 首启生成世界，慢机器上确实要两分钟以上。 */
    private static final long BOOT_TIMEOUT_MS = 240_000;
    /** 进度 creep 的参考耗时，只用来画条，不代表服务端真给了进度。 */
    private static final double BOOT_ESTIMATE_MS = 90_000;

    public enum Phase {
        IDLE("未运行", "phase.idle"), PREPARING("服务器创建中", "phase.preparing"),
        STARTING("服务器启动中", "phase.starting"), READY("运行中", "phase.ready"),
        STOPPING("服务器停止中", "phase.stopping"), STOPPED("已停止", "phase.stopped"),
        FAILED("失败", "phase.failed");

        private final String label;
        /** 界面文字的家在语言文件里：label 给日志和探针用，key 给 UI 用。 */
        private final String key;

        Phase(String label, String key) {
            this.label = label;
            this.key = key;
        }

        public String label() {
            return label;
        }

        public String key() {
            return key;
        }
    }

    /** UI 每帧读一次的快照；全是不可变值，读的时候不需要锁。 */
    public record Status(Phase phase, String headline, double progress, boolean progressEstimated,
                         long elapsedMs, String profileName, int port, String mode, String layout,
                         String lastAction, boolean exitPatchArmed, boolean running) {
        public boolean busy() {
            return phase == Phase.PREPARING || phase == Phase.STARTING || phase == Phase.STOPPING;
        }

        /**
         * 进度条只在「有一段活儿正在跑」时存在：跑完（就绪 / 停止 / 失败）就撤，
         * 挂着一条永远 100% 的条子只会让人以为它还在报什么。
         */
        public boolean showProgress() {
            return busy();
        }
    }

    private final ServerLayout layout;
    /** 构造时的真 stdout：宿主起服后会把它换成 tee，日志必须继续写到这个上，否则自我回调。 */
    private final java.io.PrintStream out = System.out;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable ->
            new Thread(runnable, "msc-focus-server"));
    private final Deque<String> logLines = new ArrayDeque<>();
    private final Deque<Long> logTimes = new ArrayDeque<>();

    private volatile Phase phase = Phase.IDLE;
    private volatile String headline = "未启动过服务器";
    private volatile String lastAction = "无";
    private volatile String modeHint = "未启动";
    private volatile long startedAt;
    /** 停服那一段的起点：进度条按它走，但不占用 startedAt，否则运行时长会被停服动作冲掉。 */
    private volatile long stopStartedAt;
    /** 停服 / 失败那一刻定格的时长；0 表示还在跑，读数继续走。下次起服会清掉。 */
    private volatile long frozenElapsedMs;
    private volatile ServerProfile profile;
    private volatile FocusGateway focusGateway = FocusGateway.unattached();
    /** 最近一次起服算出来的焦点玩家目标；没起过就是 null，焦点视角面板靠它说话。 */
    private volatile FocusTarget focusTarget;

    private volatile EmbeddedPaperHost host;
    private volatile ClassLoader serverLoader;
    private volatile Object nmsServer;
    private volatile LeakProbe probe;

    public ServerInstance() {
        this(ServerLayout.discover());
    }

    public ServerInstance(ServerLayout layout) {
        this.layout = layout;
        log("布局: " + layout.describe());
    }

    public ServerLayout layout() {
        return layout;
    }

    /** 服务端 loader；没起起来就是 null，插件面靠它决定能不能反射。 */
    public ClassLoader serverLoader() {
        return serverLoader;
    }

    /** NMS 的 MinecraftServer 实例，插件动作要用它把活儿排给 tick 线程。 */
    public Object nmsServer() {
        return nmsServer;
    }

    public Phase phase() {
        return phase;
    }

    /** 焦点客户端在这里注册：起服就绪后自动 attach，停服前自动 detach。 */
    public void setFocusGateway(FocusGateway gateway) {
        focusGateway = gateway == null ? FocusGateway.unattached() : gateway;
        log("焦点客户端接入位 = " + focusGateway.name());
    }

    public String focusGatewayName() {
        return focusGateway.name();
    }

    /**
     * 焦点客户端本体：界面要问状态、要代玩家发命令与聊天，都从这里拿。
     * 没注册时拿到的是「未接入」占位，它自己会把「没接」照实说出来。
     */
    public FocusGateway focusGateway() {
        return focusGateway;
    }

    /** 焦点玩家该连到哪里；起服算出来后一直留着，停服也留着（面板要说的是「刚才那个」）。 */
    public FocusTarget focusTarget() {
        return focusTarget;
    }

    public Status status() {
        long elapsed = elapsedNow();
        long stopElapsed = stopStartedAt == 0 ? 0 : System.currentTimeMillis() - stopStartedAt;
        double progress = switch (phase) {
            case IDLE, STOPPED -> 0.0;
            case FAILED -> 1.0;
            case PREPARING -> 0.05;
            case STARTING -> Math.min(0.95, 0.1 + 0.85 * Math.min(1.0, elapsed / BOOT_ESTIMATE_MS));
            case STOPPING -> Math.min(0.95, stopElapsed / 30_000.0);
            case READY -> 1.0;
        };
        return new Status(phase, headline, progress, phase == Phase.STARTING, elapsed,
                profile == null ? "—" : profile.name(), profile == null ? 0 : profile.port(),
                modeHint, layout.describe(), lastAction, dev.msc.agent.ExitPatch.patchedCount() > 0,
                phase == Phase.READY);
    }

    /**
     * 服务端停了，计时就该停在它真跑了多久上 —— 之前它跟着墙钟一直涨，
     * 一个停了两小时的服务端会显示「运行 2 小时」，那是假的。
     */
    public long elapsedNow() {
        long frozen = frozenElapsedMs;
        if (frozen > 0) {
            return frozen;
        }
        long start = startedAt;
        return start == 0 ? 0 : System.currentTimeMillis() - start;
    }

    /** 把时长定格在现在这一刻（停服与失败两条路都走这里）。 */
    private void freezeElapsed() {
        long start = startedAt;
        frozenElapsedMs = start == 0 ? 0 : System.currentTimeMillis() - start;
    }

    /** 启动服务器：立刻返回，真活儿在 worker 上排队。已经在跑或正忙就一句话解释为什么不动。 */
    public String start(ServerProfile wanted) {
        if (wanted == null) {
            return "未选中条目，不启动服务器";
        }
        Phase current = phase;
        if (current == Phase.PREPARING || current == Phase.STARTING || current == Phase.STOPPING) {
            return "正忙（" + current.label() + "），请等这一步完成";
        }
        if (current == Phase.READY) {
            return "服务器已在运行：" + (profile == null ? "?" : profile.name()) + "，请先停止再启动";
        }
        profile = wanted;
        startedAt = System.currentTimeMillis();
        // 上一期定格住的时长清零：新起一次服，计时必须从 0 走
        frozenElapsedMs = 0;
        stopStartedAt = 0;
        focusTarget = null;
        phase = Phase.PREPARING;
        headline = "准备启动 " + wanted.name();
        worker.submit(() -> doStart(wanted));
        return "已排入服务器启动队列：" + wanted.name() + " 端口 " + wanted.port();
    }

    private void doStart(ServerProfile wanted) {
        try {
            if (!wanted.eulaAccepted()) {
                fail("该条目未勾选 EULA，MSC 不代用户同意，也不写 eula.txt");
                return;
            }
            if (!layout.hasBundle()) {
                fail("找不到 paperclip bundle jar —— " + layout.describe());
                return;
            }
            Files.createDirectories(layout.pluginsDir());
            if (!ServerPropertiesTuner.eulaAccepted(layout.serverDir())) {
                ServerPropertiesTuner.acceptEula(layout.serverDir());
                log("条目里勾过 EULA，已写 " + layout.serverDir().resolve("eula.txt"));
            }

            MscServerConfig config = new MscServerConfig(layout.serverDir(), layout.bundleJar(),
                    wanted.port(), wanted.onlineMode(), wanted.enforceSecureProfile(),
                    "MSC 焦点服务端 - " + wanted.name(), wanted.gameMode(), wanted.options());
            var props = ServerPropertiesTuner.apply(config);
            log("server.properties: server-port=" + props.getProperty("server-port")
                    + " online-mode=" + props.getProperty("online-mode")
                    + " enforce-secure-profile=" + props.getProperty("enforce-secure-profile")
                    + " gamemode=" + props.getProperty("gamemode")
                    + " 附加项 " + wanted.options().size() + " 条");
            // 焦点玩家的权限只在焦点客户端在线那一段生效，靠服务端内存里的临时条目给；
            // 内存里加一条时服务端自己会落一次盘，MSC 随即按改动前那份写回；别人的 OP 条目与昵称一律不动。
            log("焦点玩家权限: " + (wanted.focusPlayerOp()
                    ? "条目勾了临时提权 - 由焦点客户端在连接建立后向服务端内存申请，盘上的 ops.json 按改动前原样写回"
                    : "条目未勾临时提权 - 焦点客户端进服后不申请任何权限，MSC 不碰 ops.json"));
            reportHeapTruth(wanted);

            phase = Phase.STARTING;
            startedAt = System.currentTimeMillis();
            headline = "等待服务端加载世界";
            probe = new LeakProbe();
            host = new EmbeddedPaperHost(config, probe);
            host.onLogLine(this::logFromServer);
            host.start();
            modeHint = host.mode();
            log("驱动方式 = " + host.mode());

            ClassLoader loader = host.awaitServerLoader(BOOT_TIMEOUT_MS);
            if (loader == null) {
                fail("服务器启动失败：最后停在「" + host.readinessFailure() + "」，原因见日志尾部");
                cleanupAfterFailedBoot();
                return;
            }
            serverLoader = loader;
            nmsServer = host.nmsServerOrNull();
            log(host.describeServer());

            focusTarget = new FocusTarget("127.0.0.1", wanted.port(), wanted.focusPlayer(),
                    wanted.gameMode(), wanted.onlineMode(), wanted.enforceSecureProfile(),
                    wanted.focusPlayerOp(), host.serverVersion(), serverLoader, nmsServer);
            if (wanted.autoJoinFocusPlayer()) {
                // 自动加入算启动这一步的一部分：放在 READY 之前的话，进度条撤了、状态写着「运行中」，
                // 焦点玩家其实还没连上，面板会亮一句「未接入」——那是几十毫秒后才填真的位置。
                headline = "焦点玩家加入服务器中";
                log("焦点玩家: " + focusGateway.attach(focusTarget));
            } else {
                log("条目未设自动加入，跳过焦点玩家（目标 " + focusTarget.describe() + "）");
            }

            phase = Phase.READY;
            headline = "运行中 · 端口 " + wanted.port();
            lastAction = "启动耗时 " + Times.human(System.currentTimeMillis() - startedAt);
            log("服务端就绪，耗时 " + Times.human(System.currentTimeMillis() - startedAt));
        } catch (Throwable failure) {
            Throwable root = failure;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            fail("服务器启动异常 " + root.getClass().getName() + ": " + root.getMessage());
            root.printStackTrace();
            cleanupAfterFailedBoot();
        }
    }

    /**
     * 内嵌模式下堆大小改不了：-Xmx 在 JVM 启动那一刻就定死了。
     * 与其假装条目里的 heapMb 生效，不如把两个数一起打出来。
     */
    private void reportHeapTruth(ServerProfile wanted) {
        long maxMb = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        log("堆: 本进程 -Xmx = " + maxMb + "MB，条目写的 " + wanted.heapMb() + "MB —— "
                + (maxMb >= wanted.heapMb() ? "够用（内嵌服务端共用本进程的堆）"
                : "超出，服务端只能用到 " + maxMb + "MB；要按条目给的堆跑就得让服务端独立成进程"));
    }

    public String stop() {
        Phase current = phase;
        if (current == Phase.PREPARING || current == Phase.STARTING || current == Phase.STOPPING) {
            return "正忙（" + current.label() + "），停止指令已忽略";
        }
        if (host == null) {
            return "无运行中的服务器可停止";
        }
        stopStartedAt = System.currentTimeMillis();
        phase = Phase.STOPPING;
        headline = "服务器停止中";
        worker.submit(this::doStop);
        return "已排入服务器停止队列";
    }

    /**
     * 顺序是实测出来的，不能随意调：
     * 先摘服务端自己的 shutdown hook（否则它们钉着 loader，还可能把退出拖死），
     * 再走 API 停服（控制台 /stop 在内嵌下 NPE），等 tick 线程真结束，
     * 然后收日志后端 —— log4j 的 AsyncAppender 线程和上下文直接引用服务端类，
     * 不收就永远测不出卸载。
     */
    private void doStop() {
        EmbeddedPaperHost stopping = host;
        try {
            log("焦点客户端: " + focusGateway.detach());
            log("摘服务端 shutdown hook = " + stopping.dropHooksOwnedByServer());
            log(stopping.stopViaApi());
            if (dev.msc.agent.ExitPatch.patchedCount() == 0) {
                log("提醒：本进程未加载 ExitPatch（缺 -javaagent），服务端 onServerExit 末尾的 "
                        + "System.exit 会把 MSC 一起带走；gradlew run 已配好 agent，手动 java 启动才会缺");
            }
            log(stopping.awaitTermination(90_000));
            log(stopping.closeLoggingBackend());
            int reaped = ThreadCensus.reapServerThreads(stopping.serverLoader(), stopping.paperclipLoader(), 1500);
            log("回收服务端线程 = " + reaped + " 条");
            stopping.release();
            List<String> retained = probe == null ? List.of() : probe.awaitUnload(15_000);
            log(retained.isEmpty() ? "类加载器全部真卸载" : "仍被钉住的 loader = " + retained);
            lastAction = "服务器停止耗时 " + Times.human(System.currentTimeMillis() - stopStartedAt)
                    + "，本次运行 " + Times.human(System.currentTimeMillis() - startedAt);
            freezeElapsed();
            phase = Phase.STOPPED;
            headline = "已停止";
        } catch (Throwable failure) {
            fail("服务器停止异常: " + failure);
            failure.printStackTrace();
        } finally {
            stopping.restoreConsole();
            host = null;
            serverLoader = null;
            nmsServer = null;
        }
    }

    private void cleanupAfterFailedBoot() {
        EmbeddedPaperHost stuck = host;
        if (stuck == null) {
            return;
        }
        try {
            log("失败收尾: 摘 hook = " + stuck.dropHooksOwnedByServer());
            stuck.release();
            stuck.restoreConsole();
        } catch (Throwable alsoFailed) {
            log("失败收尾未完全: " + alsoFailed);
        }
        host = null;
        serverLoader = null;
        nmsServer = null;
    }

    private void fail(String reason) {
        phase = Phase.FAILED;
        headline = reason;
        lastAction = reason;
        freezeElapsed();
        log(reason);
    }

    /** 控制台文本转发；只在服务端真在跑时才写，管道断了要说清。 */
    public String console(String line) {
        EmbeddedPaperHost current = host;
        if (current == null || phase != Phase.READY) {
            return "服务端未运行，命令未发送: " + line;
        }
        try {
            current.sendConsoleCommand(line);
            log("> " + line);
            return "已送入服务端控制台（结果看日志）";
        } catch (Exception broken) {
            return "命令写入失败: " + broken;
        }
    }

    /** 磁盘视图：不需要服务端在跑，界面任何时候都能列出 plugins/ 里有什么。 */
    public List<PluginJar> diskPlugins() {
        return PluginJar.index(layout.pluginsDir()).scan();
    }

    /** 服务端里的真状态；读不到就带着一句实话回来。 */
    public PluginControl.View runtimePlugins() {
        return PluginControl.read(serverLoader);
    }

    public String describeRunning() {
        EmbeddedPaperHost current = host;
        if (current == null) {
            return "无运行中的服务端（phase=" + phase.label() + "，最后一次动作: " + lastAction + "）";
        }
        return current.describeServer();
    }

    public String tickThreadState() {
        EmbeddedPaperHost current = host;
        if (current == null) {
            return "无";
        }
        Thread tick = current.tickThread();
        return tick == null ? "tick 线程不在（服务端可能已经停了）"
                : tick.getName() + " alive=" + tick.isAlive();
    }

    /** 插件动作全部排队执行：它们要等 tick 线程，最长 15 秒，不能让界面冻住。 */
    public String act(String label, Supplier<String> action) {
        Phase current = phase;
        if (current == Phase.PREPARING || current == Phase.STARTING || current == Phase.STOPPING) {
            return "正忙（" + current.label() + "），" + label + "已忽略";
        }
        worker.submit(() -> {
            try {
                String outcome = action.get();
                lastAction = label + ": " + outcome;
                log(lastAction);
            } catch (Throwable failure) {
                lastAction = label + " 抛异常: " + failure;
                log(lastAction);
            }
        });
        return label + " 已排队，结果写进日志";
    }

    /** 关窗口时用这个：把停服跑完再返回，否则非守护的服务端线程会让进程赖着不走。 */
    public void stopAndWait(long timeoutMs) {
        if (host == null) {
            return;
        }
        Future<?> pending = worker.submit(this::doStop);
        try {
            pending.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception tooSlow) {
            log("停止未在 " + timeoutMs + "ms 内完成: " + tooSlow);
        }
    }

    public void log(String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        ring(line);
        out.println("[MSC] " + line);
    }

    /**
     * 服务端自己已经打到 stdout 了，这类行只进环。
     * 再打一次会经过宿主装的 tee 回调回来，日志就会自我刷屏 —— 这是实测踩过的坑。
     */
    public void logFromServer(String line) {
        if (line != null && !line.isBlank()) {
            ring(line);
        }
    }

    private void ring(String line) {
        synchronized (logLines) {
            logLines.addLast(line);
            logTimes.addLast(System.currentTimeMillis());
            while (logLines.size() > LOG_LIMIT) {
                logLines.removeFirst();
                logTimes.removeFirst();
            }
        }
    }

    /** 尾部若干行，附带毫秒时间戳 —— 出问题时要能看出是哪一步、什么时候。 */
    public List<String> tail(int lines) {
        List<String> stamped = new ArrayList<>();
        synchronized (logLines) {
            int from = Math.max(0, logLines.size() - lines);
            List<String> all = new ArrayList<>(logLines);
            List<Long> times = new ArrayList<>(logTimes);
            for (int index = from; index < all.size(); index++) {
                stamped.add(String.format("%1$tH:%1$tM:%1$tS  %2$s", times.get(index), all.get(index)));
            }
        }
        return stamped;
    }

    public boolean pluginsDirExists() {
        return Files.isDirectory(layout.pluginsDir());
    }
}
