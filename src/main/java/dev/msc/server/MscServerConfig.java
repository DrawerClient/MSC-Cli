package dev.msc.server;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * 「服务器运行」模式的服务端配置。这里的每一项都应当能在界面上控制，不做隐藏默认值。
 *
 * @param serverDir            Paper 运行目录（cache/、libraries/、plugins/、server.properties 都在这里）
 * @param bundleJar            paperclip bundle jar 路径
 * @param port                 server.properties 里的 server-port；焦点客户端连的就是这个口
 * @param onlineMode           false 才能让本机焦点玩家用离线身份进服
 * @param enforceSecureProfile 1.21.x 默认 true，会让未签名聊天被拒，自研客户端必须能关掉它
 * @param motd                 server.properties 里的 motd，null 表示不改
 * @param gameMode             server.properties 里的 gamemode（survival/creative/adventure/spectator），
 *                             服务端设置界面里那一项就是它；null 表示不改
 * @param options              服务端设置页上其余那些 server.properties 项，键即文件里的键名；
 *                             原样写下去，空白项不写（让服务端用自己的默认）
 */
public record MscServerConfig(
        Path serverDir,
        Path bundleJar,
        int port,
        boolean onlineMode,
        boolean enforceSecureProfile,
        String motd,
        String gameMode,
        Map<String, String> options
) {
    /** 上面几个字段各占一行，附加项不许越过去改写它们 —— 那会让界面和日志对不上。 */
    public Set<String> ownedKeys() {
        return Set.of("server-port", "online-mode", "enforce-secure-profile", "motd", "gamemode");
    }
}
