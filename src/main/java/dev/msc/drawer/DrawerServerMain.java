package dev.msc.drawer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * MSC Drawer 账号 API 的轻量实现：JDK HttpServer + SQLite。
 * 生产环境应放在 TLS 反向代理后；本类不处理 TLS。
 */
public final class DrawerServerMain {
    private static final Gson GSON = new Gson();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();
    private static final long TOKEN_TTL_MS = 7L * 24 * 60 * 60 * 1000;
    private static final Map<String, long[]> RATE = new ConcurrentHashMap<>();

    private final Connection db;
    private final byte[] secret;
    private final int port;
    private final String bindHost;
    private final Path dbFile;
    private final java.security.KeyPair yggKey;

    private DrawerServerMain(Connection db, byte[] secret, int port, String bindHost, Path dbFile,
                             java.security.KeyPair yggKey) {
        this.db = db;
        this.secret = secret;
        this.port = port;
        this.bindHost = bindHost;
        this.dbFile = dbFile;
        this.yggKey = yggKey;
    }

    public static void main(String[] args) throws Exception {
        Path base = Path.of(System.getProperty("drawer.home",
                System.getProperty("user.home") + "/.msc/drawer"));
        Files.createDirectories(base);
        Class.forName("org.sqlite.JDBC");
        Path dbFile = base.resolve("drawer.db");
        Connection db = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
        init(db);
        Path secretFile = base.resolve("drawer-secret.key");
        byte[] secret;
        if (Files.isRegularFile(secretFile)) {
            secret = Base64.getDecoder().decode(Files.readString(secretFile).trim());
        } else {
            secret = new byte[32];
            RANDOM.nextBytes(secret);
            Files.writeString(secretFile, Base64.getEncoder().encodeToString(secret));
        }
        int port = Integer.parseInt(System.getenv().getOrDefault("DRAWER_PORT", "8765"));
        // 账号 API 只管本机那台 authlib-injector，默认只听回环；要让局域网别台机器也能用，显式写 DRAWER_BIND
        String bindHost = System.getenv().getOrDefault("DRAWER_BIND", "127.0.0.1");
        java.security.KeyPair yggKey = loadYggKey(base);
        DrawerServerMain app = new DrawerServerMain(db, secret, port, bindHost, dbFile, yggKey);
        app.start();
    }

    private static void init(Connection db) throws SQLException {
        db.createStatement().executeUpdate("""
                CREATE TABLE IF NOT EXISTS accounts(
                  id TEXT PRIMARY KEY,
                  username TEXT NOT NULL UNIQUE COLLATE NOCASE,
                  display_name TEXT NOT NULL,
                  password_hash TEXT NOT NULL DEFAULT '',
                  salt TEXT NOT NULL DEFAULT '',
                  email TEXT NOT NULL DEFAULT '',
                  msa_uuid TEXT NOT NULL DEFAULT '',
                  created_at INTEGER NOT NULL,
                  status TEXT NOT NULL DEFAULT 'active'
                )""");
        for (String sql : new String[]{
                "ALTER TABLE accounts ADD COLUMN cape_png BLOB",
                "ALTER TABLE accounts ADD COLUMN skin_png BLOB",
                "ALTER TABLE accounts ADD COLUMN slim INTEGER NOT NULL DEFAULT 0"}) {
            try {
                db.createStatement().executeUpdate(sql);
            } catch (SQLException ignored) {
                // 已存在
            }
        }
        db.createStatement().executeUpdate(
                "CREATE UNIQUE INDEX IF NOT EXISTS idx_accounts_msa ON accounts(msa_uuid) WHERE msa_uuid <> ''");
        db.createStatement().executeUpdate("""
                CREATE TABLE IF NOT EXISTS room_members(
                  room_code TEXT NOT NULL,
                  account_id TEXT NOT NULL,
                  joined_at INTEGER NOT NULL,
                  PRIMARY KEY(room_code, account_id)
                )""");
        db.createStatement().executeUpdate("""
                CREATE TABLE IF NOT EXISTS ygg_sessions(
                  server_id TEXT PRIMARY KEY,
                  account_id TEXT NOT NULL,
                  created_at INTEGER NOT NULL
                )""");
        db.createStatement().executeUpdate("""
                CREATE TABLE IF NOT EXISTS rooms(
                  code TEXT PRIMARY KEY,
                  host_id TEXT NOT NULL,
                  host_name TEXT NOT NULL,
                  name TEXT NOT NULL,
                  address TEXT NOT NULL,
                  version TEXT NOT NULL DEFAULT '',
                  created_at INTEGER NOT NULL,
                  expires_at INTEGER NOT NULL
                )""");
    }

    private void start() throws IOException {
        InetSocketAddress bind = new InetSocketAddress(bindHost, port);
        if (bind.getAddress() == null) {
            throw new IOException("DRAWER_BIND=" + bindHost + " 解不出地址，服务没起");
        }
        HttpServer server = HttpServer.create(bind, 0);
        server.createContext("/v1/health", this::health);
        server.createContext("/v1/accounts/register", this::register);
        server.createContext("/v1/accounts/login", this::login);
        server.createContext("/v1/accounts/register/msa", this::registerMsa);
        server.createContext("/v1/accounts/me", this::me);
        server.createContext("/v1/accounts/cape", this::cape);
        server.createContext("/v1/accounts/skin", this::skin);
        server.createContext("/v1/accounts/refresh", this::refresh);
        server.createContext("/v1/accounts/profile/", this::publicProfile);
        server.createContext("/v1/accounts/by-name/", this::byName);
        server.createContext("/v1/textures/", this::texture);
        server.createContext("/", this::yggdrasilRoot);
        server.createContext("/authserver/authenticate", this::yggAuthenticate);
        server.createContext("/authserver/refresh", this::yggRefresh);
        server.createContext("/authserver/validate", this::yggValidate);
        server.createContext("/authserver/invalidate", this::yggNoContent);
        server.createContext("/authserver/signout", this::yggNoContent);
        server.createContext("/sessionserver/session/minecraft/join", this::yggJoin);
        server.createContext("/sessionserver/session/minecraft/hasJoined", this::yggHasJoined);
        server.createContext("/sessionserver/session/minecraft/profile/", this::yggProfile);
        server.createContext("/api/profiles/minecraft", this::yggProfiles);
        server.createContext("/v1/rooms", this::rooms);
        server.createContext("/v1/rooms/", this::roomByCode);
        server.start();
        System.out.println("[Drawer] listening on http://" + bindHost + ":" + port + " db="
                + dbFile.toAbsolutePath());
    }

    private void health(HttpExchange ex) throws IOException {
        write(ex, 200, Map.of("ok", true));
    }

    private void register(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        if (!"POST".equals(ex.getRequestMethod())) {
            writeError(ex, 405, "method not allowed");
            return;
        }
        JsonObject body = body(ex);
        String username = str(body, "username").trim();
        String password = str(body, "password");
        String email = str(body, "email").trim();
        if (!username.matches("[A-Za-z0-9_]{3,16}")) {
            writeError(ex, 400, "用户名需为 3-16 位字母、数字或下划线");
            return;
        }
        if (password.length() < 8) {
            writeError(ex, 400, "密码至少 8 位");
            return;
        }
        if (!rate(ex)) {
            writeError(ex, 429, "请求过于频繁，请稍后再试");
            return;
        }
        try {
            if (findByUsername(username) != null) {
                writeError(ex, 409, "用户名已被占用");
                return;
            }
            String id = UUID.randomUUID().toString();
            byte[] salt = new byte[16];
            RANDOM.nextBytes(salt);
            try (PreparedStatement ps = db.prepareStatement(
                    "INSERT INTO accounts(id,username,display_name,password_hash,salt,email,created_at) "
                            + "VALUES(?,?,?,?,?,?,?)")) {
                ps.setString(1, id);
                ps.setString(2, username);
                ps.setString(3, username);
                ps.setString(4, hash(password, salt));
                ps.setString(5, Base64.getEncoder().encodeToString(salt));
                ps.setString(6, email);
                ps.setLong(7, System.currentTimeMillis());
                ps.executeUpdate();
            }
            write(ex, 200, session(id, username, username, email, ""));
        } catch (Exception failure) {
            writeError(ex, 500, "注册失败：" + failure.getMessage());
        }
    }

    private void login(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        if (!"POST".equals(ex.getRequestMethod())) {
            writeError(ex, 405, "method not allowed");
            return;
        }
        JsonObject body = body(ex);
        String username = str(body, "username").trim();
        String password = str(body, "password");
        try {
            Row row = findByUsername(username);
            if (row == null || row.passwordHash().isEmpty()
                    || !hash(password, Base64.getDecoder().decode(row.salt()))
                    .equals(row.passwordHash())) {
                writeError(ex, 401, "账号不存在或密码错误");
                return;
            }
            write(ex, 200, session(row.id(), row.username(), row.displayName(), row.email(),
                    row.msaUuid()));
        } catch (Exception failure) {
            writeError(ex, 500, "登录失败：" + failure.getMessage());
        }
    }

    private void registerMsa(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        if (!"POST".equals(ex.getRequestMethod())) {
            writeError(ex, 405, "method not allowed");
            return;
        }
        JsonObject body = body(ex);
        String accessToken = str(body, "accessToken");
        if (accessToken.isBlank()) {
            writeError(ex, 400, "缺少 Microsoft access token");
            return;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("https://api.minecraftservices.com/minecraft/profile"))
                    .header("Authorization", "Bearer " + accessToken)
                    .timeout(Duration.ofSeconds(15)).GET().build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                writeError(ex, 401, "Microsoft/Minecraft 身份验证失败");
                return;
            }
            JsonObject profile = JsonParser.parseString(response.body()).getAsJsonObject();
            String msaUuid = profile.get("id").getAsString();
            String msaName = profile.get("name").getAsString();
            Row linked = findByMsa(msaUuid);
            if (linked != null) {
                write(ex, 200, session(linked.id(), linked.username(), linked.displayName(),
                        linked.email(), linked.msaUuid()));
                return;
            }
            String username = str(body, "username").trim();
            if (!username.matches("[A-Za-z0-9_]{3,16}")) {
                username = msaName.replaceAll("[^A-Za-z0-9_]", "_");
                if (username.length() < 3) username = "Player_" + username;
                if (username.length() > 16) username = username.substring(0, 16);
            }
            String unique = username;
            int suffix = 1;
            while (findByUsername(unique) != null) {
                String tail = String.valueOf(suffix++);
                unique = (username.length() + tail.length() > 16
                        ? username.substring(0, 16 - tail.length()) : username) + tail;
            }
            String id = UUID.randomUUID().toString();
            try (PreparedStatement ps = db.prepareStatement(
                    "INSERT INTO accounts(id,username,display_name,msa_uuid,created_at) VALUES(?,?,?,?,?)")) {
                ps.setString(1, id);
                ps.setString(2, unique);
                ps.setString(3, msaName);
                ps.setString(4, msaUuid);
                ps.setLong(5, System.currentTimeMillis());
                ps.executeUpdate();
            }
            write(ex, 200, session(id, unique, msaName, "", msaUuid));
        } catch (Exception failure) {
            writeError(ex, 500, "Microsoft 注册失败：" + failure.getMessage());
        }
    }

    private void cape(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        if (!"POST".equals(ex.getRequestMethod())) {
            writeError(ex, 405, "method not allowed");
            return;
        }
        Claims claims = verify(bearer(ex));
        if (claims == null) {
            writeError(ex, 401, "未登录或登录已过期");
            return;
        }
        JsonObject body = body(ex);
        try {
            byte[] png = Base64.getDecoder().decode(str(body, "png"));
            if (png.length == 0 || png.length > 256_000) {
                writeError(ex, 400, "披风文件过大或为空");
                return;
            }
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(
                    new java.io.ByteArrayInputStream(png));
            if (image == null || image.getWidth() != 64 || image.getHeight() != 32) {
                writeError(ex, 400, "披风必须是 64x32 PNG");
                return;
            }
            try (PreparedStatement ps = db.prepareStatement(
                    "UPDATE accounts SET cape_png = ? WHERE id = ?")) {
                ps.setBytes(1, png);
                ps.setString(2, claims.sub());
                ps.executeUpdate();
            }
            write(ex, 200, Map.of("ok", true));
        } catch (Exception failure) {
            writeError(ex, 400, "披风保存失败：" + failure.getMessage());
        }
    }

    private void skin(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        if (!"POST".equals(ex.getRequestMethod())) {
            writeError(ex, 405, "method not allowed");
            return;
        }
        Claims claims = verify(bearer(ex));
        if (claims == null) {
            writeError(ex, 401, "未登录或登录已过期");
            return;
        }
        JsonObject body = body(ex);
        try {
            byte[] png = Base64.getDecoder().decode(str(body, "png"));
            if (png.length == 0 || png.length > 128_000) {
                writeError(ex, 400, "皮肤文件过大或为空");
                return;
            }
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(
                    new java.io.ByteArrayInputStream(png));
            if (image == null || image.getWidth() != 64
                    || (image.getHeight() != 64 && image.getHeight() != 32)) {
                writeError(ex, 400, "皮肤必须是 64x64 或 64x32 PNG");
                return;
            }
            try (PreparedStatement ps = db.prepareStatement(
                    "UPDATE accounts SET skin_png = ?, slim = ? WHERE id = ?")) {
                ps.setBytes(1, png);
                ps.setInt(2, body.has("slim") && body.get("slim").getAsBoolean() ? 1 : 0);
                ps.setString(3, claims.sub());
                ps.executeUpdate();
            }
            write(ex, 200, Map.of("ok", true));
        } catch (Exception failure) {
            writeError(ex, 400, "皮肤保存失败：" + failure.getMessage());
        }
    }

    private void refresh(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        Claims claims = verify(bearer(ex));
        if (claims == null) {
            writeError(ex, 401, "未登录或登录已过期");
            return;
        }
        try {
            Row row = findById(claims.sub());
            if (row == null) {
                writeError(ex, 401, "账号不存在");
                return;
            }
            write(ex, 200, session(row.id(), row.username(), row.displayName(), row.email(),
                    row.msaUuid()));
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void publicProfile(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        String uuid = path.substring(path.lastIndexOf('/') + 1);
        try {
            if (!uuid.matches("[0-9a-fA-F-]{8,40}")) {
                writeError(ex, 400, "invalid uuid");
                return;
            }
            try (PreparedStatement ps = db.prepareStatement(
                    "SELECT username,display_name,skin_png,slim,cape_png,msa_uuid "
                            + "FROM accounts WHERE id = ?")) {
                ps.setString(1, uuid);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        writeError(ex, 404, "not found");
                        return;
                    }
                    JsonObject out = new JsonObject();
                    out.addProperty("uuid", uuid);
                    out.addProperty("username", rs.getString("username"));
                    out.addProperty("displayName", rs.getString("display_name"));
                    out.addProperty("slim", rs.getInt("slim") != 0);
                    out.addProperty("msaUuid", rs.getString("msa_uuid"));
                    byte[] skin = rs.getBytes("skin_png");
                    byte[] cape = rs.getBytes("cape_png");
                    if (skin != null) out.addProperty("skin", Base64.getEncoder().encodeToString(skin));
                    if (cape != null) out.addProperty("cape", Base64.getEncoder().encodeToString(cape));
                    write(ex, 200, out);
                }
            }
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void rooms(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        if ("GET".equals(ex.getRequestMethod())) {
            try (PreparedStatement ps = db.prepareStatement(
                    "SELECT * FROM rooms WHERE expires_at > ? ORDER BY created_at DESC LIMIT 50")) {
                ps.setLong(1, System.currentTimeMillis());
                com.google.gson.JsonArray list = new com.google.gson.JsonArray();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) list.add(roomJson(rs));
                }
                JsonObject out = new JsonObject();
                out.add("rooms", list);
                write(ex, 200, out);
            } catch (Exception failure) {
                writeError(ex, 500, failure.getMessage());
            }
            return;
        }
        if (!"POST".equals(ex.getRequestMethod())) {
            writeError(ex, 405, "method not allowed");
            return;
        }
        Claims claims = verify(bearer(ex));
        if (claims == null) {
            writeError(ex, 401, "未登录或登录已过期");
            return;
        }
        JsonObject body = body(ex);
        String name = str(body, "name").trim();
        String address = str(body, "address").trim();
        String version = str(body, "version").trim();
        if (name.isBlank() || !address.matches("[^\\s]+:[0-9]{1,5}")) {
            writeError(ex, 400, "房间名或地址无效");
            return;
        }
        try {
            String code = randomCode();
            long now = System.currentTimeMillis();
            Row account = findById(claims.sub());
            long expires = now + Math.max(5, Math.min(720, body.has("minutes")
                    ? body.get("minutes").getAsInt() : 120)) * 60_000L;
            try (PreparedStatement ps = db.prepareStatement(
                    "INSERT INTO rooms(code,host_id,host_name,name,address,version,created_at,expires_at) "
                            + "VALUES(?,?,?,?,?,?,?,?)")) {
                ps.setString(1, code);
                ps.setString(2, claims.sub());
                ps.setString(3, account == null ? "" : account.displayName());
                ps.setString(4, name);
                ps.setString(5, address);
                ps.setString(6, version);
                ps.setLong(7, now);
                ps.setLong(8, expires);
                ps.executeUpdate();
            }
            try (PreparedStatement member = db.prepareStatement(
                    "INSERT OR IGNORE INTO room_members(room_code,account_id,joined_at) "
                            + "VALUES(?,?,?)")) {
                member.setString(1, code);
                member.setString(2, claims.sub());
                member.setLong(3, now);
                member.executeUpdate();
            }
            com.google.gson.JsonObject out = new JsonObject();
            out.addProperty("code", code);
            out.addProperty("expiresAt", expires);
            write(ex, 200, out);
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void roomByCode(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        String[] segments = path.split("/");
        String code;
        String action = "";
        if (segments.length >= 5 && ("join".equals(segments[4]) || "members".equals(segments[4]))) {
            code = segments[3].toUpperCase();
            action = segments[4];
        } else {
            code = path.substring(path.lastIndexOf('/') + 1).toUpperCase();
        }
        if ("join".equals(action)) {
            roomJoin(ex, code);
            return;
        }
        if ("members".equals(action)) {
            roomMembers(ex, code);
            return;
        }
        if ("DELETE".equals(ex.getRequestMethod())) {
            Claims claims = verify(bearer(ex));
            if (claims == null) {
                writeError(ex, 401, "未登录或登录已过期");
                return;
            }
            try (PreparedStatement ps = db.prepareStatement(
                    "DELETE FROM rooms WHERE code = ? AND host_id = ?")) {
                ps.setString(1, code);
                ps.setString(2, claims.sub());
                ps.executeUpdate();
                write(ex, 200, Map.of("ok", true));
            } catch (Exception failure) {
                writeError(ex, 500, failure.getMessage());
            }
            return;
        }
        try (PreparedStatement ps = db.prepareStatement("SELECT * FROM rooms WHERE code = ?")) {
            ps.setString(1, code);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    writeError(ex, 404, "房间不存在或已过期");
                    return;
                }
                write(ex, 200, roomJson(rs));
            }
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void roomJoin(HttpExchange ex, String code) throws IOException {
        if (preflight(ex)) return;
        if (!"POST".equals(ex.getRequestMethod())) {
            writeError(ex, 405, "method not allowed");
            return;
        }
        Claims claims = verify(bearer(ex));
        if (claims == null) {
            writeError(ex, 401, "未登录或登录已过期");
            return;
        }
        try (PreparedStatement room = db.prepareStatement(
                "SELECT code FROM rooms WHERE code = ? AND expires_at > ?")) {
            room.setString(1, code);
            room.setLong(2, System.currentTimeMillis());
            try (ResultSet rs = room.executeQuery()) {
                if (!rs.next()) {
                    writeError(ex, 404, "房间不存在或已过期");
                    return;
                }
            }
            try (PreparedStatement ps = db.prepareStatement(
                    "INSERT OR IGNORE INTO room_members(room_code,account_id,joined_at) "
                            + "VALUES(?,?,?)")) {
                ps.setString(1, code);
                ps.setString(2, claims.sub());
                ps.setLong(3, System.currentTimeMillis());
                ps.executeUpdate();
            }
            write(ex, 200, Map.of("ok", true));
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void roomMembers(HttpExchange ex, String code) throws IOException {
        if (preflight(ex)) return;
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT a.id,a.username,a.display_name,a.msa_uuid,a.skin_png,a.cape_png "
                        + "FROM room_members m JOIN accounts a ON a.id=m.account_id "
                        + "WHERE m.room_code = ?")) {
            ps.setString(1, code);
            com.google.gson.JsonArray list = new com.google.gson.JsonArray();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    JsonObject item = new JsonObject();
                    item.addProperty("uuid", rs.getString("id"));
                    item.addProperty("name", rs.getString("username"));
                    item.addProperty("displayName", rs.getString("display_name"));
                    item.addProperty("skin", rs.getBytes("skin_png") != null);
                    item.addProperty("cape", rs.getBytes("cape_png") != null);
                    list.add(item);
                }
            }
            JsonObject out = new JsonObject();
            out.add("members", list);
            write(ex, 200, out);
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private JsonObject roomJson(ResultSet rs) throws SQLException {
        JsonObject out = new JsonObject();
        out.addProperty("code", rs.getString("code"));
        out.addProperty("hostId", rs.getString("host_id"));
        out.addProperty("hostName", rs.getString("host_name"));
        out.addProperty("name", rs.getString("name"));
        out.addProperty("address", rs.getString("address"));
        out.addProperty("version", rs.getString("version"));
        out.addProperty("expiresAt", rs.getLong("expires_at"));
        return out;
    }

    private static String randomCode() {
        String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 6; i++) out.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return out.toString();
    }

    private void byName(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        String name = java.net.URLDecoder.decode(
                path.substring(path.lastIndexOf('/') + 1), StandardCharsets.UTF_8);
        try {
            Row row = findByUsername(name);
            if (row == null) {
                writeError(ex, 404, "not found");
                return;
            }
            byte[] skin = skinBytes(row.id());
            byte[] cape = capeBytes(row.id());
            JsonObject out = new JsonObject();
            out.addProperty("uuid", row.id());
            out.addProperty("name", row.username());
            out.addProperty("displayName", row.displayName());
            out.addProperty("skin", skin != null);
            out.addProperty("cape", cape != null);
            out.addProperty("slim", slim(row.id()));
            write(ex, 200, out);
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void texture(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        String[] parts = path.split("/");
        // /v1/textures/<uuid>/<skin|cape>.png
        if (parts.length < 5) {
            writeError(ex, 404, "not found");
            return;
        }
        String uuid = parts[3];
        String kind = parts[4];
        try {
            byte[] png = kind.startsWith("cape") ? capeBytes(uuid) : skinBytes(uuid);
            if (png == null) {
                writeError(ex, 404, "not found");
                return;
            }
            String etag = "\"" + Integer.toHexString(java.util.Arrays.hashCode(png)) + "\"";
            if (etag.equals(ex.getRequestHeaders().getFirst("If-None-Match"))) {
                ex.sendResponseHeaders(304, -1);
                ex.close();
                return;
            }
            ex.getResponseHeaders().set("Content-Type", "image/png");
            ex.getResponseHeaders().set("Cache-Control", "public, max-age=3600");
            ex.getResponseHeaders().set("ETag", etag);
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
            ex.sendResponseHeaders(200, png.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(png);
            }
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private boolean slim(String id) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT slim FROM accounts WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) != 0;
            }
        }
    }

    private byte[] skinBytes(String id) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT skin_png FROM accounts WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBytes(1) : null;
            }
        }
    }

    private byte[] capeBytes(String id) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT cape_png FROM accounts WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBytes(1) : null;
            }
        }
    }

    private void yggdrasilRoot(HttpExchange ex) throws IOException {
        if (!"/".equals(ex.getRequestURI().getPath())) {
            writeError(ex, 404, "not found");
            return;
        }
        JsonObject meta = new JsonObject();
        meta.addProperty("serverName", "MSC Drawer");
        meta.addProperty("implementationName", "MSC Drawer");
        meta.addProperty("implementationVersion", "0.1.0");
        JsonObject links = new JsonObject();
        links.addProperty("homepage", "https://github.com/LimDN/MSC");
        meta.add("links", links);
        JsonObject out = new JsonObject();
        out.add("meta", meta);
        com.google.gson.JsonArray domains = new com.google.gson.JsonArray();
        domains.add("127.0.0.1");
        domains.add("localhost");
        out.add("skinDomains", domains);
        out.addProperty("signaturePublickey", publicKeyPem(yggKey));
        write(ex, 200, out);
    }

    private void yggAuthenticate(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        JsonObject body = body(ex);
        String username = str(body, "username").trim();
        String password = str(body, "password");
        try {
            Row row = findByUsername(username);
            if (row == null || row.passwordHash().isEmpty()
                    || !hash(password, Base64.getDecoder().decode(row.salt()))
                    .equals(row.passwordHash())) {
                writeError(ex, 403, "Invalid credentials. Invalid username or password.");
                return;
            }
            JsonObject out = authPayload(ex, row);
            write(ex, 200, out);
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void yggRefresh(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        JsonObject body = body(ex);
        Claims claims = verify(str(body, "accessToken"));
        if (claims == null) {
            writeError(ex, 403, "Invalid token");
            return;
        }
        try {
            Row row = findById(claims.sub());
            if (row == null) {
                writeError(ex, 403, "Invalid token");
                return;
            }
            write(ex, 200, authPayload(ex, row));
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private JsonObject authPayload(HttpExchange ex, Row row) {
        String access = token(row.id(), row.username());
        JsonObject profile = new JsonObject();
        profile.addProperty("id", row.id().replace("-", ""));
        profile.addProperty("name", row.username());
        JsonObject out = new JsonObject();
        out.addProperty("accessToken", access);
        out.addProperty("clientToken", Long.toHexString(System.nanoTime()));
        out.add("selectedProfile", profile);
        out.add("availableProfiles", com.google.gson.JsonParser.parseString("[" + profile + "]"));
        out.addProperty("userType", "legacy");
        return out;
    }

    private void yggValidate(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        JsonObject body = body(ex);
        if (verify(str(body, "accessToken")) == null) {
            writeError(ex, 403, "Invalid token");
            return;
        }
        ex.sendResponseHeaders(204, -1);
        ex.close();
    }

    private void yggJoin(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        JsonObject body = body(ex);
        Claims claims = verify(str(body, "accessToken"));
        if (claims == null) {
            writeError(ex, 403, "Invalid token");
            return;
        }
        String serverId = str(body, "serverId");
        // selectedProfile 两种形状都要接：authlib（和服务端自己）发的是无连字符串，
        // 老的 Yggdrasil 客户端发的是 {"id": "..."} 对象
        String selected = "";
        if (body.has("selectedProfile")) {
            var profile = body.get("selectedProfile");
            selected = profile.isJsonObject()
                    ? str(profile.getAsJsonObject(), "id")
                    : profile.isJsonNull() ? "" : profile.getAsString();
        }
        if (serverId.isBlank() || selected.isBlank()) {
            writeError(ex, 400, "serverId/selectedProfile required");
            return;
        }
        String accountId = claims.sub().replace("-", "");
        if (!selected.equalsIgnoreCase(accountId)) {
            writeError(ex, 403, "Invalid profile");
            return;
        }
        try (PreparedStatement ps = db.prepareStatement(
                "INSERT OR REPLACE INTO ygg_sessions(server_id,account_id,created_at) "
                        + "VALUES(?,?,?)")) {
            ps.setString(1, serverId);
            ps.setString(2, claims.sub());
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
            ex.sendResponseHeaders(204, -1);
            ex.close();
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void yggNoContent(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        ex.sendResponseHeaders(204, -1);
        ex.close();
    }

    private void yggHasJoined(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        String query = ex.getRequestURI().getRawQuery();
        String name = null;
        if (query != null) {
            for (String part : query.split("&")) {
                if (part.startsWith("username=")) {
                    name = java.net.URLDecoder.decode(part.substring(9), StandardCharsets.UTF_8);
                }
            }
        }
        try {
            String serverId = null;
            if (query != null) {
                for (String part : query.split("&")) {
                    if (part.startsWith("serverId=")) {
                        serverId = java.net.URLDecoder.decode(part.substring(9),
                                StandardCharsets.UTF_8);
                    }
                }
            }
            Row row = name == null ? null : findByUsername(name);
            if (row == null || serverId == null) {
                ex.sendResponseHeaders(204, -1);
                ex.close();
                return;
            }
            try (PreparedStatement ps = db.prepareStatement(
                    "SELECT 1 FROM ygg_sessions WHERE server_id = ? AND account_id = ?")) {
                ps.setString(1, serverId);
                ps.setString(2, row.id());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        ex.sendResponseHeaders(204, -1);
                        ex.close();
                        return;
                    }
                }
            }
            write(ex, 200, yggProfileJson(ex, row));
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void yggProfile(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        String path = ex.getRequestURI().getPath();
        String id = path.substring(path.lastIndexOf('/') + 1);
        if (id.length() == 32) {
            id = id.substring(0, 8) + "-" + id.substring(8, 12) + "-" + id.substring(12, 16)
                    + "-" + id.substring(16, 20) + "-" + id.substring(20);
        }
        try {
            Row row = findById(id);
            if (row == null) {
                writeError(ex, 404, "not found");
                return;
            }
            write(ex, 200, yggProfileJson(ex, row));
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private void yggProfiles(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        com.google.gson.JsonArray names = body(ex).getAsJsonArray("names");
        com.google.gson.JsonArray out = new com.google.gson.JsonArray();
        try {
            for (var element : names) {
                Row row = findByUsername(element.getAsString());
                if (row != null) {
                    JsonObject item = new JsonObject();
                    item.addProperty("id", row.id().replace("-", ""));
                    item.addProperty("name", row.username());
                    out.add(item);
                }
            }
            write(ex, 200, out);
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private JsonObject yggProfileJson(HttpExchange ex, Row row) throws SQLException {
        String base = publicBase(ex);
        JsonObject textures = new JsonObject();
        byte[] skin = skinBytes(row.id());
        byte[] cape = capeBytes(row.id());
        if (skin != null) {
            JsonObject item = new JsonObject();
            item.addProperty("url", base + "/v1/textures/" + row.id() + "/skin.png");
            textures.add("SKIN", item);
        }
        if (cape != null) {
            JsonObject item = new JsonObject();
            item.addProperty("url", base + "/v1/textures/" + row.id() + "/cape.png");
            textures.add("CAPE", item);
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("timestamp", System.currentTimeMillis());
        payload.addProperty("profileId", row.id().replace("-", ""));
        payload.addProperty("profileName", row.username());
        payload.add("textures", textures);
        JsonObject property = new JsonObject();
        property.addProperty("name", "textures");
        String encoded = Base64.getEncoder().encodeToString(
                payload.toString().getBytes(StandardCharsets.UTF_8));
        property.addProperty("value", encoded);
        property.addProperty("signature", signYgg(encoded));
        com.google.gson.JsonArray properties = new com.google.gson.JsonArray();
        properties.add(property);
        JsonObject out = new JsonObject();
        out.addProperty("id", row.id().replace("-", ""));
        out.addProperty("name", row.username());
        out.add("properties", properties);
        return out;
    }

    private static java.security.KeyPair loadYggKey(Path base) throws Exception {
        Path privateFile = base.resolve("yggdrasil-private.key");
        if (Files.isRegularFile(privateFile)) {
            byte[] der = Base64.getDecoder().decode(Files.readString(privateFile).trim());
            var factory = java.security.KeyFactory.getInstance("RSA");
            var privateKey = factory.generatePrivate(
                    new java.security.spec.PKCS8EncodedKeySpec(der));
            byte[] pub = Files.readAllBytes(base.resolve("yggdrasil-public.der"));
            var publicKey = factory.generatePublic(
                    new java.security.spec.X509EncodedKeySpec(pub));
            return new java.security.KeyPair(publicKey, privateKey);
        }
        var generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        Files.writeString(privateFile, Base64.getEncoder()
                .encodeToString(pair.getPrivate().getEncoded()));
        Files.write(base.resolve("yggdrasil-public.der"), pair.getPublic().getEncoded());
        return pair;
    }

    private static String publicKeyPem(java.security.KeyPair pair) {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'})
                .encodeToString(pair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
    }

    private String signYgg(String value) {
        try {
            var signature = java.security.Signature.getInstance("SHA1withRSA");
            signature.initSign(yggKey.getPrivate());
            signature.update(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String publicBase(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        if (host == null || host.isBlank()) host = "127.0.0.1:" + ex.getLocalAddress().getPort();
        return "http://" + host;
    }

    private void me(HttpExchange ex) throws IOException {
        if (preflight(ex)) return;
        String token = bearer(ex);
        Claims claims = verify(token);
        if (claims == null) {
            writeError(ex, 401, "未登录或登录已过期");
            return;
        }
        try {
            Row row = findById(claims.sub());
            if (row == null) {
                writeError(ex, 401, "账号不存在");
                return;
            }
            write(ex, 200, session(row.id(), row.username(), row.displayName(), row.email(),
                    row.msaUuid()));
        } catch (Exception failure) {
            writeError(ex, 500, failure.getMessage());
        }
    }

    private Map<String, Object> session(String id, String username, String displayName,
                                        String email, String msaUuid) {
        JsonObject account = new JsonObject();
        account.addProperty("uuid", id);
        account.addProperty("username", username);
        account.addProperty("displayName", displayName);
        account.addProperty("email", email);
        account.addProperty("msaUuid", msaUuid);
        JsonObject result = new JsonObject();
        result.addProperty("token", token(id, username));
        result.add("account", account);
        return GSON.fromJson(result, Map.class);
    }

    private String token(String id, String username) {
        long exp = System.currentTimeMillis() + TOKEN_TTL_MS;
        JsonObject payload = new JsonObject();
        payload.addProperty("sub", id);
        payload.addProperty("name", username);
        payload.addProperty("exp", exp);
        String head = b64("{\"alg\":\"HS256\",\"typ\":\"JWT\"}");
        String data = b64(payload.toString());
        return head + "." + data + "." + sign(head + "." + data);
    }

    private Claims verify(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3 || !sign(parts[0] + "." + parts[1]).equals(parts[2])) {
                return null;
            }
            JsonObject payload = JsonParser.parseString(new String(
                    Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)).getAsJsonObject();
            if (payload.get("exp").getAsLong() < System.currentTimeMillis()) {
                return null;
            }
            return new Claims(payload.get("sub").getAsString());
        } catch (Exception ignored) {
            return null;
        }
    }

    private String sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String b64(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(String password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 65536, 256);
        return Base64.getEncoder().encodeToString(SecretKeyFactory
                .getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
    }

    private Row findByUsername(String username) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT * FROM accounts WHERE username = ? COLLATE NOCASE")) {
            ps.setString(1, username);
            return row(ps.executeQuery());
        }
    }

    private Row findById(String id) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement("SELECT * FROM accounts WHERE id = ?")) {
            ps.setString(1, id);
            return row(ps.executeQuery());
        }
    }

    private Row findByMsa(String msaUuid) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement(
                "SELECT * FROM accounts WHERE msa_uuid = ?")) {
            ps.setString(1, msaUuid);
            return row(ps.executeQuery());
        }
    }

    private static Row row(ResultSet rs) throws SQLException {
        return rs.next() ? new Row(rs.getString("id"), rs.getString("username"),
                rs.getString("display_name"), rs.getString("password_hash"),
                rs.getString("salt"), rs.getString("email"), rs.getString("msa_uuid")) : null;
    }

    private JsonObject body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            if (text.length() > 64_000) throw new IOException("body too large");
            JsonObject object = JsonParser.parseString(text).getAsJsonObject();
            return object;
        } catch (Exception failure) {
            return new JsonObject();
        }
    }

    private static String str(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }

    private static String bearer(HttpExchange ex) {
        String header = ex.getRequestHeaders().getFirst("Authorization");
        return header != null && header.startsWith("Bearer ") ? header.substring(7) : "";
    }

    private boolean rate(HttpExchange ex) {
        String ip = ex.getRemoteAddress().getAddress().getHostAddress();
        long now = System.currentTimeMillis();
        long[] state = RATE.computeIfAbsent(ip, ignored -> new long[]{now, 0});
        if (now - state[0] > 60_000) {
            state[0] = now;
            state[1] = 0;
        }
        return ++state[1] <= 20;
    }

    private boolean preflight(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Authorization, Content-Type");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        if ("OPTIONS".equals(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return true;
        }
        return false;
    }

    private void write(HttpExchange ex, int status, Object value) throws IOException {
        byte[] bytes = GSON.toJson(value).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void writeError(HttpExchange ex, int status, String message) throws IOException {
        write(ex, status, Map.of("error", message));
    }

    private record Row(String id, String username, String displayName, String passwordHash,
                       String salt, String email, String msaUuid) {
    }

    private record Claims(String sub) {
    }
}
