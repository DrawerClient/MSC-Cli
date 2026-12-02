package dev.msc.entity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 实体类型 id（{@code minecraft:add_entity} 第三个字段）→ {@code minecraft:cow} 这样的名字。
 *
 * 这个号是服务端注册表里的**下标**，随版本变，所以表按协议号存。MSC 这边的来源有两条：
 * 盘上缓存的这一份（{@link #load}），以及——还没做——从运行中的服务端把
 * {@code EntityType.REGISTRY} 抄下来（同 {@link dev.msc.protocol.PacketIdRegistry} 那条路）。
 *
 * 两条都空着也能用：{@link #describe(int)} 报「实体类型 #12（表里没有）」，
 * 数字是真的，名字不猜。把 {@code 12} 硬翻成 {@code minecraft:cow} 一旦在下标错位时发生，
 * 界面上就会一本正经地显示错东西，比空着难查得多。
 */
public final class EntityTypeNames {
    private static final String HEADER_MARK = "#msc-entity-types";
    private static final DateTimeFormatter WRITTEN_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Map<Integer, String> byId = new LinkedHashMap<>();

    public int size() {
        return byId.size();
    }

    public boolean isEmpty() {
        return byId.isEmpty();
    }

    public void put(int id, String name) {
        if (name != null && !name.isBlank()) {
            byId.put(id, name.strip());
        }
    }

    /** 查不到返回 {@code null} —— 空串不算「查到了」，别让它流进界面当名字。 */
    public String name(int id) {
        return byId.get(id);
    }

    public String describe(int id) {
        String name = byId.get(id);
        return name == null ? "实体类型 #" + id + "（表里没有）" : name + " #" + id;
    }

    public String summary(int protocol) {
        return "实体类型表 " + byId.size() + " 条（" + fileFor(protocol).getFileName() + "）";
    }

    // ------------------------------------------------------------------ 盘上那份

    /** 与包号表、方块状态表同一个家目录。 */
    public static Path dir() {
        return Path.of(System.getProperty("msc.home",
                System.getProperty("user.home") + "/.msc"), "protocol");
    }

    public static Path fileFor(int protocol) {
        return dir().resolve("entity-types-" + protocol + ".tsv");
    }

    public static String save(int protocol, EntityTypeNames names, Consumer<String> log) {
        Path file = fileFor(protocol);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text(protocol, names), StandardCharsets.UTF_8);
            return "已写 " + file.getFileName() + "（" + names.size() + " 条，" + Files.size(file) + " 字节）";
        } catch (IOException failure) {
            log.accept("实体类型表未写入 " + file.toAbsolutePath().normalize() + " = " + failure.getMessage());
            return "写入失败：" + failure.getMessage();
        }
    }

    /** 首行的协议号对不上就当空表：别的版本的编号顶上来比没编号更容易骗人。 */
    public static EntityTypeNames load(int protocol, Consumer<String> log) {
        EntityTypeNames names = new EntityTypeNames();
        Path file = fileFor(protocol);
        if (!Files.isRegularFile(file)) {
            log.accept("实体类型表未命中：" + file.toAbsolutePath().normalize() + " 不存在（还没灌过表）");
            return names;
        }
        try {
            int skipped = 0;
            boolean mismatched = false;
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.strip();
                if (trimmed.startsWith(HEADER_MARK)) {
                    mismatched = !Integer.toString(protocol).equals(headerValue(trimmed, "protocol"));
                    continue;
                }
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                String[] fields = trimmed.split("\t");
                if (fields.length < 2) {
                    skipped++;
                    continue;
                }
                try {
                    names.put(Integer.parseInt(fields[0].strip()), fields[1]);
                } catch (NumberFormatException notNumber) {
                    skipped++;
                }
            }
            if (mismatched) {
                log.accept("实体类型表不可用：" + file.getFileName() + " 首行的 protocol 与要读的 "
                        + protocol + " 对不上，本轮按空表处理");
                return new EntityTypeNames();
            }
            log.accept("实体类型表命中：" + file.toAbsolutePath().normalize() + "（" + names.size() + " 条"
                    + (skipped == 0 ? "" : "，跳过 " + skipped + " 行读不懂的") + "）");
            return names;
        } catch (IOException failure) {
            log.accept("实体类型表读不动 " + file.toAbsolutePath().normalize() + " = " + failure.getMessage());
            return new EntityTypeNames();
        }
    }

    private static String headerValue(String header, String key) {
        for (String part : header.split("\\s+")) {
            if (part.startsWith(key + "=")) {
                return part.substring(key.length() + 1);
            }
        }
        return "";
    }

    public static String text(int protocol, EntityTypeNames names) {
        StringBuilder text = new StringBuilder(HEADER_MARK).append(" protocol=").append(protocol)
                .append(" written=").append(LocalDateTime.now().format(WRITTEN_AT))
                .append(" total=").append(names.size()).append('\n');
        names.byId.forEach((id, name) -> text.append(id).append('\t').append(name).append('\n'));
        return text.toString();
    }
}
