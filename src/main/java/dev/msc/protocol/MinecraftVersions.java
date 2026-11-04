package dev.msc.protocol;

import java.util.List;

/**
 * MSC 支持的目标版本表。协议号取自 minecraft.wiki 的 Protocol_version 表（2026-11 核对），
 * 实现某版本的包结构时，以官方 registry dump 为准再校对一次。
 */
public final class MinecraftVersions {
    public static final ProtocolVersion V1_20_1 = new ProtocolVersion("1.20.1", 763);
    public static final ProtocolVersion V1_21 = new ProtocolVersion("1.21", 767);
    public static final ProtocolVersion V1_21_1 = new ProtocolVersion("1.21.1", 767);
    public static final ProtocolVersion V1_21_4 = new ProtocolVersion("1.21.4", 769);
    public static final ProtocolVersion V1_21_8 = new ProtocolVersion("1.21.8", 772);
    public static final ProtocolVersion V1_21_11 = new ProtocolVersion("1.21.11", 774);
    public static final ProtocolVersion V26_3 = new ProtocolVersion("26.3", 777);

    /** 临时默认：Paper 有公开构建、插件生态最活跃的 1.21 线末端；定下来后改这一行或用 -Dmsc.version 覆盖。 */
    public static final ProtocolVersion DEFAULT = V1_21_11;

    public static final List<ProtocolVersion> ALL =
            List.of(V1_20_1, V1_21, V1_21_1, V1_21_4, V1_21_8, V1_21_11, V26_3);

    private MinecraftVersions() {
    }

    public static ProtocolVersion byId(String id) {
        return ALL.stream()
                .filter(v -> v.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("MSC 尚未登记该版本: " + id));
    }
}
