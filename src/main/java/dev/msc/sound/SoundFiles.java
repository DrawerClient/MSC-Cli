package dev.msc.sound;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import dev.msc.config.GlobalSettings;

/**
 * 按类目找音频文件。两个出处，内置的先排：
 * <ul>
 *   <li>打包在 `resources/msc/sound/&lt;类目&gt;/` 里的那一份；</li>
 *   <li>使用者自己往 `~/.msc/sounds/&lt;类目&gt;/` 丢的那一份 —— 想换主界面音乐不用重编。</li>
 * </ul>
 *
 * 类目就是文件夹：主界面背景音乐是 `music/menu`，按键声是 `ui`。
 * 目录枚举要同时顾两种装载形态 —— `gradle run` 下资源是磁盘目录，打成 jar 后是 jar 条目。
 */
public final class SoundFiles {
    /** 主界面背景音乐。 */
    public static final String MENU_MUSIC = "music/menu";
    /** 按钮与界面的音。 */
    public static final String UI = "ui";

    private static final String BUNDLE_PREFIX = "/msc/sound/";

    /** 一个候选文件：要么在磁盘上（file），要么是 classpath 资源（resource）。 */
    public record Item(String name, String origin, Path file, String resource) {
        public byte[] bytes() throws IOException {
            if (file != null) {
                return Files.readAllBytes(file);
            }
            try (InputStream in = SoundFiles.class.getResourceAsStream(resource)) {
                if (in == null) {
                    throw new IOException("资源读不到: " + resource);
                }
                return in.readAllBytes();
            }
        }
    }

    private SoundFiles() {
    }

    public static List<Item> list(String category) {
        List<Item> items = new ArrayList<>();
        fromBundle(items, category);
        fromDirectory(items, GlobalSettings.home().resolve("sounds").resolve(category), "本机");
        return items;
    }

    private static void fromBundle(List<Item> items, String category) {
        URL url = SoundFiles.class.getResource(BUNDLE_PREFIX + category);
        if (url == null) {
            return;
        }
        if ("jar".equals(url.getProtocol())) {
            try {
                JarURLConnection connection = (JarURLConnection) url.openConnection();
                String entryPrefix = url.getPath().substring(url.getPath().indexOf("!/") + 2) + "/";
                try (var jar = connection.getJarFile()) {
                    jar.stream()
                            .filter(entry -> !entry.isDirectory() && entry.getName().startsWith(entryPrefix))
                            .map(entry -> entry.getName())
                            .sorted()
                            .forEach(name -> items.add(new Item(fileName(name),
                                    "MSC 内置 jar " + name, null, "/" + name)));
                }
            } catch (IOException unreadable) {
                System.err.println("[MSC] 内置音频目录读不动: " + category + " —— " + unreadable);
            }
            return;
        }
        try {
            fromDirectory(items, Path.of(url.toURI()), "MSC 内置");
        } catch (Exception notADirectory) {
            System.err.println("[MSC] 内置音频目录认不出来: " + category + " —— " + notADirectory);
        }
    }

    private static void fromDirectory(List<Item> items, Path directory, String origin) {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (Stream<Path> files = Files.list(directory)) {
            files.filter(Files::isRegularFile)
                    .sorted()
                    .forEach(file -> items.add(new Item(file.getFileName().toString(),
                            origin + " " + file.getFileName(), file, null)));
        } catch (IOException unreadable) {
            System.err.println("[MSC] 音频目录读不动: " + directory + " —— " + unreadable);
        }
    }

    private static String fileName(String entryName) {
        int slash = entryName.lastIndexOf('/');
        return slash < 0 ? entryName : entryName.substring(slash + 1);
    }
}
