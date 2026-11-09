package dev.msc.ui.screen;

import java.awt.Desktop;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.JFileChooser;

import dev.msc.auth.Account;
import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 单人世界进入前的客户端选择页：目前接通原版客户端启动。 */
public final class ClientSelectScreen extends Screen {
    private static final int PANEL_WIDTH = 464;
    private static final int PANEL_TOP = 60;
    private static final int MODE_Y = 32;
    private static final int DONE_BOTTOM = 26;

    private final String worldName;
    private final Path worldPath;
    private final List<GuiButton> tabs = new ArrayList<>();
    private final List<Path> versions = new ArrayList<>();
    private final List<GuiButton> versionButtons = new ArrayList<>();
    private final dev.msc.ui.ScrollArea versionScroll = new dev.msc.ui.ScrollArea();
    private int listLeft;
    private int listTop;
    private int listWidth;
    private int listHeight;
    private GuiTextField folderField;
    private GuiButton browseButton;
    private GuiButton launchButton;
    private GuiButton launchSettingsButton;
    private GuiButton doneButton;
    private Path minecraftDir;
    private int selectedVersion = -1;
    private int mode;
    private String status = "";
    private volatile Process launchProcess;
    private volatile int launchPercent;
    private volatile String launchStep = "";
    private volatile int launchSeverity;
    private volatile String launchVersion = "";
    private volatile boolean stopping;
    private final java.util.concurrent.ConcurrentLinkedDeque<String> launchLog =
            new java.util.concurrent.ConcurrentLinkedDeque<>();
    private GuiButton consoleButton;
    private static final java.util.Map<String, ClientSelectScreen> CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static ClientSelectScreen cached(String worldName, Path worldPath) {
        String key = worldPath == null ? worldName : worldPath.toAbsolutePath().toString();
        return CACHE.computeIfAbsent(key, ignored -> new ClientSelectScreen(worldName, worldPath));
    }

    private int panelLeft;
    private int panelTop;
    private int panelBottom;
    private int panelWidth;

    public ClientSelectScreen(String worldName, Path worldPath) {
        this.worldName = worldName;
        this.worldPath = worldPath;
        String saved = GlobalSettings.shared().minecraftDir();
        this.minecraftDir = saved == null || saved.isBlank()
                ? Path.of(System.getProperty("user.home"), "AppData", "Roaming", ".minecraft")
                : Path.of(saved);
    }

    @Override
    protected void init() {
        int gap = 6;
        int each = (Math.min(PANEL_WIDTH, width - 8) - gap * 3) / 4;
        int left = width / 2 - (each * 4 + gap * 3) / 2;
        for (int i = 0; i < 4; i++) {
            final int index = i;
            GuiButton tab = new GuiButton(left + i * (each + gap), MODE_Y, each,
                    Lang.t("clientselect.tab." + i), () -> mode = index);
            tabs.add(tab);
        }
        folderField = new GuiTextField(0, 0, 100, minecraftDir.toString());
        browseButton = new GuiButton(0, 0, 60, Lang.t("clientselect.browse"), this::browse);
        launchButton = new GuiButton(0, 0, 100, Lang.t("clientselect.launch"), this::launch);
        launchSettingsButton = new GuiButton(0, 0, 100, Lang.t("clientselect.launchSettings"),
                () -> window.push(new LaunchSettingsScreen()));
        doneButton = new GuiButton(0, 0, 100, Lang.t("common.done"), () -> window.pop());
        consoleButton = new GuiButton(width - 4 - 26, 4, 26, 26,
                Lang.t("clientselect.console"), this::openConsole)
                .setIcon(dev.msc.ui.UiTextures.FOCUS_VIEW);
        scanVersions();
    }

    private void browse() {
        JFileChooser chooser = new JFileChooser(minecraftDir.toFile());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            minecraftDir = chooser.getSelectedFile().toPath();
            folderField.setValue(minecraftDir.toString());
            GlobalSettings.shared().setMinecraftDir(minecraftDir.toString());
            scanVersions();
        }
    }

    private void scanVersions() {
        versions.clear();
        versionButtons.clear();
        selectedVersion = -1;
        Path dir = minecraftDir.resolve("versions");
        if (Files.isDirectory(dir)) {
            try (var stream = Files.list(dir)) {
                for (Path path : stream.filter(Files::isDirectory).toList()) {
                    String name = path.getFileName().toString();
                    if (Files.isRegularFile(path.resolve(name + ".json"))
                            && Files.isRegularFile(path.resolve(name + ".jar"))) {
                        versions.add(path);
                    }
                }
            } catch (Exception ignored) {
                status = "无法读取版本目录";
            }
        }
        versions.sort((a, b) -> b.getFileName().toString()
                .compareToIgnoreCase(a.getFileName().toString()));
        if (!versions.isEmpty()) {
            selectedVersion = 0;
        }
        versionScroll.setRows(versions.size());
    }

    private void launch() {
        if (launchProcess != null && launchProcess.isAlive()) {
            stopping = true;
            setProgress(launchPercent, Lang.t("clientselect.stopping"), 1);
            launchProcess.destroy();
            return;
        }
        stopping = false;
        try {
            Path typed = Path.of(folderField.value());
            if (!typed.equals(minecraftDir) && Files.isDirectory(typed)) {
                minecraftDir = typed;
                GlobalSettings.shared().setMinecraftDir(minecraftDir.toString());
                scanVersions();
            }
        } catch (Exception ignored) {
            // 保留浏览按钮选出的目录
        }
        if (selectedVersion < 0 || selectedVersion >= versions.size()) {
            setProgress(0, Lang.t("clientselect.noVersion"), 2);
            return;
        }
        launchVersion = versions.get(selectedVersion).getFileName().toString();
        launchLog.clear();
        setProgress(2, Lang.t("clientselect.step.version"), 0);
        Thread worker = new Thread(this::launchWorker, "MSC 原版客户端启动");
        worker.setDaemon(true);
        worker.start();
    }

    private void launchWorker() {
        try {
            Path versionDir = versions.get(selectedVersion);
            String version = versionDir.getFileName().toString();
            String json = Files.readString(versionDir.resolve(version + ".json"),
                    StandardCharsets.UTF_8);
            launchVersion = version;
            setProgress(12, Lang.t("clientselect.step.read"), 0);
            String mainClass = value(json, "mainClass", "net.minecraft.client.main.Main");
            Matcher assetMatcher = Pattern.compile(
                            "\"assetIndex\"\\s*:\\s*\\{[^}]*?\"id\"\\s*:\\s*\"([^\"]+)\"")
                    .matcher(json);
            String assetIndex = assetMatcher.find() ? assetMatcher.group(1) : version;
            String uuid = offlineUuid();
            String name = GlobalSettings.shared().offlineName();
            String token = "0";
            String userType = "legacy";
            var profile = Account.current();
            if (profile != null) {
                uuid = profile.uuid() == null ? uuid : profile.uuid().replace("-", "");
                name = profile.name() == null ? name : profile.name();
                token = profile.accessToken() == null ? token : profile.accessToken();
                userType = "msa";
            }
            setProgress(28, Lang.t("clientselect.step.classpath"), 0);
            String classpath = classpath(versionDir);
            Path javaHome = Path.of(System.getProperty("java.home"), "bin");
            Path java = javaHome.resolve("java.exe");
            String configuredJava = GlobalSettings.shared().launchJava();
            if (configuredJava != null && !configuredJava.isBlank()
                    && Files.isRegularFile(Path.of(configuredJava))) {
                Path candidate = Path.of(configuredJava);
                int required = requiredJavaMajor(json);
                int actual = javaMajor(candidate);
                if (actual > 0 && required > 0 && actual < required) {
                    setProgress(18, Lang.t("clientselect.step.javaTooOld", actual, required), 1);
                } else {
                    java = candidate;
                }
            }
            Path launchGameDir = prepareLaunchGameDir();
            int memory = GlobalSettings.shared().launchMemoryMb();
            List<String> command = new ArrayList<>();
            command.add(java.toString());
            command.add("-Xms" + Math.max(256, memory / 2) + "M");
            command.add("-Xmx" + memory + "M");
            if (GlobalSettings.shared().launchPerformance() == 1) {
                command.add("-XX:+UseG1GC");
                command.add("-XX:+ParallelRefProcEnabled");
                command.add("-XX:MaxGCPauseMillis=50");
            } else if (GlobalSettings.shared().launchPerformance() == 2) {
                command.add("-XX:+UseSerialGC");
            }
            Path natives = prepareNatives(versionDir);
            command.add("-Djava.library.path=" + natives);
            command.add("-cp");
            command.add(classpath);
            command.add(mainClass);
            command.addAll(List.of("--username", name, "--version", version,
                    "--gameDir", launchGameDir.toString(),
                    "--assetsDir", minecraftDir.resolve("assets").toString(),
                    "--assetIndex", assetIndex, "--uuid", uuid,
                    "--accessToken", token, "--userType", userType,
                    "--versionType", "release",
                    "--width", GlobalSettings.shared().launchWindow() == 1 ? "854" : "1280",
                    "--height", GlobalSettings.shared().launchWindow() == 1 ? "480" : "720",
                    "--quickPlaySingleplayer", worldName));
            setProgress(55, Lang.t("clientselect.step.args"), 0);
            List<String> args = command.subList(1, command.size());
            Path argFile = Files.createTempFile("msc-launch-", ".args");
            argFile.toFile().deleteOnExit();
            StringBuilder argText = new StringBuilder();
            for (String arg : args) {
                argText.append(quoteArg(arg)).append('\n');
            }
            Files.writeString(argFile, argText.toString(), StandardCharsets.UTF_8);
            ProcessBuilder builder = new ProcessBuilder(command.get(0), "@" + argFile);
            builder.directory(launchGameDir.toFile());
            builder.redirectErrorStream(true);
            setProgress(70, Lang.t("clientselect.step.process"), 0);
            Process process = builder.start();
            launchProcess = process;
            readOutput(process);
            for (int i = 0; i < 30; i++) {
                if (!process.isAlive()) {
                    if (stopping) {
                        setProgress(0, Lang.t("clientselect.stopped"), 0);
                    } else {
                        String last = launchLog.isEmpty() ? "" : launchLog.peekLast();
                        setProgress(0, Lang.t("clientselect.step.exited",
                                String.valueOf(process.exitValue()))
                                + (last == null || last.isBlank() ? "" : " - " + last), 2);
                    }
                    return;
                }
                setProgress(Math.min(99, 76 + i), Lang.t(i < 10
                        ? "clientselect.step.window" : "clientselect.step.loading"), 0);
                Thread.sleep(100L);
            }
            setProgress(100, Lang.t("clientselect.step.done"), 0);
        } catch (Exception failure) {
            System.err.println("[ClientSelect] launch failed: " + failure);
            setProgress(0, Lang.t("clientselect.step.failed", failure.toString()), 2);
        }
    }

    private void readOutput(Process process) {
        Thread reader = new Thread(() -> {
            try (var in = new java.io.BufferedReader(
                    new java.io.InputStreamReader(process.getInputStream(),
                            StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    launchLog.addLast(line);
                    try {
                        Files.writeString(Path.of(System.getProperty("java.io.tmpdir"),
                                        "msc-launch.log"), String.join("\n", launchLog),
                                StandardCharsets.UTF_8);
                    } catch (Exception ignored) {
                        // 日志仅辅助诊断
                    }
                    while (launchLog.size() > 300) {
                        launchLog.removeFirst();
                    }
                }
            } catch (Exception ignored) {
                // 进程结束时管道会关闭
            }
        }, "MSC 原版客户端日志");
        reader.setDaemon(true);
        reader.start();
    }

    private void setProgress(int percent, String step, int severity) {
        launchPercent = Math.max(0, Math.min(100, percent));
        launchStep = step;
        launchSeverity = severity;
    }

    private static int requiredJavaMajor(String versionJson) {
        Matcher matcher = Pattern.compile("\"majorVersion\"\\s*:\\s*(\\d+)")
                .matcher(versionJson);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    private static int javaMajor(Path javaExe) {
        try {
            Path release = javaExe.toAbsolutePath().getParent().getParent().resolve("release");
            if (!Files.isRegularFile(release)) {
                return 0;
            }
            for (String line : Files.readAllLines(release, StandardCharsets.UTF_8)) {
                if (line.startsWith("JAVA_VERSION=")) {
                    Matcher matcher = Pattern.compile("(\\d+)").matcher(line);
                    return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
                }
            }
        } catch (Exception ignored) {
            // 无法判断时沿用用户指定路径
        }
        return 0;
    }

    /** 原版 launcher 会把 natives jar 里的 dll 解出来；这里做同样的事。 */
    private Path prepareNatives(Path versionDir) throws Exception {
        Path natives = versionDir.resolve("natives-msc");
        Files.createDirectories(natives);
        Path libraries = minecraftDir.resolve("libraries");
        if (!Files.isDirectory(libraries)) {
            return natives;
        }
        try {
            for (Path jar : libraryJars(versionDir)) {
                if (!jar.getFileName().toString().contains("natives-windows")) {
                    continue;
                }
                try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
                    var entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        var entry = entries.nextElement();
                        String name = entry.getName();
                        if (entry.isDirectory() || !(name.endsWith(".dll")
                                || name.endsWith(".so") || name.endsWith(".dylib"))) {
                            continue;
                        }
                        try (var in = zip.getInputStream(entry)) {
                            Path target = natives.resolve(Path.of(name).getFileName().toString());
                            Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        } catch (Exception brokenEntry) {
                            // 单个损坏条目不应拖垮整个启动
                        }
                    }
                } catch (Exception brokenJar) {
                    System.err.println("[ClientSelect] skip broken natives jar: " + jar
                            + " (" + brokenJar + ")");
                }
            }
        } catch (Exception brokenLibraries) {
            System.err.println("[ClientSelect] natives scan failed: " + brokenLibraries);
        }
        return natives;
    }

    /** 原版 quickPlay 只认 <gameDir>/saves/<文件夹名>；MSC 的世界可能直接在 server/world。 */
    private Path prepareLaunchGameDir() throws Exception {
        if (worldPath == null) {
            return minecraftDir;
        }
        Path parent = worldPath.getParent();
        if (parent != null && "saves".equals(parent.getFileName().toString())) {
            return parent.getParent();
        }
        Path staging = Path.of(System.getProperty("java.io.tmpdir"), "msc-quickplay",
                Integer.toHexString(worldPath.toString().hashCode()));
        Path saves = staging.resolve("saves");
        Files.createDirectories(saves);
        Path link = saves.resolve(worldName);
        if (!Files.isDirectory(link)) {
            Process linkProcess = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J",
                    link.toString(), worldPath.toString()).redirectErrorStream(true).start();
            linkProcess.waitFor();
        }
        if (!Files.isDirectory(link)) {
            // Junction 不可用时退回复制；大世界会慢，但能进入。
            copyWorld(worldPath, link);
        }
        return staging;
    }

    private static void copyWorld(Path source, Path target) throws Exception {
        try (var stream = Files.walk(source)) {
            for (Path path : stream.toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static String quoteArg(String arg) {
        return '"' + arg.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private String classpath(Path versionDir) throws Exception {
        List<String> entries = new ArrayList<>();
        entries.add(versionDir.resolve(versionDir.getFileName() + ".jar").toString());
        for (Path jar : libraryJars(versionDir)) {
            entries.add(jar.toString());
        }
        return String.join(File.pathSeparator, entries);
    }

    /** 按版本 JSON 的 Maven 坐标挑库，避免把 libraries 下多个版本的同名库全塞进 classpath。 */
    private List<Path> libraryJars(Path versionDir) throws Exception {
        String json = Files.readString(versionDir.resolve(versionDir.getFileName() + ".json"),
                StandardCharsets.UTF_8);
        Matcher matcher = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        java.util.LinkedHashSet<Path> jars = new java.util.LinkedHashSet<>();
        Path libraries = minecraftDir.resolve("libraries");
        while (matcher.find()) {
            String[] parts = matcher.group(1).split(":");
            if (parts.length < 3) {
                continue;
            }
            String group = parts[0].replace('.', '/');
            String artifact = parts[1];
            String version = parts[2];
            String classifier = parts.length > 3 ? "-" + parts[3] : "";
            Path jar = libraries.resolve(group).resolve(artifact).resolve(version)
                    .resolve(artifact + "-" + version + classifier + ".jar");
            if (Files.isRegularFile(jar)) {
                jars.add(jar);
            }
        }
        return new ArrayList<>(jars);
    }

    private String offlineUuid() {
        String name = GlobalSettings.shared().offlineName();
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8))
                .toString().replace("-", "");
    }

    private static String value(String json, String key, String fallback) {
        Matcher matcher = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        return matcher.find() ? matcher.group(1) : fallback;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        layout();
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("clientselect.title"), width / 2, 16, 8,
                UiColors.WHITE, true);
        consoleButton.render(graphics, mouseX, mouseY);
        String consoleCaption = launchProcess != null && launchProcess.isAlive()
                ? Lang.t("clientselect.console.client") : Lang.t("clientselect.console");
        graphics.text(consoleCaption, width - 4 - graphics.textWidth(consoleCaption), 36,
                UiColors.DIM);
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).setSelected(i == mode);
            tabs.get(i).render(graphics, mouseX, mouseY);
        }
        graphics.fill(panelLeft, panelTop, panelWidth, panelBottom - panelTop, 0xC8000000);
        graphics.outline(panelLeft, panelTop, panelWidth, panelBottom - panelTop, UiColors.EDGE);
        if (mode == 0) {
            folderField.render(graphics, seconds);
            browseButton.render(graphics, mouseX, mouseY);
            graphics.fill(listLeft, listTop, listWidth, listHeight, 0x50000000);
            graphics.outline(listLeft - 2, listTop - 2, listWidth + 4, listHeight + 4, UiColors.EDGE);
            if (versions.isEmpty()) {
                graphics.textCentered(Lang.t("clientselect.noVersions"), width / 2,
                        listTop + 16, 8, UiColors.HINT, false);
            }
            for (int i = 0; i < versionButtons.size(); i++) {
                versionButtons.get(i).render(graphics, mouseX, mouseY);
            }
            versionScroll.render(graphics, mouseX, mouseY);
            boolean clientRunning = launchProcess != null && launchProcess.isAlive();
            launchButton.setLabel(Lang.t(clientRunning
                    ? "clientselect.stopProcess" : "clientselect.launch"));
            launchButton.setLabelColor(clientRunning ? UiColors.WARNING : 0);
            launchButton.render(graphics, mouseX, mouseY);
            launchSettingsButton.render(graphics, mouseX, mouseY);
            renderLaunchStatus(graphics, seconds);
            graphics.text(Lang.t("clientselect.world", worldName), panelLeft + 8,
                    panelTop + 12, UiColors.GOLD);
        } else {
            graphics.textCentered(Lang.t("clientselect.pending"), width / 2,
                    panelTop + 40, 8, UiColors.HINT, false);
        }
        doneButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    private void layout() {
        panelWidth = Math.min(PANEL_WIDTH, width - 8);
        panelLeft = width / 2 - panelWidth / 2;
        panelTop = PANEL_TOP;
        panelBottom = height - DONE_BOTTOM - 10;
        folderField.setBounds(panelLeft + 8, panelTop + 26, panelWidth - 84);
        browseButton.setBounds(panelLeft + panelWidth - 70, panelTop + 26, 62);
        listLeft = panelLeft + 8;
        listWidth = panelWidth - 16;
        listTop = panelTop + 52;
        listHeight = Math.max(24, panelBottom - 44 - listTop);
        versionScroll.layout(listLeft, listTop, listWidth, listHeight, 15);
        versionScroll.setRows(versions.size());
        versionButtons.clear();
        int visible = Math.max(1, listHeight / 15);
        int first = versionScroll.first();
        for (int i = 0; i < visible; i++) {
            int index = first + i;
            if (index >= versions.size()) {
                break;
            }
            final int chosen = index;
            GuiButton button = new GuiButton(listLeft + 12, listTop + i * 15, listWidth - 24, 14,
                    versions.get(index).getFileName().toString(), () -> selectedVersion = chosen);
            button.setSelected(index == selectedVersion);
            versionButtons.add(button);
        }
        launchButton.setBounds(panelLeft + panelWidth - 108, panelBottom - 30, 100);
        launchSettingsButton.setBounds(panelLeft + 8, panelBottom - 30, 100);
        int doneWidth = Math.min(200, panelWidth);
        doneButton.setBounds(panelLeft + (panelWidth - doneWidth) / 2, height - DONE_BOTTOM,
                doneWidth);
        consoleButton.setBounds(width - 4 - 26, 4, 26);
    }

    private void renderLaunchStatus(GuiGraphics graphics, double seconds) {
        int y = panelBottom - 9;
        int x = panelLeft + 8;
        String headline = launchProcess != null
                ? Lang.t("clientselect.startedHead") : Lang.t("clientselect.launch");
        graphics.text(headline, x, y, launchSeverity == 2 ? UiColors.WARNING : UiColors.GREEN);
        int cursor = x + graphics.textWidth(headline) + 6;
        if (launchPercent > 0 && launchPercent < 100) {
            String spin = "|/-\\";
            graphics.text(String.valueOf(spin.charAt((int) (seconds * 8) % spin.length())),
                    cursor, y, UiColors.WHITE);
            cursor += 7;
        }
        String percent = launchPercent + "/100";
        graphics.text(percent, cursor, y, UiColors.WHITE);
        cursor += graphics.textWidth(percent) + 6;
        int color = launchSeverity == 2 ? UiColors.WARNING
                : launchSeverity == 1 ? UiColors.GOLD : UiColors.GREEN;
        String step = launchStep == null || launchStep.isBlank()
                ? Lang.t("clientselect.step.ready") : launchStep;
        int room = panelLeft + panelWidth - 8 - cursor;
        graphics.text(graphics.fit(step, Math.max(0, room)), cursor, y, color);
    }

    private void openConsole() {
        if (launchProcess != null && launchProcess.isAlive() && launchPercent >= 100) {
            bringClientToFront();
            return;
        }
        window.push(new ClientConsoleScreen(launchVersion, launchProcess, launchLog,
                launchPercent, launchStep));
    }

    private void bringClientToFront() {
        try {
            long pid = launchProcess.pid();
            new ProcessBuilder("powershell", "-NoProfile", "-Command",
                    "(New-Object -ComObject WScript.Shell).AppActivate(" + pid + ")")
                    .start();
        } catch (Exception ignored) {
            // 无窗口或系统不支持时保持原样
        }
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (consoleButton.click(mouseX, mouseY)) {
            return true;
        }
        for (GuiButton tab : tabs) {
            if (tab.click(mouseX, mouseY)) {
                return true;
            }
        }
        if (mode == 0) {
            if (folderField.click(mouseX, mouseY) || browseButton.click(mouseX, mouseY)) {
                return true;
            }
            if (versionScroll.press(mouseX, mouseY)) {
                return true;
            }
            for (GuiButton version : versionButtons) {
                if (version.click(mouseX, mouseY)) {
                    return true;
                }
            }
            if (launchButton.click(mouseX, mouseY)
                    || launchSettingsButton.click(mouseX, mouseY)) {
                return true;
            }
        }
        return doneButton.click(mouseX, mouseY);
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        versionScroll.drag(mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        versionScroll.release();
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        if (mode == 0) {
            versionScroll.scroll(amount);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key) {
        return folderField.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        folderField.charTyped(value);
        return true;
    }
}
