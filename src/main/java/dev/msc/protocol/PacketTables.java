package dev.msc.protocol;

import java.util.Map;
import java.util.TreeMap;

/**
 * 服务端自己报的包号表：按 {@code 状态 -> (包号 -> 包名)} 存两份（收 / 发各一侧）。
 *
 * 包号随版本变，MSC 里不抄死数字 —— 表由 {@link PacketIdRegistry} 从运行中的服务端的
 * {@code *Protocols} 注册表抄下来，服务端没在跑时改用 {@link PacketTableStore} 存在盘上的那一份。
 * 两条路都没表就照实说没表。查不到的号就**不发**，宁缺不猜：猜错一个号发出去，
 * 服务端按它自己的表解，解出来的是一段莫名其妙的数据。
 *
 * 名字必须和状态、方向一起看：1.21.11 里 {@code game} 的 0x30 收侧是 {@code minecraft:login}
 * （进 play 的第一包），发侧却是 {@code minecraft:resource_pack}。
 */
public final class PacketTables {
    private final Map<String, Map<Integer, String>> clientbound = new TreeMap<>();
    private final Map<String, Map<Integer, String>> serverbound = new TreeMap<>();

    public String clientboundName(String state, int id) {
        Map<Integer, String> ids = clientbound.get(state);
        return ids == null ? "（" + state + " 侧未取到表）"
                : ids.getOrDefault(id, "表中无此号 0x" + Integer.toHexString(id));
    }

    /** 反向查：按包名要发送侧的包号；表里没有就返回 null（调用方据此不发）。 */
    public Integer serverboundId(String state, String name) {
        Map<Integer, String> ids = serverbound.get(state);
        if (ids == null) {
            return null;
        }
        return ids.entrySet().stream().filter(entry -> entry.getValue().equals(name))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    void put(String state, String side, int id, String name) {
        ("CLIENTBOUND".equals(side) ? clientbound : serverbound)
                .computeIfAbsent(state, unused -> new TreeMap<>())
                .put(id, name);
    }

    Map<String, Map<Integer, String>> clientbound() {
        return clientbound;
    }

    Map<String, Map<Integer, String>> serverbound() {
        return serverbound;
    }

    public int total() {
        return clientbound.values().stream().mapToInt(Map::size).sum()
                + serverbound.values().stream().mapToInt(Map::size).sum();
    }
}
