package dev.msc.remote;

import dev.msc.protocol.Json;
import dev.msc.protocol.ServerStatus;
import dev.msc.protocol.chat.ComponentText;

import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * 一条远程条目的 status 读数 —— M1 这一片只到「看得见」，不到「连进去」。
 *
 * 每个字段都可能读不出来，读不出来就留 null 让界面写「未解析」，不拿默认值顶：
 * 服务端没回 players 与回了 {@code players.online=0} 是两件不同的事，界面上必须分得开。
 *
 * 原始 JSON 一起留着（{@code json}）：界面上任何一行解析出来的字，都能回到那句原话上去核对。
 * {@code software} 与 {@code playerNames} 都是「服务端自己公布了什么」，不是 MSC 查出来的事实：
 * 前者从 {@code version.name} 或那两个非标准字段推，后者是 {@code players.sample} 里那几行字，
 * 界面要把它们当别人家的自述来摆，不能写成「这台机器上有几个人」。
 */
public record RemotePing(String error, String versionName, String software, Integer protocol, Integer online,
                         Integer max, List<String> playerNames, String motd, byte[] faviconPng,
                         long pingMicros, String json, String channelLabel) {

    /**
     * {@code version.name} 开头常见的那些牌子，照它们自己公布时的写法认，不翻译也不改大小写。
     * {@code PaperFocus} 是 MSC 焦点服务端自己报的那个词（见 EmbeddedPaperHost#FOCUS_BRAND_NAME），
     * 它排在 {@code Paper} 前面才有意义 —— 匹配按最长的那个来，别把「我自己起的那台」读成一台普通 Paper。
     */
    private static final List<String> KNOWN_BRANDS = List.of("PaperFocus", "Paper", "Purpur", "Folia", "Leaves",
            "Leaf", "Glitchless", "Vulcan", "DragonLite", "Spigot", "CraftBukkit", "Bukkit", "Glowstone",
            "Glowkit", "Forge", "NeoForge", "Fabric", "Quilt", "Mohist", "CatServer", "Arclight", "Magma",
            "LoliServer", "Sponge", "Velocity", "Waterfall", "BungeeCord", "Limbo", "Vanilla");

    public boolean ok() {
        return error == null;
    }

    /**
     * 问一次 status。连接、回包、解析三条路各自的失败都变成 {@code error} 里那句话，
     * 调用方（界面的后台查询线程）只管把这条结果放进表里，不接异常。
     */
    public static RemotePing fetch(RemoteServerEntry entry, int protocolId, int timeoutMs) {
        if (entry.host().isBlank()) {
            return failed("条目未填写地址，无可查询内容");
        }
        try {
            ServerStatus fetched = ServerStatus.fetch(entry.host(), entry.port(), protocolId, timeoutMs);
            return parse(fetched);
        } catch (IOException unreachable) {
            return failed(whyUnreachable(unreachable));
        } catch (RuntimeException unparsable) {
            // JSON 读不懂、字段形状不对都走这里：把原话给出去，不猜任何一个字段
            return failed("回包无法解析：" + unparsable.getMessage());
        }
    }

    /** 失败只有 error 这一句话有意义：其余字段一律留空，别让界面把 0 当成在线人数。 */
    private static RemotePing failed(String reason) {
        return new RemotePing(reason, null, null, null, null, null, List.of(), null, null, 0, "", "");
    }

    private static RemotePing parse(ServerStatus fetched) {
        return parseJson(fetched.json(), fetched.pingMicros(), fetched.channelLabel());
    }

    /** 把一段 status JSON 摊成读数：单测拿的就是这一层，不需要真连一台机器。 */
    public static RemotePing parseJson(String json, long pingMicros, String channelLabel) {
        Map<String, Object> root = Json.readObject(json);
        Map<String, Object> version = objectAt(root, "version");
        Map<String, Object> players = objectAt(root, "players");
        String versionName = stringAt(version == null ? Map.of() : version, "name");
        return new RemotePing(null,
                versionName,
                softwareOf(root, versionName),
                intAt(version == null ? Map.of() : version, "protocol"),
                intAt(players == null ? Map.of() : players, "online"),
                intAt(players == null ? Map.of() : players, "max"),
                namesAt(players),
                describeComponent(root.get("description")),
                faviconAt(root),
                pingMicros,
                json,
                channelLabel);
    }

    /**
     * 服务端自己报的牌子。status 协议里没有「服务端软件」这一项，能依据的只有三处：
     * 代理式回包里常见的非标准 {@code software} / {@code brand} 字段、{@code version.name} 开头那个词，
     * 以及「name 纯粹是个版本号」这一种原版自己的报法（记 Vanilla）。三处都认不出来就返回 null，
     * 界面写「未公布」——猜出来的牌子会一路进列表、进气泡，比空着一格更害人。
     */
    static String softwareOf(Map<String, Object> root, String versionName) {
        for (String key : List.of("software", "brand")) {
            String published = plainText(root.get(key));
            if (published != null) {
                return published;
            }
        }
        if (versionName == null) {
            return null;
        }
        String head = versionName.trim();
        String matched = null;
        for (String brand : KNOWN_BRANDS) {
            if (head.regionMatches(true, 0, brand, 0, brand.length())
                    && (matched == null || brand.length() > matched.length())) {
                matched = brand;
            }
        }
        if (matched != null) {
            return matched;
        }
        return head.matches("\\d[\\d.]*(\\(.*\\))?") ? "Vanilla" : null;
    }

    /** {@code software} / {@code brand} 既可能是字符串，也可能是 {@code {"name":...,"brand":...}} 那种小对象。 */
    private static String plainText(Object node) {
        if (node instanceof String text && !text.isBlank()) {
            return text.trim();
        }
        if (node instanceof Map<?, ?> map) {
            for (String key : List.of("name", "brand")) {
                Object value = map.get(key);
                if (value instanceof String text && !text.isBlank()) {
                    return text.trim();
                }
            }
        }
        return null;
    }

    /**
     * {@code players.sample} 里公布的玩家名，顺序照回包，服务端给几行就几行。
     * 没有 sample 就是空表 —— 不拿 {@code online} 那个数去凑出几个名字来。
     */
    static List<String> namesAt(Map<String, Object> players) {
        if (players == null) {
            return List.of();
        }
        Object node = players.get("sample");
        if (!(node instanceof List<?> rows)) {
            return List.of();
        }
        List<String> names = new java.util.ArrayList<>();
        for (Object row : rows) {
            String name = row instanceof Map<?, ?> map
                    ? plainText(map) : row instanceof String text ? text : null;
            if (name != null && !name.isBlank()) {
                names.add(name);
            }
        }
        return List.copyOf(names);
    }

    /**
     * description 既可能是纯字符串，也可能是带 {@code extra} 的组件树（新版还能是 {@code contents}）；
     * 摊成一行文字的活儿交给 {@link ComponentText}，无法转换为可读文本的片段由它照实标注。
     */
    private static String describeComponent(Object node) {
        if (node == null) {
            return null;
        }
        String text = ComponentText.flatten(node);
        return text.isBlank() ? null : text.replace('\n', ' ').replace('\r', ' ');
    }

    /** favicon 是 {@code data:image/png;base64,...}；前缀认不认都得脱掉，脱不干净就当没有。 */
    private static byte[] faviconAt(Map<String, Object> root) {
        Object raw = root.get("favicon");
        if (!(raw instanceof String value) || value.isBlank()) {
            return null;
        }
        int comma = value.indexOf(',');
        String body = value.startsWith("data:") && comma >= 0 ? value.substring(comma + 1) : value;
        try {
            byte[] png = Base64.getDecoder().decode(body.trim());
            return png.length == 0 ? null : png;
        } catch (IllegalArgumentException notBase64) {
            return null;
        }
    }

    private static Map<String, Object> objectAt(Map<String, Object> root, String key) {
        Object value = root.get(key);
        return value instanceof Map<?, ?> map ? cast(map) : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static String stringAt(Map<String, Object> object, String key) {
        Object value = object.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof List || value instanceof Map) {
            return null;
        }
        return String.valueOf(value);
    }

    /** 数字字段只认数：JSON 里写成字符串的号不接，那是要照实说「未解析」的东西。 */
    private static Integer intAt(Map<String, Object> object, String key) {
        Object value = object.get(key);
        return value instanceof Number number ? number.intValue() : null;
    }

    /** 连不上这句话要分得开：超时、被拒、找不到主机是三件事，界面上不该都写成「失败」。 */
    private static String whyUnreachable(IOException failure) {
        String message = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
        if (failure instanceof java.net.SocketTimeoutException) {
            return "等待回包超时 - " + message;
        }
        if (failure instanceof java.net.ConnectException) {
            return "无法连接（端口未监听或连接被拒）- " + message;
        }
        if (failure instanceof java.net.UnknownHostException) {
            return "主机名无法解析 - " + message;
        }
        return message;
    }
}
