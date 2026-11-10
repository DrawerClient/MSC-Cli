package dev.msc.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import dev.msc.config.GlobalSettings;

/** MSC Drawer HTTP API 的最小客户端。 */
public final class DrawerApiClient {
    public record Result(String error, String token, DrawerAccountStore.Account account) {
        public boolean ok() {
            return error == null || error.isEmpty();
        }
    }

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();

    public static Result register(String username, String password, String email) {
        JsonObject body = new JsonObject();
        body.addProperty("username", username);
        body.addProperty("password", password);
        body.addProperty("email", email);
        return post("/v1/accounts/register", body);
    }

    public static Result login(String username, String password) {
        JsonObject body = new JsonObject();
        body.addProperty("username", username);
        body.addProperty("password", password);
        return post("/v1/accounts/login", body);
    }

    public static Result registerMsa(String accessToken, String username) {
        JsonObject body = new JsonObject();
        body.addProperty("accessToken", accessToken);
        body.addProperty("username", username);
        return post("/v1/accounts/register/msa", body);
    }

    public static Result uploadCape(String token, byte[] png) {
        JsonObject body = new JsonObject();
        body.addProperty("png", java.util.Base64.getEncoder().encodeToString(png));
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(GlobalSettings.shared().drawerApiUrl() + "/v1/accounts/cape"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
                return new Result(json.has("error") ? json.get("error").getAsString()
                        : "HTTP " + response.statusCode(), "", null);
            }
            return new Result("", token, null);
        } catch (Exception failure) {
            return new Result("无法连接 Drawer API：" + failure.getMessage(), "", null);
        }
    }

    public static Result uploadSkin(String token, byte[] png, boolean slim) {
        JsonObject body = new JsonObject();
        body.addProperty("png", java.util.Base64.getEncoder().encodeToString(png));
        body.addProperty("slim", slim);
        return authorizedPost(token, "/v1/accounts/skin", body);
    }

    public static Result refresh(String token) {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(GlobalSettings.shared().drawerApiUrl() + "/v1/accounts/refresh"))
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(10)).GET().build();
            return parse(HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            return new Result("无法连接 Drawer API：" + failure.getMessage(), "", null);
        }
    }

    private static Result authorizedPost(String token, String path, JsonObject body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(GlobalSettings.shared().drawerApiUrl() + path))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            return parse(HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            return new Result("无法连接 Drawer API：" + failure.getMessage(), "", null);
        }
    }

    private static Result parse(HttpResponse<String> response) {
        try {
            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
            if (response.statusCode() / 100 != 2) {
                return new Result(json.has("error") ? json.get("error").getAsString()
                        : "HTTP " + response.statusCode(), "", null);
            }
            if (!json.has("account")) {
                return new Result("", json.has("token") ? json.get("token").getAsString() : "", null);
            }
            JsonObject account = json.getAsJsonObject("account");
            DrawerAccountStore.Account value = new DrawerAccountStore.Account(
                    account.get("username").getAsString(),
                    account.get("displayName").getAsString(),
                    account.get("uuid").getAsString(),
                    account.has("email") ? account.get("email").getAsString() : "",
                    account.has("msaUuid") ? account.get("msaUuid").getAsString() : "");
            return new Result("", json.get("token").getAsString(), value);
        } catch (Exception failure) {
            return new Result("Drawer API 返回无效响应", "", null);
        }
    }

    public record Room(String code, String hostId, String hostName, String name, String address,
                       String version, long expiresAt) {
    }

    public static java.util.List<Room> rooms() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(GlobalSettings.shared().drawerApiUrl() + "/v1/rooms"))
                .timeout(Duration.ofSeconds(10)).GET().build();
        HttpResponse<String> response = HTTP.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        com.google.gson.JsonArray array = JsonParser.parseString(response.body())
                .getAsJsonObject().getAsJsonArray("rooms");
        java.util.List<Room> rooms = new java.util.ArrayList<>();
        for (var element : array) {
            var object = element.getAsJsonObject();
            rooms.add(new Room(object.get("code").getAsString(),
                    object.has("hostId") ? object.get("hostId").getAsString() : "",
                    object.get("hostName").getAsString(), object.get("name").getAsString(),
                    object.get("address").getAsString(),
                    object.has("version") ? object.get("version").getAsString() : "",
                    object.get("expiresAt").getAsLong()));
        }
        return rooms;
    }

    public static Room room(String code) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(GlobalSettings.shared().drawerApiUrl() + "/v1/rooms/" + code))
                .timeout(Duration.ofSeconds(10)).GET().build();
        HttpResponse<String> response = HTTP.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() == 404) {
            return null;
        }
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        var object = JsonParser.parseString(response.body()).getAsJsonObject();
        return new Room(object.get("code").getAsString(),
                object.has("hostId") ? object.get("hostId").getAsString() : "",
                object.get("hostName").getAsString(), object.get("name").getAsString(),
                object.get("address").getAsString(),
                object.has("version") ? object.get("version").getAsString() : "",
                object.get("expiresAt").getAsLong());
    }

    public static byte[] skinBytes(String uuid) {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(GlobalSettings.shared().drawerApiUrl()
                                    + "/v1/textures/" + uuid + "/skin.png"))
                    .timeout(Duration.ofSeconds(8)).GET().build();
            HttpResponse<byte[]> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofByteArray());
            return response.statusCode() / 100 == 2 ? response.body() : null;
        } catch (Exception failure) {
            return null;
        }
    }

    public static String joinRoom(String token, String code) {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(GlobalSettings.shared().drawerApiUrl()
                                    + "/v1/rooms/" + code + "/join"))
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString());
            return response.statusCode() / 100 == 2 ? "" : "HTTP " + response.statusCode();
        } catch (Exception failure) {
            return failure.getMessage();
        }
    }

    public static String createRoom(String token, String name, String address, String version,
                                    int minutes) {
        JsonObject body = new JsonObject();
        body.addProperty("name", name);
        body.addProperty("address", address);
        body.addProperty("version", version);
        body.addProperty("minutes", minutes);
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(GlobalSettings.shared().drawerApiUrl() + "/v1/rooms"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + token)
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
            if (response.statusCode() / 100 != 2) {
                return json.has("error") ? json.get("error").getAsString()
                        : "HTTP " + response.statusCode();
            }
            return json.get("code").getAsString();
        } catch (Exception failure) {
            return "无法连接 Drawer API：" + failure.getMessage();
        }
    }

    private static Result post(String path, JsonObject body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(GlobalSettings.shared().drawerApiUrl() + path))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(20))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
            if (response.statusCode() / 100 != 2) {
                return new Result(json.has("error") ? json.get("error").getAsString()
                        : "HTTP " + response.statusCode(), "", null);
            }
            JsonObject account = json.getAsJsonObject("account");
            DrawerAccountStore.Account value = new DrawerAccountStore.Account(
                    account.get("username").getAsString(),
                    account.get("displayName").getAsString(),
                    account.get("uuid").getAsString(),
                    account.has("email") ? account.get("email").getAsString() : "",
                    account.has("msaUuid") ? account.get("msaUuid").getAsString() : "");
            return new Result("", json.get("token").getAsString(), value);
        } catch (Exception failure) {
            return new Result("无法连接 Drawer API：" + failure.getMessage(), "", null);
        }
    }
}
