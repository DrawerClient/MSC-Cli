package dev.msc.ui.screen;

import java.awt.Desktop;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

import org.lwjgl.BufferUtils;

import dev.msc.auth.Account;
import dev.msc.auth.SkinFetcher;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.PaperDollRenderer;
import dev.msc.ui.Screen;
import dev.msc.ui.ScrollArea;
import dev.msc.ui.Sprite;
import dev.msc.ui.UiColors;

/** 缓存皮肤：左侧滚动列表，右侧 PaperDoll 预览。 */
public final class SkinCacheScreen extends Screen {
    private record Entry(Path path, String label, boolean slim) {
    }

    private final List<Entry> entries = new ArrayList<>();
    private final ScrollArea scroll = new ScrollArea();
    private int selected = -1;
    private Sprite skin;
    private Sprite cape;

    private GuiButton previewButton;
    private GuiButton openFolderButton;
    private GuiButton useButton;
    private GuiButton pushButton;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;

    @Override
    protected void init() {
        entries.clear();
        entries.addAll(scan());
        selected = entries.isEmpty() ? -1 : 0;
        panelLeft = 8;
        panelTop = 30;
        panelWidth = width / 2 - 16;
        panelHeight = height - 82;
        scroll.layout(panelLeft, panelTop, panelWidth, panelHeight, 26);
        scroll.setRows(entries.size());

        int bottom = height - 34;
        int gap = 4;
        int bw = (width - 16 - gap * 3) / 4;
        previewButton = new GuiButton(8, bottom, bw, Lang.t("cache.preview"), this::preview);
        openFolderButton = new GuiButton(8 + bw + gap, bottom, bw, Lang.t("cache.folder"),
                this::openFolder);
        useButton = new GuiButton(8 + (bw + gap) * 2, bottom, bw, Lang.t("cache.use"), this::use);
        pushButton = new GuiButton(8 + (bw + gap) * 3, bottom, bw, Lang.t("cache.push"), null);
        pushButton.setEnabled(false);
        if (!entries.isEmpty()) {
            load(entries.get(0));
        }
    }

    private List<Entry> scan() {
        List<Entry> found = new ArrayList<>();
        Path cache = Path.of(System.getProperty("msc.home",
                System.getProperty("user.home") + "/.msc"), "skin-cache");
        if (Files.isDirectory(cache)) {
            try (var files = Files.list(cache)) {
                files.filter(path -> path.getFileName().toString().endsWith(".png")
                                && !path.getFileName().toString().endsWith(".cape.png"))
                        .sorted()
                        .forEach(path -> found.add(new Entry(path,
                                path.getFileName().toString().replace(".png", ""),
                                Files.isRegularFile(cache.resolve(
                                        path.getFileName().toString().replace(".png", ".slim"))))));
            } catch (Exception ignored) {
                // 缓存目录不可读时只显示下载目录
            }
        }
        Path downloads = Path.of(System.getProperty("user.home"), "Downloads");
        if (Files.isDirectory(downloads)) {
            try (var files = Files.list(downloads)) {
                files.filter(path -> path.getFileName().toString().endsWith("-skin.png"))
                        .sorted()
                        .forEach(path -> found.add(new Entry(path,
                                path.getFileName().toString().replace("-skin.png", ""), false)));
            } catch (Exception ignored) {
                // 下载目录不可读时忽略
            }
        }
        return found;
    }

    private void load(Entry entry) {
        try {
            skin = sprite(Files.readAllBytes(entry.path()));
            Path cape = entry.path().resolveSibling(
                    entry.path().getFileName().toString().replace(".png", ".cape.png"));
            cape = Files.isRegularFile(cape) ? cape : null;
            this.cape = cape == null ? null : sprite(Files.readAllBytes(cape));
        } catch (Exception failure) {
            noticeWarn(Lang.t("cache.loadFailed", failure.getMessage()));
        }
    }

    private static Sprite sprite(byte[] png) throws Exception {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        if (image == null) {
            throw new IllegalStateException("不是有效 PNG");
        }
        ByteBuffer pixels = BufferUtils.createByteBuffer(image.getWidth() * image.getHeight() * 4);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                pixels.put((byte) (argb >> 16));
                pixels.put((byte) (argb >> 8));
                pixels.put((byte) argb);
                pixels.put((byte) (argb >> 24));
            }
        }
        pixels.flip();
        return Sprite.rgba(pixels, image.getWidth(), image.getHeight());
    }

    private void preview() {
        if (selected >= 0 && selected < entries.size()) {
            load(entries.get(selected));
        }
    }

    private void openFolder() {
        if (selected < 0 || selected >= entries.size()) {
            return;
        }
        try {
            Desktop.getDesktop().open(entries.get(selected).path().getParent().toFile());
        } catch (Exception failure) {
            noticeWarn(Lang.t("cache.openFailed", failure.getMessage()));
        }
    }

    private void use() {
        if (selected < 0 || selected >= entries.size()) {
            return;
        }
        try {
            Entry entry = entries.get(selected);
            byte[] bytes = Files.readAllBytes(entry.path());
            SkinFetcher.Assets assets = new SkinFetcher.Assets(bytes, null, entry.slim());
            SkinFetcher.setAvatar(assets);
            if (Account.current() != null) {
                SkinFetcher.cache(Account.current().uuid(), assets, entry.label());
            }
            notice(Lang.t("cache.used", entry.label()));
        } catch (Exception failure) {
            noticeWarn(Lang.t("cache.loadFailed", failure.getMessage()));
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("cache.title"), width / 2, 10, 8, UiColors.WHITE, true);
        graphics.fill(panelLeft, panelTop, panelWidth, panelHeight, 0xC8000000);
        graphics.outline(panelLeft, panelTop, panelWidth, panelHeight, UiColors.EDGE);
        graphics.scissor(panelLeft, panelTop, panelWidth, panelHeight);
        int first = scroll.first();
        int visible = scroll.visibleRows();
        for (int row = first; row < Math.min(entries.size(), first + visible); row++) {
            int y = panelTop + (row - first) * 26;
            if (row == selected) {
                graphics.fill(panelLeft + 2, y + 1, panelWidth - 14, 24, 0xFF365A7A);
            }
            Entry entry = entries.get(row);
            graphics.text(entry.label(), panelLeft + 8, y + 8,
                    row == selected ? UiColors.WHITE : UiColors.HINT);
        }
        graphics.endScissor();
        scroll.render(graphics, mouseX, mouseY);

        if (skin != null && selected >= 0 && selected < entries.size()) {
            PaperDollRenderer.render(width / 2 + 8, 20, 140, 180, skin, cape,
                    entries.get(selected).slim(), 25f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 2.5f, false, 0f, false, 1, 1f, null, 0f, 0f, 0f, 0f, 0f,
                    width, height);
        } else {
            graphics.textCentered(Lang.t("cache.empty"), width / 2 + width / 4,
                    panelTop + 40, 8, UiColors.HINT, false);
        }
        for (GuiButton button : new GuiButton[]{previewButton, openFolderButton, useButton,
                pushButton}) {
            button.render(graphics, mouseX, mouseY);
        }
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (scroll.press(mouseX, mouseY)) {
            return true;
        }
        if (mouseX >= panelLeft && mouseX < panelLeft + panelWidth
                && mouseY >= panelTop && mouseY < panelTop + panelHeight) {
            int row = scroll.first() + (mouseY - panelTop) / 26;
            if (row >= 0 && row < entries.size()) {
                selected = row;
                scroll.reveal(row);
                load(entries.get(row));
            }
            return true;
        }
        for (GuiButton candidate : new GuiButton[]{previewButton, openFolderButton, useButton,
                pushButton}) {
            if (candidate.click(mouseX, mouseY)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        scroll.drag(mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        scroll.release();
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        scroll.scroll(amount);
        return true;
    }
}
