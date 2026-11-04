package dev.msc.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;

/**
 * 词条表的对照测试：这三件事是界面最容易悄悄坏掉的 ——
 * 缺词条时必须看得见（显示 key 并记一笔），换语言要真的换，占位符写错不能把界面带崩。
 */
class LangTest {

    @Test
    void bundledLocalesAreAvailable() {
        assertTrue(Lang.available().contains("zh_CN"), "zh_CN 词条必须在包里: " + Lang.available());
        assertEquals("简体中文", Lang.displayName("zh_CN"));
    }

    @Test
    void readsGlobalAndLocaleEntries() {
        // global 里的是不随语言变的字面
        assertEquals("MSC", Lang.t("brand.msc"));
        // zh_CN 里的是界面上的话，带参数走 String.format
        assertEquals("完成", Lang.t("common.done"));
        assertEquals("焦点服务端 - 试验台", Lang.t("run.title", "试验台"));
    }

    @Test
    void noChineseBulletSeparatorLeft() {
        // 分隔符统一走半角 -：中文圆点在 8 号字上像个脏点，还容易和省略号混。
        // 直接读文件而不是走 Lang.t，免得为一条测试往生产 API 上加 keys()。
        for (String path : List.of("/msc/lang/zh_CN.properties", "/msc/lang/global.properties")) {
            Properties properties = new Properties();
            InputStream in = LangTest.class.getResourceAsStream(path);
            assertNotNull(in, "词条文件要在包里: " + path);
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException unreadable) {
                fail("词条读不动: " + path + " - " + unreadable);
            }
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
}
