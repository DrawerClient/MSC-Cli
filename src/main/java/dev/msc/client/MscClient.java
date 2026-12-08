package dev.msc.client;

import dev.msc.bridge.LocalPlayerGateway;
import dev.msc.bridge.RemoteSessions;
import dev.msc.i18n.Lang;
import dev.msc.protocol.MinecraftVersions;
import dev.msc.protocol.ProtocolVersion;
import dev.msc.remote.RemoteServerEntry;
import dev.msc.server.ServerInstance;
import dev.msc.server.ServerProfile;
import dev.msc.ui.Window;
import dev.msc.util.BuildInfo;
import dev.msc.ui.screen.AccessibilitySettingsScreen;
import dev.msc.ui.screen.ClientSettingsScreen;
import dev.msc.ui.screen.ConfirmScreen;
import dev.msc.ui.screen.AvatarConfigScreen;
import dev.msc.ui.screen.AvatarManagerScreen;
import dev.msc.ui.screen.ClientVideoSettingsScreen;
import dev.msc.ui.screen.ControlsScreen;
import dev.msc.ui.screen.FocusRunScreen;
import dev.msc.ui.screen.FocusTasksScreen;
import dev.msc.ui.screen.KeysSettingsScreen;
import dev.msc.ui.screen.LanguageScreen;
import dev.msc.ui.screen.LoginOptionsScreen;
import dev.msc.ui.screen.DirectConnectScreen;
import dev.msc.ui.screen.InventoryScreen;
import dev.msc.ui.screen.MainMenuScreen;
import dev.msc.ui.screen.MenuMusicSettingsScreen;
import dev.msc.ui.screen.NotWiredScreen;
import dev.msc.ui.screen.PaperSettingsScreen;
import dev.msc.ui.screen.PlaceholderScreen;
import dev.msc.ui.screen.PauseScreen;
import dev.msc.ui.screen.PlayScreen;
import dev.msc.ui.screen.PluginScreen;
import dev.msc.ui.screen.RemoteInteractScreen;
import dev.msc.ui.screen.RemoteServerEditScreen;
import dev.msc.ui.screen.RemoteServerListScreen;
import dev.msc.ui.screen.RemoteTelemetryScreen;
import dev.msc.ui.screen.ResourcePacksScreen;
import dev.msc.ui.screen.SecuritySettingsScreen;
import dev.msc.ui.screen.ServerEditScreen;
import dev.msc.ui.screen.ServerListScreen;
import dev.msc.ui.screen.EditWorldScreen;
import dev.msc.ui.screen.CreateWorldScreen;
import dev.msc.ui.screen.WorldSelectScreen;
import dev.msc.ui.screen.SettingsScreen;
import dev.msc.ui.screen.SoundSettingsScreen;
import dev.msc.ui.screen.StorageScreen;
import dev.msc.ui.screen.VideoSettingsScreen;

/**
 * MSC 入口：默认打开自绘主界面。
 * 版面核对用的参数：`-Dmsc.ui.hidden=true` 不出窗口、`-Dmsc.ui.dump=路径` 存 PNG、
 * `-Dmsc.ui.dump-frame=N` 决定存第几帧（默认 2，第 1 帧读回来是黑的）、
 * `-Dmsc.ui.cursor=x,y` 钉住鼠标、`-Dmsc.ui.click=x,y` 合成一次点击（默认落在出图前一帧，
 * 用 `-Dmsc.ui.click-frame=N` 可以把它挪早，配 `-Dmsc.ui.frames` / `dump-frame` 拍「点过之后隔一会儿」的状态）、
 * `-Dmsc.ui.fontdump=路径` 连字形图集一起导出、
 * `-Dmsc.ui.screen=main|servers|edit|run|plugins|settings|video|access|keys|security|sound|client|music|skin|chat|language|paper|confirm|progress`
 * 直接进到指定界面、
 * `-Dmsc.server.dir` / `-Dmsc.server.jar` 决定服务端落点。
 */
public final class MscClient {
    public static void main(String[] args) {
        // 部分网络到 textures.minecraft.net 的 IPv6 不可达，Java 不会自动回退 IPv4
        System.setProperty("java.net.preferIPv4Stack", "true");
        String versionId = System.getProperty("msc.version");
        ProtocolVersion target = versionId != null
                ? MinecraftVersions.byId(versionId)
                : MinecraftVersions.DEFAULT;

        System.out.println("MSC " + BuildInfo.VERSION + " (minecraft server client)");
        System.out.println("Java   : " + System.getProperty("java.version"));
        System.out.println("Target : " + target.id() + " (protocol " + target.protocol() + ")");

        int width = Integer.getInteger("msc.ui.width", 1280);
        int height = Integer.getInteger("msc.ui.height", 720);
        ServerInstance server = new ServerInstance();
        // 焦点客户端在这里接上缝：条目勾了「自动加入」就有人 attach，没勾就只是备着
        server.setFocusGateway(new LocalPlayerGateway(server::log));
        try (Window window = Window.open(width, height)) {
            window.applyConfiguredFullscreen();
            window.push(new MainMenuScreen(server));
            openRequested(window, server);
            window.run();
        } catch (RuntimeException fatal) {
            System.err.println("[MSC] 界面起不来: " + fatal.getClass().getSimpleName() + " —— " + fatal.getMessage());
            fatal.printStackTrace();
        } finally {
            // 词条自检：跑过哪些界面、缺了哪些 key，一次说出来，不用人肉盯着截图找
            System.out.println("[MSC] 界面语言 = " + Lang.locale() + "（可用: " + Lang.available() + "）");
            if (!Lang.misses().isEmpty()) {
                System.out.println("[MSC] 缺词条 " + Lang.misses().size() + " 条: " + Lang.misses());
            }
            // 远程连接是守护线程，但退出前关一次才说得上「MSC 走的时候把会话还给了服务端」
            RemoteSessions.shared().disconnect();
            leaveServerQuietly(server);
        }
    }

    /**
     * 关窗口不等于关服务端：内嵌的服务端线程是非守护的，留着它进程就退不掉。
     * 所以这里把停服跑完，再用 halt 收尾 —— 停服之后还有线程赖着不肯死是实测过的，
     * 而那时世界数据已经落盘，halt 不会丢东西。
     */
    private static void leaveServerQuietly(ServerInstance server) {
        if (server.phase() == ServerInstance.Phase.IDLE || server.phase() == ServerInstance.Phase.STOPPED
                || server.phase() == ServerInstance.Phase.FAILED) {
            return;
        }
        System.out.println("[MSC] 窗口已关闭，正在停止内嵌服务端…");
        server.stopAndWait(150_000);
        System.out.println("[MSC] Runtime.halt(0) —— 不走 System.exit，避免被服务端残留拖住");
        System.out.flush();
        Runtime.getRuntime().halt(0);
    }

    /**
     * `-Dmsc.ui.screen=servers|edit|run|plugins|settings|language|video|access|keys|security|sound|client|music|skin|chat|paper|confirm`
     * 直接进到指定界面；远程列表那几页是 `remote`（列表）、`remoteedit`（改一条）、`remoteadd`（加一条）
     * 与 `telemetry`（远程遥测面，读的是同一条连接，没连过时满页都是「未连接」）。
     * 出图核对版面时不需要人手点进去，版面问题自己就能被复现和比对。
     */
    private static void openRequested(Window window, ServerInstance server) {
        String requested = System.getProperty("msc.ui.screen");
        if (requested == null || requested.isBlank() || "main".equals(requested)) {
            return;
        }
        switch (requested) {
            case "servers", "edit" -> {
                ServerProfile.Store store = ServerProfile.Store.open();
                window.push("edit".equals(requested)
                        ? new ServerEditScreen(store, null) : new ServerListScreen(store, server));
            }
            case "worldselect" -> window.push(new WorldSelectScreen(
                    ServerProfile.Store.open(), server));
            case "createworld" -> window.push(new CreateWorldScreen(
                    ServerProfile.Store.open()));
            case "editworld" -> {
                var editStore = ServerProfile.Store.open();
                var profiles = editStore.load();
                window.push(new EditWorldScreen(editStore,
                        profiles.isEmpty() ? null : profiles.get(0),
                        java.nio.file.Path.of("server/world")));
            }
            case "run" -> window.push(new FocusRunScreen(server));
            case "focustasks" -> window.push(new FocusTasksScreen(server));
            case "remote" -> window.push(new RemoteServerListScreen(RemoteServerEntry.Store.open()));
            case "remoteedit" -> {
                // 出图要拍到「改一条」那一面：home 里已有条目就编辑第一条，空着才新建
                dev.msc.remote.RemoteServerEntry.Store remotes = dev.msc.remote.RemoteServerEntry.Store.open();
                java.util.List<dev.msc.remote.RemoteServerEntry> seeded = remotes.load();
                window.push(new RemoteServerEditScreen(remotes, seeded.isEmpty() ? null : seeded.get(0)));
            }
            case "remoteadd" -> window.push(new RemoteServerEditScreen(
                    dev.msc.remote.RemoteServerEntry.Store.open(), null));
            case "telemetry" -> window.push(new RemoteTelemetryScreen(RemoteSessions.shared()));
            case "interact" -> window.push(new RemoteInteractScreen(RemoteSessions.shared().connection()));
            case "play" -> window.push(new PlayScreen(server));
            case "plugins" -> window.push(new PluginScreen(server));
            case "settings" -> window.push(new SettingsScreen());
            case "controls" -> window.push(new ControlsScreen());
            case "clientvideo" -> window.push(new ClientVideoSettingsScreen());
            case "avatarmanager" -> window.push(new AvatarManagerScreen(null, server));
            case "avatarconfig" -> window.push(new AvatarConfigScreen(null, server));
            case "login" -> window.push(new LoginOptionsScreen());
            case "inventory" -> window.push(new InventoryScreen(1));
            case "survival" -> window.push(new InventoryScreen(0));
            case "pause" -> window.push(new PauseScreen(null, null));
            case "direct" -> window.push(new DirectConnectScreen(
                    dev.msc.remote.RemoteServerEntry.Store.open(), null));
            case "storage" -> window.push(new StorageScreen());
            case "packs" -> window.push(new ResourcePacksScreen(false));
            case "gamepacks" -> window.push(new ResourcePacksScreen(true));
            case "language" -> window.push(new LanguageScreen());
            case "video" -> window.push(new VideoSettingsScreen());
            case "access" -> window.push(new AccessibilitySettingsScreen());
            case "keys" -> window.push(new KeysSettingsScreen());
            case "security" -> window.push(new SecuritySettingsScreen());
            // 这两个名字对不上页名是故意的：sound/music 是类名的历史叫法，页面标题跟着入口走（见各自的 javadoc）
            case "sound" -> window.push(new SoundSettingsScreen());
            case "client" -> window.push(new ClientSettingsScreen());
            case "music" -> window.push(new MenuMusicSettingsScreen());
            case "skin" -> window.push(new NotWiredScreen("skin.title", "skin.note", "notice.notwired.skin"));
            case "chat" -> window.push(new NotWiredScreen("chat.title", "chat.note", "notice.notwired.chat"));
            case "paper" -> window.push(new PaperSettingsScreen(new ServerProfile()));
            case "confirm" -> window.push(new ConfirmScreen(Lang.t("confirm.quit.title"),
                    Lang.t("confirm.quit.body"), Lang.t("confirm.quit.yes"), () -> {
                    }));
            case "danger" -> window.push(ConfirmScreen.danger(() -> {
            }));
            case "progress" -> window.push(new PlaceholderScreen("进度条样式预览",
                    "样式预览：原版紫条，上半作底槽、下半作填充"));
            default -> System.err.println("[MSC] 未知界面名 msc.ui.screen=" + requested + "，停在主界面");
        }
    }
}
