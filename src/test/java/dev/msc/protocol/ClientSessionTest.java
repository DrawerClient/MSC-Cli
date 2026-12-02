package dev.msc.protocol;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 身份那三条：UUID 怎么算、去哪台会话服务器、有没有凭据。
 *
 * 离线 UUID 必须和服务端算的是同一个，否则同一个名字在离线服上每次进来都是新号。
 * 服务端那侧的算法（1.21.11 的 {@code UUIDUtil.createOfflinePlayerUUID}）是
 * {@code UUID.nameUUIDFromBytes(("OfflinePlayer:" + 名字).getBytes(UTF_8))}，
 * 这里把它按 MD5 + 版本位/变体位自己摆一遍当对照，不复用 {@link ClientSession} 的那一行。
 */
class ClientSessionTest {
    @Test
    void offlineUuidFollowsTheServersOwnFormula() throws Exception {
        for (String name : new String[] {"MSC 测试员", "Notch", "a"}) {
            assertEquals(offlineUuidTheLongWay(name), ClientSession.offlineUuid(name),
                    "离线 UUID 和服务端算的不是同一个，名字「" + name + "」每次进来都会是新号");
        }
    }

    /** 照 nameUUIDFromBytes 的规矩摆：MD5、版本号置 3、变体位置 10xx。 */
    private static UUID offlineUuidTheLongWay(String name) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5")
                .digest(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        digest[6] = (byte) (digest[6] & 0x0F | 0x30);
        digest[8] = (byte) (digest[8] & 0x3F | (byte) 0x80);
        long high = 0;
        long low = 0;
        for (int index = 0; index < 8; index++) {
            high = high << 8 | digest[index] & 0xFFL;
            low = low << 8 | digest[index + 8] & 0xFFL;
        }
        return new UUID(high, low);
    }

    @Test
    void offlineIdentityHasNoCredentialAndSaysSo() {
        ClientSession session = ClientSession.offline("MSC 测试员");
        assertEquals(ClientSession.OFFLINE, session.kind());
        assertFalse(session.online(), "离线身份不该被当成有凭据");
        assertEquals("", session.accessToken());
        assertTrue(session.describe().contains("离线身份"), session.describe());
        assertTrue(session.describe().contains("无会话凭据"), session.describe());
    }

    @Test
    void microsoftIdentityGoesToMojang() {
        UUID profile = UUID.randomUUID();
        ClientSession session = ClientSession.microsoft("MSC 测试员", profile, "token-abcdef");
        assertTrue(session.online());
        assertEquals(ClientSession.MOJANG_SESSION_SERVER, session.sessionServerBase());
        assertEquals(profile, session.uuid(), "login start 报的 uuid 必须是登录拿到那一条，不是按名字算的");
        assertTrue(session.describe().contains("Microsoft"), session.describe());
    }

    /** Drawer 的会话服务器挂在 Drawer API 根地址下的 {@code /sessionserver}，与 authlib-injector 的口径一致。 */
    @Test
    void drawerIdentityGoesToTheDrawerSessionServer() {
        UUID profile = UUID.randomUUID();
        ClientSession session = ClientSession.drawer("MSC 测试员", profile, "token-abcdef",
                "http://127.0.0.1:8765");
        assertTrue(session.online());
        assertEquals("http://127.0.0.1:8765/sessionserver", session.sessionServerBase());
        assertEquals(profile, session.uuid());
        assertTrue(session.describe().contains("Drawer"), session.describe());
    }

    /** 根地址末尾几条斜杠、甚至没填，都不能拼出 {@code //sessionserver} 这种服务端认不出的地址。 */
    @Test
    void drawerRootAddressIsTrimmedBeforeAppending() {
        assertEquals("/sessionserver", ClientSession.drawer("n", UUID.randomUUID(), "t", "///").sessionServerBase());
        assertEquals("/sessionserver",
                ClientSession.drawer("n", UUID.randomUUID(), "t", null).sessionServerBase());
    }
}
