package dev.msc.block;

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
 * 方块状态 id → 名字/属性 这张表在 MSC 这边的存法（内存一份、盘上一份）。
 *
 * **为什么必须由 MSC 自己攒**：1.20.5 之后服务端不再用 {@code registry_data} 把
 * {@code minecraft:block} 发给客户端（区块与 {@code block_update} 一律只发数字），
 * 所以线上拿不到这张表，只能从本机那份服务端注册表抄一份存着。
 *
 * 表空着是可用的，不是错误：{@link #lookup} 对任何 id 都给得出 {@link BlockState}，
 * 只是 {@code known()} 为假、{@link BlockState#describe()} 报数字。这跟
 * {@link dev.msc.protocol.PacketTableStore} 的规矩一样 —— **查不到就说查不到，不猜名字**。
 *
 * 还没有的：从运行中的服务端把 {@code Block.BLOCK_STATE_REGISTRY} 反射出来灌进这张表。
 * 那一步要么等服务端进程在手，要么改走 {@code registry_data} 之外的路径，见 README 的 M4 说明。
 */
public final class BlockStates {
    private static final String HEADER_MARK = "#msc-block-states";
    private static final DateTimeFormatter WRITTEN_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Map<Integer, BlockState> byId = new LinkedHashMap<>();

    public int size() {
        return byId.size();
    }

    public boolean isEmpty() {
        return byId.isEmpty();
    }

    public void put(int id, String name, Map<String, String> properties) {
        byId.put(id, BlockState.named(id, name, properties));
    }

    /** 查不到就返回只带数字的那一份，调用方不需要判空。 */
    public BlockState lookup(int id) {
        BlockState found = byId.get(id);
        return found == null ? BlockState.unknown(id) : found;
    }

    public String describe(int id) {
        return lookup(id).describe();
    }

    /** 一句话读数：表里有几条、该在哪个文件里。 */
    public String summary(int protocol) {
        return "方块状态表 " + byId.size() + " 条（" + fileFor(protocol).getFileName() + "）";
    }

    // ------------------------------------------------------------------ 盘上那份

    /** 与包号表同一个家目录：{@code <msc.home>/protocol}。 */
    public static Path dir() {
        return Path.of(System.getProperty("msc.home",
                System.getProperty("user.home") + "/.msc"), "protocol");
    }

    /** 按协议号存（{@code blockstates-774.tsv}），与包号表同一套命名理由。 */
    public static Path fileFor(int protocol) {
        return dir().resolve("blockstates-" + protocol + ".tsv");
    }

    public static String save(int protocol, BlockStates states, Consumer<String> log) {
        Path file = fileFor(protocol);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text(protocol, states), StandardCharsets.UTF_8);
            return "已写 " + file.getFileName() + "（" + states.size() + " 条，" + Files.size(file) + " 字节）";
        } catch (IOException failure) {
            log.accept("方块状态表未写入 " + file.toAbsolutePath().normalize() + " = " + failure.getMessage());
            return "写入失败：" + failure.getMessage();
        }
    }

    /**
     * 读盘上的表。文件不在、读不动、首行的协议号对不上，都是**空表 + 一句话**：
     * 宁可本轮报数字，也不拿别的协议号的 id 顶上来。
     */
    public static BlockStates load(int protocol, Consumer<String> log) {
        BlockStates states = new BlockStates();
        Path file = fileFor(protocol);
        if (!Files.isRegularFile(file)) {
            log.accept("方块状态表未命中：" + file.toAbsolutePath().normalize() + " 不存在（还没灌过表）");
            return states;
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
                if (!readRow(trimmed, states)) {
                    skipped++;
                }
            }
            if (mismatched) {
                log.accept("方块状态表不可用：" + file.getFileName() + " 首行的 protocol 与要读的 "
                        + protocol + " 对不上，本轮按空表处理");
                return new BlockStates();
            }
            log.accept("方块状态表命中：" + file.toAbsolutePath().normalize() + "（" + states.size() + " 条"
                    + (skipped == 0 ? "" : "，跳过 " + skipped + " 行读不懂的") + "）");
            return states;
        } catch (IOException failure) {
            log.accept("方块状态表读不动 " + file.toAbsolutePath().normalize() + " = " + failure.getMessage());
            return new BlockStates();
        }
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

    /** 一行 {@code id \t name \t k=v,k=v \t block}；第三段可以为空（该方块无属性，如 air）。 */
    private static boolean readRow(String line, BlockStates states) {
        String[] fields = line.split("\t");
        if (fields.length < 2) {
            return false;
        }
        try {
            int id = Integer.parseInt(fields[0].strip());
            Map<String, String> properties = BlockState.parseProperties(fields.length > 2 ? fields[2] : "");
            states.put(id, fields[1].strip(), properties);
            return true;
        } catch (NumberFormatException notNumber) {
            return false;
        }
    }

    public static String text(int protocol, BlockStates states) {
        StringBuilder text = new StringBuilder(HEADER_MARK).append(" protocol=").append(protocol)
                .append(" written=").append(LocalDateTime.now().format(WRITTEN_AT))
                .append(" total=").append(states.size()).append('\n');
        states.byId.forEach((id, state) -> text.append(id).append('\t').append(state.name()).append('\t')
                .append(state.propertyText()).append('\n'));
        return text.toString();
    }
}
