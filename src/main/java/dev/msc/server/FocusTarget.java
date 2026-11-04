package dev.msc.server;

/**
 * 焦点玩家要连上去，需要的全部已知条件。
 *
 * 这是「服务端模块」交给「焦点客户端」的唯一一份数据：客户端不需要知道 MSC 内部
 * 怎么起的服务端，只要拿 host/port 走协议，或拿 serverLoader + nmsServer 走对象通道。
 * 两条路都留在这一个类型里，接哪条都不必改服务端模块。
 */
public record FocusTarget(String host,
                          int port,
                          String playerName,
                          String gameMode,
                          boolean onlineMode,
                          boolean enforceSecureProfile,
                          boolean temporaryOp,
                          String serverVersion,
                          ClassLoader serverLoader,
                          Object nmsServer) {

    /** 给日志和界面用的一行话，把「能连」和「连不上」的关键条件都摆出来。 */
    public String describe() {
        return host + ":" + port + " 玩家 " + playerName + "（" + gameMode
                + "，在线验证 " + (onlineMode ? "开" : "关")
                + "，强制签名 " + (enforceSecureProfile ? "开" : "关")
                + "，临时提权 " + (temporaryOp ? "开" : "关")
                + "，服务端 " + (serverVersion == null ? "?" : serverVersion)
                + "，" + (nmsServer == null ? "无 NMS 句柄" : "已带 NMS 句柄") + "）";
    }
}
