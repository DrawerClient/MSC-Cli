package dev.msc.protocol;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /**
     * play/configuration 的字段布局已经逐包核对过的版本。协议号登记了只代表「握手号有了」，
     * 不代表聊天/移动/区块这些包的字段顺序对得上；没核对过的版本连上去会把字段解错。
     */
    public static final Set<String> VERIFIED_PLAY_LAYOUTS = Set.of("1.21.11");

    public static boolean playLayoutVerified(String id) {
        return VERIFIED_PLAY_LAYOUTS.contains(id);
    }

    /** 服务端自报的版本串里那一段 {@code (MC: 1.21.11)}。 */
    private static final Pattern SERVER_VERSION_MARK = Pattern.compile("\\(MC: ([^)]+)\\)");

    private MinecraftVersions() {
    }

    public static ProtocolVersion byId(String id) {
        return ALL.stream()
                .filter(v -> v.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("MSC 尚未登记该版本: " + id));
    }

    /**
     * 把服务端自报的版本串（{@code 1.21.11-132-c5eb079 (MC: 1.21.11)}）认成登记过的那一条。
     *
     * 认不出、或认出来但 MSC 没登记协议号，一律返回 null —— 不硬顶 {@link #DEFAULT}：
     * 顶上去就是把 774 的包号表写成另一版的，而盘上那份表later 是要被当权威用的。
     */
    public static ProtocolVersion fromServerVersion(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Matcher matcher = SERVER_VERSION_MARK.matcher(raw);
        String id = matcher.find() ? matcher.group(1).strip() : raw.strip();
        return ALL.stream().filter(version -> version.id().equals(id)
                        || version.id().equals(id.split("-")[0].strip()))
                .findFirst().orElse(null);
    }
}
