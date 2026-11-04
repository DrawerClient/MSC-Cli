package dev.msc.i18n;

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

/**
 * 界面明文的家：所有字面都写在 msc/lang/*.properties 里，代码里只留 key。
 *
 * 两份文件的分工：
 * <ul>
 *   <li>{@code global.properties} —— 不随语言变的字面：Plugin、Realms、EULA、Mojang 版权行、
 *       server.properties 里的 wire value（survival 之类）、进度条角标。这些翻不了，
 *       翻了界面就和实际写进配置的值不一致。</li>
 *   <li>{@code zh_CN.properties} —— 中文正式表，管所有「界面上的话」；以后加 en_US 就是加一个文件。</li>
 * </ul>
 * 查找顺序：当前语言 → global → key 本身。最后一级是故意的：漏词条在界面上看得见，不用猜。
 *
 * 服务端运行日志不在词条里（那是宿主写进日志环的读数，跟着界面语言变会自相矛盾）。
 */
public final class Lang {
    /** 语言候选表：文件在就算可用，所以加一门语言只要往 resources 里放一个 properties。 */
    private static final String[] CANDIDATES = {"zh_CN", "en_US"};
    private static final String FALLBACK_LOCALE = "zh_CN";

    private static volatile String locale = FALLBACK_LOCALE;
    private static volatile Map<String, String> table = load(FALLBACK_LOCALE);
    /** 要过但词条里没有的 key：界面显示原 key，同时在这里记一笔，自检跑完就能看全。 */
    private static final Set<String> misses = Collections.synchronizedSet(new LinkedHashSet<>());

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

    /** 切换语言：立刻重载词条表，返回是否真的换成了（没有那个文件就不假装换了）。 */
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

    /** 语言按钮上那一串：候选里资源真有文件的才算能选。 */
    public static List<String> available() {
        List<String> present = new ArrayList<>();
        for (String candidate : CANDIDATES) {
            if (resource("/msc/lang/" + candidate + ".properties") != null) {
                present.add(candidate);
            }
        }
        if (present.isEmpty()) {
            present.add(FALLBACK_LOCALE);
        }
        return present;
    }

    public static String nextLocale(String current) {
        List<String> options = available();
        return options.get((options.indexOf(current) + 1) % options.size());
    }

    /** 语言代码本身不翻（zh_CN 就是 zh_CN），但界面上给一句人话：见 lang.name.* 词条。 */
    public static String displayName(String code) {
        String name = table.get("lang.name." + code);
        return name == null ? code : name;
    }

    private static Map<String, String> load(String language) {
        Map<String, String> merged = new LinkedHashMap<>();
        read(merged, "/msc/lang/global.properties");
        read(merged, "/msc/lang/" + language + ".properties");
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
        } catch (IOException | NullPointerException unreadable) {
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
