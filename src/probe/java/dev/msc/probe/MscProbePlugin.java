package dev.msc.probe;

import java.nio.charset.StandardCharsets;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/** MSC 房间控制通道：向 MSC 客户端提供在线玩家表。 */
public final class MscProbePlugin extends JavaPlugin implements PluginMessageListener {
    private static final String CHANNEL = "msc:room";

    @Override
    public void onEnable() {
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getLogger().info("[MscProbe] enabled by MSC");
    }

    @Override
    public void onDisable() {
        getServer().getMessenger().unregisterIncomingPluginChannel(this, CHANNEL, this);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, CHANNEL);
        getLogger().info("[MscProbe] disabled by MSC");
    }

    @Override
    public void onPluginMessageReceived(String channel, Player sender, byte[] message) {
        if (!CHANNEL.equals(channel)) {
            return;
        }
        String command = new String(message, StandardCharsets.UTF_8);
        if (command.equals("LIST")) {
            sender.sendPluginMessage(this, CHANNEL, roster().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (!sender.isOp()) {
            reply(sender, "{\"error\":\"只有房主可以管理房间\"}");
            return;
        }
        try {
            if (command.startsWith("KICK ")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "kick " + command.substring(5));
            } else if (command.startsWith("BAN ")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ban " + command.substring(4));
            } else if (command.startsWith("IPBAN ")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ban-ip " + command.substring(6));
            } else if (command.startsWith("OP ")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "op " + command.substring(3));
            } else if (command.startsWith("DEOP ")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "deop " + command.substring(5));
            }
            reply(sender, "{\"ok\":true}");
        } catch (Exception failure) {
            reply(sender, "{\"error\":\"" + escape(failure.getMessage()) + "\"}");
        }
    }

    private String roster() {
        StringBuilder out = new StringBuilder("{\"players\":[");
        boolean first = true;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!first) out.append(',');
            first = false;
            out.append("{\"name\":\"").append(escape(player.getName()))
                    .append("\",\"uuid\":\"").append(player.getUniqueId())
                    .append("\",\"address\":\"")
                    .append(player.getAddress() == null ? "" : escape(player.getAddress().toString()))
                    .append("\"}");
        }
        return out.append("]}").toString();
    }

    private void reply(Player player, String text) {
        player.sendPluginMessage(this, CHANNEL, text.getBytes(StandardCharsets.UTF_8));
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
