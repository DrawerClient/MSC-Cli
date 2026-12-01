package dev.msc.bridge;

import dev.msc.remote.RemotePing;
import dev.msc.remote.RemoteServerEntry;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 万用客户端这一半的进程内单例：同一时刻只留一根远程连接。
 *
 * 为什么要限一根：两条连接各自排队、各自回心跳，遥测页上「当前位置」「会话计数」就成了两条流的混合数，
 * 读出来也解释不了。换目标要先断开，界面把这一条写在按钮气泡里。
 *
 * {@link #connect} 不在调用线程上跑 socket：{@link RemoteConnection#join} 要问 status、要握手、
 * 要一路走到 play，界面线程等这几秒只会变成一次冻住的画面。活儿交给一条一次性线程，
 * 状态由 {@link RemoteConnection} 自己一步步改，遥测页直接读它，不需要等返回值。
 */
public final class RemoteSessions {
    private static final RemoteSessions SHARED = new RemoteSessions();

    private final RemoteConnection connection = new RemoteConnection(RemoteSessions::stdout);
    /** 正在连接的次数：非零时「加入服务器」禁着，免得连点两下开出两根连接。 */
    private final AtomicInteger connecting = new AtomicInteger();

    private RemoteSessions() {
    }

    public static RemoteSessions shared() {
        return SHARED;
    }

    /** 遥测页读的就是这一个对象；没连过时它也只说实话，不会抛。 */
    public RemoteConnection connection() {
        return connection;
    }

    public boolean busy() {
        return connecting.get() > 0;
    }

    /**
     * 后台连一台远程机器（离线身份）。返回的是「排没排上这次连接」，进没进 play 回来看
     * {@link RemoteConnection#describe()}。
     *
     * @param reading 列表页已有的 status 读数；null 就让它自己再问一次
     */
    public String connect(RemoteServerEntry entry, RemotePing reading, String playerName) {
        return connect(entry, reading, dev.msc.protocol.ClientSession.offline(
                playerName == null || playerName.isBlank() ? "MSC" : playerName.trim()));
    }

    /**
     * 带身份的那一条：界面把设置页那一档拼好的 {@link dev.msc.protocol.ClientSession} 递进来，
     * 服务端要加密握手时拿去 join 会话服务器的就是它。
     */
    public String connect(RemoteServerEntry entry, RemotePing reading,
                          dev.msc.protocol.ClientSession identity) {
        if (connection.connected()) {
            return "远程客户端已连着 " + connection.targetLine() + "；换目标请先在遥测页点「断开」";
        }
        if (busy()) {
            return "上一次连接还在跑，请等它出结果";
        }
        if (entry == null || entry.host().isBlank()) {
            return "远程客户端未连接：条目未填写地址，无可连接目标";
        }
        connecting.incrementAndGet();
        Thread thread = new Thread(() -> {
            try {
                System.out.println("[MSC] [远程] " + connection.join(entry, reading, identity));
            } catch (Throwable failure) {
                System.out.println("[MSC] [远程] 连接流程出错：" + failure.getClass().getSimpleName()
                        + ": " + failure.getMessage());
            } finally {
                connecting.decrementAndGet();
            }
        }, "msc-remote-join");
        thread.setDaemon(true);
        thread.start();
        return "连接已排队：" + entry.displayName() + " - " + entry.address() + " - " + identity.describe();
    }

    public String disconnect() {
        return connection.disconnect();
    }

    /** 日志同时进 stdout（全量）与连接自己的日志环（界面显示最后这些）。 */
    private static void stdout(String line) {
        System.out.println("[MSC] " + line);
    }
}
