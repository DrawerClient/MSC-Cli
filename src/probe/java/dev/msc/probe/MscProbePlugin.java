package dev.msc.probe;

import org.bukkit.plugin.java.JavaPlugin;

/**
 * 插件载入链路的自检样本：能被 plugin.yml 读到、能被服务端装载、能启用与停用，
 * 日志里留一句原话，界面上的状态词才有对照物。
 */
public final class MscProbePlugin extends JavaPlugin {
    @Override
    public void onEnable() {
        getLogger().info("[MscProbe] enabled by MSC");
    }

    @Override
    public void onDisable() {
        getLogger().info("[MscProbe] disabled by MSC");
    }
}
