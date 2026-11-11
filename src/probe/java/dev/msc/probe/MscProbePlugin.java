package dev.msc.probe;

import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import com.destroystokyo.paper.profile.PlayerProfile;
import org.bukkit.profile.PlayerTextures;
import com.destroystokyo.paper.profile.ProfileProperty;

/** MSC 房间通道 + Drawer 皮肤/披风注入。 */
public final class MscProbePlugin extends JavaPlugin implements PluginMessageListener, Listener {
    private static final String CHANNEL = "msc:room";
    private static final String API = System.getenv().getOrDefault(
            "MSC_DRAWER_API", "http://127.0.0.1:8765");
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    @Override
    public void onEnable() {
        getServer().getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        getServer().getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("[MscProbe] enabled by MSC");
    }

    @Override
    public void onDisable() {
        getServer().getMessenger().unregisterIncomingPluginChannel(this, CHANNEL, this);
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, CHANNEL);
        getLogger().info("[MscProbe] disabled by MSC");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> applyDrawerTextures(player));
    }

    private void applyDrawerTextures(Player player) {
        try {
            String name = URLEncoder.encode(player.getName(), StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(API + "/v1/accounts/by-name/" + name))
                    .timeout(Duration.ofSeconds(6)).GET().build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return;
            }
            String uuid = field(response.body(), "uuid");
            if (!uuid.isEmpty()) {
                applyTexture(player, uuid);
            }
        } catch (Exception failure) {
            getLogger().warning("[MscProbe] Drawer 纹理加载失败 " + player.getName() + ": "
                    + failure.getMessage());
        }
    }

    private void applyTexture(Player player, String uuid) {
        try {
            String noDashes = uuid.replace("-", "");
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(API + "/sessionserver/session/minecraft/profile/" + noDashes))
                    .timeout(Duration.ofSeconds(6)).GET().build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return;
            }
            String value = field(response.body(), "value");
            String signature = field(response.body(), "signature");
            if (value.isEmpty()) {
                return;
            }
            Bukkit.getScheduler().runTask(this, () -> {
                if (!player.isOnline()) {
                    return;
                }
                PlayerProfile profile = player.getPlayerProfile();
                profile.setProperty(new ProfileProperty("textures", value,
                        signature.isEmpty() ? null : signature));
                player.setPlayerProfile(profile);
            });
        } catch (Exception failure) {
            getLogger().warning("[MscProbe] Drawer 纹理注入失败 " + player.getName() + ": "
                    + failure.getMessage());
        }
    }

    private void loadRoomMembers(String code) {
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                HttpRequest request = HttpRequest.newBuilder(
                                URI.create(API + "/v1/rooms/" + code + "/members"))
                        .timeout(Duration.ofSeconds(6)).GET().build();
                HttpResponse<String> response = HTTP.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() != 200) {
                    return;
                }
                Matcher matcher = Pattern.compile(
                        "\\{[^{}]*\"uuid\"\\s*:\\s*\"([^\"]+)\"[^{}]*"
                                + "\"name\"\\s*:\\s*\"([^\"]+)\"[^{}]*\\}")
                        .matcher(response.body());
                while (matcher.find()) {
                    String uuid = matcher.group(1);
                    String name = matcher.group(2);
                    Player player = Bukkit.getPlayerExact(name);
                    if (player != null) {
                        applyTexture(player, uuid);
                    }
                }
            } catch (Exception failure) {
                getLogger().warning("[MscProbe] 房间成员纹理加载失败: " + failure.getMessage());
            }
        });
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
        if (command.equals("INV")) {
            sender.sendPluginMessage(this, CHANNEL,
                    ("INVENTORY " + inventory(sender)).getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (command.startsWith("JOIN ")) {
            loadRoomMembers(command.substring(5).trim());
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

    private String inventory(Player player) {
        StringBuilder out = new StringBuilder("{\"slots\":[");
        boolean first = true;
        for (int index = 0; index < 41; index++) {
            org.bukkit.inventory.ItemStack item = player.getInventory().getItem(index);
            if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
                continue;
            }
            if (!first) out.append(',');
            first = false;
            out.append("{\"i\":").append(index)
                    .append(",\"id\":\"").append(item.getType().getKey())
                    .append("\",\"count\":").append(item.getAmount()).append('}');
        }
        return out.append("]}").toString();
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

    private static String field(String json, String key) {
        Matcher matcher = Pattern.compile("\"" + key + "\"\\s*:\\s*\"?([^,\"}]+)\"?")
                .matcher(json);
        return matcher.find() ? matcher.group(1).replace("\\/", "/") : "";
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
