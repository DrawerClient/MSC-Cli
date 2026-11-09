package dev.msc.ui.screen;

import java.awt.Desktop;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import org.lwjgl.BufferUtils;

import dev.msc.auth.Account;
import dev.msc.auth.SkinFetcher;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.PaperDollRenderer;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.UiColors;

/** 网络皮肤：按正版昵称查询、预览、缓存并设为主界面 PaperDoll。 */
public final class NetworkSkinScreen extends Screen {
    private static final int TAB_Y = 26;
    private static final int TAB_WIDTH = 128;

    private GuiTextField nameField;
    private GuiButton queryButton;
    private GuiButton tabProfile;
    private GuiButton tabCache;
    private GuiButton tabSites;
    private GuiButton downloadButton;
    private GuiButton downloadOpenButton;
    private GuiButton useButton;
    private GuiButton pushButton;

    private int mode;
    private volatile Result result;
    private volatile String status = "";
    private boolean loading;
    private Sprite skin;
    private Sprite cape;

    private record Result(String name, String uuid, boolean slim, byte[] skin, byte[] cape) {
    }

    @Override
    protected void init() {
        int gap = 4;
        int total = TAB_WIDTH * 3 + gap * 2;
        int start = width / 2 - total / 2;
        tabProfile = new GuiButton(start, TAB_Y, TAB_WIDTH, Lang.t("net.skin.profile"), () -> mode = 0);
        tabCache = new GuiButton(start + TAB_WIDTH + gap, TAB_Y, TAB_WIDTH,
                Lang.t("net.skin.cache"), () -> window.push(new SkinCacheScreen()));
        tabSites = new GuiButton(start + (TAB_WIDTH + gap) * 2, TAB_Y, TAB_WIDTH,
                Lang.t("net.skin.sites"), () -> mode = 2);

        nameField = new GuiTextField(16, 64, 160, "");
        queryButton = new GuiButton(180, 64, 60, Lang.t("net.skin.query"), this::query);

        int bottom = height - 30;
        int bw = (width - 16 - 6 * 3) / 4;
        int bx = 8;
        downloadButton = new GuiButton(bx, bottom, bw, Lang.t("net.skin.download"), this::download);
        downloadOpenButton = new GuiButton(bx + bw + 6, bottom, bw, Lang.t("net.skin.downloadOpen"),
                this::downloadOpen);
        useButton = new GuiButton(bx + (bw + 6) * 2, bottom, bw, Lang.t("net.skin.use"), this::use);
        pushButton = new GuiButton(bx + (bw + 6) * 3, bottom, bw, Lang.t("net.skin.push"), null);
        pushButton.setEnabled(false);
    }

    private void query() {
        String name = nameField.value().trim();
        if (name.isEmpty() || loading) {
            return;
        }
        loading = true;
        status = Lang.t("net.skin.loading");
        Thread worker = new Thread(() -> {
            try {
                String uuid = SkinFetcher.lookupUuid(name);
                if (uuid == null) {
                    status = Lang.t("net.skin.notFound", name);
                    loading = false;
                    return;
                }
                SkinFetcher.Assets assets = SkinFetcher.fetch(uuid);
                result = new Result(name, uuid, assets.slim(), assets.skin(), assets.cape());
                status = Lang.t("net.skin.ready", name);
            } catch (Throwable failure) {
                status = Lang.t("net.skin.failed", failure.getMessage());
                System.err.println("[NetworkSkin] " + failure);
            } finally {
                loading = false;
            }
        }, "MSC 网络皮肤查询");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    public void tick() {
        Result ready = result;
        if (ready != null && skin == null) {
            try {
                skin = sprite(ready.skin());
                cape = ready.cape() == null ? null : sprite(ready.cape());
            } catch (Exception failure) {
                status = Lang.t("net.skin.failed", failure.getMessage());
            }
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

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("net.skin.title"), width / 2, 10, 8,
                UiColors.WHITE, true);
        for (GuiButton button : new GuiButton[]{tabProfile, tabCache, tabSites}) {
            button.render(graphics, mouseX, mouseY);
        }
        if (mode == 0) {
            nameField.render(graphics, mouseX, mouseY);
            if (nameField.value().isEmpty()) {
                graphics.text(Lang.t("net.skin.placeholder"), 20, 69, 0xFF808080);
            }
            queryButton.render(graphics, mouseX, mouseY);
            int panelTop = 92;
            int panelBottom = height - 32;
            graphics.fill(6, panelTop, width - 12, panelBottom - panelTop, 0xC8000000);
            graphics.outline(6, panelTop, width - 12, panelBottom - panelTop, UiColors.EDGE);
            if (!status.isEmpty()) {
                graphics.textCentered(graphics.fit(status, width - 40), width / 2, 90, 8,
                        UiColors.GOLD, false);
            }
            if (skin != null && result != null) {
                PaperDollRenderer.render(width / 2 - 80, 40, 160, 165, skin, cape, result.slim(), 25f,
                        0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 2.5f, false, 0f,
                        false, 1, 1f, null, 0f, 0f, 0f, 0f, 0f, width, height);
                int tx = width / 2 + 40;
                graphics.text("\u00a7e" + Lang.t("net.skin.detail.name", result.name()),
                        tx, 110, UiColors.GOLD);
                graphics.text("\u00a7e" + Lang.t("net.skin.detail.uuid", result.uuid()),
                        tx, 128, UiColors.GOLD);
                graphics.text("\u00a7e" + Lang.t("net.skin.detail.model",
                        Lang.t(result.slim() ? "net.skin.slim" : "net.skin.classic")),
                        tx, 146, UiColors.GOLD);
                graphics.text("\u00a7e" + Lang.t("net.skin.detail.source"), tx, 164,
                        UiColors.GOLD);
            }
            for (GuiButton button : new GuiButton[]{downloadButton, downloadOpenButton,
                    useButton, pushButton}) {
                button.render(graphics, mouseX, mouseY);
            }
        } else if (mode == 1) {
            graphics.textCentered(Lang.t("net.skin.cache.note"), width / 2, height / 2 - 10, 8,
                    UiColors.HINT, false);
        } else {
            graphics.textCentered(Lang.t("net.skin.sites.note"), width / 2, height / 2 - 10, 8,
                    UiColors.HINT, false);
        }
        renderNotices(graphics, seconds);
    }

    private void download() {
        if (result == null) {
            return;
        }
        try {
            Path target = downloads().resolve(result.name() + "-skin.png");
            Files.write(target, result.skin());
            notice(Lang.t("net.skin.saved", target.toString()));
        } catch (Exception failure) {
            noticeWarn(Lang.t("net.skin.saveFailed", failure.getMessage()));
        }
    }

    private void downloadOpen() {
        download();
        if (result == null) {
            return;
        }
        try {
            Desktop.getDesktop().open(downloads().resolve(result.name() + "-skin.png").toFile());
        } catch (Exception failure) {
            noticeWarn(Lang.t("net.skin.openFailed", failure.getMessage()));
        }
    }

    private void use() {
        if (result == null) {
            return;
        }
        SkinFetcher.Assets assets = new SkinFetcher.Assets(result.skin(), result.cape(),
                result.slim());
        SkinFetcher.setAvatar(assets);
        if (Account.current() != null) {
            SkinFetcher.cache(Account.current().uuid(), assets, result.name());
        }
        if (dev.msc.auth.DrawerAccountStore.current() != null) {
            String skinError = dev.msc.auth.DrawerAccountStore.equipSkin(result.skin(),
                    result.slim());
            if (!skinError.isEmpty()) {
                noticeWarn(skinError);
                return;
            }
            if (result.cape() != null) {
                String capeError = dev.msc.auth.DrawerAccountStore.equipCape(result.cape());
                if (!capeError.isEmpty()) {
                    noticeWarn(capeError);
                    return;
                }
            }
        }
        notice(Lang.t("net.skin.used", result.name()));
    }

    private static Path downloads() {
        return Path.of(System.getProperty("user.home"), "Downloads");
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (tabProfile.click(mouseX, mouseY) || tabCache.click(mouseX, mouseY)
                || tabSites.click(mouseX, mouseY)) {
            return true;
        }
        if (mode == 0) {
            if (nameField.click(mouseX, mouseY) || queryButton.click(mouseX, mouseY)) {
                return true;
            }
            for (GuiButton candidate : new GuiButton[]{downloadButton, downloadOpenButton,
                    useButton, pushButton}) {
                if (candidate.click(mouseX, mouseY)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        return nameField.drag(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        nameField.release(button);
        return false;
    }

    @Override
    public boolean keyPressed(int key) {
        return nameField.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        nameField.charTyped(value);
        return nameField.focused();
    }
}
