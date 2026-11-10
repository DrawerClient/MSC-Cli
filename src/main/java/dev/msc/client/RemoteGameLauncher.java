package dev.msc.client;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.msc.auth.Account;
import dev.msc.config.GlobalSettings;

/** 从 MSC 内直接启动原版客户端并 quickPlay 进入指定远程地址。 */
public final class RemoteGameLauncher {
    public record Result(Process process, String version, String error) {
        public boolean ok() {
            return process != null && error.isEmpty();
        }
    }

    public static Result launch(String address) {
        try {
            Path minecraftDir = minecraftDir();
            Path versionDir = newestVersion(minecraftDir);
            if (versionDir == null) {
                return new Result(null, "", "未找到可启动的原版版本");
            }
            String version = versionDir.getFileName().toString();
            String json = Files.readString(versionDir.resolve(version + ".json"),
                    StandardCharsets.UTF_8);
            String mainClass = value(json, "mainClass", "net.minecraft.client.main.Main");
            Matcher assetMatcher = Pattern.compile(
                            "\"assetIndex\"\\s*:\\s*\\{[^}]*?\"id\"\\s*:\\s*\"([^\"]+)\"")
                    .matcher(json);
            String assetIndex = assetMatcher.find() ? assetMatcher.group(1) : version;

            String name = GlobalSettings.shared().offlineName();
            String uuid = offlineUuid(name);
            String token = "0";
            String userType = "legacy";
            var drawer = dev.msc.auth.DrawerAccountStore.current();
            if (drawer != null) {
                name = drawer.displayName();
                uuid = drawer.uuid().replace("-", "");
                token = dev.msc.auth.DrawerAccountStore.token();
                userType = "mojang";
            }
            var profile = Account.current();
            if (drawer == null && profile != null) {
                uuid = profile.uuid() == null ? uuid : profile.uuid().replace("-", "");
                name = profile.name() == null ? name : profile.name();
                token = profile.accessToken() == null ? token : profile.accessToken();
                userType = "msa";
            }

            Path java = Path.of(System.getProperty("java.home"), "bin", "java.exe");
            String configured = GlobalSettings.shared().launchJava();
            if (configured != null && !configured.isBlank()
                    && Files.isRegularFile(Path.of(configured))) {
                java = Path.of(configured);
            }
            int memory = GlobalSettings.shared().launchMemoryMb();
            List<String> command = new ArrayList<>();
            command.add(java.toString());
            command.add("-Xms" + Math.max(256, memory / 2) + "M");
            command.add("-Xmx" + memory + "M");
            // 多开 MSC 时 Netty direct buffer 容易先撞上进程/系统内存上限，强制走堆缓冲。
            command.add("-Dio.netty.maxDirectMemory=0");
            command.add("-XX:MaxDirectMemorySize=512M");
            if (GlobalSettings.shared().launchPerformance() == 1) {
                command.add("-XX:+UseG1GC");
                command.add("-XX:+ParallelRefProcEnabled");
                command.add("-XX:MaxGCPauseMillis=50");
            } else if (GlobalSettings.shared().launchPerformance() == 2) {
                command.add("-XX:+UseSerialGC");
            }
            if (drawer != null) {
                Path injector = injectorJar();
                if (injector != null) {
                    command.add("-javaagent:" + injector + "="
                            + GlobalSettings.shared().drawerApiUrl());
                }
            }
            command.add("-Djava.library.path=" + prepareNatives(minecraftDir, versionDir));
            command.add("-cp");
            command.add(classpath(minecraftDir, versionDir));
            command.add(mainClass);
            command.addAll(List.of("--username", name, "--version", version,
                    "--gameDir", minecraftDir.toString(),
                    "--assetsDir", minecraftDir.resolve("assets").toString(),
                    "--assetIndex", assetIndex, "--uuid", uuid,
                    "--accessToken", token, "--userType", userType,
                    "--versionType", "release",
                    "--width", GlobalSettings.shared().launchWindow() == 1 ? "854" : "1280",
                    "--height", GlobalSettings.shared().launchWindow() == 1 ? "480" : "720",
                    "--quickPlayMultiplayer", address));
            Path argFile = Files.createTempFile("msc-remote-launch-", ".args");
            argFile.toFile().deleteOnExit();
            StringBuilder text = new StringBuilder();
            for (String arg : command.subList(1, command.size())) {
                text.append(quote(arg)).append('\n');
            }
            Files.writeString(argFile, text.toString(), StandardCharsets.UTF_8);
            ProcessBuilder builder = new ProcessBuilder(command.get(0), "@" + argFile);
            builder.directory(minecraftDir.toFile());
            builder.redirectErrorStream(true);
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            return new Result(builder.start(), version, "");
        } catch (Exception failure) {
            return new Result(null, "", failure.toString());
        }
    }

    private static Path injectorJar() {
        try {
            Path target = Path.of(System.getProperty("msc.home",
                    System.getProperty("user.home") + "/.msc"), "authlib-injector.jar");
            if (Files.isRegularFile(target)) {
                return target;
            }
            try (var in = RemoteGameLauncher.class.getResourceAsStream(
                    "/msc/authlib-injector.jar")) {
                if (in == null) {
                    return null;
                }
                Files.createDirectories(target.getParent());
                Files.copy(in, target);
                return target;
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Path minecraftDir() {
        String saved = GlobalSettings.shared().minecraftDir();
        return saved == null || saved.isBlank()
                ? Path.of(System.getProperty("user.home"), "AppData", "Roaming", ".minecraft")
                : Path.of(saved);
    }

    private static Path newestVersion(Path minecraftDir) throws Exception {
        Path dir = minecraftDir.resolve("versions");
        if (!Files.isDirectory(dir)) {
            return null;
        }
        return Files.list(dir).filter(Files::isDirectory).filter(path -> {
            String name = path.getFileName().toString();
            return Files.isRegularFile(path.resolve(name + ".json"))
                    && Files.isRegularFile(path.resolve(name + ".jar"));
        }).max((a, b) -> a.getFileName().toString()
                .compareToIgnoreCase(b.getFileName().toString())).orElse(null);
    }

    private static String classpath(Path minecraftDir, Path versionDir) throws Exception {
        List<String> entries = new ArrayList<>();
        entries.add(versionDir.resolve(versionDir.getFileName() + ".jar").toString());
        for (Path jar : libraryJars(minecraftDir, versionDir)) {
            entries.add(jar.toString());
        }
        return String.join(File.pathSeparator, entries);
    }

    private static List<Path> libraryJars(Path minecraftDir, Path versionDir) throws Exception {
        String json = Files.readString(versionDir.resolve(versionDir.getFileName() + ".json"),
                StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        java.util.LinkedHashSet<Path> jars = new java.util.LinkedHashSet<>();
        Path libraries = minecraftDir.resolve("libraries");
        while (matcher.find()) {
            String[] parts = matcher.group(1).split(":");
            if (parts.length < 3) continue;
            String group = parts[0].replace('.', '/');
            String artifact = parts[1];
            String version = parts[2];
            String classifier = parts.length > 3 ? "-" + parts[3] : "";
            Path jar = libraries.resolve(group).resolve(artifact).resolve(version)
                    .resolve(artifact + "-" + version + classifier + ".jar");
            if (Files.isRegularFile(jar)) jars.add(jar);
        }
        return new ArrayList<>(jars);
    }

    private static Path prepareNatives(Path minecraftDir, Path versionDir) throws Exception {
        Path natives = versionDir.resolve("natives-msc");
        Files.createDirectories(natives);
        for (Path jar : libraryJars(minecraftDir, versionDir)) {
            if (!jar.getFileName().toString().contains("natives-windows")) continue;
            try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory() || !(name.endsWith(".dll")
                            || name.endsWith(".so") || name.endsWith(".dylib"))) continue;
                    try (var in = zip.getInputStream(entry)) {
                        Files.copy(in, natives.resolve(Path.of(name).getFileName().toString()),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } catch (Exception ignored) {
                        // 单个损坏条目不影响启动
                    }
                }
            } catch (Exception ignored) {
                // 跳过坏 natives jar
            }
        }
        return natives;
    }

    private static String offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8))
                .toString().replace("-", "");
    }

    private static String quote(String arg) {
        return '"' + arg.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static String value(String json, String key, String fallback) {
        Matcher matcher = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        return matcher.find() ? matcher.group(1) : fallback;
    }
}
