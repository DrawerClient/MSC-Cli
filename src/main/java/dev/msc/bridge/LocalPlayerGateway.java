package dev.msc.bridge;

import dev.msc.protocol.MinecraftVersions;
import dev.msc.protocol.PacketTableStore;
import dev.msc.protocol.PacketTables;
import dev.msc.protocol.ProtocolClient;
import dev.msc.protocol.ProtocolVersion;
import dev.msc.protocol.play.PlaySession;
import dev.msc.server.FocusGateway;
import dev.msc.server.FocusTarget;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 焦点客户端：用 MSC **自己的协议栈**把「焦点玩家」变成服务端里一个真玩家。
 *
 * 走的是协议那条路（127.0.0.1 → {@link ProtocolClient} → {@link PlaySession}），
 * 不是 NMS 的对象通道：凭空造一个 ServerPlayer 要 Connection、要网络线程、要一串
 * 只有原版客户端才有的东西，而协议这条路已经逐字节量过（README「play 状态」一节）。
 * 两条路对 {@code FocusGateway} 是同一张缝，以后换成对象通道不必改服务端模块。
 *
 * 名字与权限（用户定的规矩）：
 * <ul>
 *   <li>焦点玩家名只是**本机这个自研客户端**进服时用的昵称；同名别人不算焦点玩家。</li>
 *   <li>连接之前先问服务端：这个名字被别的连接占着就临时接管 —— 把占名的那条踢下线，
 *       存档与头像一概不动，他稍后照样能连。</li>
 *   <li>权限比常规 OP 高（OWNERS 级 + 无视人数上限 + 允许飞行），但只在焦点客户端在线这一段有效：
 *       只改服务端内存。盘上那份不能不管：1.21.11 的 {@code StoredUserList.add/remove} 自己就落一次盘，所以 MSC 在改动前存一份、改动后按原样写回（实测开服时 Paper 还会把这份表原样重落一次，字节一字未变）；断开时再删一次内存条目兜底。</li>
 * </ul>
 *
 * 线程模型（这条最要紧）：
 * <ul>
 *   <li>{@link #attach} 由开服线程**同步**跑到「进 play」为止，所以返回值是真话而不是「已排入」；</li>
 *   <li>进 play 之后起一条 {@code msc-focus-player} 线程一直泵包 —— 服务端每秒发一个心跳，
 *       没人回就踢人，界面卡一帧不该把玩家踢下线；</li>
 *   <li>界面要发的命令、聊天、走动只**进队列**，真正往 socket 上写字节的永远只有泵线程那一个，
 *       两个线程同时写一帧会把流打乱。走动包的目标坐标也在泵线程上算，连点两次才不会各按各的旧坐标。</li>
 * </ul>
 *
 * 做不到就照实说：在线模式要加密握手（MSC 没有 Mojang 会话）、跑起来的版本没登记协议号、
 * 抄不到包号表 —— 这三种情况一律不连，把原因写进返回值，不假装玩家已经在里面了。
 */
public final class LocalPlayerGateway implements FocusGateway {
    /** 日志环容量：焦点视角那一面只显示最后这么多行，全量在服务端日志文件里。 */
    private static final int RECENT_LINES = 240;
    /** 泵线程一次等多久：心跳按秒来，200ms 跟得上，又留得出取队列的缝隙。 */
    private static final int PUMP_WAIT_MS = 200;
    /** {@code serverVersion()} 里那段 {@code (MC: 1.21.11)}。 */
    private static final Pattern MC_VERSION = Pattern.compile("\\(MC: ([^)]+)\\)");
    /** 服务端对象读数的最短间隔（毫秒）：每帧都反射问一遍服务端太贵。 */
    private static final long VIEW_INTERVAL_MS = 500;

    /** 一件要在泵线程上做的事；走动类只带增量，坐标由泵线程按当前值算。 */
    private enum Intent {
        CHAT, COMMAND, FORWARD, STRAFE, RISE, YAW, PITCH, FLY, MOVE, SWING
    }

    private record Job(Intent intent, String text, double amount,
                       double x, double y, double z, float yaw, float pitch) {
        Job(Intent intent, String text, double amount) {
            this(intent, text, amount, 0, 0, 0, 0, 0);
        }

        static Job move(double x, double y, double z, float yaw, float pitch) {
            return new Job(Intent.MOVE, "绝对位置", 0, x, y, z, yaw, pitch);
        }
    }

    private final Consumer<String> out;
    private final List<String> recent = new ArrayList<>();
    private final Queue<Job> pending = new ConcurrentLinkedQueue<>();

    private volatile ProtocolClient client;
    private volatile PlaySession session;
    private volatile FocusPlayerControl controls;
    private volatile Thread worker;
    private volatile boolean running;
    private volatile String state = "未接入";
    private volatile String focusName = "";
    /** 会话结束时那一份计数；detach 可能比泵线程的收尾先返回，所以状态行不许它改写，只许它补这一句。 */
    private volatile String lastSummary = "";
    /** 服务端对象上读到的焦点玩家位置，按 {@link #VIEW_INTERVAL_MS} 节流刷新。 */
    private volatile String serverView = "未接入，无服务端读数";
    private volatile long serverViewAt;

    public LocalPlayerGateway(Consumer<String> out) {
        this.out = out == null ? line -> {
        } : out;
    }

    @Override
    public String name() {
        return "自研协议焦点客户端";
    }

    /** 焦点玩家现在在不在里面。 */
    public boolean attached() {
        return running;
    }

    @Override
    public int gameMode() {
        PlaySession play = session;
        return play == null || play.login() == null ? -1 : play.login().gameType();
    }

    @Override
    public int[] playerStatus() {
        PlaySession play = session;
        FocusPlayerControl current = controls;
        if (!running || play == null || current == null) {
            return null;
        }
        String line = current.statusLine(play.localPort());
        if (line == null || line.isBlank() || line.startsWith("ERR")) {
            return null;
        }
        String[] parts = line.split(",");
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[]{Math.round(Float.parseFloat(parts[0])),
                    Integer.parseInt(parts[1].trim()), Integer.parseInt(parts[2].trim())};
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    /** 客户端这一侧报出去的位置与视角；没有坐标基准就 null。 */
    @Override
    public double[] playerState() {
        PlaySession play = session;
        if (!running || play == null || !play.hasAnchor()) {
            return null;
        }
        return new double[] {play.claimedX(), play.claimedY(), play.claimedZ(),
                play.claimedYRot(), play.claimedXRot()};
    }

    /** 服务端最后一次钉下来的位置与视角；世界画面用它做纠正基准。 */
    @Override
    public double[] serverState() {
        PlaySession play = session;
        if (!running || play == null || !play.hasAnchor()) {
            return null;
        }
        return new double[] {play.anchoredX(), play.anchoredY(), play.anchoredZ(),
                play.anchoredYRot(), play.anchoredXRot()};
    }

    /** 世界画面每 tick 报一次的绝对位置；真正写 socket 的仍是泵线程。 */
    @Override
    public String moveTo(double x, double y, double z, float yaw, float pitch) {
        if (!running || session == null) {
            return "焦点客户端未连接，移动无法发送：" + state;
        }
        pending.add(Job.move(x, y, z, yaw, pitch));
        return "移动已排队";
    }

    @Override
    public String breakBlock(int x, int y, int z) {
        FocusPlayerControl current = controls;
        if (!running || current == null) {
            return "焦点客户端未连接，破坏方块无法执行：" + state;
        }
        return current.breakBlock(x, y, z);
    }

    @Override
    public String placeBlock(int x, int y, int z) {
        FocusPlayerControl current = controls;
        if (!running || current == null) {
            return "焦点客户端未连接，放置方块无法执行：" + state;
        }
        return current.placeBlock(x, y, z);
    }

    /** 界面「焦点视角」那一面的状态行；只说做得到的事，不说愿景。 */
    @Override
    public String describe() {
        String summary = lastSummary;
        return summary.isBlank() ? state : state + " - " + summary;
    }

    /** 最近若干行原始日志的副本 —— 泵线程一直在写，所以这里必须拷。 */
    @Override
    public List<String> recentLog() {
        synchronized (recent) {
            return List.copyOf(recent);
        }
    }

    /**
     * 服务端自己记的焦点玩家位置 —— 不是客户端报上去的那一份。
     * 走动包发完，界面要看的正是「服务端认不认」，所以这里读的是在线玩家对象。
     * 读数按 500ms 节流：这一行每帧都会被画，反射不该跟着帧率跑。
     */
    @Override
    public String serverPosition() {
        FocusPlayerControl current = controls;
        PlaySession play = session;
        if (!running || current == null || play == null || !current.available()) {
            return serverView;
        }
        long now = System.currentTimeMillis();
        if (now - serverViewAt < VIEW_INTERVAL_MS) {
            return serverView;
        }
        serverViewAt = now;
        FocusPlayerControl.View view = current.findByLocalPort(play.localPort());
        serverView = view == null
                ? "服务端列表里没有本端端口 " + play.localPort() + " 对应的玩家（这条连接不是本程序认出的焦点玩家）"
                        + " - 客户端报到位置 " + play.positionLine()
                : view.positionLine() + " - 客户端报到 " + String.format("(%.3f, %.3f, %.3f)",
                        play.claimedX(), play.claimedY(), play.claimedZ());
        return serverView;
    }

    /** 以焦点玩家的身份发一条命令（不带前导斜杠）。返回的是「排没排上」，不是「服务端认不认」。 */
    @Override
    public String sendCommand(String command) {
        return queue("命令", Intent.COMMAND, command, 0);
    }

    /** 以焦点玩家的身份发一条聊天（无签名，服务端得关着强制签名才收）。 */
    @Override
    public String sendChat(String message) {
        return queue("聊天", Intent.CHAT, message, 0);
    }

    /** 向前走这么多格（负数后退）：沿当前视角的水平方向，坐标由泵线程按服务端认的那份算。 */
    @Override
    public String moveForward(double blocks) {
        return queue("走动", Intent.FORWARD, String.format("%.3f 格", blocks), blocks);
    }

    /** Avatar 代理同步一次焦点交互：只发挥手包，让其他客户端看到动作。 */
    public String swing() {
        if (!running || session == null) {
            return "代理客户端未连接，挥手无法发送";
        }
        pending.add(new Job(Intent.SWING, "挥手", 0));
        return "已挥手";
    }

    /** 横向平移这么多格（正数向右）。 */
    @Override
    public String strafe(double blocks) {
        return queue("侧移", Intent.STRAFE, String.format("%.3f 格", blocks), blocks);
    }

    /** 竖直移动这么多格（正数上升）：不飞的话服务端会按重力把落点改回去，读数里能看到。 */
    @Override
    public String rise(double blocks) {
        return queue("升降", Intent.RISE, String.format("%.3f 格", blocks), blocks);
    }

    /** 转视角：第一个数是水平角（yaw），第二个是俯仰角（pitch），都是增量。 */
    @Override
    public String turn(double yawDegrees, double pitchDegrees) {
        // 一次排两件事：先转水平，再转俯仰；两项分开成两包，读数里能分别看到
        String yaw = queue("转向", Intent.YAW, String.format("%+.1f°", yawDegrees), yawDegrees);
        String pitch = queue("转俯仰", Intent.PITCH, String.format("%+.1f°", pitchDegrees), pitchDegrees);
        return yaw + "；" + pitch;
    }

    /** 请求起飞（player_command 的 START_FALL_FLYING）：要服务端已经允许飞行才有反应。 */
    @Override
    public String startFlying() {
        return queue("起飞", Intent.FLY, "", 0);
    }

    @Override
    public String attach(FocusTarget target) {
        if (running) {
            return "焦点客户端已在运行（" + state + "），不重复连接";
        }
        if (target == null) {
            return "焦点客户端未连接：服务端尚未算出焦点目标";
        }
        if (target.onlineMode()) {
            return "焦点客户端未连接：条目开了在线验证，login 阶段服务端要求加密握手，"
                    + "而 MSC 没有 Mojang 会话 —— 此路径未实现（关掉 online-mode 才进得来）";
        }
        ProtocolVersion version = bootedVersion(target);
        if (version == null) {
            return "焦点客户端未连接：运行中的服务端是 " + target.serverVersion()
                    + "，该版本的协议号 MSC 未登记（handshake 不猜号）。已登记："
                    + MinecraftVersions.ALL.stream().map(ProtocolVersion::id).toList();
        }
        if (version.protocol() < 764) {
            // 1.20.2 才引入 configuration 阶段；更早的版本连服状态机是另一条路
            return "焦点客户端未连接：服务端 " + version.id() + "（协议 " + version.protocol()
                    + "）没有 configuration 阶段，MSC 的 login→configuration→play 状态机未覆盖该版本";
        }
        if (!MinecraftVersions.playLayoutVerified(version.id())) {
            log("[焦点] 警告：服务端 " + version.id() + "（协议 " + version.protocol()
                    + "）的 play 布局 MSC 尚未逐包核对（已核对: 1.21.11）；"
                    + "按已登记的字段尽力解，解不出的字节会照实打日志");
        }
        PacketTables tables;
        try {
            // 服务端在跑就问它自己（权威），顺带把盘上那份更新；服务端没跑就用上次导的表
            PacketTableStore.Outcome read = PacketTableStore.tablesFor(version.protocol(), version.id(),
                    target.serverLoader(), line -> log("[焦点-包号] " + line));
            tables = read.tables();
            log("[焦点] 包号表来源 = " + read.source());
            if (tables.total() == 0) {
                return "焦点客户端未连接：本轮一张包号表都没有（服务端没在跑，盘上也没有导好的缓存）"
                        + " —— 包号一律查表，不猜";
            }
        } catch (Throwable unreadable) {
            return "焦点客户端未连接：读取包号表失败 " + unreadable.getClass().getSimpleName() + ": "
                    + unreadable.getMessage();
        }

        FocusPlayerControl control = new FocusPlayerControl(target.serverLoader(), target.nmsServer(),
                line -> log(line));
        controls = control;
        focusName = target.playerName();

        long startedAt = System.currentTimeMillis();
        state = "连接中 " + target.host() + ":" + target.port();
        log("[焦点] 目标 " + target.describe() + " 协议号 " + version.protocol() + "（" + version.id() + "）");
        // 接管在前：名字被别的连接占着就先请他下线，本程序连上去之后才认得出哪条是自己
        if (control.available()) {
            log("[焦点-接管] " + control.takeOver(target.playerName(), -1));
        } else {
            log("[焦点-接管] 服务端实例未取到，无法确认这个名字现在归谁 —— 直接按原样连接");
        }

        ProtocolClient connected;
        try {
            connected = ProtocolClient.connect(target.host(), target.port(), version.protocol(),
                    target.playerName(), "MSC", tables, line -> log("[焦点-连服] " + line));
        } catch (IOException refused) {
            state = "未连上";
            return "焦点客户端未连上 " + target.host() + ":" + target.port() + " —— "
                    + refused.getClass().getSimpleName() + ": " + refused.getMessage();
        }
        if (!connected.inPlay()) {
            String reason = connected.stopReason();
            connected.close();
            state = "未进入 play";
            return "焦点客户端未进入 play：" + reason;
        }

        PlaySession play = connected.toPlay(line -> log("[焦点-play] " + line));
        client = connected;
        session = play;
        running = true;
        Thread thread = new Thread(() -> pump(play), "msc-focus-player");
        thread.setDaemon(true);
        worker = thread;
        thread.start();

        // 进 play 的第一包（minecraft:login）带着实体号，等到它再返回，attach 的结论才是真的
        long waitUntil = System.currentTimeMillis() + 2_000;
        while (play.login() == null && running && System.currentTimeMillis() < waitUntil) {
            sleep(20);
        }
        state = "在 play - " + target.playerName() + (play.login() == null
                ? "（未读到 login 包）" : " entityId=" + play.login().playerId()
                + " 本端端口=" + play.localPort());
        // 提权在后：要的是「这条连接产生的那个玩家」，所以必须等本端端口能对上人
        if (target.temporaryOp() && control.available()) {
            log("[焦点-提权] " + control.grantTemporary(target.playerName(), play.localPort()));
        } else if (target.temporaryOp()) {
            log("[焦点-提权] 未做：服务端实例或 loader 未取到");
        } else {
            log("[焦点-提权] 条目未勾「焦点玩家临时提权」，服务端内存与 ops.json 都不动");
        }
        serverView = "本端端口 " + play.localPort() + " - " + play.positionLine();
        serverViewAt = System.currentTimeMillis();
        return state + "，心跳由 msc-focus-player 线程回（进 play 耗时 "
                + (System.currentTimeMillis() - startedAt) + "ms）";
    }

    @Override
    public String detach() {
        if (!running && client == null) {
            return "焦点客户端未接入";
        }
        String last = state;
        String name = focusName;
        running = false;
        Thread thread = worker;
        if (thread != null) {
            try {
                thread.join(3_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                log("[焦点] 泵线程 3 秒内未退出（它是守护线程，进程退出不会被它拖住）");
            }
        }
        ProtocolClient current = client;
        if (current != null) {
            current.close();
        }
        client = null;
        session = null;
        worker = null;
        state = "已断开";
        serverView = "未接入，无服务端读数";
        // 临时权限随玩家消失，这句只是兜底：把内存里那条删干净，磁盘依旧不动
        FocusPlayerControl control = controls;
        if (control != null && control.available() && !name.isBlank()) {
            log("[焦点-收回] " + control.revokeTemporary(name));
        }
        return "焦点客户端已断开（断开前：" + last + "）";
    }

    /** 只有这条线程往 socket 写字节；界面那边只往 {@link #pending} 里放活儿。 */
    private void pump(PlaySession play) {
        try {
            play.sendClientInformation("zh-cn");
            while (running && play.isConnected()) {
                Job job = pending.poll();
                if (job != null) {
                    try {
                        apply(play, job);
                    } catch (Throwable failure) {
                        log("[焦点] 发出错：" + failure.getClass().getSimpleName() + ": " + failure.getMessage());
                    }
                }
                play.pumpOne(PUMP_WAIT_MS);
            }
            if (!play.isConnected() && play.disconnectReason() != null) {
                log("[焦点] 连接断了：" + play.disconnectReason());
            }
        } catch (Throwable failure) {
            log("[焦点] 泵线程出事：" + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            state = "泵线程中断（" + failure.getClass().getSimpleName() + "）";
        } finally {
            lastSummary = play.describeState();
            log("[焦点] 会话结束 = " + lastSummary);
            for (String line : play.chatLines()) {
                log("[焦点]   │ " + line);
            }
            // 循环自己退出的（被踢、断线、服务端关了）不是 detach 叫的，那一趟没人改 state，
            // 于是 describe() 会一直停在「在 play」——那是句假话。状态跟着连接一起改口。
            // 这里不顺手收回临时权限：那条是按名字删的，同名对手被踢时会把焦点玩家刚拿到的权限一起收掉。
            if (running) {
                String reason = play.disconnectReason();
                state = "已断开（" + (reason == null || reason.isBlank() ? "连接断了" : reason) + "）";
            }
            running = false;
        }
    }

    /**
     * 队列里那件事在泵线程上落地。
     * 走动与转视角都按「客户端上一次报出去的值」加增量：服务端纠回来时 {@code player_position}
     * 会把基准换掉（{@link PlaySession} 里那个锚点），所以下一包跟着新值走，不跟旧值累加。
     */
    private void apply(PlaySession play, Job job) throws IOException {
        switch (job.intent()) {
            case CHAT -> play.sendChat(job.text());
            case COMMAND -> play.sendCommand(job.text());
            case FORWARD -> {
                double[] offset = PlayerMovement.forwardOffset(play.claimedYRot(), job.amount());
                move(play, offset[0], 0, offset[1]);
            }
            case STRAFE -> {
                double[] offset = PlayerMovement.rightOffset(play.claimedYRot(), job.amount());
                move(play, offset[0], 0, offset[1]);
            }
            case RISE -> move(play, 0, job.amount(), 0);
            case YAW -> play.look(PlayerMovement.wrapYaw(play.claimedYRot() + (float) job.amount()),
                    play.claimedXRot());
            case PITCH -> play.look(play.claimedYRot(),
                    PlayerMovement.clampPitch(play.claimedXRot() + (float) job.amount()));
            case FLY -> play.startFlying();
            case MOVE -> play.moveToAndLook(job.x(), job.y(), job.z(), job.yaw(), job.pitch());
            case SWING -> play.swingArm();
        }
    }

    /**
     * 视线水平方向，照原版 {@code Entity.getLookAngle()}：{@code (-sin(yaw), 0, cos(yaw))}。
     * 罗盘是 yaw=0 面朝南（+Z）、yaw=90 面朝西（-X），所以 X 增大是东、Z 增大是南。
     */
    static double[] forwardOffset(double yawDegrees, double blocks) {
        double radians = Math.toRadians(yawDegrees);
        return new double[] {-Math.sin(radians) * blocks, Math.cos(radians) * blocks};
    }

    /**
     * 右手方向：yaw 增大本身就是一记向右转，所以它是视线方向再 +90°，等于 {@code (-cos, -sin)}。
     * 面朝南时右移是往西（-X）—— 这行要是写成 (cos, sin) 就会左右反了，界面上点「右移」人却往左走。
     */
    static double[] rightOffset(double yawDegrees, double blocks) {
        double radians = Math.toRadians(yawDegrees + 90.0);
        return new double[] {-Math.sin(radians) * blocks, Math.cos(radians) * blocks};
    }

    private void move(PlaySession play, double dx, double dy, double dz) throws IOException {
        if (!play.hasAnchor()) {
            log("[焦点] 走动未发：" + play.positionLine());
            return;
        }
        play.moveTo(play.claimedX() + dx, play.claimedY() + dy, play.claimedZ() + dz);
    }

    private String queue(String what, Intent intent, String text, double amount) {
        if (!running || session == null) {
            return "焦点客户端未连接，" + what + "无法发送：" + state;
        }
        if ((intent == Intent.CHAT || intent == Intent.COMMAND) && (text == null || text.isBlank())) {
            return what + "为空，未排队";
        }
        pending.add(new Job(intent, text, amount));
        return what + "已排给焦点玩家：" + text;
    }

    private static float wrapYaw(float yaw) {
        float wrapped = yaw % 360.0F;
        return wrapped > 180.0F ? wrapped - 360.0F : wrapped < -180.0F ? wrapped + 360.0F : wrapped;
    }

    private static float clampPitch(float pitch) {
        return Math.max(-90.0F, Math.min(90.0F, pitch));
    }

    /**
     * 协议号跟着**真跑起来的那个**服务端，而不是条目里写的版本：条目版本目前并不决定起哪个 Paper，
     * 只有 {@code (MC: 1.21.11)} 这一段和握手对得上。读不到就退回 MSC 登记的默认版本
     * （attach 的日志会把实际用的协议号打出来），登记过但对不上就返回 null 让 attach 说实话。
     */
    private static ProtocolVersion bootedVersion(FocusTarget target) {
        String raw = target.serverVersion();
        if (raw == null) {
            return MinecraftVersions.DEFAULT;
        }
        Matcher matcher = MC_VERSION.matcher(raw);
        if (!matcher.find()) {
            return MinecraftVersions.DEFAULT;
        }
        try {
            return MinecraftVersions.byId(matcher.group(1));
        } catch (IllegalArgumentException unregistered) {
            return null;
        }
    }

    private void log(String line) {
        synchronized (recent) {
            recent.add(line);
            if (recent.size() > RECENT_LINES) {
                recent.subList(0, recent.size() - RECENT_LINES).clear();
            }
        }
        out.accept(line);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
