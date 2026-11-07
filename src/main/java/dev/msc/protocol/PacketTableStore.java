package dev.msc.protocol;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 包号表在磁盘上的那份。
 *
 * 包号的权威来源只有运行中的服务端（{@link PacketIdRegistry}），而它以前是**每次连服都现读**：
 * 服务端进程一停，loader 一没，MSC 就再也不知道任何包号 —— 于是「连一台别人已经在跑的服务端」
 * 这条路上根本没有表可查。这个缓存把权威读数留到盘上，读的时候照样不猜号：表里没有就照实说没有。
 *
 * 文件格式与 {@link #writeTo} 导出的那份**完全一样**（首行是元信息，之后一行一个包），
 * 所以探针导出的表可以直接改名丢进缓存目录当离线表用；两份格式各写一套迟早会对不上。
 *
 * 缓存按协议号存（{@code tables-774.tsv}），不按版本名存：MSC 发 handshake 时报的就是协议号，
 * 查表用的也必须是同一个人认的名字，别让「1.21.11」这种字符串拼写出岔子。
 */
public final class PacketTableStore {
    /** 首行的标记；没有这行就当作不是 MSC 写的表，不硬读。 */
    private static final String HEADER_MARK = "#msc-packet-tables";
    private static final DateTimeFormatter WRITTEN_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 一次取表的结果：表、这句话给用户看的来源，以及是不是从盘上读的。 */
    public record Outcome(PacketTables tables, String source, boolean fromCache) {
    }

    /** 缓存目录：{@code <msc.home>/protocol}，与 settings.properties 同一个家目录。 */
    public static Path dir() {
        return Path.of(System.getProperty("msc.home",
                System.getProperty("user.home") + "/.msc"), "protocol");
    }

    /** 协议号 → 该协议号的缓存文件路径（不一定存在）。 */
    public static Path fileFor(int protocol) {
        return dir().resolve("tables-" + protocol + ".tsv");
    }

    /**
     * 要到这张协议的表：手上有运行中的服务端就读权威的（并顺手把盘上那份更新），
     * 没有就读盘上那份。两条路都空手时返回空表 —— 调用方据此**不发**，不猜号。
     *
     * @param versionId 写进元信息的那一版的名字（{@code 1.21.11}），只是给人看的，不参与查表
     */
    public static Outcome tablesFor(int protocol, String versionId, ClassLoader serverLoader,
                                    Consumer<String> log) {
        if (serverLoader != null) {
            long started = System.currentTimeMillis();
            PacketTables live = PacketIdRegistry.read(serverLoader, log);
            int total = live.total();
            String saved = save(protocol, versionId, live, log);
            return new Outcome(live, "实时注册表（" + total + " 个包号，读表耗时 "
                    + (System.currentTimeMillis() - started) + " 毫秒；" + saved + "）", false);
        }
        PacketTables cached = load(protocol, log);
        return new Outcome(cached, cached.total() == 0 ? "无表（服务端未运行且盘上没有缓存）"
                : "缓存 " + fileFor(protocol).toAbsolutePath().normalize(), cached.total() > 0);
    }

    /** 把表写到缓存目录，返回一句落盘结果（写失败也照实说，不假装缓存好了）。 */
    public static String save(int protocol, String versionId, PacketTables tables, Consumer<String> log) {
        Path file = fileFor(protocol);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text(protocol, versionId, tables), StandardCharsets.UTF_8);
            return "缓存已写 " + file.getFileName() + "（" + Files.size(file) + " 字节）";
        } catch (IOException failure) {
            log.accept("缓存未写入 " + file.toAbsolutePath().normalize() + " = " + failure.getMessage());
            return "缓存写入失败：" + failure.getMessage();
        }
    }

    /**
     * 从盘上读这张表。文件不在、读不动、元信息对不上、行不成样子，都是**空表 + 一句话**，
     * 不是半张表：宁可让调用方知道「本轮没表」。
     */
    public static PacketTables load(int protocol, Consumer<String> log) {
        PacketTables tables = new PacketTables();
        Path file = fileFor(protocol);
        if (!Files.isRegularFile(file)) {
            log.accept("缓存未命中：" + file.toAbsolutePath().normalize() + " 不存在（还没导过表）");
            return tables;
        }
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            int bad = 0;
            String version = "?";
            for (String line : text.split("\n")) {
                String trimmed = line.strip();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (trimmed.startsWith(HEADER_MARK)) {
                    version = headerValue(trimmed, "version");
                    String claimed = headerValue(trimmed, "protocol");
                    if (!claimed.isEmpty() && !claimed.equals(Integer.toString(protocol))) {
                        log.accept("缓存不可用：" + file.getFileName() + " 首行写的是 protocol=" + claimed
                                + "，要的是 " + protocol + "（文件名与内容对不上，本轮按无表处理）");
                        return new PacketTables();
                    }
                    continue;
                }
                if (trimmed.startsWith("#")) {
                    continue;
                }
                if (!readRow(trimmed, tables, log)) {
                    bad++;
                }
            }
            log.accept("缓存命中：" + file.toAbsolutePath().normalize() + "（" + Files.size(file) + " 字节，"
                    + "版本 " + version + "，共 " + tables.total() + " 个包号"
                    + (bad == 0 ? "" : "，跳过 " + bad + " 行读不懂的") + "）");
            log.accept("缓存分状态计数：" + counts(tables));
            return tables;
        } catch (IOException failure) {
            log.accept("缓存读不动 " + file.toAbsolutePath().normalize() + " = " + failure.getMessage());
            return new PacketTables();
        }
    }

    /** 一行 {@code state flow hex id name}；hex 与 id 不一致时取 id 那列，并把不一致喊出来。 */
    private static boolean readRow(String line, PacketTables tables, Consumer<String> log) {
        String[] fields = line.split("\t");
        if (fields.length < 5) {
            log.accept("有一行不足 5 个字段，跳过：" + line);
            return false;
        }
        int id;
        try {
            id = Integer.parseInt(fields[3].strip());
        } catch (NumberFormatException notNumber) {
            log.accept("有一行的包号不是数字，跳过：" + line);
            return false;
        }
        String flow = fields[1].strip().toUpperCase();
        if (!flow.equals("CLIENTBOUND") && !flow.equals("SERVERBOUND")) {
            log.accept("有一行的方向不认识，跳过：" + line);
            return false;
        }
        String hex = fields[2].strip();
        if (hex.startsWith("0x") && !hex.equals("0x" + Integer.toHexString(id))) {
            // 只补零的那种写法（0x00 与 0x0）不是不一致：按数字比，别为一行排版喊半页警告
            boolean sameNumber;
            try {
                sameNumber = Integer.parseInt(hex.substring(2), 16) == id;
            } catch (NumberFormatException unparsable) {
                sameNumber = false;
            }
            if (!sameNumber) {
                log.accept("注意：缓存里 " + fields[0].strip() + '/' + flow + " 的 " + fields[4].strip()
                        + " 写着 " + hex + " 但 id 列是 " + id + "（0x" + Integer.toHexString(id)
                        + "），按 id 列取");
            }
        }
        tables.put(fields[0].strip(), flow, id, fields[4].strip());
        return true;
    }

    /** 元信息首行里取一个 {@code key=value}；没有就返回空串。 */
    private static String headerValue(String header, String key) {
        for (String part : header.split("\\s+")) {
            if (part.startsWith(key + "=")) {
                return part.substring(key.length() + 1);
            }
        }
        return "";
    }

    /** 每个状态每一侧多少个包，用来判断这张表是不是残缺（比如只写了 game 没写 login）。 */
    public static String counts(PacketTables tables) {
        StringBuilder text = new StringBuilder();
        appendCounts(text, tables.clientbound(), "CLIENTBOUND");
        appendCounts(text, tables.serverbound(), "SERVERBOUND");
        return text.toString();
    }

    private static void appendCounts(StringBuilder text, Map<String, Map<Integer, String>> states, String flow) {
        states.forEach((state, ids) -> {
            if (!text.isEmpty()) {
                text.append(' ');
            }
            text.append(state).append('/').append(flow).append('=').append(ids.size());
        });
    }

    /** 整份文件的内容：一行元信息加每包一行。 */
    public static String text(int protocol, String versionId, PacketTables tables) {
        StringBuilder text = new StringBuilder(HEADER_MARK).append(" protocol=").append(protocol)
                .append(" version=").append(versionId == null ? "?" : versionId)
                .append(" written=").append(LocalDateTime.now().format(WRITTEN_AT))
                .append(" total=").append(tables.total()).append('\n');
        appendRows(text, tables.clientbound(), "CLIENTBOUND");
        appendRows(text, tables.serverbound(), "SERVERBOUND");
        return text.toString();
    }

    /** 写到任意路径（探针的 dump、界面导出的副本）；缓存目录那份由 {@link #save} 走同一个方法。 */
    public static void writeTo(Path dump, int protocol, String versionId, PacketTables tables,
                               Consumer<String> log) {
        try {
            Files.createDirectories(dump.toAbsolutePath().getParent());
            Files.writeString(dump, text(protocol, versionId, tables), StandardCharsets.UTF_8);
            log.accept("全量表已写到 " + dump.toAbsolutePath().normalize() + "（"
                    + (text(protocol, versionId, tables).lines().count() - 1) + " 行包号）");
        } catch (IOException failure) {
            log.accept("表未写入 = " + failure.getMessage());
        }
    }

    private static void appendRows(StringBuilder text, Map<String, Map<Integer, String>> states, String flow) {
        states.forEach((state, ids) -> ids.forEach((id, name) -> text.append(state).append('\t').append(flow)
                .append('\t').append("0x").append(Integer.toHexString(id)).append('\t').append(id)
                .append('\t').append(name).append('\n')));
    }

    private PacketTableStore() {
    }
}
