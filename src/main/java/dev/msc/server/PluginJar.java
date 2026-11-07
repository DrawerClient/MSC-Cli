package dev.msc.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * plugins/ 里一个 jar 在磁盘上的真相：读它的 plugin.yml（Paper 插件是 paper-plugin.yml），
 * 不依赖服务端、不起 loader，所以服务端没运行时界面也能列出「有哪些、能不能载入」。
 *
 * 解析故意只做平面 key/value + 一层缩进：plugin.yml 的绝大多数条目就是这个形状，
 * 复杂结构（commands/permissions 的子项）只统计数量并原样带着 problem，不做半成品 YAML 引擎。
 */
public record PluginJar(Path file, String descriptorName, String name, String version, String main,
                       String apiVersion, String description, List<String> authors, List<String> depend,
                       List<String> softDepend, String loadOrder, int commands, int permissions,
                       long sizeBytes, long lastModified, String problem) {

    public String displayName() {
        return name == null || name.isBlank() ? file.getFileName().toString() : name;
    }

    /** 列表里那一行右侧的状态字。 */
    public String shortStatus() {
        if (problem != null) {
            return "读不出: " + problem;
        }
        return (version == null ? "?" : version) + " - " + ServerLayout.humanSize(sizeBytes);
    }

    public static PluginIndex index(Path pluginsDir) {
        return new PluginIndex(pluginsDir);
    }

    /** 目录扫描器：每次都重新读盘，界面按 F5 或点「刷新」就能看到刚丢进去的 jar。 */
    public static final class PluginIndex {
        private final Path pluginsDir;

        PluginIndex(Path pluginsDir) {
            this.pluginsDir = pluginsDir;
        }

        public Path directory() {
            return pluginsDir;
        }

        public List<PluginJar> scan() {
            List<PluginJar> found = new ArrayList<>();
            if (!Files.isDirectory(pluginsDir)) {
                return found;
            }
            try (var stream = Files.list(pluginsDir)) {
                for (Path jar : stream.filter(path -> path.getFileName().toString().endsWith(".jar"))
                        .sorted(Comparator.comparing(path -> path.getFileName().toString().toLowerCase()))
                        .toList()) {
                    found.add(read(jar));
                }
            } catch (IOException unreadable) {
                System.err.println("[MSC] plugins/ 列不出来: " + unreadable);
            }
            return found;
        }

        /** 只认 jar 根上的两份描述符；子目录里的 jar（如 .paper-remapped 缓存）不算插件。 */
        private static PluginJar read(Path jar) {
            Map<String, Object> yaml;
            String descriptorName;
            try (JarFile jarFile = new JarFile(jar.toFile())) {
                JarEntry entry = jarFile.getJarEntry("plugin.yml");
                descriptorName = "plugin.yml";
                if (entry == null) {
                    entry = jarFile.getJarEntry("paper-plugin.yml");
                    descriptorName = "paper-plugin.yml";
                }
                if (entry == null) {
                    return record(jar, null, null, "no plugin.yml / paper-plugin.yml at jar root");
                }
                try (InputStream in = jarFile.getInputStream(entry)) {
                    yaml = parse(readAll(in));
                }
            } catch (IOException broken) {
                return record(jar, null, null, "jar 读不动: " + broken.getMessage());
            }
            return record(jar, descriptorName, yaml, null);
        }

        private static PluginJar record(Path jar, String descriptorName, Map<String, Object> yaml, String problem) {
            long size = 0;
            long modified = 0;
            try {
                size = Files.size(jar);
                modified = Files.getLastModifiedTime(jar).toMillis();
            } catch (IOException vanishing) {
                problem = problem == null ? "文件属性读不出: " + vanishing.getMessage() : problem;
            }
            Map<String, Object> safe = yaml == null ? Map.of() : yaml;
            List<String> authors = strings(safe.get("authors"));
            if (authors.isEmpty()) {
                // 很多插件写的是单数 author: Name，不认的话列表里作者一栏就空着，看着像没读出来
                String single = text(safe.get("author"));
                authors = single == null ? List.of() : List.of(single);
            }
            return new PluginJar(jar, descriptorName, text(safe.get("name")), text(safe.get("version")),
                    text(safe.get("main")), text(safe.get("api-version")), text(safe.get("description")),
                    authors, strings(safe.get("depend")), strings(safe.get("softdepend")),
                    text(safe.get("load")), count(safe.get("commands")), count(safe.get("permissions")),
                    size, modified, problem);
        }

        private static String readAll(InputStream in) throws IOException {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static String text(Object value) {
        return value instanceof String scalar && !scalar.isBlank() ? scalar.trim() : null;
    }

    static List<String> strings(Object value) {
        return value instanceof List<?> list ? list.stream().map(String::valueOf).toList() : List.of();
    }

    /** 子项数量：既可能是列表，也可能是嵌套 map；其它一律算 0 并在界面上留白。 */
    static int count(Object value) {
        if (value instanceof List<?> list) {
            return list.size();
        }
        return value instanceof Map<?, ?> map ? map.size() : 0;
    }

    /**
     * 平面 YAML 读取：indent 0 的 "key: value" 存标量，"key:" 后面紧跟的缩进块存成 List，
     * List 里只登记缩进最浅那一层的条目（"- x" 算字符串，"child:" 算占位），更深一层是上一条目的
     * 子结构，各算一条就会把 commands 数成 3 而不是 1。
     * 不追求 YAML 全语法，读不懂的行直接跳过 —— problem 字段会把整份描述符的失败说清楚。
     */
    static Map<String, Object> parse(String yaml) {
        Map<String, Object> root = new LinkedHashMap<>();
        List<Object> pendingList = null;
        int pendingIndent = -1;
        for (String raw : yaml.split("\r?\n")) {
            String line = stripComment(raw);
            if (line.isBlank()) {
                continue;
            }
            boolean nested = Character.isWhitespace(line.charAt(0));
            String trimmed = line.trim();
            if (!nested) {
                pendingList = null;
                pendingIndent = -1;
                int colon = trimmed.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String key = trimmed.substring(0, colon).trim();
                String value = trimmed.substring(colon + 1).trim();
                if (value.isEmpty()) {
                    pendingList = new ArrayList<>();
                    root.put(key, pendingList);
                } else if (value.equals("[]")) {
                    root.put(key, List.of());
                } else {
                    root.put(key, unquote(value));
                }
                continue;
            }
            if (pendingList == null) {
                continue;
            }
            int indent = indentWidth(line);
            if (pendingIndent < 0) {
                pendingIndent = indent;
            } else if (indent > pendingIndent) {
                continue;
            } else if (indent < pendingIndent) {
                // 缩进退回更浅一层说明这块已经结束，后面的行不属于这个 key
                pendingList = null;
                pendingIndent = -1;
                continue;
            }
            if (trimmed.startsWith("- ")) {
                pendingList.add(unquote(trimmed.substring(2).trim()));
            } else if (trimmed.indexOf(':') > 0) {
                // 嵌套 map 的一层键：只登记一个占位，让上层数得出条目数
                pendingList.add(Map.of(unquote(trimmed.substring(0, trimmed.indexOf(':')).trim()), Boolean.TRUE));
            }
        }
        return root;
    }

    /** 制表符按 4 列算，免得混用缩进时深浅判断抖一下。 */
    private static int indentWidth(String line) {
        int width = 0;
        for (int index = 0; index < line.length(); index++) {
            char current = line.charAt(index);
            if (current == '\t') {
                width += 4;
            } else if (current == ' ') {
                width++;
            } else {
                break;
            }
        }
        return width;
    }

    private static String unquote(String value) {
        if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                || value.startsWith("'") && value.endsWith("'"))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    /** 行首注释整行丢掉；值后面的注释只在前面有空白时才算注释，URL 里的 # 不会被动。 */
    private static String stripComment(String line) {
        if (line.startsWith("#")) {
            return "";
        }
        for (int index = 1; index < line.length(); index++) {
            if (line.charAt(index) == '#' && Character.isWhitespace(line.charAt(index - 1))) {
                return line.substring(0, index).stripTrailing();
            }
        }
        return line.stripTrailing();
    }
}
