package dev.msc.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * plugin.yml 平面解析的对照测试：commands/permissions 是嵌套 map，
 * 深层的 description/usage/default 不能被各算一条，否则界面里的「命令 3」是假的。
 */
class PluginJarParseTest {

    @Test
    void 嵌套块的条目只数最浅一层() {
        Map<String, Object> yaml = PluginJar.parse("""
                name: MscProbe
                version: 0.1.0
                main: dev.msc.probe.MscProbePlugin
                api-version: '1.21'
                author: MSC
                depend: []
                softdepend:
                  - Spark
                commands:
                  mscprobe:
                    description: 打印插件自检状态
                    usage: /mscprobe
                permissions:
                  mscprobe.use:
                    description: 允许使用自检命令
                    default: op
                """);

        assertEquals("MscProbe", yaml.get("name"));
        assertEquals("1.21", yaml.get("api-version"));
        assertEquals(List.of(), yaml.get("depend"));
        assertEquals(List.of("Spark"), yaml.get("softdepend"));
        assertEquals(1, PluginJar.count(yaml.get("commands")));
        assertEquals(1, PluginJar.count(yaml.get("permissions")));
    }

    @Test
    void 列表与多个同级键都按实际条数算() {
        Map<String, Object> yaml = PluginJar.parse("""
                commands:
                  one:
                    description: a
                  two:
                    description: b
                      更深一层
                permissions:
                  - p.a
                  - p.b
                  - p.c
                """);

        assertEquals(2, PluginJar.count(yaml.get("commands")));
        assertEquals(3, PluginJar.count(yaml.get("permissions")));
    }

    @Test
    void 注释与空值不产生条目() {
        Map<String, Object> yaml = PluginJar.parse("""
                # 整行注释
                name: Sample   # 行尾注释
                description: https://example.com/#anchor
                load:
                version: 1.0
                """);

        assertEquals("Sample", yaml.get("name"));
        assertEquals("https://example.com/#anchor", yaml.get("description"));
        // "load:" 后面什么都没有：记成空块而不是 null，界面上按空值留白
        assertEquals(List.of(), yaml.get("load"));
        assertEquals("1.0", yaml.get("version"));
        assertTrue(PluginJar.count(yaml.get("commands")) == 0);
    }
}
