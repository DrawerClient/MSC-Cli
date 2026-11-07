package dev.msc.ui.screen;

import java.awt.Desktop;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiSlider;
import dev.msc.ui.RowWidget;
import dev.msc.ui.UiColors;
import dev.msc.ui.WidgetTip;

/**
 * 「存储设置」：软件设置留在 C 盘，游戏侧数据默认落在 exe/jar 同级的 .msc。
 *
 * 顶上的「客户端存储上限」不是在设配额，而是在设「允许本程序写多少」：
 * 0 = §c不保存本程序更改，拉满 = 无限制，次满 = 当前各存储位置所在盘的剩余空间之和，
 * 中间按剩余空间的百分比分 100 档（百分数读起来最直观，且 100% 正好对着「剩余空间」）。
 * 每一行是「位置 + 打开 + 重置」，重置会先弹和退出游戏同一个确认框。
 */
public final class StorageScreen extends SettingsPageScreen {
    private static final int STORE_COUNT = 100;

    private final GlobalSettings settings = GlobalSettings.shared();
    private GuiSlider limit;

    @Override
    protected void build() {
        limit = addFullSlider(Lang.t("storage.limit"), 0, STORE_COUNT + 1, 1, capPosition(),
                this::limitLabel, this::applyLimit);
        addLabel(Lang.t("storage.hint"), UiColors.DIM);
        rows.full(new StorageRow("settings", Lang.t("storage.settings")));
        rows.full(new StorageRow("server", Lang.t("storage.server")));
        rows.full(new StorageRow("saves", Lang.t("storage.saves")));
        rows.full(new StorageRow("plugins", Lang.t("storage.plugins")));
        rows.full(new StorageRow("uiPacks", Lang.t("storage.uiPacks")));
        rows.full(new StorageRow("gamePacks", Lang.t("storage.gamePacks")));
        addButton(Lang.t("storage.resetAll"), this::confirmResetAll);
    }

    private double capPosition() {
        long cap = settings.storageCap();
        if (cap < 0) {
            return STORE_COUNT + 1;
        }
        if (cap == 0) {
            return 0;
        }
        long free = Math.max(1, freeSpace());
        return Math.max(1, Math.min(STORE_COUNT,
                Math.round(cap * (double) STORE_COUNT / free)));
    }

    private void applyLimit(double position) {
        if (position >= STORE_COUNT + 0.5) {
            settings.setStorageCap(-1);
        } else if (position < 0.5) {
            settings.setStorageCap(0);
        } else {
            settings.setStorageCap(Math.round(freeSpace() * position / STORE_COUNT));
        }
    }

    private String limitLabel(double position) {
        long free = freeSpace();
        if (position < 0.5) {
            return "§c" + Lang.t("storage.limit.none");
        }
        if (position >= STORE_COUNT + 0.5) {
            return Lang.t("storage.limit.unlimited", gb(free));
        }
        if (position >= STORE_COUNT - 0.5) {
            return Lang.t("storage.limit.free", gb(free));
        }
        long value = Math.round(free * position / STORE_COUNT);
        return Lang.t("storage.limit.value", gb(value), gb(free), Math.round(position));
    }

    /** 各存储位置所在盘的去重剩余空间之和；盘找不到就跳过。 */
    private long freeSpace() {
        Set<String> seen = new HashSet<>();
        long total = 0;
        for (String key : List.of("settings", "server", "saves", "plugins", "uiPacks", "gamePacks")) {
            Path path = settings.storagePath(key);
            while (path != null && !Files.exists(path)) {
                path = path.getParent();
            }
            if (path == null) {
                continue;
            }
            try {
                FileStore store = Files.getFileStore(path);
                if (seen.add(store.name() + "|" + store.type())) {
                    total += store.getUsableSpace();
                }
            } catch (Exception ignored) {
                // 读不到这块盘就少算一块，不把 NaN 写进上限
            }
        }
        return Math.max(0, total);
    }

    private static String gb(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private void confirmResetAll() {
        window.push(ConfirmScreen.danger(() -> {
            settings.resetStorage();
            init();
        }));
    }

    @Override
    protected String title() {
        return Lang.t("storage.title");
    }

    /** 一行：名字 + 位置按钮 + 重置；位置按钮点开目录，重置只回这一项。 */
    private final class StorageRow implements RowWidget {
        private final String key;
        private final String label;
        private final GuiButton pathButton;
        private final GuiButton resetButton;

        private StorageRow(String key, String label) {
            this.key = key;
            this.label = label;
            this.pathButton = new GuiButton(0, 0, 200, settings.storagePath(key).toString(),
                    this::open);
            this.resetButton = new GuiButton(0, 0, 46, Lang.t("storage.reset"),
                    this::confirmReset);
        }

        @Override
        public void setBounds(int x, int y, int width) {
            pathButton.setBounds(x + 116, y, Math.max(60, width - 116 - 50));
            resetButton.setBounds(x + width - 46, y, 46);
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY) {
            graphics.textShadow(label, pathButton.x() - 112, pathButton.y() + 6, UiColors.WHITE);
            pathButton.render(graphics, mouseX, mouseY);
            resetButton.render(graphics, mouseX, mouseY);
        }

        @Override
        public boolean click(int mouseX, int mouseY) {
            return pathButton.click(mouseX, mouseY) || resetButton.click(mouseX, mouseY);
        }

        @Override
        public WidgetTip tipAt(int mouseX, int mouseY) {
            WidgetTip tip = pathButton.tipAt(mouseX, mouseY);
            return tip != null ? tip : resetButton.tipAt(mouseX, mouseY);
        }

        private void open() {
            Path path = settings.storagePath(key);
            try {
                Files.createDirectories(path);
                Desktop.getDesktop().open(path.toFile());
            } catch (Exception cannotOpen) {
                noticeWarn(Lang.t("storage.openFailed", cannotOpen.getMessage()));
            }
        }

        private void confirmReset() {
            window.push(ConfirmScreen.danger(() -> {
                settings.resetStoragePath(key);
                init();
            }));
        }
    }
}
