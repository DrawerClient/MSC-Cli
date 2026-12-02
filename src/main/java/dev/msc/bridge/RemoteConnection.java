package dev.msc.bridge;

import dev.msc.protocol.MinecraftVersions;
import dev.msc.protocol.PacketTableStore;
import dev.msc.protocol.PacketTables;
import dev.msc.protocol.ProtocolClient;
import dev.msc.protocol.ProtocolVersion;
import dev.msc.protocol.play.PlaySession;
import dev.msc.remote.RemotePing;
import dev.msc.remote.RemoteServerEntry;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/**
 * 万用客户端的一根远程连接：把列表里的一条条目变成**别人开的**那台服务端里的一个真玩家。
 *
 * 和 {@link LocalPlayerGateway} 的分工要说清（两半分开是用户定的规矩，不是重复建设）：
 * <ul>
 *   <li>共用的是协议栈 —— {@link ProtocolClient} 走 handshake→login→configuration，
 *       {@link PlaySession} 管心跳、认传送、收发聊天与移动包，包号一律查表；</li>
 *   <li>本类**不碰 NMS**：远程机器上没有进程内的服务端对象，所以没有临时提权、没有接管改名、
 *       没有 {@code ops.json} 那一套，也读不到服务端对象上的位置；</li>
 *   <li>焦点条目带着提权语义，远程条目只是地址与端口（{@link RemoteServerEntry}），
 *       两者的数据结构与权限逻辑都不共用。</li>
 * </ul>
 *
 * 版本与包号的来源（这一条决定连得上的还是连不上，也是界面能说清的部分）：
 * <ol>
 *   <li>协议号问 {@code status}：列表页已经查过就用现成的读数，没查过就先问一次 status
 *       —— 那只握手不登录，代价与「刷新」按钮一样；</li>
 *   <li>协议号必须是 MSC 登记过的版本，没登记就拒（{@code handshake} 不猜号）；</li>
 *   <li>包号表读盘上缓存 {@code <msc.home>/protocol/tables-<协议号>.tsv}：远程机器给不了
 *       实时注册表，缓存没这张表就拒，并指出该在哪一页导。</li>
 * </ol>
 *
 * 线程模型照焦点客户端那一套：{@link #join} 由调用方给的后台线程跑到「进 play」为止，
 * 之后 {@code msc-remote-player} 线程独自泵包并**独自往 socket 写字节**；界面只往队列里放活儿。
 * 走动与转视角的坐标基准是服务端 {@code player_position} 钉下来的那一份，数学与焦点客户端
 * 共用 {@link PlayerMovement}，两边罗盘口径不会各走各的。
 *
 * 做不到就照实说：在线服要会话验证而本次身份没凭据、协议号没登记、盘上没包号表、
 * 服务端中途踢人 —— 这些原话都留在 {@link #describe()}、{@link #encryptionLine()} 与日志环里，
 * 不假装玩家已经在里面了。
 */
public final class RemoteConnection {
    /** 日志环容量：遥测页只显示最后这么多行，全量在 stdout。 */
    private static final int RECENT_LINES = 240;
    /** 泵线程一次等多久：心跳按秒来，200ms 跟得上，又留得出取队列的缝隙。 */
    private static final int PUMP_WAIT_MS = 200;
    /** 一次 status 查询的等待上限：远程机器不该让人白等。 */
    private static final int STATUS_TIMEOUT_MS = 4_000;
    /** 进 play 后等第一枚 {@code login} 包的时间上限：等不到状态行就只能说「未读到」。 */
    private static final int LOGIN_WAIT_MS = 2_000;
    /** 档案钥匙看门线程多久看一眼到没到点：钥匙按小时计，30 秒一次足够，也不占着 HTTPS 线程不放。 */
    private static final int KEY_WATCH_MS = 30_000;
    /** 重取钥匙失败后的退避：旧钥匙还在服务端的宽限期内，不必每 30 秒去撞一次接口。 */
    private static final int KEY_RETRY_MS = 300_000;
    /** 1.20.2 才引入 configuration 阶段；更早的版本连服状态机是另一条路，MSC 没覆盖。 */
    static final int FIRST_CONFIGURATION_PROTOCOL = 764;
    /** 报给服务端的品牌，和焦点客户端同一个词：远程机器上的日志才认得出是 MSC。 */
    private static final String BRAND = "MSC";

    /** 一件要在泵线程上做的事；走动类只带增量，坐标由泵线程按当前值算。 */
    private enum Intent {
        CHAT, COMMAND, FORWARD, STRAFE, RISE, YAW, PITCH, FLY, LATENCY
    }

    private record Job(Intent intent, String text, double amount) {
    }

    private final Consumer<String> out;
    private final List<String> recent = new ArrayList<>();
    private final Queue<Job> pending = new ConcurrentLinkedQueue<>();

    private volatile ProtocolClient client;
    private volatile PlaySession session;
    /** 档案钥匙那一行：取钥匙发生在 {@link #session} 公布之前，先自己留一份，界面任何时候都读得到。 */
    private volatile String chatKeyNote;
    /**
     * {@code ProfileKey.dueRefresh()} 到点后由看门线程取回来的新钥匙。
     * 换进会话这一步**只在泵线程做**：同一条 AES/CFB8 流状态只能有一个写字节的人。
     */
    private volatile dev.msc.protocol.chat.ProfileKey pendingChatKey;
    /** 本次连接用的身份 —— 看门线程重新取钥匙要它的 access token。 */
    private volatile dev.msc.protocol.ClientSession chatIdentity;
    private volatile RemoteServerEntry entry;
    private volatile String roomPayload = "";
    private volatile String roomCode = "";
    private final dev.msc.remote.RemoteTerrain terrain = new dev.msc.remote.RemoteTerrain();
    private volatile Thread worker;
    private volatile boolean running;
    private volatile String state = "未连接";
    /** 地址与协议那一行在 join 一开始就写下，失败的时候界面才知道刚才问的是哪台机器。 */
    private volatile String targetLine = "未指定条目";
    /** 会话结束时那一份计数；界面线程可能在泵线程收尾之前就来问，所以只让它补这一句。 */
    private volatile String lastSummary = "";
    /** 这一趟用谁的身份连（离线/正版/Drawer），遥测页把它单独摆一行。 */
    private volatile String identityLine = "未指定身份";
    /** 加密握手那一步的读数：没装 AES、装了、还是停在会话服务器那一句。 */
    private volatile String encryptionLine = "未加密";

    public RemoteConnection(Consumer<String> out) {
        this.out = out == null ? line -> {
        } : out;
    }

    /**
     * 连一台远程机器，同步跑到「进 play」为止；返回值是真话，不是「已排入」。
     * 界面要把它放在后台线程上调（{@code RemoteSessions} 就是这么做的），socket 不该让画面等。
     *
     * @param reading 列表页已经查到的 status 读数；null 或没有协议号时本方法自己问一次
     * @param playerName 进服昵称，等价于一条离线身份（单测与不挑身份的调用方用它）
     */
    public String join(RemoteServerEntry entry, RemotePing reading, String playerName) {
        return join(entry, reading, dev.msc.protocol.ClientSession.offline(
                playerName == null || playerName.isBlank() ? "MSC" : playerName.trim()));
    }

    /**
     * 带身份的那一条：昵称、UUID、有没有会话凭据、该问哪台会话服务器，全在 {@code session} 里。
     * 服务端要加密握手时，MSC 拿它去 join 会话服务器；没凭据就停在 ProtocolClient 那句实话上。
     *
     * @param reading 列表页已经查到的 status 读数；null 或没有协议号时本方法自己问一次
     */
    public String join(RemoteServerEntry entry, RemotePing reading, dev.msc.protocol.ClientSession identity) {
        if (entry == null || entry.host().isBlank()) {
            state = "未连接";
            return "远程客户端未连接：条目未填写地址，无可连接目标";
        }
        if (running) {
            return "远程客户端已在运行（" + state + "），不重复连接；换目标请先断开";
        }
        this.entry = entry;
        String name = identity.name();
        identityLine = identity.shortLine();
        targetLine = entry.displayName() + " - " + entry.address() + " - 昵称 " + name;
        long startedAt = System.currentTimeMillis();
        log("[远程] 目标 " + targetLine);
        log("[远程] 身份 = " + identity.describe() + "（服务端要加密握手时，凭据与哈希都从这条身份来）");
        RemotePing status = reading != null && reading.ok() && reading.protocol() != null
                ? reading
                : askStatus(entry);
        if (status == null || !status.ok()) {
            state = "未连接";
            String reason = status == null ? "status 查询没有返回" : status.error();
            targetLine = entry.displayName() + " - " + entry.address() + " - 协议号未取到";
            return "远程客户端未连接：" + reason + "（连不进去时先用「刷新」看清这台机器的回话）";
        }
        Integer protocol = status.protocol();
        ProtocolVersion version = registered(protocol);
        if (version == null) {
            state = "未连接";
            targetLine = entry.displayName() + " - " + entry.address() + " - 协议 " + protocol
                    + "（" + status.versionName() + "）未登记";
            return "远程客户端未连接：服务端公布协议 " + protocol + "（版本 " + status.versionName()
                    + " 自报），该版本的协议号 MSC 未登记，握手不猜号。已登记："
                    + MinecraftVersions.ALL.stream().map(item -> item.id() + "=" + item.protocol()).toList();
        }
        if (protocol < FIRST_CONFIGURATION_PROTOCOL) {
            state = "未连接";
            targetLine = entry.displayName() + " - " + entry.address() + " - " + version.id() + "（协议 "
                    + protocol + "）";
            return "远程客户端未连接：服务端 " + version.id() + "（协议 " + protocol
                    + "）没有 configuration 阶段，MSC 的 login→configuration→play 状态机未覆盖该版本";
        }
        targetLine = entry.displayName() + " - " + entry.address() + " - " + version.id() + "（协议 " + protocol
                + "）- 服务端牌子上报 " + (status.software() == null ? "未公布" : status.software());
        if (!MinecraftVersions.playLayoutVerified(version.id())) {
            log("[远程] 警告：服务端 " + version.id() + "（协议 " + protocol
                    + "）的 play 布局 MSC 尚未逐包核对（已核对: 1.21.11）；"
                    + "按已登记的字段尽力解，解不出的字节会照实打日志");
        }

        PacketTables tables;
        String tableSource;
        try {
            // 远程机器给不了实时注册表，这里只能读盘上那份缓存；loader 一律传 null
            PacketTableStore.Outcome read = PacketTableStore.tablesFor(protocol, version.id(), null,
                    line -> log("[远程-包号] " + line));
            tables = read.tables();
            tableSource = read.source();
        } catch (Throwable unreadable) {
            state = "未连接";
            return "远程客户端未连接：读取包号表失败 " + unreadable.getClass().getSimpleName() + ": "
                    + unreadable.getMessage();
        }
        if (tables.total() == 0) {
            state = "未连接";
            return "远程客户端未连接：协议 " + protocol + "（" + version.id()
                    + "）在 " + PacketTableStore.dir() + " 下没有包号表 —— 包号一律查表，不猜。"
                    + "先在「焦点服务端」列表页按「导出包号表（需起一次服务端）」导一份该版本的表";
        }
        log("[远程] 包号表来源 = " + tableSource);

        ProtocolClient connected;
        state = "连接中 " + entry.address();
        try {
            connected = ProtocolClient.connect(entry.host(), entry.port(), protocol, identity, BRAND, tables,
                    line -> log("[远程-连服] " + line));
        } catch (IOException refused) {
            state = "未连上";
            encryptionLine = "未加密（没连上）";
            return "远程客户端未连上 " + entry.address() + " —— " + refused.getClass().getSimpleName() + ": "
                    + refused.getMessage();
        }
        encryptionLine = connected.encryptionNote();
        log("[远程] 加密 = " + encryptionLine);
        if (!connected.inPlay()) {
            String reason = connected.stopReason();
            connected.close();
            state = "未进入 play";
            return "远程客户端未进入 play：" + reason + "（加密 = " + encryptionLine + "）";
        }

        PlaySession play = connected.toPlay(line -> log("[远程-play] " + line));
        attachChatKey(play, identity);
        client = connected;
        session = play;
        play.setRoomMessageListener(payload -> {
            roomPayload = payload;
            if (payload.startsWith("INVENTORY ")) {
                applyInventory(payload.substring(10));
            } else if (payload.startsWith("WORLD ")) {
                terrain.ingest(payload.substring(6));
            }
        });
        if (!roomCode.isBlank()) {
            play.sendRoomMessage("JOIN " + roomCode);
        }
        play.sendRoomMessage("INV");
        play.sendRoomMessage("WORLD");
        running = true;
        pending.clear();
        Thread thread = new Thread(() -> pump(play), "msc-remote-player");
        thread.setDaemon(true);
        worker = thread;
        thread.start();

        long waitUntil = System.currentTimeMillis() + LOGIN_WAIT_MS;
        while (play.login() == null && running && System.currentTimeMillis() < waitUntil) {
            sleep(20);
        }
        state = "在 play - " + name + (play.login() == null
                ? "（未读到 login 包）" : " entityId=" + play.login().playerId()
                + " 本端端口=" + play.localPort() + " 维度=" + play.login().dimension());
        return state + "，心跳由 msc-remote-player 线程回（进 play 耗时 "
                + (System.currentTimeMillis() - startedAt) + "ms）";
    }

    /**
     * 给这条会话挂上正版档案钥匙（聊天签名用）。
     *
     * 三种身份只有正版那一条有钥匙可取：
     * <ul>
     *   <li>离线身份没有凭据，取不了，也不该取；</li>
     *   <li>Drawer 身份<strong>不是「还没实现」</strong>：本机那套 authlib-injector 1.2.7 的
     *       {@code ProfileKeyFilter} 对 {@code POST api.minecraftservices.com/player/certificates}
     *       回的是自己现生成的 dummy 钥匙，{@code publicKeySignature} 写死 {@code "AA=="}（1 字节），
     *       而 {@code YggdrasilKeyTransformUnit} 又给服务端换上了 injector 自己的 services 公钥——
     *       那枚章对任何公钥都验不出 RSA-2048 签名，公告出去就是
     *       {@code multiplayer.disconnect.invalid_public_key_signature} 一句踢线。
     *       退回无签名比递一把必被拒的钥匙好；</li>
     *   <li>正版身份拿 access token 去 {@code api.minecraftservices.com} 换 —— 这台主机是正版流程自己的
     *       主机，不是陌生服务器。</li>
     * </ul>
     * 取失败不影响连接：只是聊不了需要强制签名的服务器，日志与界面都会说清是哪一种。
     */
    private void attachChatKey(PlaySession play, dev.msc.protocol.ClientSession identity) {
        chatIdentity = identity;
        if (!identity.online()) {
            play.keyNote("身份无会话凭据（" + identity.kind() + "），取不了档案钥匙 - 聊天走无签名");
            logKey(play);
            return;
        }
        if (!dev.msc.protocol.ClientSession.MICROSOFT.equals(identity.kind())) {
            play.keyNote(identity.kind() + " 身份的钥匙由其会话服务器签发，authlib-injector 那侧回的是 "
                    + "1 字节 dummy 签章、公告必被拒 - 聊天走无签名");
            logKey(play);
            return;
        }
        try {
            dev.msc.protocol.chat.ProfileKey key = dev.msc.auth.MicrosoftAuth.fetchProfileKey(
                    identity.accessToken(), line -> log("[远程-钥匙] " + line));
            play.profileKey(key, identity.uuid());
            logKey(play);
        } catch (Throwable failure) {
            play.keyNote("档案钥匙未取得：" + failure.getClass().getSimpleName() + ": "
                    + failure.getMessage() + " - 聊天走无签名");
            logKey(play);
        }
    }

    /** 钥匙那一行既进日志，也留一份给 {@link #chatKeyLine()}——这一刻 {@link #session} 还没公布。 */
    private void logKey(PlaySession play) {
        chatKeyNote = play.chatKeyLine();
        log("[远程-钥匙] " + chatKeyNote);
    }

    /**
     * 档案钥匙的看门线程：只负责**去取**新钥匙。取一次是一回阻塞的 HTTPS，放在泵线程上会把收包一起
     * 卡住（心跳、传送确认都排在那一条上），所以取回来只塞进 {@link #pendingChatKey}，
     * 换进会话与重新公告由泵线程做。
     *
     * 为什么值得做：原版是 {@code ProfileKeyPair.dueRefresh()} 到点重取一把、再发一枚
     * {@code chat_session_update}；不接这一步的话，钥匙过掉服务端的 8 小时宽限期就是
     * {@code multiplayer.disconnect.expired_public_key} 一句踢线 —— 挂得越久越像 MSC 的错。
     */
    private void watchChatKey(PlaySession play) {
        dev.msc.protocol.ClientSession identity = chatIdentity;
        if (identity == null || !dev.msc.protocol.ClientSession.MICROSOFT.equals(identity.kind())
                || !identity.online()) {
            return;
        }
        Thread worker = new Thread(() -> {
            long pause = KEY_WATCH_MS;
            while (running && play.isConnected()) {
                dev.msc.protocol.chat.ProfileKey now = play.currentProfileKey();
                if (now != null && now.dueRefresh() && pendingChatKey == null) {
                    log("[远程-钥匙] 到点重取（refreshedAfter 已过）- 走 HTTPS，不占泵线程");
                    try {
                        dev.msc.protocol.chat.ProfileKey fresh = dev.msc.auth.MicrosoftAuth.fetchProfileKey(
                                identity.accessToken(), line -> log("[远程-钥匙] " + line));
                        pendingChatKey = fresh;
                        log("[远程-钥匙] 新钥匙备好，等泵线程换：" + fresh.describe());
                        pause = KEY_WATCH_MS;
                    } catch (Throwable failure) {
                        // 旧钥匙还在宽限期内，接着用；五分钟后再试一次，不拿失败刷屏
                        log("[远程-钥匙] 重取失败，继续用现用这把：" + failure.getClass().getSimpleName() + ": "
                                + failure.getMessage());
                        pause = KEY_RETRY_MS;
                    }
                }
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "msc-chat-key");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * 列表页没有现成读数时自己问一次 status：这一步只是握手读回原文，不发送登录、不占玩家位。
     * 返回值可能为 null（异常都转成日志里的原话），调用方按「没读到」处理。
     */
    private RemotePing askStatus(RemoteServerEntry entry) {
        log("[远程] 列表页没有这台的 status 读数，先问一次 status 取协议号 - 只握手，不登录");
        RemotePing fetched = RemotePing.fetch(entry, MinecraftVersions.DEFAULT.protocol(), STATUS_TIMEOUT_MS);
        if (!fetched.ok()) {
            log("[远程] status 未取到协议号：" + fetched.error());
            return fetched;
        }
        log("[远程] status 回：版本 " + fetched.versionName() + " 协议 " + fetched.protocol()
                + " 牌子 " + (fetched.software() == null ? "未公布" : fetched.software()));
        return fetched;
    }

    /** 断开：先让泵线程退出，再关连接。没连上过也要能安全返回。 */
    public String disconnect() {
        if (!running && client == null) {
            return "远程客户端未连接";
        }
        String last = state;
        running = false;
        Thread thread = worker;
        if (thread != null) {
            try {
                thread.join(3_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                log("[远程] 泵线程 3 秒内未退出（它是守护线程，进程退出不会被它拖住）");
            }
        }
        ProtocolClient current = client;
        if (current != null) {
            current.close();
        }
        client = null;
        session = null;
        chatKeyNote = null;
        pendingChatKey = null;
        chatIdentity = null;
        worker = null;
        state = "已断开";
        return "远程客户端已断开（断开前：" + last + "）";
    }

    public boolean connected() {
        return running;
    }

    /** 一行状态；会话结束后把计数补在后面，界面顶部那句读的就是它。 */
    public String describe() {
        String summary = lastSummary;
        return summary.isBlank() ? state : state + " - " + summary;
    }

    /** 连的是哪台、协议号与牌子从哪来的那一行。 */
    public String targetLine() {
        return targetLine;
    }

    /** 这一趟用谁的身份连的那一行。 */
    public String identityLine() {
        return identityLine;
    }

    /** 加密握手那一行：AES 装没装、会话服务器认没认、还是压根没到那一步。 */
    public String encryptionLine() {
        return encryptionLine;
    }

    private static void applyInventory(String json) {
        try {
            var root = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            var slots = root.getAsJsonArray("slots");
            dev.msc.item.PlayerInventory inventory = dev.msc.item.ClientInventory.shared();
            for (int i = 0; i < dev.msc.item.PlayerInventory.SIZE; i++) {
                inventory.set(i, dev.msc.item.ItemStack.EMPTY);
            }
            for (var element : slots) {
                var item = element.getAsJsonObject();
                int index = item.get("i").getAsInt();
                String id = item.get("id").getAsString();
                int count = item.get("count").getAsInt();
                inventory.set(index, new dev.msc.item.ItemStack(id, count));
            }
        } catch (Exception ignored) {
            // 插件未启用或回包不是库存表
        }
    }

    public RemoteServerEntry entry() {
        return entry;
    }

    public dev.msc.remote.RemoteTerrain terrain() {
        return terrain;
    }

    public double claimedX() {
        PlaySession play = session;
        return play == null ? 0 : play.claimedX();
    }

    public double claimedY() {
        PlaySession play = session;
        return play == null ? 64 : play.claimedY();
    }

    public double claimedZ() {
        PlaySession play = session;
        return play == null ? 0 : play.claimedZ();
    }

    public float claimedYaw() {
        PlaySession play = session;
        return play == null ? 0 : play.claimedYRot();
    }

    public float claimedPitch() {
        PlaySession play = session;
        return play == null ? 0 : play.claimedXRot();
    }

    public void requestWorld() {
        PlaySession play = session;
        if (play != null) {
            play.sendRoomMessage("WORLD");
        }
    }

    public void setRoomCode(String code) {
        roomCode = code == null ? "" : code;
    }

    public void requestRoomList() {
        PlaySession play = session;
        if (play != null) {
            play.requestRoomList();
        }
    }

    public String roomPayload() {
        return roomPayload;
    }

    /** 最近若干行原始日志的副本 —— 泵线程一直在写，所以这里必须拷。 */
    public List<String> recentLog() {
        synchronized (recent) {
            return List.copyOf(recent);
        }
    }

    // ------------------------------------------------------------------ 读数

    /** 服务端钉的锚点与客户端报到的位置；没连上就说没连上，不摆 0,0,0。 */
    public String positionLine() {
        PlaySession play = session;
        if (!running || play == null) {
            return "未连接，无坐标读数";
        }
        return play.positionLine();
    }

    /** 上一次客户端主动问的往返延迟；没测过就说「未测量」，测量本身是界面上那枚按钮按下去才发生的。 */
    public String latencyLine() {
        PlaySession play = session;
        if (!running || play == null) {
            return "未连接，无延迟读数";
        }
        return play.latencyLine();
    }

    /** 会话计数一行：包数、心跳、传送、收发。 */
    public String sessionLine() {
        PlaySession play = session;
        if (play == null) {
            return "未连接，无会话计数";
        }
        return running ? play.describeState() : lastSummary.isBlank() ? "无" : lastSummary;
    }

    /**
     * 收到的包按名字计数，从多到少取前 {@code limit} 行。
     * 计数相同就按名字排 —— 不然每刷新一次顺序都在跳，界面读不出名堂。
     */
    public List<String> packetCountLines(int limit) {
        PlaySession play = session;
        if (play == null) {
            return List.of("未连接，无包计数");
        }
        return play.seenByName().entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(limit)
                .map(entry -> entry.getKey() + " " + entry.getValue())
                .toList();
    }

    /**
     * 实体读数：{@link dev.msc.protocol.play.PlaySession} 真解出来的那一份 —— 在场几个、各包多少、
     * 有没有对不上号的、{@code set_entity_data} 停在哪个序列化器。不拿包计数编「附近有几个人」。
     */
    public String entityLine() {
        PlaySession play = session;
        if (!running || play == null) {
            return "未连接，无实体读数";
        }
        return play.entitySummary();
    }

    /** 方块与表：解出几个 {@code block_update}、最近一次是哪个状态；表空着就照说表空着。 */
    public String blockLine() {
        PlaySession play = session;
        if (!running || play == null) {
            return "未连接，无方块读数";
        }
        return play.lastBlockChangeLine() + " - " + play.tableSummary();
    }

    /**
     * 正版聊天那一行：档案钥匙有没有取到、公告了几次、签名发了几条。
     * 私钥与公钥正文都不出现（公钥只报指纹），这行是可以贴出去的。
     */
    public String chatKeyLine() {
        PlaySession play = session;
        if (play == null) {
            return chatKeyNote == null ? "未连接，无档案钥匙" : chatKeyNote;
        }
        return play.chatKeyLine();
    }

    /** 钥匙公告过且还没到期 —— 界面那一行的颜色靠这个布尔，不靠读中文文案。 */
    public boolean chatKeyAnnounced() {
        PlaySession play = session;
        return play != null && play.chatKeyValid();
    }

    // ------------------------------------------------------------------ 动作

    /** 以这个玩家的身份发一条命令（不带前导斜杠）。返回的是「排没排上」，不是「服务端认不认」。 */
    public String sendCommand(String command) {
        return queue("命令", Intent.COMMAND, command, 0);
    }

    /** 以这个玩家的身份发一条聊天（无签名；服务端开着强制签名就会被拒，那原话由它给）。 */
    public String sendChat(String message) {
        return queue("聊天", Intent.CHAT, message, 0);
    }

    /** 向前走这么多格（负数后退）：沿当前视角的水平方向，坐标由泵线程按服务端认的那份算。 */
    public String moveForward(double blocks) {
        return queue("走动", Intent.FORWARD, String.format("%.3f 格", blocks), blocks);
    }

    /** 横向平移这么多格（正数向右）。 */
    public String strafe(double blocks) {
        return queue("侧移", Intent.STRAFE, String.format("%.3f 格", blocks), blocks);
    }

    /** 竖直移动这么多格（正数上升）：服务端会按它自己的物理纠正落点，读数里能看到。 */
    public String rise(double blocks) {
        return queue("升降", Intent.RISE, String.format("%.3f 格", blocks), blocks);
    }

    /** 转视角：第一个数是水平角（yaw），第二个是俯仰角（pitch），都是增量。 */
    public String turn(double yawDegrees, double pitchDegrees) {
        String yaw = queue("转向", Intent.YAW, String.format("%+.1f°", yawDegrees), yawDegrees);
        String pitch = queue("转俯仰", Intent.PITCH, String.format("%+.1f°", pitchDegrees), pitchDegrees);
        return yaw + "；" + pitch;
    }

    /** 请求起飞（{@code player_command} 的 START_FALL_FLYING）：远程服务端不给飞行权限时就是一句实话。 */
    public String startFlying() {
        return queue("起飞", Intent.FLY, "", 0);
    }

    /** 主动量一次往返延迟：发 ping_request，等服务端回 pong_response。 */
    public String pingLatency() {
        return queue("延迟探测", Intent.LATENCY, "", 0);
    }

    private String queue(String what, Intent intent, String text, double amount) {
        if (!running || session == null) {
            return "远程客户端未连接，" + what + "无法发送：" + state;
        }
        if ((intent == Intent.CHAT || intent == Intent.COMMAND) && (text == null || text.isBlank())) {
            return what + "为空，未排队";
        }
        pending.add(new Job(intent, text, amount));
        return what + "已排给远程客户端：" + text;
    }

    /** 只有这条线程往 socket 写字节；界面那边只往 {@link #pending} 里放活儿。 */
    private void pump(PlaySession play) {
        try {
            play.sendClientInformation("zh-cn");
            if (play.hasChatKey()) {
                // 原版也是进 play 就把档案钥匙公告一次；放在这里是为了让所有写入都出自这一条线程
                play.announceChatSession();
            }
            watchChatKey(play);
            while (running && play.isConnected()) {
                Job job = pending.poll();
                if (job != null) {
                    try {
                        apply(play, job);
                    } catch (Throwable failure) {
                        log("[远程] 发出错：" + failure.getClass().getSimpleName() + ": " + failure.getMessage());
                    }
                }
                dev.msc.protocol.chat.ProfileKey fresh = pendingChatKey;
                if (fresh != null) {
                    pendingChatKey = null;
                    // 换钥匙 = 另起一条链 + 重新公告，写入仍出自这一条线程
                    if (play.rotateChatKey(fresh)) {
                        logKey(play);
                    }
                }
                play.pumpOne(PUMP_WAIT_MS);
            }
            if (!play.isConnected() && play.disconnectReason() != null) {
                log("[远程] 连接断了：" + play.disconnectReason());
            }
        } catch (Throwable failure) {
            log("[远程] 泵线程出事：" + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            state = "泵线程中断（" + failure.getClass().getSimpleName() + "）";
        } finally {
            lastSummary = play.describeState();
            log("[远程] 会话结束 = " + lastSummary);
            // 循环自己退出的（被踢、断线、服务端关了）不是 disconnect 叫的，那一趟没人改 state，
            // 于是 describe() 会一直停在「在 play」——那是句假话。状态跟着连接一起改口。
            if (running) {
                String reason = play.disconnectReason();
                state = "已断开（" + (reason == null || reason.isBlank() ? "连接断了" : reason) + "）";
                running = false;
            }
        }
    }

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
            case LATENCY -> play.sendLatencyProbe();
        }
    }

    private void move(PlaySession play, double dx, double dy, double dz) throws IOException {
        if (!play.hasAnchor()) {
            log("[远程] 走动未发：" + play.positionLine());
            return;
        }
        play.moveTo(play.claimedX() + dx, play.claimedY() + dy, play.claimedZ() + dz);
    }

    /** 协议号 → 登记过的版本；对不上返回 null，让 {@link #join} 把「未登记」这句说全。 */
    private static ProtocolVersion registered(int protocol) {
        return MinecraftVersions.ALL.stream()
                .filter(version -> version.protocol() == protocol)
                .findFirst()
                .orElse(null);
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
