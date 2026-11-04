package dev.msc.protocol;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 从运行中的服务端把包号表抄下来。
 *
 * 1.21.11（mojang 映射）的 packet 类上**已经没有** {@code TYPE} 静态字段 —— 上一轮按类名反射包号
 * 读到 0 个、失败 223 个就是这个原因。权威号只在
 * {@code net.minecraft.network.protocol.<state>.<State>Protocols} 的
 * {@code CLIENTBOUND_TEMPLATE} / {@code SERVERBOUND_TEMPLATE} 里，
 * 靠 {@code details().listPackets(visitor)} 逐个回调 {@code (PacketType, id)} 才拿得到。
 *
 * 这些类**只能在服务端跑起来之后**读：空进程里静态初始化会炸
 * {@code ExceptionInInitializerError: Not bootstrapped (registry minecraft:game_event)}。
 */
public final class PacketIdRegistry {
    /** 每个状态一个 {@code *Protocols} 注册表类。 */
    private static final List<String> PROTOCOL_STATES =
            List.of("handshake", "status", "ping", "login", "configuration", "game");

    private PacketIdRegistry() {
    }

    /**
     * @param log 每条结论的去向（探针把它接到自己的输出前缀上，界面接到日志环里）
     */
    public static PacketTables read(ClassLoader serverLoader, Consumer<String> log) {
        PacketTables tables = new PacketTables();
        if (serverLoader == null) {
            log.accept("无服务端类加载器，本轮包号表未取到");
            return tables;
        }
        try {
            Class<?> provider = Class.forName("net.minecraft.network.ProtocolInfo$DetailsProvider",
                    false, serverLoader);
            Class<?> details = Class.forName("net.minecraft.network.ProtocolInfo$Details", false, serverLoader);
            Class<?> visitor = Class.forName("net.minecraft.network.ProtocolInfo$Details$PacketVisitor",
                    false, serverLoader);
            for (String state : PROTOCOL_STATES) {
                String holderName = "net.minecraft.network.protocol." + state + '.'
                        + Character.toUpperCase(state.charAt(0)) + state.substring(1) + "Protocols";
                Class<?> holder;
                try {
                    holder = Class.forName(holderName, true, serverLoader);
                } catch (ClassNotFoundException missing) {
                    log.accept(holderName + " 不存在：" + missing.getMessage());
                    continue;
                }
                for (String side : List.of("CLIENTBOUND", "SERVERBOUND")) {
                    collect(state, side, holder, provider, details, visitor, serverLoader, tables, log);
                }
            }
        } catch (Throwable failure) {
            log.accept("读注册表失败 = " + failure.getClass().getName() + ": " + failure.getMessage());
        }
        log.accept("合计 " + tables.total() + " 个包号");
        return tables;
    }

    private static void collect(String state, String side, Class<?> holder, Class<?> provider, Class<?> details,
                                Class<?> visitor, ClassLoader loader, PacketTables tables, Consumer<String> log) {
        Object template;
        try {
            template = holder.getField(side + "_TEMPLATE").get(null);
        } catch (Throwable missing) {
            log.accept(holder.getSimpleName() + '.' + side + "_TEMPLATE 拿不到："
                    + missing.getClass().getSimpleName() + ": " + missing.getMessage());
            return;
        }
        List<String> found = new ArrayList<>();
        Object proxy = Proxy.newProxyInstance(loader, new Class<?>[] {visitor}, (unused, method, args) -> {
            if (method.getName().equals("accept") && args != null && args.length == 2) {
                describe(state, side, args[0], (Integer) args[1], tables, found, log);
            }
            return switch (method.getName()) {
                case "toString" -> "msc-packet-visitor";
                case "hashCode" -> System.identityHashCode(unused);
                case "equals" -> unused == args[0];
                default -> null;
            };
        });
        try {
            Object detail = provider.getMethod("details").invoke(template);
            details.getMethod("listPackets", visitor).invoke(detail, proxy);
        } catch (Throwable failure) {
            log.accept(state + '/' + side + " 列表未生成 = " + failure.getClass().getSimpleName() + ": "
                    + failure.getMessage());
            return;
        }
        // play 侧一百多个名字打出来会淹没别的证据，只报数量，全量在文件里
        if (state.equals("game")) {
            log.accept(state + '/' + side + " = " + found.size() + " 个（全量见文件）");
        } else {
            log.accept(state + '/' + side + " = " + found.size() + " 个：" + String.join("  ", found));
        }
    }

    /** {@code PacketType} 是 (PacketFlow, Identifier) 的 record；方向不一致就照实喊出来。 */
    private static void describe(String state, String side, Object packetType, int id, PacketTables tables,
                                 List<String> found, Consumer<String> log) {
        try {
            Object name = packetType.getClass().getMethod("id").invoke(packetType);
            Object flow = packetType.getClass().getMethod("flow").invoke(packetType);
            if (!side.equals(flow.toString())) {
                log.accept("注意：" + state + '/' + side + " 里的 " + name + " 自称 flow=" + flow);
            }
            tables.put(state, side, id, name.toString());
            found.add("0x" + Integer.toHexString(id) + '=' + name);
        } catch (Throwable failure) {
            log.accept("有个 PacketType 读不出名字 = " + failure.getClass().getSimpleName() + ": "
                    + failure.getMessage());
        }
    }

    /** 全量表进文件：界面上放不下这几百行，但 MSC 之后每接一个状态都要照着它写。 */
    public static void writeTable(PacketTables tables, Path dump, Consumer<String> log) {
        StringBuilder text = new StringBuilder("state\tflow\thex\tid\tname\n");
        appendRows(text, tables.clientbound(), "CLIENTBOUND");
        appendRows(text, tables.serverbound(), "SERVERBOUND");
        try {
            Files.createDirectories(dump.toAbsolutePath().getParent());
            Files.writeString(dump, text.toString(), StandardCharsets.UTF_8);
            log.accept("全量表已写到 " + dump.toAbsolutePath().normalize() + "（"
                    + (text.toString().lines().count() - 1) + " 行）");
        } catch (IOException failure) {
            log.accept("表未写入 = " + failure.getMessage());
        }
    }

    private static void appendRows(StringBuilder text, Map<String, Map<Integer, String>> states, String flow) {
        states.forEach((state, ids) -> ids.forEach((id, name) -> text.append(state).append('\t').append(flow)
                .append('\t').append("0x").append(Integer.toHexString(id)).append('\t').append(id)
                .append('\t').append(name).append('\n')));
    }
}
