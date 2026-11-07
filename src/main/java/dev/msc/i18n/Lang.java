package dev.msc.i18n;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IllegalFormatException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 界面明文的家：所有字面都写在 msc/lang/*.properties 里，代码里只留 key。
 *
 * 三份东西的分工：
 * <ul>
 *   <li>{@code global.properties} —— 不随语言变的字面：Plugin、Realms、EULA、Mojang 版权行、
 *       server.properties 里的 wire value（survival 之类）、进度条角标。</li>
 *   <li>{@code <locale>.properties} —— 一门语言的界面用词，外加它自己的显示名
 *       （{@code language.display}，如「简体中文 (中国大陆)」）。</li>
 *   <li>{@code languages} —— 语言清单：一行一个文件名，语言选择界面只列这里点过名的语言。
 *       清单里有、磁盘上没有的那一门会记进 {@link #missing()}，由界面在左下角报出来，
 *       不静默跳过。</li>
 * </ul>
 *
 * 查找顺序：当前语言 → global → key 本身。最后一级是故意的：漏词条在界面上看得见，
 * 不用猜。服务端运行日志不在词条里（那是宿主写进日志环的读数，跟着界面语言变会自相矛盾）。
 */
public final class Lang {
    private static final String LIST_PATH = "/msc/lang/languages";
    private static final String LOCALE_DIR = "/msc/lang/";
    private static final String FALLBACK_LOCALE = "zh_CN";
    private static final String SUFFIX = ".properties";
    /** 清单本身缺失时才用的内置候选：再坏也不能让界面没字。 */
    private static final String[] BUILT_IN = {"zh_CN", "en_US"};

    private static volatile String locale = FALLBACK_LOCALE;
    private static volatile Map<String, String> table = load(FALLBACK_LOCALE);
    /** 要过但词条里没有的 key：界面显示原 key，同时在这里记一笔，自检跑完就能看全。 */
    private static final Set<String> misses = Collections.synchronizedSet(new LinkedHashSet<>());

    /** 清单顺序就是语言列表的顺序：文件里按语言代码排，和原版一致。 */
    private static final List<String> LISTED = readList();
    /** 每种语言自称的显示名；切界面语言不会把它们翻掉，所以按语言文件缓存。 */
    private static final Map<String, String> DISPLAY_NAMES = new ConcurrentHashMap<>();

    /** 当前语言下的读数；带参数走 String.format（词条里用 %s / %d）。 */
    public static String t(String key) {
        String value = table.get(key);
        if (value == null) {
            if (misses.add(key)) {
                System.err.println("[MSC] 缺词条: " + key + "（语言 " + locale + "），界面按 key 显示");
            }
            return key;
        }
        return value;
    }

    /** 跑过一遍界面后回来看这个：非空就是漏了词条，界面上那几处正显示着 key。 */
    public static Set<String> misses() {
        synchronized (misses) {
            return new LinkedHashSet<>(misses);
        }
    }

    public static void clearMisses() {
        misses.clear();
    }

    public static String t(String key, Object... args) {
        String value = t(key);
        if (args.length == 0 || !value.contains("%")) {
            return value;
        }
        try {
            return String.format(value, args);
        } catch (IllegalFormatException malformed) {
            // 词条里的占位符写错了不能把界面带崩：原样给出去，问题在界面上看得见
            return value + " (" + malformed.getClass().getSimpleName() + ")";
        }
    }

    public static String locale() {
        return locale;
    }

    /** 切换语言：立刻重载词条表，返回是否真的换成了（清单里没有、或文件不在都不假装换了）。 */
    public static boolean setLocale(String wanted) {
        if (wanted == null || wanted.equals(locale)) {
            return true;
        }
        if (!available().contains(wanted)) {
            return false;
        }
        locale = wanted;
        table = load(wanted);
        return true;
    }

    /** 清单里点过名、磁盘上也真有文件的那些语言，顺序照清单。 */
    public static List<String> available() {
        List<String> present = new ArrayList<>();
        for (String code : LISTED) {
            if (resource(localePath(code)) != null) {
                present.add(code);
            }
        }
        return present;
    }

    /** 清单原文（含没文件的那些）：界面靠它的顺序排列表。 */
    public static List<String> listed() {
        return LISTED;
    }

    /** 清单里有、磁盘上没有的语言：界面拿它报「language file missing」。 */
    public static List<String> missing() {
        List<String> absent = new ArrayList<>();
        for (String code : LISTED) {
            if (resource(localePath(code)) == null) {
                absent.add(code);
            }
        }
        return absent;
    }

    /**
     * 语言在列表里那一行字：读的是那门语言自己的 {@code language.display}，
     * 不是当前界面语言的词条表 —— 原版的语言列表也永远用母语名字，切语言不会把它翻掉。
     * 文件在但没写这一条时退回代码，并在 stderr 说一声。
     */
    public static String displayName(String code) {
        if (code == null || code.isBlank()) {
            return "?";
        }
        return DISPLAY_NAMES.computeIfAbsent(code, Lang::readDisplayName);
    }

    private static String readDisplayName(String code) {
        String path = localePath(code);
        if (resource(path) == null) {
            return code;
        }
        Properties properties = new Properties();
        try (InputStream in = Lang.class.getResourceAsStream(path);
                InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException | RuntimeException unreadable) {
            System.err.println("[MSC] 语言文件读不动: " + path + " —— " + unreadable);
            return code;
        }
        String name = properties.getProperty("language.display");
        if (name == null || name.isBlank()) {
            System.err.println("[MSC] " + code + " 缺 language.display，语言列表里只能显示代码");
            return code;
        }
        return name.trim();
    }

    /** 清单文件一行一个名字；写成带 .properties 的完整文件名也认，两种写法不会并存。 */
    private static List<String> readList() {
        InputStream in = Lang.class.getResourceAsStream(LIST_PATH);
        if (in == null) {
            System.err.println("[MSC] 语言清单缺失: " + LIST_PATH + "，退回内置候选");
            return List.of(BUILT_IN);
        }
        List<String> codes = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String value = line.trim();
                if (value.isEmpty() || value.startsWith("#")) {
                    continue;
                }
                if (value.endsWith(SUFFIX)) {
                    value = value.substring(0, value.length() - SUFFIX.length()).trim();
                }
                if (!value.isEmpty() && !codes.contains(value)) {
                    codes.add(value);
                }
            }
        } catch (IOException unreadable) {
            System.err.println("[MSC] 语言清单读不动: " + LIST_PATH + " —— " + unreadable);
        }
        if (codes.isEmpty()) {
            System.err.println("[MSC] 语言清单是空的: " + LIST_PATH + "，退回内置候选");
            return List.of(BUILT_IN);
        }
        return List.copyOf(codes);
    }

    private static String localePath(String code) {
        return LOCALE_DIR + code + SUFFIX;
    }

    private static Map<String, String> load(String language) {
        Map<String, String> merged = new LinkedHashMap<>();
        read(merged, "/msc/lang/global.properties");
        read(merged, "/msc/lang/" + language + SUFFIX);
        return merged;
    }

    private static void read(Map<String, String> into, String path) {
        String resource = resource(path);
        if (resource == null) {
            System.err.println("[MSC] 语言文件缺失: " + path);
            return;
        }
        Properties properties = new Properties();
        try (InputStream in = Lang.class.getResourceAsStream(path);
                InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException | RuntimeException unreadable) {
            System.err.println("[MSC] 语言文件读不动: " + path + " —— " + unreadable);
            return;
        }
        for (String key : properties.stringPropertyNames()) {
            into.put(key, properties.getProperty(key));
        }
    }

    private static String resource(String path) {
        return Lang.class.getResource(path) == null ? null : path;
    }

    private Lang() {
    }
}
