package dev.msc.protocol;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MinecraftVersionsTest {
    @Test
    void looksUpRegisteredVersions() {
        assertEquals(763, MinecraftVersions.byId("1.20.1").protocol());
    }

    @Test
    void rejectsUnknownVersion() {
        assertThrows(IllegalArgumentException.class, () -> MinecraftVersions.byId("1.8.9"));
    }

    /**
     * 缓存文件按协议号命名，所以「服务端自报的那一版」必须认得准：
     * 认不出就返回 null 让调用方拒掉，不能顶 DEFAULT —— 顶上去会把 774 的表当成别的版本的权威。
     */
    @Test
    void readsTheVersionStringAServerReports() {
        assertEquals(774, MinecraftVersions.fromServerVersion("1.21.11-132-c5eb079 (MC: 1.21.11)").protocol());
        assertEquals(763, MinecraftVersions.fromServerVersion("Paper 1.20.1 (MC: 1.20.1)").protocol());
        assertEquals(774, MinecraftVersions.fromServerVersion("1.21.11").protocol());
        assertNull(MinecraftVersions.fromServerVersion("paper-1.7.10-2025 (MC: 1.7.10)"));
        assertNull(MinecraftVersions.fromServerVersion(null));
        assertNull(MinecraftVersions.fromServerVersion(""));
    }
}
