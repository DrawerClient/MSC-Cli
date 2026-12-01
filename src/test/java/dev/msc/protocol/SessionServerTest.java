package dev.msc.protocol;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话服务器那一问对着**回环上的假服务器**验：URL 路径、字段名、uuid 写法、状态码怎么判，
 * 这三样错了真服只会回一句 Failed to verify username!，看不出是哪一步偏了。
 *
 * 字段形状照 authlib 7.0.61 的 {@code JoinMinecraftServerRequest}（{@code accessToken} /
 * {@code selectedProfile} / {@code serverId}），{@code selectedProfile} 是 UUID 经
 * {@code UUIDTypeAdapter} 出的 **无连字符** 串 —— MSC 自己的 Drawer 服务端也按这一口径收。
 */
class SessionServerTest {
    @Test
    void joinPostsTheAuthlibShapedBodyToTheJoinPath() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        HttpServer server = start(exchange -> {
            path.set(exchange.getRequestURI().getPath());
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            body.set(read(exchange.getRequestBody()));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        try {
            UUID profile = UUID.fromString("9f1c2b3a-4d5e-6f70-8192-a3b4c5d6e7f8");
            SessionServer.Outcome outcome = SessionServer.join(base(server), "token-abcdef", profile, "1a2b3c");
            assertTrue(outcome.ok(), "join 该认下来：" + outcome.error());
            assertEquals(204, outcome.status());
            assertNull(outcome.error());
            assertEquals("/sessionserver/session/minecraft/join", path.get());
            assertEquals("application/json", contentType.get());

            JsonObject json = JsonParser.parseString(body.get()).getAsJsonObject();
            assertEquals("token-abcdef", json.get("accessToken").getAsString());
            assertEquals("1a2b3c", json.get("serverId").getAsString());
            assertEquals("9f1c2b3a4d5e6f708192a3b4c5d6e7f8", json.get("selectedProfile").getAsString(),
                    "authlib 出的是无连字符的 uuid，带连字符的写法服务端那侧按 compact 解析会直接拒");
            assertTrue(json.get("requestUser").getAsBoolean());
        } finally {
            server.stop(0);
        }
    }

    /** 会话服务器拒绝时把原话带回去，界面才有话可说；判失败只看状态码，不猜正文。 */
    @Test
    void refusalKeepsTheStatusAndTheRawBody() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        HttpServer server = start(exchange -> {
            path.set(exchange.getRequestURI().getPath());
            byte[] answer = "No characters matching the pattern".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            exchange.sendResponseHeaders(400, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        try {
            SessionServer.Outcome outcome = SessionServer.join(base(server), "token", UUID.randomUUID(), "hash");
            assertFalse(outcome.ok());
            assertEquals(400, outcome.status());
            assertTrue(outcome.error().contains("HTTP 400"), outcome.error());
            assertTrue(outcome.error().contains("No characters matching the pattern"),
                    "失败原话没带回来，界面只能编一句：\n" + outcome.error());
            assertEquals("/sessionserver/session/minecraft/join", path.get());
        } finally {
            server.stop(0);
        }
    }

    /** hasJoined 是 GET，三个查询参数都得 urlencode（服务器名里带空格是常事）。 */
    @Test
    void hasJoinedSendsTheQueryAsEncodedParameters() throws Exception {
        AtomicReference<URI> requested = new AtomicReference<>();
        HttpServer server = start(exchange -> {
            requested.set(exchange.getRequestURI());
            byte[] answer = "{\"id\":\"ab\",\"name\":\"MSC 测试员\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        try {
            SessionServer.Outcome outcome = SessionServer.hasJoined(base(server), "带 空格 的名字", "-1a2b", "token");
            assertTrue(outcome.ok());
            assertTrue(outcome.body().contains("MSC 测试员"), outcome.body());
            URI uri = requested.get();
            assertEquals("/sessionserver/session/minecraft/hasJoined", uri.getPath());
            String query = uri.getRawQuery();
            assertTrue(query.contains("username=") && query.contains("serverId=-1a2b")
                    && query.contains("accessToken=token"), query);
            assertTrue(query.contains("%20") || query.contains("+"),
                    "名字里的空格没编码，服务端解出来就断了：" + query);
        } finally {
            server.stop(0);
        }
    }

    /** 没地址、没凭据这两种情形根本不该出门问，当场把话说清。 */
    @Test
    void refusesWithoutTouchingTheNetwork() {
        SessionServer.Outcome noBase = SessionServer.join("", "token", UUID.randomUUID(), "hash");
        assertFalse(noBase.ok());
        assertEquals("没有会话服务器地址", noBase.error());

        SessionServer.Outcome noToken = SessionServer.join("https://sessionserver.mojang.com", "  ",
                UUID.randomUUID(), "hash");
        assertFalse(noToken.ok());
        assertEquals("没有会话凭据，会话服务器无从验证", noToken.error());
    }

    /** 连不上的会话服务器要给出可读的一句，而不是一路抛到界面上变成「连接失败」。 */
    @Test
    void unreachableServerIsReportedNotThrown() {
        SessionServer.Outcome outcome = SessionServer.join("http://127.0.0.1:1/sessionserver", "token",
                UUID.randomUUID(), "hash");
        assertFalse(outcome.ok());
        assertNotNull(outcome.error());
        assertTrue(outcome.error().contains("join") || outcome.error().contains("POST"), outcome.error());
    }

    // ------------------------------------------------------------------ 工具

    private interface Handler {
        void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException;
    }

    private static HttpServer start(Handler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sessionserver", exchange -> handler.handle(exchange));
        server.start();
        return server;
    }

    private static String base(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/sessionserver";
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        byte[] window = new byte[4096];
        for (; ; ) {
            int read = in.read(window);
            if (read < 0) {
                return sink.toString(StandardCharsets.UTF_8);
            }
            sink.write(window, 0, read);
        }
    }
}
