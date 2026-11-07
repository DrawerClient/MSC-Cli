package dev.msc.server;

import dev.msc.protocol.MinecraftVersions;
import dev.msc.protocol.PacketIdRegistry;
import dev.msc.protocol.PacketTableStore;
import dev.msc.protocol.PacketTables;
import dev.msc.protocol.ProtocolVersion;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 「启动一次服务器，只为把包号表抄下来」这一件事。
 *
 * 为什么要有这个：连**别人**的服务端时手上没有服务端进程，包号只能从盘上的缓存读；
 * 缓存第一次得由一个真跑起来的服务端报出来（{@link PacketIdRegistry} 的类只能在服务端起来后读）。
 *
 * 版权与协议上 MSC 不当旁观者，所以这一步被两条硬门框住，都在 {@link #autoBootBlocker}：
 * <ol>
 *   <li>{@code downloads/} 里**已经有**这一版的 bundle jar —— 要现下载就不自动起，
 *       下载制品这一步得由用户自己点；</li>
 *   <li>{@code eula.txt} 里**已经写着** eula=true —— 没勾过就不自动起，
 *       MSC 不代用户同意，也不替他把这个文件写出来。</li>
 * </ol>
 * 任一条不满足，这里只回一句话说明缺什么，然后什么都不做。
 * 两条都过了也**不**悄悄开服：调用方（界面上那枚按钮）先问过用户再调 {@link #export}。
 */
public final class PacketTableOracle {
    /** 等服务端起到的上限：导表这件事不值得让人无限等。 */
    private static final long BOOT_TIMEOUT_MS = 240_000;
    private static final long STOP_TIMEOUT_MS = 180_000;

    private PacketTableOracle() {
    }

    /**
     * 自动开服导表的门框：能起回 null，不能起就把缺的那一条说出来。
     * 说的是「盘上现在有没有」，不是「 MSC 能不能去弄来」—— 后者正是旁观者不该替用户做的事。
     */
    public static String autoBootBlocker(ServerLayout layout, ServerProfile profile) {
        Path bundle = layout.bundleForVersion(profile.version());
        if (bundle == null || !Files.isRegularFile(bundle)) {
            return "downloads/ 里没有 " + profile.version() + " 的 bundle jar（现有 "
                    + layout.availableBundles() + "）—— 导表要先启动一次服务器，"
                    + "而 MSC 不为了导表去下载服务端制品；请先在「服务端运行」里自己同意并下一次";
        }
        if (!ServerPropertiesTuner.eulaAccepted(layout.serverDir())) {
            return "服务端目录的 eula.txt 还写着 false（" + layout.serverDir().resolve("eula.txt")
                    + "）—— EULA 要用户自己点，MSC 不代用户同意，也不替他把这个文件写成 true，"
                    + "所以这一步不为导表开服务端";
        }
        return null;
    }

    /**
     * 开服 → 让服务端自己报包号 → 落进缓存 → 停服，全程阻塞，**不要在界面线程上调**。
     *
     * 版本号以**真跑起来的那一版**为准：缓存按它的协议号命名，报出来的版本和要的不一样时
     * 照实把两下里都写进返回值，不悄悄拿别的版本的表顶上去。
     *
     * @param log 每一步的原话去向（探针接自己的输出，界面接日志环）
     */
    public static String export(ServerInstance instance, ServerProfile profile, Consumer<String> log) {
        String blocker = autoBootBlocker(instance.layout(), profile);
        if (blocker != null) {
            log.accept("[导表] 未开服务端：" + blocker);
            return "未导表：" + blocker;
        }
        String started = instance.start(profile);
        log.accept("[导表] start() -> " + started);
        if (!started.startsWith("已排入")) {
            // 没排上队（未选条目、正忙、已在运行、该条目没勾 EULA）就别去等一个永远不会来的 READY
            return "未导表：" + started;
        }
        ServerInstance.Status status = awaitPhase(instance,
                List.of(ServerInstance.Phase.READY, ServerInstance.Phase.FAILED), BOOT_TIMEOUT_MS, log);
        if (Thread.currentThread().isInterrupted()) {
            log.accept("[导表] 等待服务端的过程中被打断，已请求停服");
            instance.stop();
            return "未导表：等待服务端被打断，已请求停止";
        }
        if (status.phase() != ServerInstance.Phase.READY) {
            String reason = "服务端未就绪（" + status.headline() + "）";
            log.accept("[导表] " + reason);
            instance.stopAndWait(STOP_TIMEOUT_MS);
            return "未导表：" + reason;
        }
        try {
            FocusTarget target = instance.focusTarget();
            String booted = target == null ? profile.version() : target.serverVersion();
            ProtocolVersion version = MinecraftVersions.fromServerVersion(booted);
            if (version == null) {
                log.accept("[导表] 跑起来的是 " + booted + "，MSC 未登记该版本的协议号，不导");
                return "未导表：运行中的服务端 " + booted + " 的协议号 MSC 未登记";
            }
            long readAt = System.currentTimeMillis();
            PacketTables tables = PacketIdRegistry.read(instance.serverLoader(), log);
            String saved = PacketTableStore.save(version.protocol(), version.id(), tables, log);
            return "已导表 " + version.id() + "（协议 " + version.protocol() + "）：" + tables.total()
                    + " 个包号，读表 " + (System.currentTimeMillis() - readAt) + " 毫秒，" + saved
                    + "，真跑起来的版本 = " + booted;
        } finally {
            log.accept("[导表] stop() -> " + instance.stop());
            awaitPhase(instance, List.of(ServerInstance.Phase.STOPPED, ServerInstance.Phase.FAILED),
                    STOP_TIMEOUT_MS, log);
        }
    }

    private static ServerInstance.Status awaitPhase(ServerInstance instance, List<ServerInstance.Phase> wanted,
                                                    long timeoutMs, Consumer<String> log) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        ServerInstance.Status status = instance.status();
        try {
            while (System.currentTimeMillis() < deadline && !wanted.contains(status.phase())) {
                TimeUnit.MILLISECONDS.sleep(500);
                status = instance.status();
            }
        } catch (InterruptedException interrupted) {
            // 等待被人打断：把中断原样交回去，把当前阶段当作结论 —— 调用方只看阶段，不接异常
            Thread.currentThread().interrupt();
            log.accept("[导表] 等待阶段被打断，按当前阶段 " + status.phase().label() + " 处理");
        }
        log.accept("[导表] 阶段 = " + status.phase().label() + " - " + status.headline());
        return status;
    }
}
