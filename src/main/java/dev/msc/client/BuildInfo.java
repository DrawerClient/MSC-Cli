package dev.msc.client;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** 客户端版本号，构建时由 processResources 写进 msc-version.properties。 */
public final class BuildInfo {
    public static final String VERSION = readVersion();

    private BuildInfo() {
    }

    private static String readVersion() {
        Properties props = new Properties();
        try (InputStream in = BuildInfo.class.getResourceAsStream("/msc-version.properties")) {
            if (in != null) {
                props.load(in);
            }
        } catch (IOException e) {
            return "unknown";
        }
        return props.getProperty("version", "unknown");
    }
}
