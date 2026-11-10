package dev.msc.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * 词条表的对照测试：这三件事是界面最容易悄悄坏掉的 ——
 * 缺词条时必须看得见（显示 key 并记一笔），换语言要真的换，占位符写错不能把界面带崩。
 */
class LangTest {

    @Test
    void bundledLocalesAreAvailable() {
        assertTrue(Lang.available().contains("zh_CN"), "zh_CN 词条必须在包里: " + Lang.available());
        assertEquals("简体中文 (中国大陆)", Lang.displayName("zh_CN"));
        // en_UK 以前只是躺在盘上、清单里没点过名，现在三份都是可选语言
        assertTrue(Lang.available().containsAll(List.of("en_US", "en_UK")), "清单: " + Lang.available());
    }

    @Test
    void displayNameComesFromEachLanguageFile() {
        // 列表里那一行是语言文件自称的名字，和当前界面语言无关
        assertEquals("English (US)", Lang.displayName("en_US"));
        assertEquals("English (UK)", Lang.displayName("en_UK"));
        // 没有文件的代码不硬编一个名字
        assertEquals("fr_FR", Lang.displayName("fr_FR"));
    }

    @Test
    void languagesListMatchesFilesOnDisk() {
        assertTrue(Lang.listed().containsAll(List.of("zh_CN", "en_US", "en_UK")),
                "languages 清单: " + Lang.listed());
        assertEquals(List.of(), Lang.missing(), "清单里点过名的语言都得有对应文件");
    }

    @Test
    void readsGlobalAndLocaleEntries() {
        // global 里的是不随语言变的字面
        assertEquals("MSC", Lang.t("brand.msc"));
        // zh_CN 里的是界面上的话，带参数走 String.format
        assertEquals("完成", Lang.t("common.done"));
        assertEquals("Drawer Flux 服务端 - 试验台", Lang.t("run.title", "试验台"));
    }

    @Test
    void noChineseBulletSeparatorLeft() throws IOException {
        // 分隔符统一走半角 -：中文圆点在 8 号字上像个脏点，还容易和省略号混。
        // 直接读文件而不是走 Lang.t，免得为一条测试往生产 API 上加 keys()。
        for (String path : List.of("/msc/lang/zh_CN.properties", "/msc/lang/global.properties")) {
            Properties properties = readLocale(path);
            for (String key : properties.stringPropertyNames()) {
                String value = properties.getProperty(key);
                assertFalse(value.contains("·") || value.contains("——"), key + " 还带中文分隔点: " + value);
            }
        }
    }

    @Test
    void missingKeyIsShownAndRecorded() {
        Lang.clearMisses();
        assertEquals("no.such.key.at.all", Lang.t("no.such.key.at.all"));
        assertTrue(Lang.misses().contains("no.such.key.at.all"), "缺的词条要被记下来");
        Lang.clearMisses();
        assertFalse(Lang.misses().contains("no.such.key.at.all"), "clearMisses 要真清干净");
    }

    @Test
    void refusesLocaleWithoutFile() {
        String before = Lang.locale();
        assertFalse(Lang.setLocale("fr_FR"), "没有 fr_FR.properties 就不能假装换成了");
        assertEquals(before, Lang.locale());
    }

    @Test
    void malformedPlaceholderDoesNotBreakTheScreen() {
        // %d 收到字符串：格式化失败也要把原文给出去，异常名带在后面让人看得见
        String value = Lang.t("notice.plugin.rows", "不是数字", "不是数字", "不是数字");
        assertTrue(value.startsWith("%d rows"), "要看见原词条，实际 = " + value);
    }

    @Test
    void everyLiteralKeyExistsInEveryLocale() throws IOException {
        // 缺词条 = 界面上直接摆出 key，这次就抓到过一条代码在引用、三份文件都没有的。
        // 拼出来的动态 key（引号后面接 + 的）不在这里查，只查写死的字面量。
        Set<String> used = literalKeys();
        assertFalse(used.isEmpty(), "源码里要能扫到 Lang.t 的字面量 key，扫不到就是路径变了");
        Properties global = readLocale("/msc/lang/global.properties");
        Properties zh = readLocale("/msc/lang/zh_CN.properties");
        for (String file : List.of("/msc/lang/zh_CN.properties", "/msc/lang/en_US.properties",
                "/msc/lang/en_UK.properties")) {
            Properties locale = readLocale(file);
            // global 里的字面不随语言变，所以三份都要算上它
            List<String> unresolved = used.stream()
                    .filter(key -> !locale.containsKey(key) && !global.containsKey(key))
                    .sorted()
                    .toList();
            assertEquals(List.of(), unresolved, file + " 加上 global 还补不齐这些 key");
        }
        Set<String> zhKeys = zh.stringPropertyNames();
        assertEquals(zhKeys, readLocale("/msc/lang/en_US.properties").stringPropertyNames(),
                "en_US 的 key 要和 zh_CN 一条不差");
        assertEquals(zhKeys, readLocale("/msc/lang/en_UK.properties").stringPropertyNames(),
                "en_UK 的 key 要和 zh_CN 一条不差");
    }

    @Test
    void noChineseBulletSeparatorInSource() throws IOException {
        // 语言文件之外，源码里写死的明文同样按半角 - 走：中文圆点在 8 号字上像个脏点，还容易和省略号混。
        // 上一轮书面化就漏过 29 个（探针日志、焦点玩家的状态行与 [焦点-接管] 那类标签）。
        List<String> offenders = new ArrayList<>();
        try (var paths = Files.walk(Path.of("src", "main", "java"))) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).contains("·")) {
                        offenders.add(path.getFileName() + ":" + (i + 1));
                    }
                }
            }
        }
        assertEquals(List.of(), offenders, "源码里还有中文分隔点");
    }

    private static Set<String> literalKeys() throws IOException {
        Path sourceRoot = Path.of("src", "main", "java");
        assertTrue(Files.isDirectory(sourceRoot), "扫不到源码目录: " + sourceRoot.toAbsolutePath());
        Pattern pattern = Pattern.compile("Lang\\.t\\(\"([^\"]+)\"\\s*[,)]");
        Set<String> keys = new HashSet<>();
        try (var paths = Files.walk(sourceRoot)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                Matcher matcher = pattern.matcher(Files.readString(path, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    keys.add(matcher.group(1));
                }
            }
        }
        return keys;
    }

    private static Properties readLocale(String resource) throws IOException {
        Properties properties = new Properties();
        InputStream in = LangTest.class.getResourceAsStream(resource);
        assertNotNull(in, "词条文件要在包里: " + resource);
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
