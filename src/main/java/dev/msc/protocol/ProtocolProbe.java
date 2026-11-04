package dev.msc.protocol;

import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.play.PlaySession;
import dev.msc.protocol.play.PlayWire;
import dev.msc.server.FocusTarget;
import dev.msc.server.ServerInstance;
import dev.msc.server.ServerProfile;

import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 协议层端到端探针：内嵌起一台服务端，然后用**自研协议栈**（不是 Bukkit 对象通道）连回去。
 *
 * 分五段，每段都把原始字节打出来，不写总结：
 * <ol>
 *   <li>包号表 —— 让服务端自己把每个状态的 (包号, 包名, 方向) 报出来（{@code *Protocols} 注册表）；</li>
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
    /** 起服之后 System.out 已经是服务端的 tee，探针的话走这根开服前抓住的管子。 */
    private static final PrintStream OUT = System.out;

    public static void main(String[] args) throws Exception {
        int protocol = MinecraftVersions.DEFAULT.protocol();
        OUT.println("[协议探针] 目标协议号 = " + protocol + "（" + MinecraftVersions.DEFAULT.id() + "）");

        ServerInstance instance = new ServerInstance();
        ServerProfile profile = probeProfile();
        OUT.println("[协议探针] 条目 = " + profile.summary());
        OUT.println("[协议探针] 布局 = " + instance.layout().describe());
        OUT.println("[协议探针] start() -> " + instance.start(profile));

        ServerInstance.Status status = awaitPhase(instance, List.of(ServerInstance.Phase.READY,
                ServerInstance.Phase.FAILED), BOOT_TIMEOUT_MS);
        OUT.println("[协议探针] 服务器启动结束 phase = " + status.phase().label() + " · " + status.headline());
        if (status.phase() != ServerInstance.Phase.READY) {
            OUT.println("[协议探针] 服务端未就绪，协议探针到此为止（不去连一个未监听的端口）");
            instance.stopAndWait(60_000);
            finish(1);
        }

        FocusTarget target = instance.focusTarget();
        OUT.println("[协议探针] 连接目标 = " + target.describe());

        PacketTables tables = PacketIdRegistry.read(instance.serverLoader(),
                line -> OUT.println("[协议探针][包号表] " + line));
        PacketIdRegistry.writeTable(tables, Path.of(System.getProperty("msc.probe.iddump", "protocol-ids.txt")),
                line -> OUT.println("[协议探针][包号表] " + line));

        statusRound(target, protocol);
        connectRound(target, protocol, tables);
        stringCodecCrossCheck(instance.serverLoader());
        packetCodecCrossCheck(instance.serverLoader(), instance.nmsServer());

        OUT.println("[协议探针] 服务端日志尾部：");
        for (String line : instance.tail(14)) {
            OUT.println("[协议探针]   " + line);
        }
        OUT.println("[协议探针] stop() -> " + instance.stop());
        awaitPhase(instance, List.of(ServerInstance.Phase.STOPPED, ServerInstance.Phase.FAILED), 180_000);
        finish(0);
    }

    /** 内存里的探针条目：端口、离线模式、不自动加入都是自己钉的，不受用户已有条目影响。 */
    private static ServerProfile probeProfile() {
        ServerProfile profile = new ServerProfile();
        profile.setId("protocol-probe");
        profile.setName("协议探针服务端");
        profile.setPort(Integer.getInteger("msc.probe.port", 25577));
        profile.setHeapMb(1024);
        profile.setFocusPlayer("MscProbePlayer");
        profile.setAutoJoinFocusPlayer(false);
        // 探针玩家要 OP：非 OP 的玩家连 /list、/say 都会被分发器藏掉（实测回 command.unknown.command），
        // 那样测不出「命令真的执行了」这条结论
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
        OUT.println("[协议探针][play] 进 play：包号一律查注册表，MSC 不猜");
        long open = System.currentTimeMillis();
        try {
            session.sendClientInformation("zh-cn");
            session.pumpUntil(open + 2_500, 200);
            OUT.println("[协议探针][play] 站定 = " + session.describeState());

            // 四条命令各测一条路径：普通玩家能跑的、会走 disguised_chat 的、
            // 需要权限而被分发器藏起来的（探针玩家不是 OP）、服务端根本不认的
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
            boolean simple = returns == long.class || returns == int.class || returns == float.class
                    || returns == boolean.class || returns == String.class;
            if (!simple || method.getParameterCount() != 0 || method.isSynthetic()
                    || !method.getName().startsWith("get")) {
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
