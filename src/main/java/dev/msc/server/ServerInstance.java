package dev.msc.server;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import dev.msc.protocol.MinecraftVersions;
import dev.msc.util.BuildInfo;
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
    /** 就绪等待的硬上限：F: 这类 U 盘上首启读区块会超过四分钟，给到十分钟。 */
    private static final long BOOT_TIMEOUT_MS = 600_000;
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

    private volatile ServerLayout layout;
    /** 构造时的真 stdout：宿主开服后会把它换成 tee，日志必须继续写到这个上，否则自我回调。 */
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
    /** 停服 / 失败那一刻定格的时长；0 表示还在跑，读数继续走。下次开服会清掉。 */
    private volatile long frozenElapsedMs;
    private volatile ServerProfile profile;
    private volatile FocusGateway focusGateway = FocusGateway.unattached();
    /** 最近一次开服算出来的焦点玩家目标；没起过就是 null，焦点视角面板靠它说话。 */
    private volatile FocusTarget focusTarget;
    /** 焦点客户端的可编辑信息；uuid/生命值先存着，重连只换昵称/模式/权限。 */
    private volatile String focusClientUuid = "";
    private volatile int focusClientHealth = 20;
    private volatile int focusClientOp;
    private volatile boolean avatarEnabled;
    private volatile dev.msc.bridge.LocalPlayerGateway avatarBot;
    private volatile dev.msc.bridge.FocusPlayerControl avatarControl;
    private volatile String avatarBotName = "";
    private volatile float avatarHealth = -1;
    private volatile int avatarFood = -1;
    private volatile float avatarSaturation;
    private volatile int avatarHurt;
    private volatile double[] focusLocalPose;
    private volatile long focusLocalPoseAt;
    private volatile boolean avatarSyncRequested;
    private volatile String avatarMode = "";
    private final java.util.concurrent.ConcurrentLinkedDeque<String> avatarEvents =
            new java.util.concurrent.ConcurrentLinkedDeque<>();
    private Thread avatarThread;

    private volatile EmbeddedPaperHost host;
    private volatile ClassLoader serverLoader;
    private volatile Object nmsServer;
    private volatile LeakProbe probe;
    /** 排队动作的完成计数：界面靠它知道「刚才那一下真的跑完了」，不用去猜 worker 忙不忙。 */
    private final java.util.concurrent.atomic.AtomicInteger finishedActions =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 最近一次排队动作的结论（成功/失败原话），由 worker 写、界面读。 */
    private volatile String lastActionResult = "";
    /**
     * 服务端目录的独占锁：两个 MSC 实例同时往同一个 server/ 起 Paper，会话锁会撞在
     * world/session.lock 上（实测：「另一个程序已锁定文件的一部分」），所以开服前先自己锁住
     * 整个目录，第二个实例直接得到一句人话而不是服务端的崩溃栈。
     */
    private FileChannel serverLockChannel;
    private FileLock serverLock;

    public ServerInstance() {
        this(ServerLayout.discover());
    }

    public ServerInstance(ServerLayout layout) {
        this.layout = layout;
        avatarEnabled = dev.msc.config.GlobalSettings.shared().avatarEnabled();
        log("布局: " + layout.describe());
        if (avatarEnabled) {
            setAvatarEnabled(true);
        }
    }

    public ServerLayout layout() {
        return layout;
    }

    /** 切换下一次启动使用的服务端目录；运行中不允许换。 */
    public void useLayout(ServerLayout next) {
        if (phase == Phase.IDLE || phase == Phase.STOPPED || phase == Phase.FAILED) {
            layout = next;
        }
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

    /** 焦点客户端在这里注册：开服就绪后自动 attach，停服前自动 detach。 */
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

    /** 焦点玩家该连到哪里；开服算出来后一直留着，停服也留着（面板要说的是「刚才那个」）。 */
    public FocusTarget focusTarget() {
        return focusTarget;
    }

    public String focusClientUuid() {
        return focusClientUuid;
    }

    public int focusClientHealth() {
        return focusClientHealth;
    }

    public int focusClientOp() {
        return focusClientOp;
    }

    /** 当前断开状态下重新部署同一套目标；没有目标就照实说。 */
    public String reattachFocusClient() {        FocusTarget target = focusTarget;
        if (target == null) {
            return "焦点客户端还没有可重连的目标：先把服务端开起来";
        }
        return reattachFocusClient(target.playerName(), focusClientUuid, target.gameMode(),
                focusClientHealth, focusClientOp);
    }

    /** 编辑后重连：昵称、模式、权限会写进新目标；uuid/生命值先记着，协议层还没用上。 */
    public String reattachFocusClient(String name, String uuid, String gameMode, int health,
                                      int op) {
        FocusTarget old = focusTarget;
        if (old == null) {
            return "焦点客户端还没有可重连的目标：先把服务端开起来";
        }
        if (focusGateway.attached()) {
            return "焦点客户端已经接入，先结束它再部署新的";
        }
        if (name == null || name.isBlank()) {
            return "昵称不能为空";
        }
        FocusTarget updated = new FocusTarget(old.host(), old.port(), name, gameMode,
                old.onlineMode(), old.enforceSecureProfile(), op > 0, old.serverVersion(),
                old.serverLoader(), old.nmsServer());
        focusTarget = updated;
        focusClientUuid = uuid == null ? "" : uuid;
        focusClientHealth = Math.max(0, Math.min(20, health));
        focusClientOp = Math.max(0, Math.min(4, op));
        String result = focusGateway.attach(updated);
        log("焦点客户端重新部署: " + result);
        return result;
    }

    public boolean avatarEnabled() {
        return avatarEnabled;
    }

    public String avatarName() {
        return avatarBotName;
    }

    /** Focus 视角执行 tp 时查询目标玩家坐标。 */
    public double[] playerPosition(String playerName) {
        dev.msc.bridge.FocusPlayerControl control = avatarControl;
        return control == null ? null : control.position(playerName);
    }

    public boolean avatarAttached() {
        var bot = avatarBot;
        return bot != null && bot.attached();
    }

    /** Avatar 管理页的「立即同步」：只脉冲一次，不等 50ms 周期。 */
    public void syncAvatarNow() {
        avatarSyncRequested = true;
    }

    public float avatarHealth() {
        return avatarHealth;
    }

    public int avatarFood() {
        return avatarFood;
    }

    public float avatarSaturation() {
        return avatarSaturation;
    }

    public int avatarHurt() {
        return avatarHurt;
    }

    public java.util.List<String> avatarEvents() {
        return java.util.List.copyOf(avatarEvents);
    }

    /** PlayScreen 每帧把本机第一人称的位置报上来，Avatar 用它替代有延迟的服务端读数。 */
    public void noteFocusPose(double x, double y, double z, float yaw, float pitch) {
        focusLocalPose = new double[]{x, y, z, yaw, pitch};
        focusLocalPoseAt = System.currentTimeMillis();
    }

    /** 焦点客户端做了破坏/放置/攻击：让代理也挥手，其他客户端能看到动作。 */
    public void noteFocusAction(String action) {
        pushAvatarEvent("交互: " + action);
        var bot = avatarBot;
        if (bot != null && bot.attached()) {
            bot.swing();
        }
    }

    /** 代理客户端最近收到的交互/聊天行，给界面端看。 */
    public java.util.List<String> avatarLogs() {
        var bot = avatarBot;
        if (bot == null) {
            return java.util.List.of();
        }
        java.util.List<String> lines = bot.recentLog();
        if (lines.size() > 4) {
            lines = lines.subList(lines.size() - 4, lines.size());
        }
        return java.util.List.copyOf(lines);
    }

    private void updateAvatarFeedback(dev.msc.bridge.FocusPlayerControl.PlayerStatus status) {
        float previous = avatarHealth;
        avatarHealth = status.health();
        avatarFood = status.food();
        avatarSaturation = status.saturation();
        avatarHurt = status.hurtTime();
        if (previous < 0) {
            pushAvatarEvent(String.format("接入：HP %.1f / 20，饱食 %d", status.health(), status.food()));
        } else if (status.health() < previous) {
            pushAvatarEvent(String.format("受击：HP %.1f → %.1f", previous, status.health()));
        }
        if (status.health() <= 0) {
            pushAvatarEvent("代理死亡");
        }
    }

    private void pushAvatarEvent(String line) {
        avatarEvents.addFirst(line);
        while (avatarEvents.size() > 8) {
            avatarEvents.removeLast();
        }
    }

    /** Avatar 代理实体：打开后由后台线程把焦点玩家的位置/朝向同步给一个盔甲架。 */
    public void setAvatarEnabled(boolean enabled) {
        avatarEnabled = enabled;
        if (!enabled) {
            stopAvatar();
            return;
        }
        if (avatarThread == null || !avatarThread.isAlive()) {
            avatarThread = new Thread(this::avatarLoop, "MSC-Avatar");
            avatarThread.setDaemon(true);
            avatarThread.start();
        }
    }

    private static String avatarModeName(int mode) {
        return switch (mode) {
            case 0 -> "survival";
            case 1 -> "creative";
            case 2 -> "adventure";
            case 3 -> "spectator";
            default -> "";
        };
    }

    private void avatarLoop() {        int feedbackTick = 0;
        int syncTick = 0;
        while (avatarEnabled) {
            try {
                FocusGateway gateway = focusGateway;
                FocusTarget target = focusTarget;
                double[] local = focusLocalPose;
                double[] pos = local != null
                        && System.currentTimeMillis() - focusLocalPoseAt < 1_000 ? local
                        : gateway.playerState();
                if (pos != null && target != null && phase == Phase.READY) {
                    if (avatarBot != null && !avatarBot.attached()) {
                        avatarBot = null;
                        avatarBotName = "";
                        avatarMode = "";
                    }
                    String liveMode = avatarModeName(gateway.gameMode());
                    if (avatarBot != null && avatarBot.attached() && liveMode != null
                            && !liveMode.isBlank() && !liveMode.equalsIgnoreCase(avatarMode)) {
                        avatarBot.detach();
                        avatarBot = null;
                        avatarBotName = "";
                        avatarMode = "";
                    }
                    if (avatarBot == null) {
                        String base = dev.msc.config.GlobalSettings.shared().avatarName()
                                + "_" + target.playerName();
                        String name = base.length() > 16 ? base.substring(0, 16) : base;
                        FocusTarget botTarget = new FocusTarget(target.host(), target.port(), name,
                                target.gameMode(), target.onlineMode(),
                                target.enforceSecureProfile(), false, target.serverVersion(),
                                target.serverLoader(), target.nmsServer());
                        dev.msc.bridge.LocalPlayerGateway bot =
                                new dev.msc.bridge.LocalPlayerGateway(this::log);
                        String result = bot.attach(botTarget);
                        log("Avatar 代理客户端: " + result);
                        if (bot.attached()) {
                            avatarBot = bot;
                            avatarBotName = name;
                            avatarMode = target.gameMode();
                            if (target.serverLoader() != null && target.nmsServer() != null) {
                                avatarControl = new dev.msc.bridge.FocusPlayerControl(
                                        target.serverLoader(), target.nmsServer(), this::log);
                                log("Avatar 生命值: "
                                        + avatarControl.setHealth(name, focusClientHealth));
                            }
                        }
                    }
                    if (avatarBot != null && avatarBot.attached()) {
                        boolean keep = dev.msc.config.GlobalSettings.shared().avatarKeepSynced();
                        if (keep || avatarSyncRequested) {
                            avatarBot.moveTo(pos[0], pos[1], pos[2], (float) pos[3],
                                    (float) pos[4]);
                            avatarSyncRequested = false;
                            if (avatarControl != null) {
                                String synced = avatarControl.teleport(avatarBotName,
                                        pos[0], pos[1], pos[2], (float) pos[3], (float) pos[4]);
                                if (synced.startsWith("同步失败")) {
                                    log("Avatar 位置同步: " + synced);
                                }
                            }
                        }
                        if (avatarControl != null && !avatarBotName.isBlank()
                                && feedbackTick++ % 4 == 0) {
                            var status = avatarControl.status(avatarBotName);
                            if (status != null) {
                                updateAvatarFeedback(status);
                            }
                        }
                    }
                }
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                return;
            } catch (Throwable failure) {
                log("Avatar 同步失败: " + failure);
            }
        }
    }

    private void stopAvatar() {
        avatarEnabled = false;
        Thread thread = avatarThread;
        avatarThread = null;
        if (thread != null) {
            thread.interrupt();
        }
        var bot = avatarBot;
        avatarBot = null;
        avatarControl = null;
        avatarBotName = "";
        avatarMode = "";
        avatarHealth = -1;
        avatarFood = -1;
        avatarSaturation = 0;
        avatarHurt = 0;
        avatarEvents.clear();
        if (bot != null) {
            log("Avatar 代理客户端: " + bot.detach());
        }
    }

    private void runOnServer(Runnable action) {
        try {
            nmsServer.getClass().getMethod("executeIfPossible", Runnable.class)
                    .invoke(nmsServer, action);
        } catch (Throwable failure) {
            log("Avatar 排不进服务端 tick: " + failure);
        }
    }

    public Status status() {        long elapsed = elapsedNow();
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
            if (!acquireServerLock()) {
                fail("另一个 MSC 进程正在使用服务端目录 " + layout.serverDir()
                        + "（.msc-server.lock 被占用）—— 同一个 world/ 不能两个进程一起开");
                return;
            }
            if (!wanted.eulaAccepted()) {
                fail("该条目未勾选 EULA，MSC 不代用户同意，也不写 eula.txt");
                return;
            }
            // 版本号必须落到真正要起的那份 jar 上：downloads/paper-<版本>-*.jar；没有就按版本去下载
            java.nio.file.Path bundle = layout.bundleForVersion(wanted.version());
            if (bundle == null) {
                log("downloads/ 里没有 " + wanted.version() + " 的 bundle，向 Paper 要最新构建…");
                bundle = PaperDownloads.ensure(wanted.version(),
                        layout.serverDir().resolve("downloads"), this::log);
            }
            if (bundle == null) {
                fail("没有 " + wanted.version() + " 的 bundle jar：downloads/ 里找不到 paper-"
                        + wanted.version() + "-*.jar，自动下载也没成功；现有 " + layout.availableBundles());
                return;
            }
            Files.createDirectories(layout.pluginsDir());
            if (!ServerPropertiesTuner.eulaAccepted(layout.serverDir())) {
                ServerPropertiesTuner.acceptEula(layout.serverDir());
                log("条目里勾过 EULA，已写 " + layout.serverDir().resolve("eula.txt"));
            }

            MscServerConfig config = new MscServerConfig(layout.serverDir(), bundle,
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
            // 焦点服务端要在远程列表的 ping 里认得出自己：牌子在这一刻改掉，
            // 之后每一台由本程序起的 Paper 都报 PaperFocus（同一进程内只改一次）。
            log(host.publishFocusBrand());
            // 外面那一行是「别人家的服务端报了什么」，这一行是「MSC 这边跑的是哪一版」。
            // 构建号只从 ServerBuildInfo 那三格读，条目里的目标版本不能冒充跑起来的东西。
            log("MSCFocus 版本 " + BuildInfo.VERSION + " - 内嵌服务端 "
                    + (host.publishedBuild() == null ? "未取到" : host.publishedBuild())
                    + " - 协议 " + MinecraftVersions.DEFAULT.protocol());
            String actualVersion = host.serverVersion();
            if (actualVersion != null && !actualVersion.contains(wanted.version())) {
                log("注意：条目写的是 " + wanted.version() + "，跑起来的服务端是 " + actualVersion
                        + " —— 版本号和 bundle 对不上");
            }

            focusTarget = new FocusTarget("127.0.0.1", wanted.port(), wanted.focusPlayer(),
                    wanted.gameMode(), wanted.onlineMode(), wanted.enforceSecureProfile(),
                    wanted.focusPlayerOp(), host.serverVersion(), serverLoader, nmsServer);
            focusClientUuid = java.util.UUID.nameUUIDFromBytes(
                    ("OfflinePlayer:" + wanted.focusPlayer()).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .toString();
            focusClientHealth = 20;
            focusClientOp = wanted.focusPlayerOp() ? 4 : 0;
            if (wanted.autoJoinFocusPlayer()) {
                // 自动加入算启动这一步的一部分：放在 READY 之前的话，进度条撤了、状态写着「运行中」，
                // 焦点玩家其实还没连上，面板会亮一句「未接入」——那是几十毫秒后才填真的位置。
                headline = "焦点玩家加入服务器中";
                log("焦点玩家: " + focusGateway.attach(focusTarget));
            } else {
                log("条目未设自动加入，跳过焦点玩家（目标 " + focusTarget.describe() + "）");
            }

            phase = Phase.READY;
            headline = "运行中 - 端口 " + wanted.port();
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
            releaseServerLock();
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
        releaseServerLock();
        phase = Phase.FAILED;
        headline = reason;
        lastAction = reason;
        freezeElapsed();
        log(reason);
    }

    /**
     * 独占锁放在服务端目录里，但锁的是文件句柄，不是文件内容：进程崩溃/被关掉时系统自动释放，
     * 不会留下「上次没解锁」的假占用。tryLock 失败就是另一个活着的进程拿着它。
     */
    private boolean acquireServerLock() {
        try {
            Files.createDirectories(layout.serverDir());
            serverLockChannel = FileChannel.open(layout.serverDir().resolve(".msc-server.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            serverLock = serverLockChannel.tryLock();
            if (serverLock == null) {
                releaseServerLock();
                return false;
            }
            return true;
        } catch (Throwable failure) {
            releaseServerLock();
            log("服务端目录锁拿不到: " + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            return false;
        }
    }

    private void releaseServerLock() {
        if (serverLock != null) {
            try {
                serverLock.release();
            } catch (IOException ignored) {
                // 已经随句柄关掉也无所谓
            }
            serverLock = null;
        }
        if (serverLockChannel != null) {
            try {
                serverLockChannel.close();
            } catch (IOException ignored) {
                // 同上
            }
            serverLockChannel = null;
        }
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

    /**
     * 服务端自己报的构建（牌子 + Minecraft 版本 + 构建号）。还没开服就是 null，
     * 界面要照实摆「未起」，不能拿条目里写的目标版本顶上。
     */
    public String publishedBuild() {
        EmbeddedPaperHost current = host;
        if (current == null || status().phase() != Phase.READY) {
            return null;
        }
        return current.publishedBuild();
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
                lastActionResult = outcome;
                log(lastAction);
            } catch (Throwable failure) {
                lastAction = label + " 抛异常: " + failure;
                lastActionResult = label + " 抛异常: " + failure;
                log(lastAction);
            } finally {
                finishedActions.incrementAndGet();
            }
        });
        return label + " 已排队，结果写进日志";
    }

    /** 已完成的排队动作数：只增不减，界面记住上次的值就知道有没有新结论。 */
    public int finishedActions() {
        return finishedActions.get();
    }

    /** 最近一次排队动作的结论；还没跑过就是空串。 */
    public String lastActionResult() {
        return lastActionResult;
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
