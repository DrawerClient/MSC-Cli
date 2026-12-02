package dev.msc.util;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;

/**
 * 测试里「这个端口上没人听」该用的端口号。
 *
 * 拿固定号（比如 25599）等于把用例和「本机这会儿没开服」绑在一起：使用者自己起一台服、
 * 或跑一次端到端验收，四条只断「拒绝连接」的用例就一起红。所以向系统要一个刚释放的临时端口，
 * 只绑回环，不碰任何外部机器。
 */
public final class DeadPort {

    /** 先占一个系统挑的回环端口，再立刻放掉，返回那个号。 */
    public static int free() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException failed) {
            throw new IllegalStateException("回环上拿不到一个临时端口，测试没法假装「没人听」", failed);
        }
    }

    private DeadPort() {
    }
}
