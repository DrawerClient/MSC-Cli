package dev.msc.protocol;

import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.play.PlaySession;
import dev.msc.protocol.play.PlayWire;
import dev.msc.server.FocusTarget;
import dev.msc.server.ServerInstance;
import dev.msc.server.ServerProfile;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 协议层端到端探针：内嵌起一台服务端，然后用**自研协议栈**（不是 Bukkit 对象通道）连回去。
 *
 * 分五段，每段都把原始字节打出来，不写总结：
 * <ol>
 *   <li>包号表离线化 —— 让服务端自己把每个状态的 (包号, 包名, 方向) 报出来（{@code *Protocols} 注册表），
 *       落一份到 {@code <msc.home>/protocol/tables-<协议号>.tsv}，再在**手上没有 loader** 的情况下读回来：
 *       逐包对照、把 MSC 要发的包逐个查号，最后用读回来那张表去连服（缓存好不好用由连接说话，不由文件说话）；</li>
 *   <li>status 握手 —— 用自研栈跑一遍 status + ping；</li>
 *   <li>连服 —— 走 {@link ProtocolClient}（和焦点客户端同一条码）：login_start → 压缩 →
 *       login_finished → login_acknowledged → configuration 的 brand 与已知数据包 →
 *       finish_configuration；</li>
 *   <li>play —— 交给 {@link PlaySession}：认传送、回心跳、收聊天、发命令，全部走完再收；</li>
 *   <li>编解码对照 —— 拿服务端自己的缓冲区与包类，把 MSC 写出的字节解回去，也把它写出的字节
 *       让 MSC 读一遍：字段顺序对不对只有两边对得上才算数。</li>
 * </ol>
 * 跑法：{@code ./gradlew runProtocolProbe}（界面开着时加 {@code -x jar}）。
 * 完整包号表另存一份到 {@code -Dmsc.probe.iddump}（默认 build/protocol-ids.txt）。
 */
public final class ProtocolProbe {
    private static final long BOOT_TIMEOUT_MS = 240_000;
    private static final int IO_TIMEOUT_MS = 5_000;
    /** play 段最多待多久：心跳在服务端默认 15 秒没回就踢，留出两轮心跳的时间。 */
    private static final int PLAY_WINDOW_MS = 14_000;
    /** 开服之后 System.out 已经是服务端的 tee，探针的话走这根开服前抓住的管子。 */
    private static final PrintStream OUT = System.out;

    public static void main(String[] args) throws Exception {
        int protocol = MinecraftVersions.DEFAULT.protocol();
        // 包号缓存落在 <msc.home>/protocol/；探针的 msc.home 由构建脚本指到 build/msc-home，
        // 不碰用户主目录那份（真缓存由焦点客户端的生产路径写，看 runLocalPlayerProbe 的「缓存已写」那行）
        OUT.println("[协议探针] msc.home = " + System.getProperty("msc.home")
                + " → 包号缓存目录 = " + PacketTableStore.dir().toAbsolutePath().normalize());
        OUT.println("[协议探针] 目标协议号 = " + protocol + "（" + MinecraftVersions.DEFAULT.id() + "）");

        ServerInstance instance = new ServerInstance();
        ServerProfile profile = probeProfile();
        OUT.println("[协议探针] 条目 = " + profile.summary());
        OUT.println("[协议探针] 布局 = " + instance.layout().describe());
        OUT.println("[协议探针] start() -> " + instance.start(profile));

        ServerInstance.Status status = awaitPhase(instance, List.of(ServerInstance.Phase.READY,
                ServerInstance.Phase.FAILED), BOOT_TIMEOUT_MS);
        OUT.println("[协议探针] 服务器启动结束 phase = " + status.phase().label() + " - " + status.headline());
        if (status.phase() != ServerInstance.Phase.READY) {
            OUT.println("[协议探针] 服务端未就绪，协议探针到此为止（不去连一个未监听的端口）");
            instance.stopAndWait(60_000);
            finish(1);
        }

        FocusTarget target = instance.focusTarget();
        OUT.println("[协议探针] 连接目标 = " + target.describe());

        PacketTables tables = cacheRoundTrip(protocol, MinecraftVersions.DEFAULT.id(), instance.serverLoader());
        PacketTableStore.writeTo(Path.of(System.getProperty("msc.probe.iddump", "protocol-ids.txt")),
                protocol, MinecraftVersions.DEFAULT.id(), tables,
                line -> OUT.println("[协议探针][包号表] " + line));

        statusRound(target, protocol);
        connectRound(target, protocol, tables);
        stringCodecCrossCheck(instance.serverLoader());
        packetCodecCrossCheck(instance.serverLoader(), instance.nmsServer());
        interactionShapeProbe(instance.serverLoader(), instance.nmsServer());

        OUT.println("[协议探针] 服务端日志尾部：");
        for (String line : instance.tail(14)) {
            OUT.println("[协议探针]   " + line);
        }
        OUT.println("[协议探针] stop() -> " + instance.stop());
        awaitPhase(instance, List.of(ServerInstance.Phase.STOPPED, ServerInstance.Phase.FAILED), 180_000);
        finish(0);
    }

    /**
     * 包号表离线化这一段的全部结论，按「权威 → 盘上 → 拿盘上当权威用」的顺序打原话。
     *
     * 交给连服那一段用的是**最后从盘上读回来的那份**（而且读的时候手上没有服务端 loader，
     * 正是 M1 连别人服务端时的情形），所以缓存管不管用不靠「字节数对得上」这种说法，
     * 靠的是同一个服务端被这条协议栈连进去、走完 login→configuration→play。
     */
    private static PacketTables cacheRoundTrip(int protocol, String versionId, ClassLoader loader) {
        Consumer<String> say = line -> OUT.println("[协议探针][包号表] " + line);
        PacketTableStore.Outcome live = PacketTableStore.tablesFor(protocol, versionId, loader, say);
        say.accept("有 loader 时 tablesFor：来源 = " + live.source() + " 用缓存吗 = " + live.fromCache()
                + " 总包号 = " + live.tables().total() + " 分状态 = " + PacketTableStore.counts(live.tables()));
        say.accept("缓存文件 = " + PacketTableStore.fileFor(protocol).toAbsolutePath().normalize());

        PacketTables cold = PacketTableStore.load(protocol,
                line -> OUT.println("[协议探针][冷读缓存] " + line));
        OUT.println("[协议探针][逐包对照] 实时表 vs 盘上表 = " + diffTables(live.tables(), cold));

        // 焦点客户端和协议栈真正会发的那几包，逐个从盘上那张表要号；要不到就是这张表不能拿去连服
        StringBuilder lookups = new StringBuilder();
        for (String[] pair : SENT_PACKETS) {
            Integer id = cold.serverboundId(pair[0], pair[1]);
            if (!lookups.isEmpty()) {
                lookups.append(" | ");
            }
            lookups.append(pair[0]).append(':').append(pair[1].replace("minecraft:", "")).append('=')
                    .append(id == null ? "表中无" : "0x" + Integer.toHexString(id));
        }
        OUT.println("[协议探针][发侧查号] 用盘上那张表查 MSC 要发的包 = " + lookups);

        // 没有 loader 的那条路（M1 的情形）：表只可能来自盘上
        PacketTableStore.Outcome offline = PacketTableStore.tablesFor(protocol, versionId, null,
                line -> OUT.println("[协议探针][无 loader] " + line));
        OUT.println("[协议探针][无 loader] 来源 = " + offline.source() + " 用缓存吗 = " + offline.fromCache()
                + " 总包号 = " + offline.tables().total());

        // 未命中：没导过的协议号要说「不存在，还没导过」，不能含糊地回一张空表就完事
        PacketTableStore.tablesFor(protocol + 1, versionId, null,
                line -> OUT.println("[协议探针][缓存未命中] " + line));
        brokenCacheEvidence(protocol);
        // 拿去连服的是「手上没有 loader」那条路读回来的表 —— 正是 M1 连别人的服务端时的取表方式
        return offline.tables();
    }

    /** 坏文件的三条分支：首行协议号对不上、字段不足、包号不是数字 —— 都要照实喊出来而不是静默跳过。 */
    private static void brokenCacheEvidence(int protocol) {
        Consumer<String> say = line -> OUT.println("[协议探针][坏缓存] " + line);
        try {
            Path wrongHeader = PacketTableStore.fileFor(protocol + 2);
            Files.writeString(wrongHeader, "#msc-packet-tables protocol=" + (protocol + 3)
                    + " version=假表\nlogin\tCLIENTBOUND\t0x00\t0\tminecraft:fake\n", StandardCharsets.UTF_8);
            OUT.println("[协议探针][坏缓存] 首行 protocol 与文件名不符的那份，load() 结果 = 总数 "
                    + PacketTableStore.load(protocol + 2, say).total());
            Path junk = PacketTableStore.fileFor(protocol + 3);
            Files.writeString(junk, "#msc-packet-tables protocol=" + (protocol + 3) + " version=假表\n"
                    + "只有三个字段\t啊\t哈\n"
                    + "login\tCLIENTBOUND\t0xzz\t不是数字\tminecraft:x\n"
                    + "login\tSERVERBOUND\t0x00\t0\tminecraft:hello\n"
                    + "login\tUNKNOWN\t0x01\t1\tminecraft:hello\n"
                    + "game\tCLIENTBOUND\t0x0f\t16\tminecraft:liar\n", StandardCharsets.UTF_8);
            PacketTables half = PacketTableStore.load(protocol + 3, say);
            OUT.println("[协议探针][坏缓存] 混着坏行的那份：读回来 " + half.total() + " 个，分状态 = "
                    + PacketTableStore.counts(half) + "；补零的 0x00/id=0 不该喊，自相矛盾的 0x0f/id=16 该喊并按 id 取"
                    + "：game 16 号 = " + half.clientboundName("game", 16)
                    + "，方向不认识的 login 1 号 = " + half.clientboundName("login", 1));
            Files.deleteIfExists(wrongHeader);
            Files.deleteIfExists(junk);
            OUT.println("[协议探针][坏缓存] 两个假文件已删除，缓存目录剩下 = " + cacheDirListing());
        } catch (IOException failure) {
            say.accept("假缓存文件写不出去 = " + failure.getMessage() + "（这三条分支本轮未取到）");
        }
    }

    private static String cacheDirListing() {
        try (var files = Files.list(PacketTableStore.dir())) {
            return files.map(path -> path.getFileName() + "(" + path.toFile().length() + " 字节)")
                    .sorted().toList().toString();
        } catch (IOException unreadable) {
            return "列不出来：" + unreadable.getMessage();
        }
    }

    /** 两张表逐包比：先比每个状态每一侧的个数，再把对不上的 (状态/方向/包号) 列出来。 */
    private static String diffTables(PacketTables a, PacketTables b) {
        StringBuilder text = new StringBuilder();
        for (Map.Entry<String, Map<Integer, String>> side : sides(a)) {
            String state = side.getKey();
            String flow = state.endsWith("#CLIENTBOUND") ? "CLIENTBOUND" : "SERVERBOUND";
            String bare = state.substring(0, state.length() - flow.length() - 1);
            Map<Integer, String> other = flow.equals("CLIENTBOUND")
                    ? b.clientbound().get(bare) : b.serverbound().get(bare);
            Map<Integer, String> mine = side.getValue();
            int otherSize = other == null ? 0 : other.size();
            if (mine.size() != otherSize) {
                text.append(bare).append('/').append(flow).append(" 个数 ").append(mine.size())
                        .append(" vs ").append(otherSize).append("；");
            }
            if (other == null) {
                text.append(bare).append('/').append(flow).append(" 盘上整侧缺失；");
                continue;
            }
            for (Map.Entry<Integer, String> entry : mine.entrySet()) {
                String back = other.get(entry.getKey());
                if (back == null) {
                    text.append(bare).append('/').append(flow).append(" 0x")
                            .append(Integer.toHexString(entry.getKey())).append(" 盘上无此号；");
                } else if (!back.equals(entry.getValue())) {
                    text.append(bare).append('/').append(flow).append(" 0x")
                            .append(Integer.toHexString(entry.getKey())).append(" 实时=")
                            .append(entry.getValue()).append(" 盘上=").append(back).append('；');
                }
            }
        }
        return text.isEmpty() ? "每个状态的个数、每个包号对应的名字全部一致（共 " + a.total() + " 个包号）"
                : "有出入：" + text;
    }

    /** 把两张方向的表拉成 {@code 状态#方向 -> 包号表}，好一次比完。 */
    private static List<Map.Entry<String, Map<Integer, String>>> sides(PacketTables tables) {
        List<Map.Entry<String, Map<Integer, String>>> all = new java.util.ArrayList<>();
        tables.clientbound().forEach((state, ids) -> all.add(Map.entry(state + "#CLIENTBOUND", ids)));
        tables.serverbound().forEach((state, ids) -> all.add(Map.entry(state + "#SERVERBOUND", ids)));
        return all;
    }

    /**
     * MSC 真正会发出去的那几包（{@code ProtocolClient} 与 {@code PlaySession} 里查的号）。
     * 缓存里少任意一条，离线连服就会在半路停下来说「表中无」，所以这几条必须逐个点名。
     */
    private static final List<String[]> SENT_PACKETS = List.of(
            new String[] {"login", "minecraft:hello"},
            new String[] {"login", "minecraft:login_acknowledged"},
            new String[] {"login", "minecraft:custom_query_answer"},
            new String[] {"configuration", "minecraft:keep_alive"},
            new String[] {"configuration", "minecraft:pong"},
            new String[] {"configuration", "minecraft:custom_payload"},
            new String[] {"configuration", "minecraft:select_known_packs"},
            new String[] {"configuration", "minecraft:finish_configuration"},
            new String[] {"game", "minecraft:keep_alive"},
            new String[] {"game", "minecraft:accept_teleportation"},
            new String[] {"game", "minecraft:chat"},
            new String[] {"game", "minecraft:chat_command"},
            new String[] {"game", "minecraft:chat_ack"},
            new String[] {"game", "minecraft:client_information"},
            new String[] {"game", "minecraft:chunk_batch_received"},
            new String[] {"game", "minecraft:move_player_pos"},
            new String[] {"game", "minecraft:move_player_pos_rot"},
            new String[] {"game", "minecraft:move_player_rot"},
            new String[] {"game", "minecraft:move_player_status_only"},
            new String[] {"game", "minecraft:player_command"});

    /** 内存里的探针条目：端口、离线模式、不自动加入都是自己钉的，不受用户已有条目影响。 */
    private static ServerProfile probeProfile() {
        ServerProfile profile = new ServerProfile();
        profile.setId("protocol-probe");
        profile.setName("协议探针服务端");
        profile.setPort(Integer.getInteger("msc.probe.port", 25577));
        profile.setHeapMb(1024);
        profile.setFocusPlayer("MscProbePlayer");
        profile.setAutoJoinFocusPlayer(false);
        // 探针玩家要 OP：/list、/say 这类命令发给非 OP 时服务端按「没这条命令」处理，看不到执行结果。
        // 下面 play 段故意发一条真不存在的命令当对照组，两边一起看才分得清「无权限」和「真不存在」。
        profile.setFocusPlayerOp(true);
        // 探针玩家没有 Mojang 会话，也不签聊天：这两项开着的话服务端一定踢人，测的就不是协议栈了
        profile.setOnlineMode(false);
        profile.setEnforceSecureProfile(false);
        profile.setEulaAccepted(true);
        return profile;
    }

    private static void statusRound(FocusTarget target, int protocol) {
        try {
            ServerStatus fetched = ServerStatus.fetch(target.host(), target.port(), protocol, IO_TIMEOUT_MS);
            OUT.println("[协议探针][status] 通道 = " + fetched.channelLabel());
            OUT.println("[协议探针][status] 原始 JSON " + fetched.rawJson().length + " 字节，前 48 字节 hex = "
                    + hex(fetched.rawJson(), 48));
            OUT.println("[协议探针][status] JSON = " + fetched.json());
            OUT.println("[协议探针][status] ping = " + fetched.pingMicros() + " µs");
        } catch (Exception failure) {
            OUT.println("[协议探针][status] 失败 = " + failure.getClass().getName() + ": " + failure.getMessage());
        }
    }

    /**
     * 探针玩家连服：走的是 {@link ProtocolClient} 那条**和焦点客户端共用**的路
     * （handshake → login_start → 压缩 → login_finished → login_acknowledged → configuration 的
     * brand 与已知数据包 → finish_configuration），每行日志照旧顶着探针的前缀打原始帧与 hex；
     * 进了 play 就把会话取回来交给 {@link #playRound}。
     */
    private static void connectRound(FocusTarget target, int protocol, PacketTables tables) {
        try (ProtocolClient client = ProtocolClient.connect(target.host(), target.port(), protocol,
                target.playerName(), "MSC", tables, line -> OUT.println("[协议探针][连服] " + line))) {
            if (!client.inPlay()) {
                OUT.println("[协议探针][连服] 未进入 play，原因见上面几行：" + client.stopReason());
                return;
            }
            playRound(client.toPlay(line -> OUT.println("[协议探针][play] " + line)));
        } catch (Exception failure) {
            OUT.println("[协议探针][连服] 失败 = " + failure.getClass().getName() + ": " + failure.getMessage());
        }
    }

    /**
     * play 段：{@link PlaySession} 负责认传送、回心跳、收发聊天；探针按时间点安排动作，
     * 好让证据按「站定 → 发命令 → 发聊天 → 撑过一轮心跳」的顺序落进日志。
     * 命令与聊天的回话都从服务端来，所以每条都打原文，不替它总结。
     */
    private static void playRound(PlaySession session) {
        OUT.println("[协议探针][play] 进 play：包号一律查表 —— 本轮这张表是从盘上缓存读回来的，MSC 不猜");
        long open = System.currentTimeMillis();
        try {
            session.sendClientInformation("zh-cn");
            session.pumpUntil(open + 2_500, 200);
            OUT.println("[协议探针][play] 站定 = " + session.describeState());

            // 四条命令各测一条路径：要服务端回名单的、走 disguised_chat 的、会广播给全服的、服务端根本不认的
            session.sendCommand("list");
            session.pumpUntil(System.currentTimeMillis() + 800, 100);
            session.sendCommand("me 探针举了举手");
            session.pumpUntil(System.currentTimeMillis() + 800, 100);
            session.sendCommand("say MSC 探针说话");
            session.pumpUntil(System.currentTimeMillis() + 800, 100);
            session.sendCommand("这条命令不存在");
            session.pumpUntil(System.currentTimeMillis() + 800, 100);

            // 聊天：无签名的一条，看服务端收不收（enforce-secure-profile 已经关了）
            session.sendChat("你好 MSC 探针");
            session.pumpUntil(open + PLAY_WINDOW_MS, 250);
        } catch (Exception failure) {
            OUT.println("[协议探针][play] 失败 = " + failure.getClass().getName() + ": " + failure.getMessage());
        }
        OUT.println("[协议探针][play] 结束 = " + session.describeState());
        // 界面那两行原样打出来：不点开窗口也能核「钉回几包、停在哪个序列化器」不是只写在界面上的话
        OUT.println("[协议探针][play] " + session.entitySummary());
        OUT.println("[协议探针][play] " + session.lastBlockChangeLine() + " - " + session.tableSummary());
        OUT.println("[协议探针][play] 收到的包按名字计数 = " + session.seenByName());
        OUT.println("[协议探针][play] 聊天行（原样，" + session.chatLines().size() + " 条）：");
        for (String line : session.chatLines()) {
            OUT.println("[协议探针][play]   │ " + line);
        }
        if (session.login() != null) {
            PlayWire.Login login = session.login();
            OUT.println("[协议探针][play] login 解出：playerId=" + login.playerId() + " 维度=" + login.dimension()
                    + " 模式=" + PlayWire.gameTypeName(login.gameType()));
        }
        if (session.position() != null) {
            OUT.println("[协议探针][play] 坐标 = " + PlayWire.describe(session.position()));
        }
    }

    /**
     * 用服务端自己的缓冲区写一遍字符串，看它把 varint 前缀写成字节数还是码元数。
     * 反射拿不到就照实说拿不到，并把它真正可用的方法名列出来 —— 这条结论是协议栈的根据。
     * 实测 1.21.11 的 Paper（mojang 映射）上这方法是 {@code writeUtf}/{@code readUtf}，
     * {@code writeString(String)} 并不存在，所以这里按「首参是 String 的写方法」去找，不认名字。
     */
    private static void stringCodecCrossCheck(ClassLoader serverLoader) {
        if (serverLoader == null) {
            OUT.println("[协议探针][字符串] 无服务端类加载器，对照跳过");
            return;
        }
        String sample = "中文abc😀";
        try {
            Class<?> byteBufClass = Class.forName("io.netty.buffer.ByteBuf", false, serverLoader);
            Class<?> unpooled = Class.forName("io.netty.buffer.Unpooled", false, serverLoader);
            Class<?> owner = null;
            Method write = null;
            for (String name : List.of("net.minecraft.network.FriendlyByteBuf",
                    "net.minecraft.network.RegistryFriendlyByteBuf")) {
                try {
                    Class<?> candidate = Class.forName(name, false, serverLoader);
                    write = findWriteString(candidate);
                    owner = candidate;
                    break;
                } catch (ClassNotFoundException | IllegalStateException missing) {
                    OUT.println("[协议探针][字符串] " + name + " 不可用：" + missing.getMessage());
                }
            }
            if (owner == null) {
                OUT.println("[协议探针][字符串] 两个缓冲区类均无「首参是 String 的写方法」，这条结论本轮未取到");
                listStringMethods(serverLoader);
                return;
            }
            Object buffer = unpooled.getMethod("buffer", int.class).invoke(null, 256);
            Object buf = owner.getConstructor(byteBufClass).newInstance(buffer);

            Method read = findReadString(owner);
            OUT.println("[协议探针][字符串] 用的是 " + owner.getName() + " 的 " + write.getName()
                    + '/' + write.getParameterCount() + " 参 与 " + read.getName() + '/'
                    + read.getParameterCount() + " 参");
            invokeWithString(write, buf, sample);
            byte[] written = rawBytes(buffer, byteBufClass);
            int prefix = PacketBuffer.wrap(written).readVarInt();
            Object back = read.getParameterCount() == 0 ? read.invoke(buf) : read.invoke(buf, 32767);

            int utf8 = sample.getBytes(StandardCharsets.UTF_8).length;
            OUT.println("[协议探针][字符串] 服务端写 \"" + sample + "\" 的字节 = " + hex(written, 32)
                    + "，前缀 varint = " + prefix + "；UTF-8 字节数 = " + utf8 + "，UTF-16 码元数 = "
                    + sample.length());
            OUT.println("[协议探针][字符串] MSC 这边写的前缀 = " + mscPrefix(sample) + " —— "
                    + (prefix == mscPrefix(sample) ? "一致" : "不一致，要改 PacketBuffer.writeString"));
            OUT.println("[协议探针][字符串] 服务端自己读回来 = " + back + "（等值 " + sample.equals(back) + "）");
        } catch (Throwable failure) {
            OUT.println("[协议探针][字符串] 反射未走通 = " + failure.getClass().getName() + ": "
                    + failure.getMessage() + "（这条结论本轮未取到）");
            listStringMethods(serverLoader);
        }
    }

    /**
     * play 的包对照：MSC 按 {@link PlayWire} 写出字节，再让**服务端的包类自己解**这些字节
     * （{@code STREAM_CODEC.decode}），把它解出来的记录原样打出来。
     * 两边对得上，字段顺序才算真验证过；对不上就是解不出来或解成别的值，照样打出来给人看。
     *
     * 类名只在这里出现，包号还是查注册表 —— 抄错类名只会让这一段少一条结论，不会让协议栈发错包。
     */
    private static void packetCodecCrossCheck(ClassLoader serverLoader, Object nmsServer) {
        if (serverLoader == null || nmsServer == null) {
            OUT.println("[协议探针][play 对照] 无服务端类加载器或实例，本轮对照未取到");
            return;
        }
        OUT.println("[协议探针][play 对照] MSC 写的字节 → 服务端包类自己解");
        PacketBuffer keepAlive = new PacketBuffer(16);
        PlayWire.writeKeepAlive(keepAlive, 0x0102030405060708L);
        decodeWithServer(serverLoader, nmsServer, "net.minecraft.network.protocol.common.ServerboundKeepAlivePacket",
                keepAlive, "心跳 id=0x0102030405060708");

        PacketBuffer teleportAck = new PacketBuffer(8);
        PlayWire.writeAcceptTeleport(teleportAck, 300);
        decodeWithServer(serverLoader, nmsServer, "net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket",
                teleportAck, "认传送 id=300");

        PacketBuffer command = new PacketBuffer(64);
        PlayWire.writeChatCommand(command, "time query day");
        decodeWithServer(serverLoader, nmsServer, "net.minecraft.network.protocol.game.ServerboundChatCommandPacket",
                command, "命令 \"time query day\"");

        PacketBuffer chat = new PacketBuffer(128);
        PlayWire.writeUnsignedChat(chat, "你好 MSC 探针", 1_700_000_000_000L, 0x1122334455667788L);
        decodeWithServer(serverLoader, nmsServer, "net.minecraft.network.protocol.game.ServerboundChatPacket", chat,
                "无签名聊天 \"你好 MSC 探针\" 时间戳=1700000000000 salt=0x1122334455667788");

        PacketBuffer ack = new PacketBuffer(8);
        PlayWire.writeChatAck(ack, 7);
        decodeWithServer(serverLoader, nmsServer, "net.minecraft.network.protocol.game.ServerboundChatAckPacket", ack,
                "聊天确认 offset=7");

        PacketBuffer information = new PacketBuffer(64);
        PlayWire.writeClientInformation(information, "zh-cn", 8, 0xFF, true);
        decodeWithServer(serverLoader, nmsServer, "net.minecraft.network.protocol.common.ServerboundClientInformationPacket",
                information, "客户端信息 zh-cn 视距 8");

        PacketBuffer batch = new PacketBuffer(8);
        PlayWire.writeChunkBatchReceived(batch, 1.0F);
        decodeWithServer(serverLoader, nmsServer, "net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket",
                batch, "每秒 1 批");

        OUT.println("[协议探针][play 对照] 反过来：服务端包类写的字节 → MSC 读");
        // 传送包是 plain FriendlyByteBuf，能让服务端自己编一遍再让 MSC 解
        encodeFromServerThenRead(serverLoader, nmsServer);
    }

    /** 让服务端的包类解 MSC 写的字节，解出什么就打什么（解不出来也照实打）。 */
    private static void decodeWithServer(ClassLoader loader, Object nmsServer, String className, PacketBuffer body,
                                         String note) {
        try {
            Class<?> packetClass = Class.forName(className, false, loader);
            Object codec = packetClass.getField("STREAM_CODEC").get(null);
            Object buffer = friendlyBuffer(loader, body.toArray(), nmsServer);
            // 方法必须从**公开接口**上取：STREAM_CODEC 的实际实现是 StreamCodec$9 这类包内匿名类，
            // 用 codec.getClass() 找方法会在反射可达性上炸（IllegalAccessException），跟协议无关。
            Object decoded = streamCodec(loader).getMethod("decode", Object.class).invoke(codec, buffer);
            OUT.println("[协议探针][play 对照]   " + packetClass.getSimpleName() + " 解 MSC 的 " + hex(body.toArray(), 24)
                    + "（MSC 侧 = " + note + "）→ " + decoded + fieldsOf(decoded));
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println("[协议探针][play 对照]   " + className + " 解 MSC 写的 " + hex(body.toArray(), 24)
                    + " 未成功 = " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    /** {@code StreamCodec} 接口本身：编解码方法要从这里取，不能从实现的匿名类上取。 */
    private static Class<?> streamCodec(ClassLoader loader) throws ClassNotFoundException {
        return Class.forName("net.minecraft.network.codec.StreamCodec", false, loader);
    }

    /**
     * 不是 record 的包类 {@code toString} 只有 {@code XxxPacket@1b2c3}，解出来的值一个都看不见。
     * 这里把它自己的简单 getter（无参、返回基本类型或字符串）逐个调一遍补上；
     * record 那种自带 {@code [field=value]} 的就不重复补了。
     */
    private static String fieldsOf(Object decoded) {
        if (decoded == null || decoded.toString().contains("[")) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (Method method : decoded.getClass().getDeclaredMethods()) {
            Class<?> returns = method.getReturnType();
            // 枚举也算「一眼读得出值」：action=SWAP_ITEM_WITH_OFFHAND、direction=UP 正是换手档要看的
            boolean simple = returns == long.class || returns == int.class || returns == float.class
                    || returns == double.class || returns == boolean.class || returns == String.class
                    || returns.isEnum();
            boolean noise = method.getName().equals("getType") || method.getName().equals("hashCode")
                    || method.getName().equals("toString") || method.getName().equals("priority")
                    || method.getName().equals("attemptSerialization") || method.getName().equals("handle")
                    || method.getName().equals("isValidClickAction");
            if (!simple || noise || !java.lang.reflect.Modifier.isPublic(method.getModifiers())
                    || method.getParameterCount() != 0 || method.isSynthetic()) {
                continue;
            }
            try {
                text.append(' ').append(method.getName()).append('=')
                        .append(method.invoke(decoded));
            } catch (Throwable unavailable) {
                text.append(' ').append(method.getName()).append("=调不到");
            }
        }
        return text.length() == 0 ? "" : "（服务端解出来的取值：" + text.toString().strip() + "）";
    }

    /**
     * 服务端造一个传送包写出来，MSC 读一遍，两边逐字段对。
     * 造不出来（构造签名变了）就照实说，不硬编一条假的成功。
     */
    private static void encodeFromServerThenRead(ClassLoader loader, Object nmsServer) {
        try {
            Class<?> vec3 = Class.forName("net.minecraft.world.phys.Vec3", false, loader);
            Object position = vec3.getConstructor(double.class, double.class, double.class)
                    .newInstance(1.5, 66.0, -8.5);
            Object movement = vec3.getConstructor(double.class, double.class, double.class)
                    .newInstance(0.0, 0.0, 0.0);
            Class<?> change = Class.forName("net.minecraft.world.entity.PositionMoveRotation", false, loader);
            Object rotation = change.getConstructor(vec3, vec3, float.class, float.class)
                    .newInstance(position, movement, 90.0F, 180.0F);
            Class<?> packetClass = Class.forName("net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket",
                    false, loader);
            Object packet = packetClass.getConstructor(int.class, change, Set.class)
                    .newInstance(42, rotation, Set.of());
            Object codec = packetClass.getField("STREAM_CODEC").get(null);
            Object netty = Class.forName("io.netty.buffer.Unpooled", false, loader)
                    .getMethod("buffer", int.class).invoke(null, 64);
            Object friendly = Class.forName("net.minecraft.network.FriendlyByteBuf", false, loader)
                    .getConstructor(Class.forName("io.netty.buffer.ByteBuf", false, loader)).newInstance(netty);
            streamCodec(loader).getMethod("encode", Object.class, Object.class).invoke(codec, friendly, packet);
            byte[] written = rawBytes(netty, Class.forName("io.netty.buffer.ByteBuf", false, loader));
            PlayWire.Teleport read = PlayWire.readTeleport(PacketBuffer.wrap(written));
            OUT.println("[协议探针][play 对照]   服务端写 " + packet + " → 字节 " + hex(written, 48));
            OUT.println("[协议探针][play 对照]   MSC 读回 " + PlayWire.describe(read) + "（id 42/42 = "
                    + (read.id() == 42) + "，x 1.5 = " + (read.x() == 1.5) + "，yRot 90 = "
                    + (read.yRot() == 90.0F) + "）");
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println("[协议探针][play 对照]   服务端造传送包未成功 = " + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage() + "（这条结论本轮未取到）");
        }
    }

    /**
     * 服务端的缓冲区对象：能用运行中的服务端注册表就造 {@code RegistryFriendlyByteBuf}
     * （带注册表的包只有它能解），拿不到就退回普通 {@code FriendlyByteBuf} —— 退回后解不出来的那几条
     * 照样打「未成功」，不会假装解过了。
     */
    private static Object friendlyBuffer(ClassLoader loader, byte[] content, Object nmsServer) throws Exception {
        Class<?> byteBufClass = Class.forName("io.netty.buffer.ByteBuf", false, loader);
        Object netty = Class.forName("io.netty.buffer.Unpooled", false, loader)
                .getMethod("wrappedBuffer", byte[].class).invoke(null, (Object) content);
        if (nmsServer != null) {
            try {
                Object registries = nmsServer.getClass().getMethod("registryAccess").invoke(nmsServer);
                return Class.forName("net.minecraft.network.RegistryFriendlyByteBuf", false, loader)
                        .getConstructor(byteBufClass, Class.forName("net.minecraft.core.RegistryAccess", false, loader))
                        .newInstance(netty, registries);
            } catch (Throwable unavailable) {
                Throwable cause = unavailable.getCause() == null ? unavailable : unavailable.getCause();
                OUT.println("[协议探针][play 对照]   RegistryFriendlyByteBuf 造不出来 = "
                        + cause.getClass().getSimpleName() + ": " + cause.getMessage()
                        + "，改用普通 FriendlyByteBuf（带注册表的包可能解不出）");
            }
        }
        return Class.forName("net.minecraft.network.FriendlyByteBuf", false, loader)
                .getConstructor(byteBufClass).newInstance(netty);
    }

    // -------------------------------------------------- 交互与容器：形状只从服务端的 codec 量

    private static final String SHAPE = "[协议探针][交互]";

    /**
     * ItemStack、下行容器包、上行交互包的**真实字节**：全部让服务端自己的 codec 写，
     * MSC 只负责把字节拆开给人看。
     *
     * 为什么不在 {@code tools/ItemStackProbe.java} 里量：那边的 {@code Bootstrap.bootStrap()} 没有跑起来的
     * 服务端，Paper 的 {@code ItemComponentSanitizer} 静态初始化直接炸（{@code NoClassDefFoundError}），
     * 32 个样本一个都编不出来 —— 只有内嵌服务端的这个探针能走到真正的编码器里。
     *
     * 每一条都是「服务端写 → MSC 逐字段读」，读完把剩余字节数打出来：剩余为 0 才说明字段顺序猜对了。
     */
    private static void interactionShapeProbe(ClassLoader loader, Object nmsServer) {
        if (loader == null || nmsServer == null) {
            OUT.println(SHAPE + " 无服务端类加载器或实例，本轮形状未量到");
            return;
        }
        try {
            Object itemRegistry = builtInRegistry(loader, "ITEM");
            Object componentRegistry = builtInRegistry(loader, "DATA_COMPONENT_TYPE");
            OUT.println(SHAPE + " DATA_COMPONENT_TYPE 条目数 = " + registrySize(loader, componentRegistry));
            OUT.println(SHAPE + " ===== ItemStack（strict = ItemStack.STREAM_CODEC，optional = OPTIONAL_STREAM_CODEC）");
            for (Object[] sample : stackSamples(loader, itemRegistry)) {
                String label = (String) sample[0];
                Object stack = sample[1];
                shapeOfStack(loader, nmsServer, "strict",
                        Class.forName("net.minecraft.world.item.ItemStack", false, loader).getField("STREAM_CODEC").get(null),
                        stack, label);
                shapeOfStack(loader, nmsServer, "optional",
                        Class.forName("net.minecraft.world.item.ItemStack", false, loader)
                                .getField("OPTIONAL_STREAM_CODEC").get(null), stack, label);
            }
            OUT.println(SHAPE + " ===== 枚举的线上序号（写出来是 varint(ordinal) 还是另有表，只有字节说话）");
            shapeOfEnums(loader, nmsServer);
            OUT.println(SHAPE + " ===== 下行容器包（服务端造包 → 写 → MSC 拆）");
            clientboundContainerShapes(loader, nmsServer, itemRegistry);
            OUT.println(SHAPE + " ===== 上行交互/容器包（服务端造包 → 写 → MSC 拆）");
            serverboundInteractionShapes(loader, nmsServer, itemRegistry);
            OUT.println(SHAPE + " ===== 组件宽度普查（每个物品的默认组件全过一遍服务端编码器）");
            componentWidthCensus(loader, nmsServer, itemRegistry);
            OUT.println(SHAPE + " ===== 手持物品普查（按住几 tick 结算、动画、consumable/food 值与线上字节）");
            itemUseCensus(loader, nmsServer, itemRegistry);
            OUT.println(SHAPE + " ===== MSC 写的交互包 → 服务端包类自己解");
            mscInteractionCrossCheck(loader, nmsServer);
            OUT.println(SHAPE + " ===== 补丁哈希对照：服务端生成器 vs MSC 的 HashOps，逐项 + 整包字节");
            hashedStackCrossCheck(loader, nmsServer);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + " 这一段整体未跑通 = " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    /**
     * MSC 的 {@link PlayWire} 写出来的交互/容器包，丢回服务端自己的 {@code STREAM_CODEC.decode} 里读。
     * 解出来的 {@code toString()} 与字段值原样打出来 —— 字段顺序、序号、short/varint 哪一枚写错了，
     * 服务端这一读就会露出来（要么炸，要么解出一个不像样的数）。
     */
    private static void mscInteractionCrossCheck(ClassLoader loader, Object nmsServer) {
        String game = "net.minecraft.network.protocol.game.";
        PacketBuffer swing = new PacketBuffer(8);
        PlayWire.writeSwing(swing, PlayWire.HAND_OFF);
        decodeWithServer(loader, nmsServer, game + "ServerboundSwingPacket", swing, "挥副手");

        PacketBuffer carried = new PacketBuffer(8);
        PlayWire.writeSetCarriedItem(carried, 4);
        decodeWithServer(loader, nmsServer, game + "ServerboundSetCarriedItemPacket", carried, "切到第 4 格");

        PacketBuffer dig = new PacketBuffer(24);
        PlayWire.writePlayerAction(dig, PlayWire.ACTION_START_DIG,
                new PacketBuffer.BlockPosition(-7, 64, 12).packed(), 1, 21);
        decodeWithServer(loader, nmsServer, game + "ServerboundPlayerActionPacket", dig, "开始挖 (-7,64,12) 上面");

        // 换手档复用 player_action 的布局，那枚 byte 服务端读作 getSwapIndex —— 只在这一读才证得实
        PacketBuffer swap = new PacketBuffer(16);
        PlayWire.writeSwapOffhand(swap, 4, 9);
        decodeWithServer(loader, nmsServer, game + "ServerboundPlayerActionPacket", swap, "换手到第 4 格");

        PacketBuffer use = new PacketBuffer(24);
        PlayWire.writeUseItem(use, PlayWire.HAND_MAIN, 22, 1.5F, -0.25F);
        decodeWithServer(loader, nmsServer, game + "ServerboundUseItemPacket", use, "主手手持使用");

        PacketBuffer place = new PacketBuffer(32);
        PlayWire.writeUseItemOn(place, PlayWire.HAND_MAIN,
                new PacketBuffer.BlockPosition(-7, 64, 12).packed(), 1,
                0.5F, 0.25F, -0.5F, false, false, 23);
        decodeWithServer(loader, nmsServer, game + "ServerboundUseItemOnPacket", place, "对着 (-7,64,12) 上面放");

        PacketBuffer hit = new PacketBuffer(16);
        PlayWire.writeInteract(hit, 61, 0, PlayWire.HAND_MAIN, false);
        decodeWithServer(loader, nmsServer, game + "ServerboundInteractPacket", hit, "右点实体 61 主手");

        PacketBuffer punch = new PacketBuffer(16);
        PlayWire.writeInteract(punch, 61, PlayWire.INTERACT_ATTACK, PlayWire.HAND_MAIN, false);
        decodeWithServer(loader, nmsServer, game + "ServerboundInteractPacket", punch, "攻击实体 61");

        PacketBuffer aimed = new PacketBuffer(24);
        PlayWire.writeInteractAtLocation(aimed, 61, 0.5, 0.25, -0.5, PlayWire.HAND_MAIN, false);
        decodeWithServer(loader, nmsServer, game + "ServerboundInteractPacket", aimed, "定点右点实体 61");

        PacketBuffer close = new PacketBuffer(8);
        PlayWire.writeContainerClose(close, 17);
        decodeWithServer(loader, nmsServer, game + "ServerboundContainerClosePacket", close, "关容器 17");

        PacketBuffer button = new PacketBuffer(8);
        PlayWire.writeContainerButtonClick(button, 17, 1);
        decodeWithServer(loader, nmsServer, game + "ServerboundContainerButtonClickPacket", button, "容器 17 按钮 1");

        PacketBuffer click = new PacketBuffer(32);
        PlayWire.writeContainerClickEmpty(click, 17, 5, 13, 0, 0);
        decodeWithServer(loader, nmsServer, game + "ServerboundContainerClickPacket", click,
                "容器 17 状态 5 槽 13 键 0 类型 PICKUP（改动表空）");
    }

    /**
     * #28 的验收：服务端写出的 ItemStack 字节 → MSC 读 → MSC 自己算补丁哈希 → 与服务端生成器的整数逐项对，
     * 再把 MSC 写的 {@code HashedStack} 字节与服务端 codec 的字节对。
     *
     * 这一段必须跑在<b>活着的服务端</b>上：Paper 给 {@code ItemStack.STREAM_CODEC} 挂了
     * {@code ItemComponentSanitizer}，编码时直接读 {@code MinecraftServer.getServer().registryAccess()}，
     * 裸 JVM 里编不出来（在 {@code HashOpsProbe} 上试过一次，报的就是那个 NPE）。
     */
    private static void hashedStackCrossCheck(ClassLoader loader, Object nmsServer) {
        Object generator = serverHashGenerator(loader, nmsServer);
        if (generator == null) {
            OUT.println(SHAPE + "   造不出服务端的 HashGenerator（HashOps.CRC32C_INSTANCE 那条路不通），这一段不跑");
            return;
        }
        try {
            Class<?> hashedStackClass = Class.forName("net.minecraft.network.HashedStack", false, loader);
            Class<?> itemStackClass = Class.forName("net.minecraft.world.item.ItemStack", false, loader);
            Class<?> generatorFace = Class.forName("net.minecraft.network.HashedPatchMap$HashGenerator", false, loader);
            Object hashedCodec = hashedStackClass.getField("STREAM_CODEC").get(null);
            Object itemCodec = itemStackClass.getField("STREAM_CODEC").get(null);
            // 组件号要从公开的 Registry 接口上取：实现类是包内的，从它的 class 上取方法会被可达性拦下
            Class<?> registryFace = Class.forName("net.minecraft.core.Registry", false, loader);
            Object componentRegistry = builtInRegistry(loader, "DATA_COMPONENT_TYPE");
            Object itemRegistry = builtInRegistry(loader, "ITEM");
            int agree = 0;
            int disagree = 0;
            int blocked = 0;
            int contentBad = 0;
            for (Object[] sample : stackSamples(loader, itemRegistry)) {
                String label = (String) sample[0];
                Object stack = sample[1];
                if (stack == null) {
                    continue;
                }
                // 空栈服务端 strict codec 直接抛 EncoderException，压根不上线；对照只能拿真栈做
                if (Boolean.TRUE.equals(itemStackClass.getMethod("isEmpty").invoke(stack))) {
                    OUT.println(SHAPE + "   " + label + " 空栈不上线（strict codec 抛「Empty ItemStack not allowed」），跳过");
                    continue;
                }
                try {
                byte[] wire = encodeWithServer(loader, nmsServer, itemCodec, stack);
                PlayWire.WireItem read = PlayWire.readItemStack(PacketBuffer.wrap(wire));
                PlayWire.HashedStack mine = PlayWire.hashed(read);
                Object theirs = createHashed(loader, hashedStackClass, itemStackClass, generatorFace, generator, stack);
                byte[] theirBytes = theirs == null ? null : encodeWithServer(loader, nmsServer, hashedCodec, theirs);
                PacketBuffer out = new PacketBuffer(64);
                PlayWire.writeHashedStack(out, mine);
                byte[] myBytes = out.toArray();

                // 服务端侧的 (类型号 → 整数)：走补丁 split 后的 added，和服务端 HashedPatchMap 同一条路
                Object context = hashContextOf(loader, nmsServer);
                java.util.Map<Integer, Integer> serverHashes = new java.util.LinkedHashMap<>();
                java.util.List<Integer> serverRemoved = new java.util.ArrayList<>();
                Object patch = itemStackClass.getMethod("getComponentsPatch").invoke(stack);
                Object split = invokeNamed(patch, "split");
                Object addedMap = split == null ? null : invokeNamed(split, "added");
                if (addedMap != null) {
                    invokeNamed(addedMap, "forEach", (Consumer<Object>) typed -> {
                        try {
                            Object type = typed.getClass().getMethod("type").invoke(typed);
                            Integer number = (Integer) registryFace.getMethod("getId", Object.class)
                                    .invoke(componentRegistry, type);
                            Integer code = hashValue(loader, context, typed);
                            serverHashes.put(number, code);
                        } catch (ReflectiveOperationException broken) {
                            OUT.println(SHAPE + "   取组件号失败 " + broken.getClass().getSimpleName()
                                    + ": " + broken.getMessage());
                        }
                    });
                }
                Object removedSet = split == null ? null : invokeNamed(split, "removed");
                if (removedSet instanceof java.util.Collection<?> gone) {
                    for (Object type : gone) {
                        try {
                            serverRemoved.add((Integer) registryFace.getMethod("getId", Object.class)
                                    .invoke(componentRegistry, type));
                        } catch (ReflectiveOperationException broken) {
                            OUT.println(SHAPE + "   取删除组件号失败 " + broken);
                        }
                    }
                }
                StringBuilder compare = new StringBuilder();
                for (java.util.Map.Entry<Integer, Integer> entry : serverHashes.entrySet()) {
                    Integer mineHash = null;
                    for (PlayWire.HashedComponent component : mine.added()) {
                        if (component.typeId() == entry.getKey()) {
                            mineHash = component.hash();
                        }
                    }
                    Integer serverHash = entry.getValue();
                    String verdict;
                    if (serverHash == null) {
                        verdict = "服务端哈希未取到";
                    } else if (mineHash == null) {
                        verdict = "MSC 拦下";
                    } else {
                        verdict = mineHash.intValue() == serverHash.intValue() ? "一致" : "*** 不符 ***";
                    }
                    compare.append("\n     #").append(entry.getKey())
                            .append(String.format(" 服务端=%s MSC=%s -> %s",
                                    serverHash == null ? "<取不到>" : String.format("0x%08x", serverHash),
                                    mineHash == null ? "<不发>" : String.format("0x%08x", mineHash), verdict));
                    if ("一致".equals(verdict)) {
                        agree++;
                    } else if ("*** 不符 ***".equals(verdict)) {
                        disagree++;
                    } else {
                        blocked++;
                    }
                }
                // MSC 拦下的项（服务端算得出、MSC 没算）也要报出来，否则「一致 N 项」听着像全对
                for (PlayWire.HashedComponent component : mine.added()) {
                    if (!serverHashes.containsKey(component.typeId())) {
                        compare.append("\n     #").append(component.typeId())
                                .append(String.format(" 服务端=（不在补丁里）MSC=0x%08x -> *** 多算 ***", component.hash()));
                    }
                }
                boolean sameBytes = theirBytes != null && java.util.Arrays.equals(theirBytes, myBytes);
                // 项序不同不代表内容不同：服务端 HashedPatchMap 内部是身份哈希表，遍历序由 DataComponentType
                // 的 identityHashCode 决定（实测同两项补丁，插入序 19,1,3 编出 3,19,1）。解码端读进 map，
                // matches 也比内容 —— 所以 MSC 按线上补丁序写是对的，只要内容一致就不能报「不符」。
                java.util.Map<Integer, Integer> mineAsMap = new java.util.TreeMap<>();
                for (PlayWire.HashedComponent component : mine.added()) {
                    mineAsMap.put(component.typeId(), component.hash());
                }
                boolean sameContent = mineAsMap.equals(new java.util.TreeMap<>(serverHashes))
                        && new java.util.TreeSet<>(serverRemoved).equals(new java.util.TreeSet<>(mine.removed()));
                OUT.println(SHAPE + "   " + label + " 线上 " + hex(wire, 96)
                        + "\n     服务端写 " + (theirBytes == null ? "<未造出>" : hex(theirBytes, 96))
                        + "\n     MSC 写   " + hex(myBytes, 96) + " 字节"
                        + (sameBytes ? "一致" : sameContent ? "仅项序不同（服务端 map 遍历序，内容一致）" : "*** 内容不符 ***")
                        + "  可发=" + mine.sendable()
                        + (mine.blocked().isEmpty() ? "" : " 拦下 " + mine.blocked())
                        + (serverRemoved.isEmpty() ? "" : "  服务端删 " + serverRemoved)
                        + (mine.removed().isEmpty() ? "" : "  MSC 删 " + mine.removed()) + compare);
                if (!sameBytes && !sameContent) {
                    contentBad++;
                }
                } catch (Throwable failure) {
                    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                    OUT.println(SHAPE + "   " + label + " 这一例未跑通 = " + cause.getClass().getSimpleName() + ": "
                            + cause.getMessage() + frames(cause, 4) + chain(cause));
                }
            }
            OUT.println(SHAPE + "   逐项合计 一致 " + agree + " 不符 " + disagree
                    + " 单边未对 " + blocked + "；整栈内容对不上的 " + contentBad + " 个");
            hashedClickRoundtrip(loader, nmsServer, generator, itemRegistry);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + " 这一段未跑通 = " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    /** MSC 写一枚带改动表的 container_click，让服务端自己解、自己判 {@code matches}。 */
    private static void hashedClickRoundtrip(ClassLoader loader, Object nmsServer, Object generator,
                                             Object itemRegistry) throws Exception {
        Class<?> itemStackClass = Class.forName("net.minecraft.world.item.ItemStack", false, loader);
        Class<?> hashedStackClass = Class.forName("net.minecraft.network.HashedStack", false, loader);
        Class<?> generatorFace = Class.forName("net.minecraft.network.HashedPatchMap$HashGenerator", false, loader);
        Class<?> clickType = Class.forName("net.minecraft.world.inventory.ClickType", false, loader);
        Object itemCodec = itemStackClass.getField("STREAM_CODEC").get(null);

        // 改动格故意带「加一项 + 去一项」：改动表要过的不只是单项哈希，还有补丁里两类项的写法
        Object changed = stackSample(loader, itemRegistry, "改动格", "minecraft:iron_sword", 1,
                "REPAIR_COST", "int:9", "MAX_DAMAGE", "remove")[1];
        Object carried = stackSample(loader, itemRegistry, "光标", "minecraft:stone", 7, null, null)[1];
        PlayWire.HashedStack mineChanged = PlayWire.hashed(
                PlayWire.readItemStack(PacketBuffer.wrap(encodeWithServer(loader, nmsServer, itemCodec, changed))));
        PlayWire.HashedStack mineCarried = PlayWire.hashed(
                PlayWire.readItemStack(PacketBuffer.wrap(encodeWithServer(loader, nmsServer, itemCodec, carried))));
        OUT.println(SHAPE + "   MSC 眼里的改动格 " + mineChanged + " 光标 " + mineCarried);

        PacketBuffer body = new PacketBuffer(64);
        PlayWire.writeContainerClick(body, 17, 5, 13, 0, 0,
                List.of(new PlayWire.ChangedSlot(77, mineChanged)), mineCarried);
        Class<?> packetClass = Class.forName(
                "net.minecraft.network.protocol.game.ServerboundContainerClickPacket", false, loader);
        Object codec = packetClass.getField("STREAM_CODEC").get(null);
        Object buffer = friendlyBuffer(loader, body.toArray(), nmsServer);
        Object decoded;
        try {
            decoded = streamCodec(loader).getMethod("decode", Object.class).invoke(codec, buffer);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   服务端解 MSC 的整包 " + hex(body.toArray(), 64) + " 未成功 = "
                    + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            return;
        }
        OUT.println(SHAPE + "   服务端解 MSC 的整包 " + hex(body.toArray(), 64) + " → " + decoded
                + fieldsOf(decoded));
        Object changes = invokeNamed(decoded, "changedSlots");
        Object decodedEntry = changes == null ? null
                : changes.getClass().getMethod("get", int.class).invoke(changes, 77);
        if (decodedEntry != null) {
            Object matches = hashedStackClass.getMethod("matches", itemStackClass, generatorFace)
                    .invoke(decodedEntry, changed, generator);
            OUT.println(SHAPE + "   解出的改动格 " + decodedEntry + " 对真栈 matches=" + matches);
        }
        Object intMap = emptyIntMap(loader);
        Object theirHashed = createHashed(loader, hashedStackClass, itemStackClass, generatorFace, generator, changed);
        invokeNamed(intMap, "put", 77, theirHashed);
        Object theirCarried = createHashed(loader, hashedStackClass, itemStackClass, generatorFace, generator, carried);
        Object theirPacket = newClickPacket(packetClass, 17, 5, (short) 13, (byte) 0,
                enumNamed(loader, clickType, "PICKUP"), intMap, theirCarried);
        byte[] theirBytes = encodeWithServer(loader, nmsServer, codec, theirPacket);
        OUT.println(SHAPE + "   服务端写同值包 " + hex(theirBytes, 96) + (java.util.Arrays.equals(theirBytes,
                body.toArray()) ? " == MSC 一致" : " != 与 MSC 不符"));
    }

    /** {@code HashedStack.create(stack, generator)}；服务端的 create 会自己校验，造不出就回 null 让调用方标出来。 */
    private static Object createHashed(ClassLoader loader, Class<?> hashedStackClass, Class<?> itemStackClass,
                                       Class<?> generatorFace, Object generator, Object stack) {
        try {
            return hashedStackClass.getMethod("create", itemStackClass, generatorFace)
                    .invoke(null, stack, generator);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   HashedStack.create 未成功 = " + cause.getClass().getSimpleName() + ": "
                    + cause.getMessage());
            return null;
        }
    }

    private static Object emptyIntMap(ClassLoader loader) throws Exception {
        return Class.forName("it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap", false, loader)
                .getConstructor().newInstance();
    }

    private static Object newClickPacket(Class<?> packetClass, int containerId, int stateId, short slot,
                                         byte button, Object clickType, Object changes, Object carried)
            throws Exception {
        for (java.lang.reflect.Constructor<?> constructor : packetClass.getConstructors()) {
            if (constructor.getParameterCount() == 7) {
                return constructor.newInstance(containerId, stateId, slot, button, clickType, changes, carried);
            }
        }
        throw new IllegalStateException("container_click 找不到七参构造器");
    }

    /** {@code registryAccess().createSerializationContext(HashOps.CRC32C_INSTANCE)}，服务端生成器用的那一份。 */
    private static Object hashContextOf(ClassLoader loader, Object nmsServer) throws Exception {
        Object registryAccess = nmsServer.getClass().getMethod("registryAccess").invoke(nmsServer);
        Object crc = Class.forName("net.minecraft.util.HashOps", false, loader).getField("CRC32C_INSTANCE").get(null);
        return invokeNamed(registryAccess, "createSerializationContext", crc);
    }

    /** 与服务端 {@code ServerPlayer$1$1.load} 同一条缝：{@code encodeValue(ops).getOrThrow().asInt()}。 */
    private static Object serverHashGenerator(ClassLoader loader, Object nmsServer) {
        try {
            Object context = hashContextOf(loader, nmsServer);
            Class<?> face = Class.forName("net.minecraft.network.HashedPatchMap$HashGenerator", false, loader);
            Class<?> registryFace = Class.forName("net.minecraft.core.Registry", false, loader);
            Object componentRegistry = builtInRegistry(loader, "DATA_COMPONENT_TYPE");
            return java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] {face},
                    (proxy, method, argv) -> {
                        // HashGenerator extends Function<TypedDataComponent, Integer>：擦除后就是
                        // apply(Object)->Object，按返回类型筛会把它筛没（服务端拿到 null 哈希，写包才炸）
                        boolean hashing = "apply".equals(method.getName()) && argv != null && argv.length == 1
                                && argv[0] != null;
                        if (!hashing) {
                            return switch (method.getName()) {
                                case "toString" -> "mscProbeGenerator";
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "equals" -> proxy == argv[0];
                                default -> null;
                            };
                        }
                        Object type = invokeNamed(argv[0], "type");
                        Object key = type == null ? "?"
                                : registryFace.getMethod("getKey", Object.class).invoke(componentRegistry, type);
                        Integer hash = hashValue(loader, context, argv[0]);
                        OUT.println(SHAPE + "   服务端生成器 " + key + " -> " + (hash == null ? "<取不到>"
                                : String.format("0x%08x (%d)", hash, hash)));
                        if (hash == null) {
                            throw new IllegalStateException("组件 " + key + " 的哈希取不出，不拿 0 冒充");
                        }
                        return hash;
                    });
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   哈希生成器造不出 = " + cause.getClass().getSimpleName() + ": "
                    + cause.getMessage());
            return null;
        }
    }

    private static Integer hashValue(ClassLoader loader, Object context, Object typed) {
        if (context == null || typed == null) {
            return null;
        }
        try {
            Object result = invokeNamed(typed, "encodeValue", context);
            Object code = unwrapDataResult(result);
            if (code == null) {
                return null;
            }
            // asInt 要从 HashCode 接口上取：实际对象是 HashCode$IntHashCode 这种包内实现，
            // 从它的 class 上拿方法会被可达性拦下（IllegalAccessException），跟哈希本身无关
            Class<?> hashCodeFace = Class.forName("com.google.common.hash.HashCode", false, loader);
            return (Integer) hashCodeFace.getMethod("asInt").invoke(code);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   哈希取不出 = " + cause.getClass().getSimpleName() + ": " + cause.getMessage()
                    + frames(cause, 4));
            return null;
        }
    }

    /** {@code DataResult} 有三种取法（{@code result()} / {@code get()} / {@code getOrThrow}），逐一试，不猜版本。 */
    private static Object unwrapDataResult(Object result) {
        if (result == null) {
            return null;
        }
        for (String name : new String[] {"result", "get"}) {
            Object boxed = invokeNamed(result, name);
            if (boxed instanceof java.util.Optional<?> optional && optional.isPresent()) {
                return optional.get();
            }
            if (boxed != null && !(boxed instanceof java.util.Optional)) {
                return boxed;
            }
        }
        Object thrown = invokeNamed(result, "getOrThrow", (Function<String, Throwable>) RuntimeException::new);
        return thrown instanceof java.util.Optional<?> optional ? optional.orElse(null) : thrown;
    }

    /** 失败时把前若干帧原样打出来：探针里的 NPE 光看消息定不了位，栈才定得了。 */
    private static String frames(Throwable failure, int max) {
        StringBuilder text = new StringBuilder();
        StackTraceElement[] trace = failure.getStackTrace();
        for (int index = 0; index < Math.min(max, trace.length); index++) {
            text.append("\n       at ").append(trace[index]);
        }
        return text.toString();
    }

    /** 服务端的包装异常只说「Error encoding component …」，真正的原因在因果链里，一层层原样带出来。 */
    private static String chain(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Throwable current = failure.getCause();
        for (int depth = 0; current != null && depth < 4; depth++, current = current.getCause()) {
            text.append("\n       因 = ").append(current.getClass().getSimpleName()).append(": ")
                    .append(current.getMessage()).append(frames(current, 2));
        }
        return text.toString();
    }

    /** 按名字 + 元数找方法调一次；接口上的 default 方法 {@code getMethods()} 才看得见。 */
    private static Object invokeNamed(Object target, String name, Object... argv) {
        if (target == null) {
            return null;
        }
        for (Method method : target.getClass().getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != argv.length) {
                continue;
            }
            Class<?>[] types = method.getParameterTypes();
            boolean fits = true;
            for (int index = 0; index < types.length; index++) {
                Object arg = argv[index];
                if (arg == null || types[index].isInstance(arg) || types[index].isPrimitive()) {
                    continue;
                }
                fits = false;
                break;
            }
            if (!fits) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(target, argv);
            } catch (ReflectiveOperationException rejected) {
                // 换下一个同名重载
            }
        }
        return null;
    }

    /**
     * 一个样本物品栈：标签 + 服务端 ItemStack 对象。
     *
     * 组件写 {@code (名, 值)} 成对给出，可以给两三项 —— 改动表的<b>项序</b>只有多组件样本才量得出来。
     */
    private static Object[] stackSample(ClassLoader loader, Object itemRegistry, String label, String itemId,
                                        int count, String... componentPairs) {
        try {
            Class<?> itemStackClass = Class.forName("net.minecraft.world.item.ItemStack", false, loader);
            Class<?> typeClass = Class.forName("net.minecraft.core.component.DataComponentType", false, loader);
            Object item = registryValue(loader, itemRegistry, itemId);
            Object stack = itemStackClass.getConstructor(
                    Class.forName("net.minecraft.world.level.ItemLike", false, loader), int.class)
                    .newInstance(item, count);
            StringBuilder noted = new StringBuilder();
            for (int index = 0; index + 1 < componentPairs.length; index += 2) {
                String component = componentPairs[index];
                String value = componentPairs[index + 1];
                if (component == null) {
                    continue;
                }
                noted.append(' ').append("remove".equals(value) ? "-" : "+").append(component);
                Object type = dataComponentType(loader, component);
                if ("remove".equals(value)) {
                    itemStackClass.getMethod("remove", typeClass).invoke(stack, type);
                } else {
                    itemStackClass.getMethod("set", typeClass, Object.class)
                            .invoke(stack, type, componentValue(loader, value));
                }
            }
            return new Object[] {label + "（" + itemId + " x" + count + noted + "）", stack};
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return new Object[] {label + "（构造未成功 = " + cause.getClass().getSimpleName() + ": "
                    + cause.getMessage() + "）", null};
        }
    }

    private static List<Object[]> stackSamples(ClassLoader loader, Object itemRegistry) {
        List<Object[]> samples = new java.util.ArrayList<>();
        samples.add(stackSample(loader, itemRegistry, "空栈", "minecraft:air", 0, null, null));
        samples.add(stackSample(loader, itemRegistry, "空气 x1", "minecraft:air", 1, null, null));
        samples.add(stackSample(loader, itemRegistry, "石头 x1", "minecraft:stone", 1, null, null));
        samples.add(stackSample(loader, itemRegistry, "石头 x64", "minecraft:stone", 64, null, null));
        samples.add(stackSample(loader, itemRegistry, "石头 x127", "minecraft:stone", 127, null, null));
        samples.add(stackSample(loader, itemRegistry, "石头 x128", "minecraft:stone", 128, null, null));
        samples.add(stackSample(loader, itemRegistry, "铁剑 x1", "minecraft:iron_sword", 1, null, null));
        samples.add(stackSample(loader, itemRegistry, "钻石 x12", "minecraft:diamond", 12, null, null));
        samples.add(stackSample(loader, itemRegistry, "带耐久", "minecraft:iron_sword", 1, "DAMAGE", "int:3"));
        samples.add(stackSample(loader, itemRegistry, "改名（长文本）", "minecraft:iron_sword", 1, "CUSTOM_NAME",
                "text:名字"));
        samples.add(stackSample(loader, itemRegistry, "去默认组件", "minecraft:iron_sword", 3, "MAX_DAMAGE", "remove"));
        samples.add(stackSample(loader, itemRegistry, "药水", "minecraft:potion", 1, null, null));
        samples.add(stackSample(loader, itemRegistry, "潜影盒", "minecraft:shulker_box", 1, null, null));
        samples.add(stackSample(loader, itemRegistry, "改名（表内 nbt 型）", "minecraft:iron_sword", 1,
                "CUSTOM_NAME", "text:名"));
        samples.add(stackSample(loader, itemRegistry, "物品模型（utf 型）", "minecraft:stone", 1, "ITEM_MODEL",
                "id:minecraft:test_model"));
        samples.add(stackSample(loader, itemRegistry, "滑翔翼（零宽型）", "minecraft:elytra", 1, "GLIDER", "unit"));
        samples.add(stackSample(loader, itemRegistry, "稀有度（枚举 varint）", "minecraft:stone", 1, "RARITY",
                "enum:net.minecraft.world.item.Rarity:EPIC"));
        samples.add(stackSample(loader, itemRegistry, "修理花费（varint）", "minecraft:iron_sword", 5, "REPAIR_COST",
                "int:9"));
        samples.add(stackSample(loader, itemRegistry, "最大堆叠（varint）", "minecraft:dirt", 1, "MAX_STACK_SIZE",
                "int:16"));
        // 下面几例专挑「哈希形状」表的每一类都走到：unit / bool 真假两支 / map 套 int / nbt 复合 / MSC 该拦下的
        samples.add(stackSample(loader, itemRegistry, "不可破坏（unit 型）", "minecraft:iron_sword", 1, "UNBREAKABLE",
                "unit"));
        samples.add(stackSample(loader, itemRegistry, "滑翔翼贴到石头（unit 型有补丁）", "minecraft:stone", 1, "GLIDER",
                "unit"));
        samples.add(stackSample(loader, itemRegistry, "附魔光效（bool 真）", "minecraft:stone", 1,
                "ENCHANTMENT_GLINT_OVERRIDE", "bool:true"));
        samples.add(stackSample(loader, itemRegistry, "附魔光效（bool 假）", "minecraft:diamond_sword", 1,
                "ENCHANTMENT_GLINT_OVERRIDE", "bool:false"));
        samples.add(stackSample(loader, itemRegistry, "可附魔（线上 varint，序列化 map）", "minecraft:iron_sword", 1,
                "ENCHANTABLE", "rec:net.minecraft.world.item.enchantment.Enchantable:int:9"));
        samples.add(stackSample(loader, itemRegistry, "物品名（nbt 复合）", "minecraft:stone", 1, "ITEM_NAME",
                "text:另一个名字"));
        // 石头默认就是 entity.item.break，设成同值等于没改（补丁里没有 #78）——换一个才测得到拦下这条路
        samples.add(stackSample(loader, itemRegistry, "破坏音效（MSC 只有号没有名）", "minecraft:stone", 1,
                "BREAK_SOUND", "holder:SOUND_EVENT:minecraft:entity.arrow.shoot"));
        // 多项补丁：改动表里各项的**先后**只有这种样本才量得出来（MSC 照线上序写，服务端照补丁序写）
        samples.add(stackSample(loader, itemRegistry, "两项（小号在前）", "minecraft:iron_sword", 1,
                "DAMAGE", "int:5", "REPAIR_COST", "int:9"));
        samples.add(stackSample(loader, itemRegistry, "两项（大号在前）", "minecraft:iron_sword", 1,
                "REPAIR_COST", "int:9", "DAMAGE", "int:5"));
        samples.add(stackSample(loader, itemRegistry, "加两项去一项", "minecraft:iron_sword", 2,
                "MAX_DAMAGE", "remove", "DAMAGE", "int:7", "UNBREAKABLE", "unit"));
        // 加/去各自的**书写序**都要钉死：这两例故意把大号写在前头，看服务端出包时排不排序
        samples.add(stackSample(loader, itemRegistry, "三项乱序", "minecraft:iron_sword", 1,
                "REPAIR_COST", "int:4", "MAX_STACK_SIZE", "int:32", "DAMAGE", "int:2"));
        samples.add(stackSample(loader, itemRegistry, "去两项（大号在前）", "minecraft:iron_sword", 1,
                "MAX_DAMAGE", "remove", "MAX_STACK_SIZE", "remove"));
        return samples;
    }

    /** 用 MSC 生产代码那套读法读一遍服务端写的字节，报「读尽 / 停在哪一项 / 剩几字节」。 */
    private static String mscReadsItemStack(byte[] bytes) {
        try {
            PacketBuffer buffer = PacketBuffer.wrap(bytes);
            PlayWire.WireItem item = PlayWire.readItemStack(buffer);
            return (item.isEmpty() ? "空栈" : item.id() + " x" + item.count())
                    + " 加项=" + item.added() + " 去项=" + item.removed()
                    + " 停在=" + (item.stoppedAtComponent() == PlayWire.STOPPED_CLEAN ? "干净收尾"
                    : item.stoppedAtComponent() == PlayWire.STOPPED_TRUNCATED ? "帧已到尽头"
                            : "组件 #" + item.stoppedAtComponent())
                    + " MSC 剩字节=" + buffer.readableBytes();
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return "MSC 读崩了 = " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
    }

    /** 服务端写一个 ItemStack，然后把字节逐个字段读回来（字段宽度全用服务端自己的读法量）。 */
    private static void shapeOfStack(ClassLoader loader, Object nmsServer, String codecName, Object codec,
                                     Object stack, String label) {
        if (stack == null) {
            OUT.println(SHAPE + "   " + codecName + " " + label + " → 样本没造出来，跳过");
            return;
        }
        try {
            byte[] bytes = encodeWithServer(loader, nmsServer, codec, stack);
            OUT.println(SHAPE + "   " + codecName + " " + label + " → " + bytes.length + " 字节 hex=" + hex(bytes, 96));
            OUT.println(SHAPE + "     拆解 " + walkItemStack(loader, nmsServer, bytes));
            OUT.println(SHAPE + "     MSC 读 " + mscReadsItemStack(bytes));
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   " + codecName + " " + label + " → 未写成 = " + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage());
        }
    }

    /**
     * 按 {@code ItemStack$2}（OPTIONAL_STREAM_CODEC）的字节码走一遍：
     * varint(count)；count<=0 直接是空栈；否则 varint(item 注册表号) + 组件补丁
     * （{@code DataComponentPatch$3}：varint(toAdd) + varint(toRemove) + toAdd 个 varint(类型号)+值 + toRemove 个 varint(类型号)）。
     * 每个组件值的宽度用**该类型自己的 streamCodec** 现读现量，量出来的才是这条版本线的事实。
     */
    private static String walkItemStack(ClassLoader loader, Object nmsServer, byte[] bytes) throws Exception {
        Class<?> friendly = Class.forName("net.minecraft.network.FriendlyByteBuf", false, loader);
        Class<?> byteBufClass = Class.forName("io.netty.buffer.ByteBuf", false, loader);
        Object buffer = friendlyBuffer(loader, bytes, nmsServer);
        java.util.function.Supplier<Integer> at = () -> {
            try {
                return (int) byteBufClass.getMethod("readerIndex").invoke(buffer);
            } catch (ReflectiveOperationException unavailable) {
                return -1;
            }
        };
        StringBuilder text = new StringBuilder();
        int count = (int) friendly.getMethod("readVarInt").invoke(buffer);
        text.append("count=").append(count);
        if (count <= 0) {
            text.append(" 余 ").append(remaining(byteBufClass, buffer)).append(" 字节（count<=0 就是空栈，不再读 id）");
            return text.toString();
        }
        int itemId = (int) friendly.getMethod("readVarInt").invoke(buffer);
        text.append(" itemId=").append(itemId).append('(').append(registryName(loader,
                builtInRegistry(loader, "ITEM"), itemId)).append(')');
        int toAdd = (int) friendly.getMethod("readVarInt").invoke(buffer);
        int toRemove = (int) friendly.getMethod("readVarInt").invoke(buffer);
        text.append(" toAdd=").append(toAdd).append(" toRemove=").append(toRemove);
        Object components = builtInRegistry(loader, "DATA_COMPONENT_TYPE");
        Class<?> typeClass = Class.forName("net.minecraft.core.component.DataComponentType", false, loader);
        Method typeStreamCodec = typeClass.getMethod("streamCodec");
        Class<?> streamCodec = streamCodec(loader);
        for (int index = 0; index < toAdd; index++) {
            int typeId = (int) friendly.getMethod("readVarInt").invoke(buffer);
            Object type = registryById(loader, components, typeId);
            if (type == null) {
                text.append(" | 加#").append(typeId).append("(注册表里没有，剩下不猜)");
                break;
            }
            int before = at.get();
            Object value = streamCodec.getMethod("decode", Object.class)
                    .invoke(typeStreamCodec.invoke(type), buffer);
            int after = at.get();
            text.append(" | 加#").append(typeId).append('(').append(registryName(loader, components, typeId))
                    .append(") 宽=").append(after - before).append(" 值=").append(abbreviate(String.valueOf(value), 60));
        }
        for (int index = 0; index < toRemove; index++) {
            int typeId = (int) friendly.getMethod("readVarInt").invoke(buffer);
            text.append(" | 去#").append(typeId).append('(').append(registryName(loader, components, typeId)).append(')');
        }
        text.append(" 余 ").append(remaining(byteBufClass, buffer)).append(" 字节");
        return text.toString();
    }

    private static int remaining(Class<?> byteBufClass, Object buffer) throws Exception {
        return (int) byteBufClass.getMethod("readableBytes").invoke(buffer);
    }

    private static String abbreviate(String value, int max) {
        String flat = value.replace('\n', ' ');
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    /** 枚举与 enum-like 的线上序号：挥手的 MAIN_HAND 是 0 还是别的，只有字节说话。 */
    private static void shapeOfEnums(ClassLoader loader, Object nmsServer) throws Exception {
        for (String className : List.of("net.minecraft.world.InteractionHand",
                "net.minecraft.world.entity.EquipmentSlot",
                "net.minecraft.world.inventory.ClickType",
                "net.minecraft.network.protocol.game.ServerboundPlayerActionPacket$Action",
                "net.minecraft.network.protocol.game.ServerboundInteractPacket$ActionType",
                "net.minecraft.core.Direction")) {
            try {
                Class<?> type = Class.forName(className, false, loader);
                Object[] constants = type.getEnumConstants();
                if (constants == null) {
                    OUT.println(SHAPE + "   " + className + " 不是枚举（没有 enumConstants）");
                    continue;
                }
                StringBuilder text = new StringBuilder();
                for (Object constant : constants) {
                    text.append(constant).append('=').append(hex(writeWith(loader, nmsServer, "writeEnum",
                            constant), 4)).append(' ');
                }
                OUT.println(SHAPE + "   " + type.getSimpleName() + " 共 " + constants.length
                        + " 项声明序，writeEnum 字节 = " + text);
            } catch (Throwable unavailable) {
                Throwable cause = unavailable.getCause() == null ? unavailable : unavailable.getCause();
                OUT.println(SHAPE + "   " + className + " 未量到 = " + cause.getClass().getSimpleName() + ": "
                        + cause.getMessage());
            }
        }
        // EquipmentSlot 自带 STREAM_CODEC，未必等于 ordinal 表 —— 单独量一份
        try {
            Class<?> slotClass = Class.forName("net.minecraft.world.entity.EquipmentSlot", false, loader);
            Object codec = slotClass.getField("STREAM_CODEC").get(null);
            StringBuilder text = new StringBuilder();
            for (Object slot : slotClass.getEnumConstants()) {
                text.append(slot).append('=').append(hex(encodeWithServer(loader, nmsServer, codec, slot), 4)).append(' ');
            }
            OUT.println(SHAPE + "   EquipmentSlot.STREAM_CODEC 字节 = " + text);
        } catch (Throwable unavailable) {
            OUT.println(SHAPE + "   EquipmentSlot.STREAM_CODEC 未量到 = " + unavailable.getMessage());
        }
        // 组件类型号 → 名字（MSC 的宽度表要按号索引，名字只为人看）
        try {
            Object registry = builtInRegistry(loader, "DATA_COMPONENT_TYPE");
            StringBuilder text = new StringBuilder();
            for (int id = 0; id < registrySize(loader, registry); id++) {
                Object type = registryById(loader, registry, id);
                if (type == null) {
                    continue;
                }
                if (!text.isEmpty()) {
                    text.append(' ');
                }
                text.append('#').append(id).append('=')
                        .append(Class.forName("net.minecraft.core.Registry", false, loader)
                                .getMethod("getKey", Object.class).invoke(registry, type));
            }
            OUT.println(SHAPE + "   DATA_COMPONENT_TYPE 号表 = " + text);
        } catch (Throwable unavailable) {
            OUT.println(SHAPE + "   DATA_COMPONENT_TYPE 号表未取到 = " + unavailable.getMessage());
        }
    }

    /** open_screen / set_content / set_slot / set_equipment / container_close / set_data。 */
    private static void clientboundContainerShapes(ClassLoader loader, Object nmsServer, Object itemRegistry) {
        String game = "net.minecraft.network.protocol.game.";
        try {
            Object stone = stackSample(loader, itemRegistry, "石头", "minecraft:stone", 1, null, null)[1];
            Object sword = stackSample(loader, itemRegistry, "铁剑", "minecraft:iron_sword", 1, null, null)[1];
            Object air = stackSample(loader, itemRegistry, "空气", "minecraft:air", 0, null, null)[1];
            Class<?> componentClass = Class.forName("net.minecraft.network.chat.Component", false, loader);
            Object title = componentClass.getMethod("literal", String.class).invoke(null, "箱子");

            Class<?> menuTypeClass = Class.forName("net.minecraft.world.inventory.MenuType", false, loader);
            Object chestMenu = menuTypeClass.getField("GENERIC_9x3").get(null);
            encodeClientbound(loader, nmsServer, game + "ClientboundOpenScreenPacket",
                    new Class<?>[] {int.class, menuTypeClass, componentClass}, new Object[] {17, chestMenu, title},
                    "open_screen containerId=17 menu=GENERIC_9X3 title=箱子");

            encodeClientbound(loader, nmsServer, game + "ClientboundContainerSetSlotPacket",
                    new Class<?>[] {int.class, int.class, int.class,
                            Class.forName("net.minecraft.world.item.ItemStack", false, loader)},
                    new Object[] {0, 5, 13, sword}, "set_slot 0/状态 5/槽 13/铁剑");
            encodeClientbound(loader, nmsServer, game + "ClientboundContainerSetSlotPacket",
                    new Class<?>[] {int.class, int.class, int.class,
                            Class.forName("net.minecraft.world.item.ItemStack", false, loader)},
                    new Object[] {0, 5, -1, sword}, "set_slot 0/状态 5/槽 -1（掉落槽）/铁剑");
            encodeClientbound(loader, nmsServer, game + "ClientboundContainerSetSlotPacket",
                    new Class<?>[] {int.class, int.class, int.class,
                            Class.forName("net.minecraft.world.item.ItemStack", false, loader)},
                    new Object[] {0, 5, 8, air}, "set_slot 0/状态 5/槽 8/空栈");

            Class<?> listClass = List.class;
            Object stacks = List.of(stone, sword, air);
            encodeClientbound(loader, nmsServer, game + "ClientboundContainerSetContentPacket",
                    new Class<?>[] {int.class, int.class, listClass,
                            Class.forName("net.minecraft.world.item.ItemStack", false, loader)},
                    new Object[] {0, 9, stacks, sword}, "set_content 0/状态 9/[石头,铁剑,空]/光标铁剑");

            Class<?> slotClass = Class.forName("net.minecraft.world.entity.EquipmentSlot", false, loader);
            Class<?> pairClass = Class.forName("com.mojang.datafixers.util.Pair", false, loader);
            Method of = pairClass.getMethod("of", Object.class, Object.class);
            Object pairs = List.of(of.invoke(null, slotClass.getField("MAINHAND").get(null), sword),
                    of.invoke(null, slotClass.getField("CHEST").get(null), stone));
            encodeClientbound(loader, nmsServer, game + "ClientboundSetEquipmentPacket",
                    new Class<?>[] {int.class, listClass}, new Object[] {34, pairs}, "set_equipment 实体 34/主手剑+胸石头");
            encodeClientbound(loader, nmsServer, game + "ClientboundSetEquipmentPacket",
                    new Class<?>[] {int.class, listClass, boolean.class}, new Object[] {34, pairs, true},
                    "set_equipment 带第三参 true");

            encodeClientbound(loader, nmsServer, game + "ClientboundContainerClosePacket",
                    new Class<?>[] {int.class}, new Object[] {17}, "container_close 17");
            encodeClientbound(loader, nmsServer, game + "ClientboundContainerSetDataPacket",
                    new Class<?>[] {int.class, int.class, int.class}, new Object[] {17, 0, 42},
                    "container_set_data 17/0/42");
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   下行容器样本未跑通 = " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    /** swing / player_action / use_item / use_item_on / interact / set_carried / container_*。 */
    private static void serverboundInteractionShapes(ClassLoader loader, Object nmsServer, Object itemRegistry) {
        String game = "net.minecraft.network.protocol.game.";
        try {
            Class<?> handClass = Class.forName("net.minecraft.world.InteractionHand", false, loader);
            Object mainHand = handClass.getField("MAIN_HAND").get(null);
            Object offHand = handClass.getField("OFF_HAND").get(null);
            encodeServerbound(loader, nmsServer, game + "ServerboundSwingPacket",
                    new Class<?>[] {handClass}, new Object[] {mainHand}, "swing 主手");
            encodeServerbound(loader, nmsServer, game + "ServerboundSetCarriedItemPacket",
                    new Class<?>[] {int.class}, new Object[] {3}, "set_carried_item 3");
            encodeServerbound(loader, nmsServer, game + "ServerboundSetCarriedItemPacket",
                    new Class<?>[] {int.class}, new Object[] {9}, "set_carried_item 9（越界值只为看字段宽度）");
            encodeServerbound(loader, nmsServer, game + "ServerboundContainerClosePacket",
                    new Class<?>[] {int.class}, new Object[] {17}, "container_close 17");
            encodeServerbound(loader, nmsServer, game + "ServerboundContainerButtonClickPacket",
                    new Class<?>[] {int.class, int.class}, new Object[] {17, 1}, "container_button_click 17/1");

            Class<?> posClass = Class.forName("net.minecraft.core.BlockPos", false, loader);
            Object pos = posClass.getConstructor(int.class, int.class, int.class).newInstance(-7, 64, 12);
            Class<?> actionClass = Class.forName(
                    "net.minecraft.network.protocol.game.ServerboundPlayerActionPacket$Action", false, loader);
            Object start = enumNamed(loader, actionClass, "START_DESTROY_BLOCK");
            Object stop = enumNamed(loader, actionClass, "STOP_DESTROY_BLOCK");
            Object abort = enumNamed(loader, actionClass, "ABORT_DESTROY_BLOCK");
            Object swap = enumNamed(loader, actionClass, "SWAP_ITEM_WITH_OFFHAND");
            Class<?> directionClass = Class.forName("net.minecraft.core.Direction", false, loader);
            Object up = directionClass.getField("UP").get(null);
            encodeServerbound(loader, nmsServer, game + "ServerboundPlayerActionPacket",
                    new Class<?>[] {actionClass, posClass, directionClass, int.class},
                    new Object[] {start, pos, up, 7}, "player_action START/-7,64,12/UP/序列 7");
            encodeServerbound(loader, nmsServer, game + "ServerboundPlayerActionPacket",
                    new Class<?>[] {actionClass, posClass, directionClass, int.class},
                    new Object[] {stop, pos, up, 8}, "player_action STOP");
            encodeServerbound(loader, nmsServer, game + "ServerboundPlayerActionPacket",
                    new Class<?>[] {actionClass, posClass, directionClass, int.class},
                    new Object[] {abort, pos, up, 0}, "player_action ABORT");
            encodeServerbound(loader, nmsServer, game + "ServerboundPlayerActionPacket",
                    new Class<?>[] {actionClass, posClass, directionClass, int.class},
                    new Object[] {swap, pos, up, 0}, "player_action SWAP_ITEM_WITH_OFFHAND");

            encodeServerbound(loader, nmsServer, game + "ServerboundUseItemPacket",
                    new Class<?>[] {handClass, int.class, float.class, float.class},
                    new Object[] {mainHand, 11, 1.5F, -0.25F}, "use_item 主手/序列 11/yRot1.5/xRot-0.25");
            encodeServerbound(loader, nmsServer, game + "ServerboundUseItemPacket",
                    new Class<?>[] {handClass, int.class, float.class, float.class},
                    new Object[] {offHand, 0, 0.0F, 0.0F}, "use_item 副手/0/0/0");

            Class<?> hitClass = Class.forName("net.minecraft.world.phys.BlockHitResult", false, loader);
            Object hit = newBlockHit(loader, hitClass, posClass, pos, up, 0.5, 0.25, -0.5);
            encodeServerbound(loader, nmsServer, game + "ServerboundUseItemOnPacket",
                    new Class<?>[] {handClass, hitClass, int.class},
                    new Object[] {mainHand, hit, 12}, "use_item_on 主手/命中(-7,64,12) UP 内点(0.5,0.25,-0.5)/序列 12");

            Class<?> interactClass = Class.forName(game + "ServerboundInteractPacket", false, loader);
            java.lang.reflect.Field attackField = interactClass.getDeclaredField("ATTACK_ACTION");
            attackField.setAccessible(true);
            Object attackAction = attackField.get(null);
            Constructor<?> hidden = interactClass.getDeclaredConstructor(int.class, boolean.class,
                    Class.forName(game + "ServerboundInteractPacket$Action", false, loader));
            hidden.setAccessible(true);
            encodeBytes(loader, "interact 攻击实体 61", hidden.newInstance(61, false, attackAction),
                    nmsServer, interactClass.getField("STREAM_CODEC").get(null));
            Object interaction = declaredNew(loader, game + "ServerboundInteractPacket$InteractionAction", mainHand);
            encodeBytes(loader, "interact 右点实体 61 主手", hidden.newInstance(61, true, interaction),
                    nmsServer, interactClass.getField("STREAM_CODEC").get(null));
            Object atPoint = Class.forName("net.minecraft.world.phys.Vec3", false, loader)
                    .getConstructor(double.class, double.class, double.class).newInstance(0.5, 0.25, -0.5);
            Object atLocation = atLocationAction(loader, atPoint, mainHand);
            encodeBytes(loader, "interact 定点右点实体 61 主手", hidden.newInstance(61, false, atLocation),
                    nmsServer, interactClass.getField("STREAM_CODEC").get(null));
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   上行交互样本未跑通 = " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    /** 按参数个数与可赋值关系挑构造器，私有/包内的也能调（这些 Action 类不公开构造）。 */
    private static Object declaredNew(ClassLoader loader, String className, Object... args) throws Exception {
        Class<?> type = Class.forName(className, false, loader);
        for (Constructor<?> candidate : type.getDeclaredConstructors()) {
            Class<?>[] types = candidate.getParameterTypes();
            if (types.length != args.length) {
                continue;
            }
            boolean fits = true;
            for (int index = 0; index < types.length && fits; index++) {
                fits = args[index] == null ? !types[index].isPrimitive()
                        : types[index].isAssignableFrom(args[index].getClass());
            }
            if (fits) {
                candidate.setAccessible(true);
                return candidate.newInstance(args);
            }
        }
        StringBuilder shapes = new StringBuilder();
        for (Constructor<?> candidate : type.getDeclaredConstructors()) {
            if (!shapes.isEmpty()) {
                shapes.append(" | ");
            }
            shapes.append(candidate.getParameterCount()).append('(');
            Class<?>[] types = candidate.getParameterTypes();
            for (int index = 0; index < types.length; index++) {
                shapes.append(index == 0 ? "" : ", ").append(types[index].getSimpleName());
            }
            shapes.append(')');
        }
        throw new NoSuchMethodException(className + " 没有能装下这 " + args.length + " 个参数的构造器，"
                + "它有的 = " + shapes);
    }

    /**
     * {@code ServerboundInteractPacket$InteractionAtLocationAction}：右点实体的「打在哪一点」那档。
     * 构造器量到的是 {@code (InteractionHand, Vec3)}（手在前，不是想象中那个「点在前」），另一个单参的是读包用的。
     */
    private static Object atLocationAction(ClassLoader loader, Object point, Object hand) throws Exception {
        return declaredNew(loader,
                "net.minecraft.network.protocol.game.ServerboundInteractPacket$InteractionAtLocationAction",
                hand, point);
    }

    /** 按名字取枚举项：{@code Enum.valueOf} 的泛型在反射场景里绕不过去，直接扫常量表。 */
    private static Object enumNamed(ClassLoader loader, Class<?> type, String name) {
        for (Object constant : type.getEnumConstants()) {
            if (constant.toString().equals(name)) {
                return constant;
            }
        }
        throw new IllegalArgumentException(type.getSimpleName() + " 里没有 " + name + " 这一项");
    }

    /** BlockHitResult(Vec3 命中点, Direction, BlockPos, isInside, isWorldBorderHit) —— 参数序按 jar 的构造签名。 */
    private static Object newBlockHit(ClassLoader loader, Class<?> hitClass, Class<?> posClass, Object pos,
                                      Object direction, double x, double y, double z) throws Exception {
        Class<?> vec3 = Class.forName("net.minecraft.world.phys.Vec3", false, loader);
        Object location = vec3.getConstructor(double.class, double.class, double.class).newInstance(x, y, z);
        for (Constructor<?> candidate : hitClass.getConstructors()) {
            Class<?>[] types = candidate.getParameterTypes();
            if (types.length == 5 && types[0] == vec3 && types[2] == posClass) {
                return candidate.newInstance(location, direction, pos, false, false);
            }
        }
        throw new NoSuchMethodException("BlockHitResult 没有 (Vec3, Direction, BlockPos, bool, bool) 这档构造");
    }

    /** 服务端造一个下行包、用它自己的 codec 写出来、把字节摊开给人看。造不出来照实说。 */
    private static void encodeClientbound(ClassLoader loader, Object nmsServer, String className,
                                          Class<?>[] types, Object[] args, String note) {
        try {
            Class<?> packetClass = Class.forName(className, false, loader);
            Object packet = packetClass.getConstructor(types).newInstance(args);
            encodeBytes(loader, note, packet, nmsServer, packetClass.getField("STREAM_CODEC").get(null));
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   " + note + " → 包没造出来 = " + cause.getClass().getSimpleName() + ": "
                    + cause.getMessage());
        }
    }

    private static void encodeServerbound(ClassLoader loader, Object nmsServer, String className, Class<?>[] types,
                                          Object[] args, String note) {
        encodeClientbound(loader, nmsServer, className, types, args, note);
    }

    /** 服务端把包写成字节 → 原始 hex + 头几个字段的读法（varint/byte 交替，先看形状不猜语义）。 */
    private static void encodeBytes(ClassLoader loader, String note, Object packet, Object nmsServer, Object codec) {
        try {
            byte[] bytes = encodeWithServer(loader, nmsServer, codec, packet);
            OUT.println(SHAPE + "   " + note + " → " + bytes.length + " 字节 hex=" + hex(bytes, 96)
                    + " 字段拆=" + walkFields(loader, nmsServer, bytes));
            mscReadsClientboundFrame(packet.getClass().getSimpleName(), bytes);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "   " + note + " → 未写成 = " + cause.getClass().getSimpleName() + ": "
                    + cause.getMessage());
        }
    }

    /**
     * 服务端刚写出来的字节交回 MSC 自己的读法跑一遍：容器/装备这五类的字段顺序只有「两边读出同一组数」
     * 才算证住。读法炸了就照实说炸在哪，不静默跳过。
     */
    private static void mscReadsClientboundFrame(String simpleName, byte[] bytes) {
        try {
            PacketBuffer body = PacketBuffer.wrap(bytes);
            switch (simpleName) {
                case "ClientboundOpenScreenPacket" -> {
                    PlayWire.OpenScreen open = PlayWire.readOpenScreen(body);
                    OUT.println(SHAPE + "     MSC 读 open_screen 容器=" + open.containerId()
                            + " 菜单号=" + open.menuTypeId() + "（" + dev.msc.menu.MenuTypes.describe(open.menuTypeId())
                            + "）标题=" + open.title() + " MSC 剩字节=" + body.readableBytes());
                }
                case "ClientboundContainerSetSlotPacket" -> {
                    PlayWire.SetSlot slot = PlayWire.readContainerSetSlot(body);
                    OUT.println(SHAPE + "     MSC 读 set_slot 容器=" + slot.containerId() + " 状态=" + slot.stateId()
                            + " 槽=" + slot.slot() + " 栈=" + dev.msc.menu.OpenMenu.summary(slot.item())
                            + " MSC 剩字节=" + body.readableBytes());
                }
                case "ClientboundContainerSetContentPacket" -> {
                    PlayWire.SetContent content = PlayWire.readContainerSetContent(body);
                    StringBuilder slots = new StringBuilder();
                    for (PlayWire.WireItem item : content.slots()) {
                        slots.append(dev.msc.menu.OpenMenu.summary(item)).append(' ');
                    }
                    OUT.println(SHAPE + "     MSC 读 set_content 容器=" + content.containerId()
                            + " 状态=" + content.stateId() + " 槽数=" + content.slots().size() + " ["
                            + slots.toString().strip() + "] 光标="
                            + dev.msc.menu.OpenMenu.summary(content.cursor()) + " MSC 剩字节=" + body.readableBytes());
                }
                case "ClientboundSetEquipmentPacket" -> {
                    PlayWire.SetEquipment equipment = PlayWire.readSetEquipment(body);
                    StringBuilder text = new StringBuilder();
                    for (PlayWire.Equipment slot : equipment.slots()) {
                        text.append("槽").append(slot.slotCode()).append('=')
                                .append(dev.msc.menu.OpenMenu.summary(slot.item())).append(' ');
                    }
                    OUT.println(SHAPE + "     MSC 读 set_equipment 实体=" + equipment.entityId() + " 项数="
                            + equipment.slots().size() + " " + text.toString().strip()
                            + " MSC 剩字节=" + body.readableBytes());
                }
                case "ClientboundContainerSetDataPacket" -> {
                    PlayWire.ContainerData data = PlayWire.readContainerData(body);
                    OUT.println(SHAPE + "     MSC 读 container_data 容器=" + data.containerId()
                            + " 属性=" + data.property() + " 值=" + data.value()
                            + " MSC 剩字节=" + body.readableBytes());
                }
                default -> {
                }
            }
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            OUT.println(SHAPE + "     MSC 读 " + simpleName + " 未走通 = " + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage());
        }
    }

    /**
     * 只知道「一串 varint」的时候怎么把字节摊开：每次先按 varint 解，解出来的值单独打，
     * 剩下读不动的原样保留成 hex —— 让字节自己说话，不拿语义硬套。
     */
    private static String walkFields(ClassLoader loader, Object nmsServer, byte[] bytes) throws Exception {
        StringBuilder text = new StringBuilder();
        int offset = 0;
        while (offset < bytes.length && text.length() < 400) {
            int first = bytes[offset] & 0xFF;
            if (first == 0xFF) {
                text.append("FF ");
                offset++;
                continue;
            }
            int value = 0;
            int shift = 0;
            int cursor = offset;
            boolean varint = true;
            while (true) {
                if (cursor >= bytes.length) {
                    varint = false;
                    break;
                }
                int part = bytes[cursor] & 0xFF;
                value |= (part & 0x7F) << shift;
                cursor++;
                if ((part & 0x80) == 0) {
                    break;
                }
                shift += 7;
                if (shift > 28) {
                    varint = false;
                    break;
                }
            }
            if (varint && cursor - offset <= 3) {
                text.append(value).append('(').append(cursor - offset).append("B) ");
                offset = cursor;
            } else {
                text.append("字节 ").append(String.format("%02x", first)).append("… ");
                offset++;
            }
        }
        return text.length() == 0 ? "（空）" : text.toString().strip();
    }

    /** 服务端写一个对象到一个**可增长**的缓冲区，返回字节（wrappedBuffer 的容量钉死，写不下会炸）。 */
    private static byte[] encodeWithServer(ClassLoader loader, Object nmsServer, Object codec, Object value)
            throws Exception {
        Class<?> byteBufClass = Class.forName("io.netty.buffer.ByteBuf", false, loader);
        Object netty = Class.forName("io.netty.buffer.Unpooled", false, loader)
                .getMethod("buffer", int.class).invoke(null, 4096);
        Object buffer = Class.forName("net.minecraft.network.RegistryFriendlyByteBuf", false, loader)
                .getConstructor(byteBufClass, Class.forName("net.minecraft.core.RegistryAccess", false, loader))
                .newInstance(netty, nmsServer.getClass().getMethod("registryAccess").invoke(nmsServer));
        streamCodec(loader).getMethod("encode", Object.class, Object.class).invoke(codec, buffer, value);
        return rawBytes(netty, byteBufClass);
    }

    /** 在可增长缓冲区里调用 FriendlyByteBuf 自己的某个 write 方法，返回字节。 */
    private static byte[] writeWith(ClassLoader loader, Object nmsServer, String method, Object value)
            throws Exception {
        Class<?> byteBufClass = Class.forName("io.netty.buffer.ByteBuf", false, loader);
        Class<?> friendly = Class.forName("net.minecraft.network.FriendlyByteBuf", false, loader);
        Object netty = Class.forName("io.netty.buffer.Unpooled", false, loader)
                .getMethod("buffer", int.class).invoke(null, 4096);
        Object buffer = Class.forName("net.minecraft.network.RegistryFriendlyByteBuf", false, loader)
                .getConstructor(byteBufClass, Class.forName("net.minecraft.core.RegistryAccess", false, loader))
                .newInstance(netty, nmsServer.getClass().getMethod("registryAccess").invoke(nmsServer));
        for (Method candidate : friendly.getMethods()) {
            if (!candidate.getName().equals(method) || candidate.getParameterCount() != 1) {
                continue;
            }
            Class<?> parameter = candidate.getParameterTypes()[0];
            if (parameter.isInstance(value) || (parameter == int.class && value instanceof Integer)) {
                candidate.invoke(buffer, value);
                return rawBytes(netty, byteBufClass);
            }
        }
        throw new NoSuchMethodException("FriendlyByteBuf." + method + "(单参) 装不下 "
                + (value == null ? "null" : value.getClass().getSimpleName()));
    }

    private static Object builtInRegistry(ClassLoader loader, String fieldName) throws Exception {
        return Class.forName("net.minecraft.core.registries.BuiltInRegistries", false, loader)
                .getField(fieldName).get(null);
    }

    private static Object registryValue(ClassLoader loader, Object registry, String id) throws Exception {
        Class<?> identifier = Class.forName("net.minecraft.resources.Identifier", false, loader);
        Object key = identifier.getMethod("parse", String.class).invoke(null, id);
        // 从 Registry 接口上取方法：实现类是包内的，反射调不动
        return Class.forName("net.minecraft.core.Registry", false, loader)
                .getMethod("getValue", identifier).invoke(registry, key);
    }

    /** {@code byId}/{@code size} 在 {@code IdMap} 上（{@code Registry} 自己不声明）。 */
    private static Object registryById(ClassLoader loader, Object registry, int id) throws Exception {
        return Class.forName("net.minecraft.core.IdMap", false, loader).getMethod("byId", int.class)
                .invoke(registry, id);
    }

    private static String registryName(ClassLoader loader, Object registry, int id) {
        try {
            Object value = registryById(loader, registry, id);
            if (value == null) {
                return "无此号";
            }
            Object key = Class.forName("net.minecraft.core.Registry", false, loader).getMethod("getKey", Object.class)
                    .invoke(registry, value);
            return String.valueOf(key);
        } catch (Throwable unavailable) {
            return "名字取不到";
        }
    }

    private static int registrySize(ClassLoader loader, Object registry) throws Exception {
        return (int) Class.forName("net.minecraft.core.IdMap", false, loader).getMethod("size").invoke(registry);
    }

    /** 组件类型对象就是 {@code DataComponents} 上的那个静态字段。 */
    private static Object dataComponentType(ClassLoader loader, String name) throws Exception {
        return Class.forName("net.minecraft.core.component.DataComponents", false, loader).getField(name).get(null);
    }

    /** "int:3" / "text:你好" / "unit" / "remove" —— 组件值只有这几档，够把宽度量出来。 */
    private static Object componentValue(ClassLoader loader, String spec) throws Exception {
        if (spec == null || spec.startsWith("remove")) {
            return null;
        }
        if (spec.startsWith("int:")) {
            return Integer.parseInt(spec.substring(4));
        }
        if (spec.startsWith("bool:")) {
            return Boolean.parseBoolean(spec.substring(5));
        }
        // 组件值必须是**它自己那个类**：给 ENCHANTABLE 塞个裸 Integer，服务端编码器在 encode 阶段才炸
        // （Error encoding component minecraft:enchantable），量不到形状也证不了哈希
        if (spec.startsWith("rec:")) {
            // rec:<类全名>:int:<数> —— 单 int 分量的 record（Enchantable 这种）
            String[] parts = spec.substring(4).split(":");
            Object boxed = Integer.parseInt(parts[2]);
            return Class.forName(parts[0], false, loader).getConstructor(int.class).newInstance((Integer) boxed);
        }
        if (spec.startsWith("holder:")) {
            // holder:<注册表字段>:<id> —— BREAK_SOUND 那类要的是 Holder.Reference，不是注册表里的原值；
            // registry.get(id) 正好给的就是 Optional<Holder.Reference>
            String[] parts = spec.substring(7).split(":", 2);
            Object registry = builtInRegistry(loader, parts[0]);
            Class<?> identifier = Class.forName("net.minecraft.resources.Identifier", false, loader);
            Object key = identifier.getMethod("parse", String.class).invoke(null, parts[1]);
            Object found = Class.forName("net.minecraft.core.Registry", false, loader)
                    .getMethod("get", identifier).invoke(registry, key);
            return ((java.util.Optional<?>) found).orElse(null);
        }
        if (spec.startsWith("sound:")) {
            return registryValue(loader, builtInRegistry(loader, "SOUND_EVENT"), spec.substring(6));
        }
        if (spec.startsWith("id:")) {
            Class<?> identifier = Class.forName("net.minecraft.resources.Identifier", false, loader);
            return identifier.getMethod("parse", String.class).invoke(null, spec.substring(3));
        }
        if (spec.startsWith("enum:")) {
            int at = spec.lastIndexOf(':');
            return enumNamed(loader, Class.forName(spec.substring(5, at), false, loader), spec.substring(at + 1));
        }
        if (spec.startsWith("text:")) {
            return Class.forName("net.minecraft.network.chat.Component", false, loader)
                    .getMethod("literal", String.class).invoke(null, spec.substring(5));
        }
        if (spec.equals("unit")) {
            return Class.forName("com.mojang.serialization.Codec", false, loader) == null ? null
                    : Class.forName("net.minecraft.util.Unit", false, loader).getField("INSTANCE").get(null);
        }
        throw new IllegalArgumentException("不认识的组件值写法 " + spec);
    }

    /**
     * 每种数据组件在线上占多少字节 —— MSC 的解包器要的是**能跳过**，不是能看懂。
     *
     * 值从哪来：遍历注册表里每个物品，把它自己的默认组件当样本（同一类型在不同物品上默认值不同，
     * 正好看得出宽度会不会变）。**不能**走「把默认值 set 回栈再编整个 ItemStack」那条路：
     * 补丁只装与默认**不同**的项，设回默认等于什么都没写（2026-12-08 实测：1504 个物品编出来 toAdd 全 0，
     * 一种类型都没量到）。所以这里直接拿每型自己的 {@code DataComponentType.streamCodec()} 编一个值 ——
     * 补丁里每项就是「varint 类型号 + 这段字节」，量到这段就是 MSC 要跳过的宽度。
     *
     * 分类按 MSC 能不能自己把这段读尽：
     * <ul>
     *   <li>{@code nbt} —— 这段正好是一个网络 NBT 标签，MSC 用 {@link dev.msc.protocol.nbt.NetworkNbt} 就能读尽；</li>
     *   <li>{@code varint} —— 整段就是一个 varint；</li>
     *   <li>{@code fixed} —— 所有样本同宽且不是上面两种（宽度进表，值不猜）；</li>
     *   <li>{@code empty} —— 零宽（unit 那种「有就是意思」的组件）；</li>
     *   <li>{@code opaque} —— 宽度随值变又不是一个 NBT：MSC 走到这里必须停下并报出来；</li>
     *   <li>{@code unencodable} / {@code no_codec} / {@code unsampled} —— 这一型没量到，同样是要报的状态。</li>
     * </ul>
     * 表写到 {@code -Dmsc.probe.components}（默认 build-out/registry/data_component_wire.json）。
     */
    private static void componentWidthCensus(ClassLoader loader, Object nmsServer, Object itemRegistry)
            throws Exception {
        Class<?> itemStackClass = Class.forName("net.minecraft.world.item.ItemStack", false, loader);
        Class<?> typeClass = Class.forName("net.minecraft.core.component.DataComponentType", false, loader);
        Class<?> registryInterface = Class.forName("net.minecraft.core.Registry", false, loader);
        Method getKey = registryInterface.getMethod("getKey", Object.class);
        Method typeStreamCodec = typeClass.getMethod("streamCodec");
        Method decode = streamCodec(loader).getMethod("decode", Object.class);
        Method getId = Class.forName("net.minecraft.core.IdMap", false, loader).getMethod("getId", Object.class);
        Method readableBytes = Class.forName("net.minecraft.network.FriendlyByteBuf", false, loader)
                .getMethod("readableBytes");
        Object components = builtInRegistry(loader, "DATA_COMPONENT_TYPE");
        int componentTotal = registrySize(loader, components);

        // 每种类型攒几个**互不相同**的默认值当样本；同一个类型在不同物品上默认值不同，正好量到宽度会变不会
        Map<Integer, List<Object>> valueSamples = new java.util.TreeMap<>();
        Map<Integer, String> names = new java.util.LinkedHashMap<>();
        Map<Integer, String> valueClasses = new java.util.LinkedHashMap<>();
        int items = 0;
        for (Object item : (Iterable<?>) itemRegistry) {
            Object stack;
            try {
                stack = itemStackClass.getConstructor(
                        Class.forName("net.minecraft.world.level.ItemLike", false, loader), int.class)
                        .newInstance(item, 1);
            } catch (Throwable unavailable) {
                continue;
            }
            if (Boolean.TRUE.equals(itemStackClass.getMethod("isEmpty").invoke(stack))) {
                continue;
            }
            items++;
            Object componentMap = itemStackClass.getMethod("getComponents").invoke(stack);
            Object keys = componentMap.getClass().getMethod("keySet").invoke(componentMap);
            for (Object key : (Iterable<?>) keys) {
                Object value = componentMap.getClass().getMethod("get", typeClass).invoke(componentMap, key);
                if (value == null) {
                    continue;
                }
                int typeId = (int) getId.invoke(components, key);
                names.putIfAbsent(typeId, String.valueOf(getKey.invoke(components, key)));
                valueClasses.putIfAbsent(typeId, value.getClass().getName());
                List<Object> bucket = valueSamples.computeIfAbsent(typeId, unused -> new java.util.ArrayList<>());
                if (bucket.size() < MAX_COMPONENT_SAMPLES && !containsEqual(bucket, value)) {
                    bucket.add(value);
                }
            }
        }
        OUT.println(SHAPE + "   遍历到非空物品 " + items + " 个，见到 " + names.size() + " 种组件类型"
                + "（注册表共 " + componentTotal + " 项）");

        Map<Integer, String> kinds = new java.util.TreeMap<>();
        Map<Integer, List<Integer>> widths = new java.util.TreeMap<>();
        Map<Integer, String> heads = new java.util.LinkedHashMap<>();
        Map<Integer, Boolean> roundTrips = new java.util.LinkedHashMap<>();
        Map<Integer, String> errors = new java.util.LinkedHashMap<>();
        for (Map.Entry<Integer, List<Object>> entry : valueSamples.entrySet()) {
            int typeId = entry.getKey();
            List<Integer> seen = new java.util.ArrayList<>();
            Object type = registryById(loader, components, typeId);
            if (type == null) {
                errors.put(typeId, "号 " + typeId + " 不在注册表里");
                kinds.put(typeId, "unmapped");
                continue;
            }
            Object codec;
            try {
                codec = typeStreamCodec.invoke(type);
            } catch (Throwable unavailable) {
                errors.put(typeId, causeName(unavailable));
                kinds.put(typeId, "no_codec");
                continue;
            }
            if (codec == null) {
                errors.put(typeId, "streamCodec() 返回 null");
                kinds.put(typeId, "no_codec");
                continue;
            }
            for (Object value : entry.getValue()) {
                byte[] bytes;
                try {
                    bytes = encodeWithServer(loader, nmsServer, codec, value);
                } catch (Throwable unavailable) {
                    errors.put(typeId, causeName(unavailable));
                    break;
                }
                seen.add(bytes.length);
                heads.putIfAbsent(typeId, hex(bytes, 16));
                boolean roundTrip;
                try {
                    Object buffer = friendlyBuffer(loader, bytes, nmsServer);
                    Object back = decode.invoke(codec, buffer);
                    roundTrip = back != null && (int) readableBytes.invoke(buffer) == 0;
                } catch (Throwable unavailable) {
                    roundTrip = false;
                    errors.put(typeId, "编得出来解不回来 = " + causeName(unavailable));
                }
                roundTrips.merge(typeId, roundTrip, (a, b) -> a && b);
            }
            if (seen.isEmpty()) {
                kinds.put(typeId, "unencodable");
                continue;
            }
            widths.put(typeId, seen);
            boolean sameWidth = new java.util.HashSet<>(seen).size() == 1;
            boolean everyNbt = true;
            boolean everyVarint = true;
            boolean everyUtf = true;
            for (byte[] probe : encodingsOf(loader, nmsServer, codec, entry.getValue(), seen.size())) {
                everyNbt &= fitsAsNbt(loader, probe);
                everyVarint &= isSingleVarint(probe);
                everyUtf &= isLengthPrefixed(probe);
            }
            if (seen.get(0) == 0 && sameWidth) {
                kinds.put(typeId, "empty");
            } else if (everyNbt) {
                kinds.put(typeId, "nbt");
            } else if (everyVarint) {
                kinds.put(typeId, "varint");
            } else if (everyUtf) {
                kinds.put(typeId, "utf");
            } else if (sameWidth) {
                kinds.put(typeId, "fixed");
            } else {
                kinds.put(typeId, "opaque");
            }
        }
        for (int typeId = 0; typeId < componentTotal; typeId++) {
            if (!kinds.containsKey(typeId)) {
                kinds.put(typeId, "unsampled");
                names.putIfAbsent(typeId, registryName(loader, components, typeId));
                errors.putIfAbsent(typeId, "没有任何物品把这项当默认组件，样本取不到");
            }
        }

        Map<String, Integer> tally = new java.util.TreeMap<>();
        kinds.values().forEach(kind -> tally.merge(kind, 1, Integer::sum));
        OUT.println(SHAPE + "   分类 = " + tally);
        for (Map.Entry<Integer, String> entry : kinds.entrySet()) {
            String kind = entry.getValue();
            if (kind.equals("nbt") || kind.equals("varint") || kind.equals("empty")) {
                continue;
            }
            OUT.println(SHAPE + "   #" + entry.getKey() + ' ' + names.get(entry.getKey()) + " → " + kind
                    + " 宽=" + (widths.containsKey(entry.getKey()) ? widthSample(widths.get(entry.getKey())) : "未量")
                    + " 头=" + heads.getOrDefault(entry.getKey(), "（无字节）")
                    + " 值类=" + valueClasses.getOrDefault(entry.getKey(), "?")
                    + (errors.containsKey(entry.getKey()) ? " 因=" + errors.get(entry.getKey()) : ""));
        }

        StringBuilder json = new StringBuilder();
        json.append("{\n  \"protocol\": ").append(MinecraftVersions.DEFAULT.protocol())
                .append(",\n  \"version\": \"").append(MinecraftVersions.DEFAULT.id()).append('"')
                .append(",\n  \"registry_size\": ").append(componentTotal)
                .append(",\n  \"entries\": [\n");
        List<Integer> ids = new java.util.ArrayList<>(kinds.keySet());
        boolean first = true;
        for (int typeId : ids) {
            if (!first) {
                json.append(",\n");
            }
            first = false;
            json.append("    {\"id\": ").append(typeId)
                    .append(", \"name\": \"").append(names.getOrDefault(typeId, "?"))
                    .append("\", \"kind\": \"").append(kinds.get(typeId))
                    .append("\", \"samples\": ").append(widths.containsKey(typeId) ? widths.get(typeId).size() : 0)
                    .append(", \"widths\": ").append(widths.containsKey(typeId)
                            ? widthSample(widths.get(typeId)) : "null")
                    .append(", \"roundtrip\": ").append(Boolean.TRUE.equals(roundTrips.get(typeId)))
                    .append(", \"value_class\": \"").append(valueClasses.getOrDefault(typeId, ""))
                    .append("\", \"head\": \"").append(heads.getOrDefault(typeId, "")).append("\"")
                    .append(errors.containsKey(typeId)
                            ? ", \"note\": \"" + escapeJson(errors.get(typeId)) + "\"" : "")
                    .append('}');
        }
        json.append("\n  ]\n}\n");
        Path out = Path.of(System.getProperty("msc.probe.components",
                "build-out/registry/data_component_wire.json"));
        Files.createDirectories(out.getParent());
        Files.writeString(out, json.toString(), StandardCharsets.UTF_8);
        OUT.println(SHAPE + "   宽度表已写 = " + out.toAbsolutePath().normalize() + "（" + ids.size() + " 项）");
    }

    /**
     * 「手里这东西按住几 tick 结算」普查：每个物品问服务端本人，产物写
     * {@code -Dmsc.probe.itemuse}（默认 {@code build-out/registry/item_use.json}）。
     *
     * 为什么不能沿用旧版那句「吃东西 32 tick」：1.21.11 的 {@code Item.getUseDuration(ItemStack, LivingEntity)}
     * 已经完全数据驱动（字节码见 {@code build-out/use-itemduration.txt}）——
     * 带 {@code consumable} 组件就回 {@code (int)(consumeSeconds * 20.0f)}（<b>截断</b>，不是四舍五入），
     * 否则带 {@code blocks_attacks} 或 {@code kinetic_weapon} 回 {@code 72000}，再否则回 {@code 0}。
     * 也就是说 MSC 要按住多久，只能读这张表；<b>表里没有的物品就是「按了不结算」</b>，
     * 不是「默认 32」—— 拿 32 兜底会对一堆根本不能用右键按住的东西发出永远不松手的包。
     *
     * 每行同时带上服务端自己写的<b>整栈线上字节</b>与 {@code consumable} <b>组件字节</b>：
     * MSC 侧的读法（{@link dev.msc.protocol.play.ItemComponents}）拿这两串对着验，
     * 而不是照组件类的字段声明猜宽度。
     */
    private static void itemUseCensus(ClassLoader loader, Object nmsServer, Object itemRegistry)
            throws Exception {
        Class<?> itemStackClass = Class.forName("net.minecraft.world.item.ItemStack", false, loader);
        Class<?> typeClass = Class.forName("net.minecraft.core.component.DataComponentType", false, loader);
        Class<?> animationClass = Class.forName("net.minecraft.world.item.ItemUseAnimation", false, loader);
        Class<?> consumableClass = Class.forName("net.minecraft.world.item.component.Consumable", false, loader);
        Class<?> foodClass = Class.forName("net.minecraft.world.food.FoodProperties", false, loader);
        Class<?> holderClass = Class.forName("net.minecraft.core.Holder", false, loader);
        Class<?> idMapClass = Class.forName("net.minecraft.core.IdMap", false, loader);
        Class<?> registryInterface = Class.forName("net.minecraft.core.Registry", false, loader);
        Method getUseDuration = itemStackClass.getMethod("getUseDuration",
                Class.forName("net.minecraft.world.entity.LivingEntity", false, loader));
        Method getUseAnimation = itemStackClass.getMethod("getUseAnimation");
        Method useOnRelease = itemStackClass.getMethod("useOnRelease");
        Method animationName = animationClass.getMethod("getSerializedName");
        Method stackGet = itemStackClass.getMethod("get", typeClass);
        Method stackMaxStack = itemStackClass.getMethod("getMaxStackSize");
        Method typeStreamCodec = typeClass.getMethod("streamCodec");
        Method holderValue = holderClass.getMethod("value");
        Method getId = idMapClass.getMethod("getId", Object.class);
        Method getKey = registryInterface.getMethod("getKey", Object.class);
        Method consumeSeconds = consumableClass.getMethod("consumeSeconds");
        Method consumeTicks = consumableClass.getMethod("consumeTicks");
        Method consumeSound = consumableClass.getMethod("sound");
        Method consumeParticles = consumableClass.getMethod("hasConsumeParticles");
        Method consumeEffects = consumableClass.getMethod("onConsumeEffects");
        Method nutrition = foodClass.getMethod("nutrition");
        Method saturation = foodClass.getMethod("saturation");
        Method canAlwaysEat = foodClass.getMethod("canAlwaysEat");
        Object itemCodec = itemStackClass.getField("STREAM_CODEC").get(null);
        Object consumableType = dataComponentType(loader, "CONSUMABLE");
        Object foodType = dataComponentType(loader, "FOOD");
        Object consumableCodec = typeStreamCodec.invoke(consumableType);
        Object soundRegistry = builtInRegistry(loader, "SOUND_EVENT");

        List<String> log = new java.util.ArrayList<>();
        List<String> rows = new java.util.ArrayList<>();
        Map<String, Integer> byAnimation = new java.util.TreeMap<>();
        Map<Integer, Integer> byDuration = new java.util.TreeMap<>();
        int items = 0;
        for (Object item : (Iterable<?>) itemRegistry) {
            Object stack;
            try {
                stack = itemStackClass.getConstructor(
                        Class.forName("net.minecraft.world.level.ItemLike", false, loader), int.class)
                        .newInstance(item, 1);
            } catch (Throwable unavailable) {
                continue;
            }
            if (Boolean.TRUE.equals(itemStackClass.getMethod("isEmpty").invoke(stack))) {
                continue;
            }
            items++;
            int duration;
            try {
                duration = (int) getUseDuration.invoke(stack, (Object) null);
            } catch (Throwable unavailable) {
                duration = -1;
            }
            String animation;
            try {
                animation = String.valueOf(animationName.invoke(getUseAnimation.invoke(stack)));
            } catch (Throwable unavailable) {
                animation = "?";
            }
            Object consumable;
            try {
                consumable = stackGet.invoke(stack, consumableType);
            } catch (Throwable unavailable) {
                consumable = null;
            }
            Object food;
            try {
                food = stackGet.invoke(stack, foodType);
            } catch (Throwable unavailable) {
                food = null;
            }
            // 「松手才结算」：LivingEntity.updateUsingItem 里 useItemRemaining 数尽时，
            // 服务端是 completeUsingItem() 还是什么都不做，全看 ItemStack.useOnRelease()（build-out/use-living.txt）
            boolean releaseSettles;
            try {
                releaseSettles = (boolean) useOnRelease.invoke(stack);
            } catch (Throwable unavailable) {
                releaseSettles = false;
            }
            byAnimation.merge(animation, 1, Integer::sum);
            byDuration.merge(duration, 1, Integer::sum);
            // 只登记「右键按住有用」的那批：时长 0、无 consumable、无 food、动画 none 的物品与这一刀无关
            if (duration <= 0 && consumable == null && food == null && animation.equals("none")
                    && !releaseSettles) {
                continue;
            }
            String name = String.valueOf(getKey.invoke(itemRegistry, item));
            int itemId = (int) getId.invoke(itemRegistry, item);
            StringBuilder line = new StringBuilder();
            line.append('#').append(itemId).append(' ').append(name)
                    .append(" 时长=").append(duration).append("tick 动画=").append(animation)
                    .append(" 上限=").append(stackMaxStack.invoke(stack))
                    .append(" 松手结算=").append(releaseSettles);
            String seconds = "", effectTicks = "", particles = "", sound = "", soundId = "", effects = "";
            String consumableHex = "";
            if (consumable != null) {
                seconds = String.valueOf((float) consumeSeconds.invoke(consumable));
                effectTicks = String.valueOf((int) consumeTicks.invoke(consumable));
                particles = String.valueOf(consumeParticles.invoke(consumable));
                List<?> effectList = (List<?>) consumeEffects.invoke(consumable);
                StringBuilder effectText = new StringBuilder();
                for (Object effect : effectList) {
                    if (effectText.length() > 0) {
                        effectText.append('+');
                    }
                    effectText.append(effect.getClass().getSimpleName());
                }
                effects = effectText.toString();
                try {
                    Object event = holderValue.invoke(consumeSound.invoke(consumable));
                    sound = String.valueOf(getKey.invoke(soundRegistry, event));
                    soundId = String.valueOf((int) getId.invoke(soundRegistry, event));
                } catch (Throwable unavailable) {
                    sound = "取不到(" + causeName(unavailable) + ")";
                }
                line.append(" consumable{秒=").append(seconds).append(" 截断=").append(effectTicks)
                        .append(" 粒子=").append(particles).append(" 音效=").append(sound)
                        .append('(').append(soundId).append(") 效果=").append(effectList.size())
                        .append('[').append(effects).append("]}");
                try {
                    consumableHex = hex(encodeWithServer(loader, nmsServer, consumableCodec, consumable), 400);
                    line.append(" 组件=").append(consumableHex);
                } catch (Throwable unavailable) {
                    line.append(" 组件=编不出 ").append(causeName(unavailable));
                }
            }
            String foodText = "";
            if (food != null) {
                foodText = nutrition.invoke(food) + "," + saturation.invoke(food) + "," + canAlwaysEat.invoke(food);
                line.append(" food{营养=").append(nutrition.invoke(food))
                        .append(" 饱和=").append(saturation.invoke(food))
                        .append(" 随时可吃=").append(canAlwaysEat.invoke(food)).append('}');
            }
            try {
                line.append(" 整栈=").append(hex(encodeWithServer(loader, nmsServer, itemCodec, stack), 400));
            } catch (Throwable unavailable) {
                line.append(" 整栈=编不出 ").append(causeName(unavailable));
            }
            log.add(line.toString());
            rows.add("{\"id\": " + itemId + ", \"name\": \"" + escapeJson(name)
                    + "\", \"max_stack\": " + stackMaxStack.invoke(stack)
                    + ", \"duration_ticks\": " + duration
                    + ", \"animation\": \"" + escapeJson(animation) + "\""
                    + ", \"use_on_release\": " + releaseSettles
                    + (consumable == null ? "" : ", \"consume_seconds\": " + seconds
                            + ", \"consume_ticks\": " + effectTicks
                            + ", \"consume_particles\": " + particles
                            + ", \"sound\": \"" + escapeJson(sound) + "\""
                            + ", \"sound_id\": " + (soundId.isEmpty() ? "-1" : soundId)
                            + ", \"effects\": \"" + escapeJson(effects) + "\""
                            + ", \"consumable_hex\": \"" + consumableHex + "\"")
                    + (food == null ? "" : ", \"food\": [" + escapeJson(foodText) + "]")
                    + '}');
        }
        OUT.println(SHAPE + "   物品 " + items + " 个，其中「右键按住有用」的 " + rows.size() + " 个");
        OUT.println(SHAPE + "   动画分布 = " + byAnimation);
        OUT.println(SHAPE + "   时长分布 = " + byDuration);
        for (String line : log) {
            OUT.println(SHAPE + "   " + line);
        }
        Path out = Path.of(System.getProperty("msc.probe.itemuse", "build-out/registry/item_use.json"));
        Files.createDirectories(out.getParent());
        Files.writeString(out, "{\n  \"protocol\": " + MinecraftVersions.DEFAULT.protocol()
                + ",\n  \"version\": \"" + MinecraftVersions.DEFAULT.id()
                + "\",\n  \"items\": " + items + ",\n  \"entries\": [\n"
                + String.join(",\n", rows) + "\n  ]\n}\n", StandardCharsets.UTF_8);
        OUT.println(SHAPE + "   手持用表已写 = " + out.toAbsolutePath().normalize() + "（" + rows.size() + " 行）");
    }

    /** 每型攒这么多互不相同的默认值就够判宽度了，再多只是把这一段拖长。 */
    private static final int MAX_COMPONENT_SAMPLES = 6;

    private static boolean containsEqual(List<Object> bucket, Object value) {
        for (Object existing : bucket) {
            if (java.util.Objects.equals(existing, value)) {
                return true;
            }
        }
        return false;
    }

    private static String causeName(Throwable failure) {
        Throwable cause = failure.getCause() == null ? failure : failure.getCause();
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }

    private static String escapeJson(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }

    /** 把已经编过的样本再编一遍取回字节（只为了拿宽度分类，值本身不变）。 */
    private static List<byte[]> encodingsOf(ClassLoader loader, Object nmsServer, Object codec,
                                            List<Object> values, int count) {
        List<byte[]> out = new java.util.ArrayList<>();
        for (int index = 0; index < count && index < values.size(); index++) {
            try {
                out.add(encodeWithServer(loader, nmsServer, codec, values.get(index)));
            } catch (Throwable unavailable) {
                out.add(new byte[0]);
            }
        }
        return out;
    }

    /** 样本宽度只报「最小/最大/不同值个数」，全量写进日志会把这一段淹掉。 */
    private static String widthSample(List<Integer> widths) {
        int min = widths.stream().mapToInt(Integer::intValue).min().orElse(0);
        int max = widths.stream().mapToInt(Integer::intValue).max().orElse(0);
        return "[" + min + "," + max + "," + new java.util.HashSet<>(widths).size() + "]";
    }

    /** 这段字节是不是**正好**一个网络 NBT 标签（MSC 侧真能读尽才算 nbt）。 */
    private static boolean fitsAsNbt(ClassLoader loader, byte[] slice) {
        if (slice.length == 0) {
            return false;
        }
        try {
            PacketBuffer buffer = PacketBuffer.wrap(slice);
            Object parsed = dev.msc.protocol.nbt.NetworkNbt.read(buffer);
            return parsed != null && buffer.readableBytes() == 0;
        } catch (Throwable unreadable) {
            return false;
        }
    }

    /** 这段是不是「varint 长度 + 正好那么多个字节」—— {@code Identifier} 那类就是这个形状。 */
    private static boolean isLengthPrefixed(byte[] slice) {
        int shift = 0;
        int length = 0;
        for (int index = 0; index < 5 && index < slice.length; index++) {
            int part = slice[index] & 0xFF;
            length |= (part & 0x7F) << shift;
            if ((part & 0x80) == 0) {
                return length >= 0 && index + 1 + length == slice.length;
            }
            shift += 7;
        }
        return false;
    }

    private static boolean isSingleVarint(byte[] slice) {
        if (slice.length == 0 || slice.length > 5) {
            return false;
        }
        int shift = 0;
        for (int index = 0; index < slice.length; index++) {
            int part = slice[index] & 0xFF;
            boolean last = index == slice.length - 1;
            if (last != ((part & 0x80) == 0)) {
                return false;
            }
            shift += 7;
        }
        return (slice[slice.length - 1] & 0xFF) < 0x80;
    }

    private static void listStringMethods(ClassLoader serverLoader) {
        for (String name : List.of("net.minecraft.network.FriendlyByteBuf",
                "net.minecraft.network.RegistryFriendlyByteBuf")) {
            try {
                Class<?> owner = Class.forName(name, false, serverLoader);
                StringBuilder names = new StringBuilder();
                for (Method method : owner.getMethods()) {
                    String methodName = method.getName();
                    if (!methodName.toLowerCase().contains("string") && !methodName.toLowerCase().contains("utf")) {
                        continue;
                    }
                    if (!names.isEmpty()) {
                        names.append(" | ");
                    }
                    names.append(methodName).append('/').append(method.getParameterCount()).append('(');
                    Class<?>[] types = method.getParameterTypes();
                    for (int index = 0; index < types.length; index++) {
                        names.append(index == 0 ? "" : ",").append(types[index].getSimpleName());
                    }
                    names.append(')');
                }
                OUT.println("[协议探针][字符串] " + owner.getSimpleName() + " 上带 string/utf 的方法 = " + names);
            } catch (Throwable unavailable) {
                OUT.println("[协议探针][字符串] " + name + " 列不出来：" + unavailable.getMessage());
            }
        }
    }

    /** 首参必须是 String：writeComponent(Component) 那种同名不同类的重载不算。 */
    private static Method findWriteString(Class<?> owner) {
        for (Method method : owner.getMethods()) {
            if ((method.getName().equals("writeString") || method.getName().equals("writeUtf"))
                    && method.getParameterCount() >= 1 && method.getParameterTypes()[0] == String.class) {
                return method;
            }
        }
        throw new IllegalStateException("未找到首参是 String 的 writeString/writeUtf");
    }

    /** 读侧优先要无参的那档；只剩带最大长度的一档时由调用方补 32767。 */
    private static Method findReadString(Class<?> owner) {
        for (int params = 0; params <= 1; params++) {
            for (Method method : owner.getMethods()) {
                if (!method.getName().equals("readString") && !method.getName().equals("readUtf")) {
                    continue;
                }
                if (method.getParameterCount() != params) {
                    continue;
                }
                if (params == 1 && method.getParameterTypes()[0] != int.class) {
                    continue;
                }
                return method;
            }
        }
        throw new IllegalStateException("未找到 readString/readUtf 的 0 参或 int 参版本");
    }

    private static void invokeWithString(Method method, Object target, String value) throws Exception {
        Class<?>[] types = method.getParameterTypes();
        Object[] args = new Object[types.length];
        args[0] = value;
        for (int index = 1; index < types.length; index++) {
            args[index] = types[index] == int.class ? 32767
                    : types[index] == long.class ? 32767L : defaultOf(types[index]);
        }
        method.invoke(target, args);
    }

    private static Object defaultOf(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == long.class) {
            return 0L;
        }
        return 0;
    }

    private static int mscPrefix(String sample) {
        PacketBuffer buffer = new PacketBuffer(64);
        buffer.writeString(sample);
        return buffer.toArray()[0] & 0xFF;
    }

    /** netty 缓冲里的已写字节，拷出来才好逐字节看。
     *
     * */
    private static byte[] rawBytes(Object nettyBuffer, Class<?> byteBufClass) throws Exception {
        int length = (int) byteBufClass.getMethod("writerIndex").invoke(nettyBuffer);
        byte[] out = new byte[length];
        byteBufClass.getMethod("getBytes", int.class, byte[].class).invoke(nettyBuffer, 0, out);
        return out;
    }

    private static String hex(byte[] value, int maxBytes) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < Math.min(value.length, maxBytes); index++) {
            text.append(String.format("%02x", value[index]));
        }
        if (value.length > maxBytes) {
            text.append("…(共 ").append(value.length).append(" 字节)");
        }
        return text.toString();
    }

    private static ServerInstance.Status awaitPhase(ServerInstance instance, List<ServerInstance.Phase> wanted,
                                                    long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        ServerInstance.Status status = instance.status();
        while (System.currentTimeMillis() < deadline && !wanted.contains(status.phase())) {
            TimeUnit.MILLISECONDS.sleep(500);
            status = instance.status();
        }
        return status;
    }

    private static void finish(int code) {
        System.exit(code);
    }
}
