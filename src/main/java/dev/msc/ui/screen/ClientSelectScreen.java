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
    private GuiTextField folderField;
    private GuiButton browseButton;
    private GuiButton launchButton;
    private GuiButton doneButton;
    private Path minecraftDir;
    private int selectedVersion = -1;
    private int mode;
    private String status = "";

    private int panelLeft;
    private int panelTop;
    private int panelBottom;
    private int panelWidth;

    public ClientSelectScreen(String worldName, Path worldPath) {
        this.worldName = worldName;
        this.worldPath = worldPath;
        this.minecraftDir = Path.of(System.getProperty("user.home"), "AppData", "Roaming", ".minecraft");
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
        doneButton = new GuiButton(0, 0, 100, Lang.t("common.done"), () -> window.pop());
        scanVersions();
    }

    private void browse() {
        JFileChooser chooser = new JFileChooser(minecraftDir.toFile());
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            minecraftDir = chooser.getSelectedFile().toPath();
            folderField.setValue(minecraftDir.toString());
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
    }

    private void launch() {
        try {
            Path typed = Path.of(folderField.value());
            if (!typed.equals(minecraftDir) && Files.isDirectory(typed)) {
                minecraftDir = typed;
                scanVersions();
            }
        } catch (Exception ignored) {
            // 保留浏览按钮选出的目录
        }
        if (selectedVersion < 0 || selectedVersion >= versions.size()) {
            status = Lang.t("clientselect.noVersion");
            return;
        }
        try {
            Path versionDir = versions.get(selectedVersion);
            String version = versionDir.getFileName().toString();
            String json = Files.readString(versionDir.resolve(version + ".json"),
                    StandardCharsets.UTF_8);
            String mainClass = value(json, "mainClass", "net.minecraft.client.main.Main");
            String assetIndex = value(json, "assetIndex", version);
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
            String classpath = classpath(versionDir);
            Path javaHome = Path.of(System.getProperty("java.home"), "bin");
            Path java = Files.isRegularFile(javaHome.resolve("javaw.exe"))
                    ? javaHome.resolve("javaw.exe") : javaHome.resolve("java.exe");
            List<String> command = new ArrayList<>();
            command.add(java.toString());
            Path natives = versionDir.resolve("natives");
            if (Files.isDirectory(natives)) {
                command.add("-Djava.library.path=" + natives);
            }
            command.add("-cp");
            command.add(classpath);
            command.add(mainClass);
            command.addAll(List.of("--username", name, "--version", version,
                    "--gameDir", minecraftDir.toString(),
                    "--assetsDir", minecraftDir.resolve("assets").toString(),
                    "--assetIndex", assetIndex, "--uuid", uuid,
                    "--accessToken", token, "--userType", userType,
                    "--versionType", "release", "--quickPlaySingleplayer", worldName));
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(minecraftDir.toFile());
            builder.redirectErrorStream(true);
            builder.start();
            status = Lang.t("clientselect.started", version);
        } catch (Exception failure) {
            status = Lang.t("clientselect.failed", failure.getMessage());
        }
    }

    private String classpath(Path versionDir) throws Exception {
        List<String> entries = new ArrayList<>();
        entries.add(versionDir.resolve(versionDir.getFileName() + ".jar").toString());
        Path libraries = minecraftDir.resolve("libraries");
        if (Files.isDirectory(libraries)) {
            try (var stream = Files.walk(libraries)) {
                stream.filter(path -> path.toString().endsWith(".jar"))
                        .forEach(path -> entries.add(path.toString()));
            }
        }
        return String.join(File.pathSeparator, entries);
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
        for (GuiButton tab : tabs) {
            tab.render(graphics, mouseX, mouseY);
        }
        graphics.fill(panelLeft, panelTop, panelWidth, panelBottom - panelTop, 0xC8000000);
        graphics.outline(panelLeft, panelTop, panelWidth, panelBottom - panelTop, UiColors.EDGE);
        if (mode == 0) {
            folderField.render(graphics, seconds);
            browseButton.render(graphics, mouseX, mouseY);
            if (versions.isEmpty()) {
                graphics.textCentered(Lang.t("clientselect.noVersions"), width / 2,
                        panelTop + 44, 8, UiColors.HINT, false);
            }
            for (int i = 0; i < versionButtons.size(); i++) {
                versionButtons.get(i).render(graphics, mouseX, mouseY);
            }
            launchButton.render(graphics, mouseX, mouseY);
            if (!status.isEmpty()) {
                graphics.textCentered(graphics.fit(status, panelWidth - 16), width / 2,
                        panelBottom - 20, 8, UiColors.HINT, false);
            }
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
        int row = panelTop + 52;
        versionButtons.clear();
        for (int i = 0; i < Math.min(versions.size(), 6); i++) {
            final int index = i;
            GuiButton button = new GuiButton(panelLeft + 8, row + i * 15, panelWidth - 16,
                    13, versions.get(i).getFileName().toString(), () -> selectedVersion = index);
            button.setSelected(i == selectedVersion);
            versionButtons.add(button);
        }
        int launchY = panelTop + 52 + Math.min(versions.size(), 6) * 15 + 6;
        launchButton.setBounds(panelLeft + panelWidth / 2 - 70, launchY, 140);
        int doneWidth = Math.min(200, panelWidth);
        doneButton.setBounds(panelLeft + (panelWidth - doneWidth) / 2, height - DONE_BOTTOM,
                doneWidth);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        for (GuiButton tab : tabs) {
            if (tab.click(mouseX, mouseY)) {
                return true;
            }
        }
        if (mode == 0) {
            if (folderField.click(mouseX, mouseY) || browseButton.click(mouseX, mouseY)) {
                return true;
            }
            for (GuiButton version : versionButtons) {
                if (version.click(mouseX, mouseY)) {
                    return true;
                }
            }
            if (launchButton.click(mouseX, mouseY)) {
                return true;
            }
        }
        return doneButton.click(mouseX, mouseY);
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
