package dev.msc.ui.screen;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import dev.msc.i18n.Lang;
import dev.msc.server.ServerProfile;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 编辑世界：名称、图标、文件夹、备份、优化；样式照原版无页签那一页。 */
public final class EditWorldScreen extends Screen {
    private final ServerProfile.Store store;
    private final ServerProfile profile;
    private final Path worldPath;
    private GuiTextField name;
    private GuiButton saveButton;
    private GuiButton cancelButton;

    public EditWorldScreen(ServerProfile.Store store, ServerProfile profile, Path worldPath) {
        this.store = store;
        this.profile = profile;
        this.worldPath = worldPath;
    }

    @Override
    protected void init() {
        int fieldLeft = width / 2 - 150;
        name = new GuiTextField(fieldLeft, 64, 300, profile == null ? "" : profile.name());
        int bottom = height - 50;
        saveButton = new GuiButton(fieldLeft, bottom, 149, Lang.t("editworld.save"), this::save);
        cancelButton = new GuiButton(fieldLeft + 151, bottom, 149, Lang.t("editworld.cancel"),
                () -> window.pop());
    }

    private void save() {
        if (profile == null || store == null) {
            noticeWarn(Lang.t("menu.configdir.note"));
            return;
        }
        String value = name.value().trim();
        if (value.isEmpty()) {
            value = Lang.t("create.defaultName");
        }
        profile.setName(value);
        try {
            store.save(profile);
            notice(Lang.t("editworld.saved", value));
            window.pop();
        } catch (RuntimeException unwritable) {
            noticeWarn(unwritable.getMessage());
        }
    }

    private void openWorldFolder() {
        open(worldPath);
    }

    private void openBackupFolder() {
        Path backups = backupDir();
        try {
            Files.createDirectories(backups);
        } catch (IOException failure) {
            noticeWarn(failure.getMessage());
            return;
        }
        open(backups);
    }

    private Path backupDir() {
        Path parent = worldPath == null || worldPath.getParent() == null
                ? Path.of("server") : worldPath.getParent();
        return parent.resolve("backups");
    }

    private void backup() {
        if (worldPath == null || !Files.isDirectory(worldPath)) {
            noticeWarn(Lang.t("editworld.noWorld"));
            return;
        }
        try {
            Path backups = backupDir();
            Files.createDirectories(backups);
            Path target = backups.resolve(worldPath.getFileName() + "-"
                    + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
            copyTree(worldPath, target);
            notice(Lang.t("editworld.backupDone", target.getFileName().toString()));
        } catch (IOException failure) {
            noticeWarn(failure.getMessage());
        }
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path destination = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private void open(Path path) {
        if (path == null || !Files.exists(path)) {
            noticeWarn(Lang.t("editworld.missing"));
            return;
        }
        try {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(path.toFile());
            } else {
                new ProcessBuilder("explorer.exe", path.toString()).start();
            }
        } catch (IOException failure) {
            noticeWarn(failure.getMessage());
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("editworld.title"), width / 2, 8, 8, UiColors.WHITE, true);
        int fieldLeft = width / 2 - 150;
        graphics.textShadow(Lang.t("editworld.name"), fieldLeft, 54, UiColors.WHITE);
        name.render(graphics, mouseX, mouseY);
        int y = 96;
        for (String key : new String[]{"resetIcon", "openFolder", "backup", "openBackup",
                "optimize"}) {
            boolean wired = key.equals("openFolder") || key.equals("backup")
                    || key.equals("openBackup");
            GuiButton button = new GuiButton(fieldLeft, y, 300, Lang.t("editworld." + key), null);
            button.setEnabled(wired);
            button.render(graphics, mouseX, mouseY);
            y += 32;
        }
        saveButton.render(graphics, mouseX, mouseY);
        cancelButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (name.mouseClicked(mouseX, mouseY)) {
            return true;
        }
        int fieldLeft = width / 2 - 150;
        int y = 96;
        for (int index = 0; index < 5; index++) {
            if (mouseX >= fieldLeft && mouseX < fieldLeft + 300 && mouseY >= y
                    && mouseY < y + 20) {
                switch (index) {
                    case 1 -> openWorldFolder();
                    case 2 -> backup();
                    case 3 -> openBackupFolder();
                    default -> {
                    }
                }
                return true;
            }
            y += 32;
        }
        return saveButton.click(mouseX, mouseY) || cancelButton.click(mouseX, mouseY);
    }

    @Override
    public boolean keyPressed(int key) {
        return name.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        name.charTyped(value);
        return name.focused();
    }
}
