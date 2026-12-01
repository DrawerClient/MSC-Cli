package dev.msc.protocol;

import java.util.UUID;

import dev.msc.bridge.RemoteConnection;
import dev.msc.remote.RemoteServerEntry;

/**
 * 「凑活能进任何服务端」这一条路的端到端验收探针：拿一条身份真连一台真服务端，
 * 把 MSC 自己看到的每一行原话打出来 —— 握手走到哪一步、AES 装没装上、会话服务器认不认、
 * 最后进没进 play。
 *
 * 探针**不读设置页、不碰本机存着的账号**：身份全部从命令行拼，跑一次不需要先登录过什么，
 * 也不会把人家的会话文件带进来。走的是 {@link RemoteConnection#join} 这一条生产路径，
 * 和界面「加入服务器 / 直接连接」点下去之后跑的是同一段代码。
 *
 * 参数：
 * <ul>
 *   <li>{@code -Dmsc.probe.host} / {@code -Dmsc.probe.port} —— 目标机器，默认 {@code 127.0.0.1:25599}；</li>
 *   <li>{@code -Dmsc.probe.identity=drawer|offline|microsoft} —— 用哪种身份，默认 drawer；</li>
 *   <li>{@code -Dmsc.probe.name} / {@code -Dmsc.probe.uuid} / {@code -Dmsc.probe.token}
 *       / {@code -Dmsc.probe.api} —— 身份的四样（api 只 drawer 用，是会话服务器的根地址）；</li>
 *   <li>{@code -Dmsc.probe.hold} —— 进 play 之后把会话留几秒（默认 6），期间发一句聊天；
 *       0 就立刻断开；</li>
 *   <li>{@code -Dmsc.probe.chat} —— 那句聊天说什么，默认 {@code hello from MSC probe}。</li>
 * </ul>
 */
public final class OnlineLoginProbe {

    public static void main(String[] args) {
        String host = System.getProperty("msc.probe.host", "127.0.0.1");
        int port = Integer.getInteger("msc.probe.port", 25599);
        ClientSession identity = identity();
        RemoteConnection connection = new RemoteConnection(line -> System.out.println("[验收] " + line));
        RemoteServerEntry entry = new RemoteServerEntry("验收目标", host, port);

        System.out.println("[验收] 目标 " + entry.address() + " 身份种类 " + identity.kind());
        String outcome = connection.join(entry, null, identity);
        System.out.println("[验收] join 返回 = " + outcome);
        System.out.println("[验收] 身份 = " + connection.identityLine());
        System.out.println("[验收] 加密 = " + connection.encryptionLine());
        System.out.println("[验收] 状态 = " + connection.describe());

        int hold = Integer.getInteger("msc.probe.hold", 6);
        if (connection.connected()) {
            System.out.println("[验收] 聊天 = " + connection.sendChat(System.getProperty("msc.probe.chat",
                    "hello from MSC probe")));
            sleep(hold * 1000L);
            System.out.println("[验收] 位置 = " + connection.positionLine());
            System.out.println("[验收] 会话 = " + connection.sessionLine());
            for (String line : connection.packetCountLines(8)) {
                System.out.println("[验收] 包计数 " + line);
            }
        }
        System.out.println("[验收] 断开 = " + connection.disconnect());
        System.out.flush();
        // 服务端那边的收尾线程不归探针管，跑完就退出，别把人家的终端挂住
        Runtime.getRuntime().halt(0);
    }

    /** 命令行拼身份：缺哪一样就照实缺着，探针不替谁编一个 token 出来。 */
    private static ClientSession identity() {
        String kind = System.getProperty("msc.probe.identity", "drawer");
        String name = System.getProperty("msc.probe.name", "MSCProbe");
        if ("offline".equals(kind)) {
            return ClientSession.offline(name);
        }
        String uuid = System.getProperty("msc.probe.uuid", "");
        String token = System.getProperty("msc.probe.token", "");
        UUID parsed = uuid.isBlank() ? ClientSession.offlineUuid(name) : UUID.fromString(uuid);
        return "microsoft".equals(kind)
                ? ClientSession.microsoft(name, parsed, token)
                : ClientSession.drawer(name, parsed, token,
                        System.getProperty("msc.probe.api", "http://127.0.0.1:8765"));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private OnlineLoginProbe() {
    }
}
