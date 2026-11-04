package dev.msc.probe;

import org.bukkit.plugin.java.JavaPlugin;

/**
 * 第二个探针插件：jar 放在 plugins/ 外面，服务端起服时扫不到它。
 * 只有「载入并启用」这条路能把它变成运行中的插件，所以它是那条路径的唯一证据。
 */
public final class MscProbeHotPlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        getLogger().info("[MscProbeHot] 运行中载入成功");
    }

    @Override
    public void onDisable() {
        getLogger().info("[MscProbeHot] 已停用");
    }
}
