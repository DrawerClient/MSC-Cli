package dev.msc.util;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * MSC 自己的版本号，构建时由 processResources 写进 msc-version.properties。
 * 放在 util 而不是 client：这串数既是界面右下角那个版本，也是日志里 MSCFocus 那一行的头，
 * 服务端模块要读它，不能反过来依赖客户端包。
 */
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
