package dev.msc.protocol;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
