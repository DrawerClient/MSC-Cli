package dev.msc.ui.screen;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javax.imageio.ImageIO;

import org.lwjgl.BufferUtils;

import dev.msc.auth.Account;
import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.protocol.MinecraftVersions;
import dev.msc.remote.RemoteServerEntry;
import dev.msc.server.ServerInstance;
import dev.msc.server.ServerProfile;
import dev.msc.sound.Sounds;
import dev.msc.ui.FallbackArt;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.MinecraftAssets;
import dev.msc.ui.Panorama;
import dev.msc.ui.ProcessPanel;
import dev.msc.ui.Screen;
import dev.msc.ui.PaperDollRenderer;
import dev.msc.ui.paperdoll.PaperDollAnimations;
import dev.msc.ui.paperdoll.PaperDollPose;
import dev.msc.ui.paperdoll.conditional.DragInertiaAnimation;
import dev.msc.ui.Sprite;
import dev.msc.ui.TextureLoader;
import dev.msc.ui.UiTextures;
import dev.msc.ui.WidgetTip;
import dev.msc.util.BuildInfo;

/**
 * 主界面：旧 Forge 那一版的排布 —— 三个整宽按钮、Plugin/Realms 并排一行、设置收尾，
 * 背景是 1.12 之前的地形 panorama，顶部用原版标题 logo 与「JAVA EDITION」条。
 *
 * 贴图随 MSC 打包（`src/main/resources/msc/…`），开箱就是原版样子；
 * 内置没带的那张再去使用者自己的 .minecraft 找，都没有才退回程序化绘制。
 */
public final class MainMenuScreen extends Screen {
    private static final String LOGO_PATH = "textures/gui/title/minecraft.png";
    private static final String EDITION_PATH = "textures/gui/title/edition.png";
    private static final String PANORAMA_TEMPLATE = "textures/gui/title/background/panorama_%d.png";

    /**
     * 标题两条 logo 画出来的宽度（逻辑像素）：和下面那列按钮同宽，整块看着才是一体的。
     * 高度一律按图里墨迹的实际宽高比推出来 —— 高清那两张的画布上下都留了全透明，
     * 按画布算会把「JAVA EDITION」放大到糊满半屏，按整张拉又会把字压扁。
     */
    private static final int LOGO_WIDTH = GuiButton.FULL_WIDTH;
    /** logo 与版本条之间的缝（原版两条是紧挨着的）。 */
    private static final int LOGO_GAP = 1;
    private static final int BUTTON_SPACING = 22;
    /** 语言那颗小方块：原版就是 20x20 的地球图标按钮，高跟其他按钮一致，所以宽也取 20。 */
    private static final int LANGUAGE_WIDTH = GuiButton.HEIGHT;
    /** 底部两行原版字（「已更改」+ 版权）占掉的竖向空间。 */
    private static final int FOOTER_BAND = 28;

    private final MinecraftAssets assets = MinecraftAssets.shared();
    private final ServerInstance server;
    private final ProcessPanel processes = new ProcessPanel();
    private final List<GuiButton> buttons = new ArrayList<>();
    private Sprite background;
    private Panorama panorama;
    private Sprite logo;
    private Sprite edition;
    /** 两张 logo 的墨迹框 {x,y,w,h}（图坐标）：装载时量一次，绘制与提示都用它。 */
    private int[] logoBox;
    private int[] editionBox;
    private ServerProfile.Store profileStore;
    /** 远程条目目录：和焦点条目各一个目录，读不出来的时候只有「多人客户端」这一个入口降级。 */
    private RemoteServerEntry.Store remoteStore;
    private String logoNote = "not probed";
    private String panoramaNote = "not probed";
    private String assetNote = "not probed";
    /** 本次装载用的全景开关，onResume 靠它判断要不要重新装载美术。 */
    private boolean panoramaSetting = true;
    /** 建这一屏时用的语言：从语言选择页回来要按新语言重建按钮与提示。 */
    private String builtLocale = "";
    private boolean loggedInAtBuild;
    private int skinIndexAtBuild;
    private int carouselIndex;
    private long lastCarouselSwap;
    private Sprite paperDollTexture;
    private Sprite paperDollCape;
    private boolean paperDollSlim;
    private volatile dev.msc.auth.SkinFetcher.Assets fetchedPaperDoll;
    private String paperDollUuid = "";
    private boolean paperDollRequested;
    private volatile String paperDollError = "";
    private long paperDollLastClickAt;
    private boolean paperDollDoubleClick;
    private Sprite paperDollSword;
    private String paperDollSwordPath = "";
    private int paperDollAvatarRevision;
    private int paperDollCapeRevision;
    private float paperDollSwordOpacity;
    private long paperDollSwordSampleAt;
    private float paperDollYaw = 40f;
    private boolean draggingPaperDoll;
    private int lastPaperDollMouseX;
    private int paperDollIdleKind = -1;
    private boolean paperDollIdleActive;
    private long paperDollIdleStart;
    private long paperDollIdleDuration;
    private long paperDollNextIdleAt;
    private int paperDollIdleDirection = 1;
    private int paperDollRaiseSide = 1;
    /** 0 = 这次动作不做整体左右摆动；否则是 -1..1 的幅度系数。 */
    private float paperDollBodySway;
    private long paperDollPressAt;
    private int paperDollPressX;
    private int paperDollPressY;
    private int paperDollDragDistance;
    private float paperDollYawSpeed;
    private float paperDollInertia;
    private long paperDollLastDragAt;
    private long paperDollNearMaxMs;
    private long paperDollNearMaxSample;
    private long paperDollDragStartedAt;
    private float paperDollMaxInertia;
    private int paperDollLastSpinDirection = 1;
    private boolean paperDollAuraActive;
    private long paperDollAuraStart;
    private long paperDollAuraDuration;
    private int paperDollAuraSpinDirection = 1;
    private float paperDollAuraSpinSpeed;
    private long paperDollHologramWindowUntil;
    private boolean paperDollHologramActive;
    private long paperDollHologramStart;
    private long paperDollHologramUntil;
    private long paperDollHologramSmashUntil;
    private int paperDollHologramRaiseSide = 1;
    private float paperDollHologramBaseYaw;
    private boolean paperDollHologramExiting;
    private long paperDollHologramExitStart;
    private boolean paperDollHologramRed;
    private long paperDollHologramRedUntil;
    private boolean paperDollHologramSelf;
    private long paperDollHologramSelfStart;
    private int paperDollHologramAutoClicks;
    private long paperDollHologramNextAutoClick;
    private GuiButton skinButton;
    private static final String[] SKIN_ICONS = {
            "textures/gui/skin_customization.png",
            "textures/gui/skin.png",
            "textures/gui/skin_capes.png"
    };

    public MainMenuScreen(ServerInstance server) {
        this.server = server;
    }

    @Override
    protected void init() {
        loadArt();
        System.out.println("[MSC] 资源: " + assetNote);
        for (String failure : assets.failures()) {
            System.out.println("[MSC]   素材问题: " + failure);
            notice(failure);
        }
        // 越靠近底部越是最后喊的：只留 5 条时，出处这几行才不会被顶掉
        notice(assets.describe());
        notice(panoramaNote);
        notice(logoNote);
        // 背景音乐一开机就随机轮 sound/music/menu；已经开着就只是再确认一次
        Sounds.shared().startMenuMusic();
        for (String problem : Sounds.shared().problems()) {
            notice(problem);
        }
        notice(Sounds.shared().describe());
        openStore();
        int centerX = width / 2;
        int startY = buttonsTop();
        int left = centerX - GuiButton.FULL_WIDTH / 2;
        buttons.clear();
        if (Account.current() == null) {
            clearPaperDoll();
        }
        buttons.add(new GuiButton(left, startY,
                GuiButton.FULL_WIDTH, Lang.t("menu.singleplayer"),
                this::openSingleplayer)
                        );
        buttons.add(new GuiButton(left, startY + BUTTON_SPACING,
                GuiButton.FULL_WIDTH, Lang.t("menu.multiplayer"), this::openRemoteList)
                        .setTooltip(Lang.t("menu.tip.multiplayer")));
        buttons.add(new GuiButton(left, startY + BUTTON_SPACING * 2,
                GuiButton.FULL_WIDTH, Lang.t("menu.focusserver"), this::openServerList)
                        .setTooltip(Lang.t("menu.tip.focusserver")));
        buttons.add(new GuiButton(left, startY + BUTTON_SPACING * 3,
                GuiButton.HALF_WIDTH, Lang.t("brand.plugin"), () -> window.push(new PluginScreen(server)))
                        .setTooltip(Lang.t("menu.tip.plugin")));
        GuiButton realms = new GuiButton(centerX + 2, startY + BUTTON_SPACING * 3,
                GuiButton.HALF_WIDTH, Lang.t("brand.realms"), null);
        realms.setEnabled(false);
        buttons.add(realms);
        // 原版这一行是「语言小方块 + 选项...」：方块 20x20，剩下的宽度都给选项，整行仍然对齐上面那几行的 200
        buttons.add(new GuiButton(left, startY + BUTTON_SPACING * 4, LANGUAGE_WIDTH,
                Lang.t("menu.language"), () -> window.push(new LanguageScreen()))
                        .setIcon(UiTextures.LANGUAGE)
                        .setTooltip(Lang.t("menu.tip.language",
                                Lang.displayName(GlobalSettings.shared().language()))));
        buttons.add(new GuiButton(left + LANGUAGE_WIDTH + 2, startY + BUTTON_SPACING * 4,
                GuiButton.FULL_WIDTH - LANGUAGE_WIDTH - 2, Lang.t("menu.settings"),
                () -> window.push(new SettingsScreen()))
                        .setTooltip(Lang.t("menu.tip.settings")));
        buttons.add(new GuiButton(left, startY + BUTTON_SPACING * 5, LANGUAGE_WIDTH,
                "", () -> window.push(new AccessibilitySettingsScreen()))
                .setIcon("textures/gui/accessibility.png")
                .setTooltip(Lang.t("client.accessibility")));
        buttons.add(new GuiButton(left + LANGUAGE_WIDTH + 2,
                startY + BUTTON_SPACING * 5, GuiButton.FULL_WIDTH - LANGUAGE_WIDTH - 2,
                Lang.t("menu.quit"), this::confirmQuit)
                .setDangerTooltip(Lang.t("menu.tip.quit")));

        loggedInAtBuild = Account.current() != null;
        skinIndexAtBuild = GlobalSettings.shared().skinIndex();
        if (dev.msc.auth.SkinFetcher.avatarAssets() != null) {
            fetchedPaperDoll = dev.msc.auth.SkinFetcher.avatarAssets();
            paperDollUuid = "avatar";
            paperDollRequested = true;
        }
        paperDollAvatarRevision = dev.msc.auth.SkinFetcher.avatarRevision();
        paperDollCapeRevision = dev.msc.auth.SkinFetcher.capeRevision();
        if (!loggedInAtBuild) {
            buttons.add(new GuiButton(4, 4, GuiButton.HEIGHT, GuiButton.HEIGHT, "",
                    () -> window.push(new LoginOptionsScreen()))
                    .setIcon("textures/gui/feedback.png"));
        } else {
            carouselIndex = GlobalSettings.shared().skinIndex();
            lastCarouselSwap = System.currentTimeMillis();
            buttons.add(new GuiButton(4, 4, GuiButton.HEIGHT, GuiButton.HEIGHT, "",
                    () -> window.push(new FriendsScreen()))
                    .setIcon("textures/gui/friends.png"));
            skinButton = new GuiButton(26, 4, GuiButton.HEIGHT, GuiButton.HEIGHT, "",
                    this::openSkin)
                    .setIcon(SKIN_ICONS[carouselIndex]);
            buttons.add(skinButton);
            if (dev.msc.auth.SkinFetcher.avatarAssets() == null) {
                requestPaperDoll(Account.current().uuid());
            }            buttons.add(new GuiButton(48, 4, GuiButton.HEIGHT, GuiButton.HEIGHT, "",
                    () -> window.push(ConfirmScreen.danger(() -> {
                        Account.clear();
                        init();
                    }))).setIcon("textures/gui/import.png"));
        }
        builtLocale = Lang.locale();
    }

    private boolean paperDollAvailable() {
        return Account.current() != null || dev.msc.auth.SkinFetcher.avatarAssets() != null;
    }

    private boolean paperDollContains(int mouseX, int mouseY) {
        return mouseX >= 0 && mouseX < 120 && mouseY >= 38 && mouseY < 228;
    }

    private void updatePaperDollIdle() {
        if (draggingPaperDoll || paperDollAuraActive || paperDollHologramActive) {
            // 拖拽/特殊抽动/全息屏期间只有头部跟随鼠标，其他待机动作不能抢占
            return;
        }
        if (paperDollTexture == null || !paperDollAvailable()) {
            paperDollIdleKind = -1;
            paperDollIdleActive = false;
            paperDollNextIdleAt = 0L;
            return;
        }
        long now = System.currentTimeMillis();
        if (paperDollIdleActive) {
            if (now - paperDollIdleStart >= paperDollIdleDuration) {
                paperDollIdleActive = false;
                paperDollIdleKind = -1;
                // 动作之间留很长一段完全静止，避免变成连续循环
                paperDollNextIdleAt = now + 12_000L + (long) (Math.random() * 25_000L);
            }
        } else if (paperDollNextIdleAt == 0L) {
            paperDollNextIdleAt = now + 8_000L + (long) (Math.random() * 10_000L);
        } else if (now >= paperDollNextIdleAt) {
            int picked = (int) (Math.random() * 8);
            if (picked == 7) {
                startPaperDollHologramSelf();
                return;
            }
            paperDollIdleKind = picked;
            paperDollIdleDirection = Math.random() < 0.5 ? -1 : 1;
            paperDollRaiseSide = Math.random() < 0.5 ? -1 : 1;
            paperDollBodySway = randomBodySway();
            paperDollIdleActive = true;
            paperDollIdleStart = now;
            paperDollIdleDuration = 2_600L + (long) (Math.random() * 1_800L);
        }
    }

    private void clearPaperDoll() {
        paperDollTexture = null;
        paperDollCape = null;
        paperDollSlim = false;
        fetchedPaperDoll = null;
        paperDollUuid = "";
        paperDollRequested = false;
        paperDollError = "";
        paperDollYaw = 40f;
        draggingPaperDoll = false;
        paperDollIdleKind = -1;
        paperDollIdleDirection = 1;
        paperDollRaiseSide = 1;
        paperDollBodySway = 0f;
        paperDollIdleActive = false;
        paperDollNextIdleAt = 0L;
        paperDollYawSpeed = 0f;
        paperDollInertia = 0f;
        paperDollNearMaxMs = 0L;
        paperDollNearMaxSample = 0L;
        paperDollDragStartedAt = 0L;
        paperDollMaxInertia = 0f;
        paperDollAuraActive = false;
        paperDollAuraStart = 0L;
        paperDollHologramActive = false;
        paperDollHologramWindowUntil = 0L;
        paperDollHologramSmashUntil = 0L;
        paperDollHologramExiting = false;
        paperDollHologramRedUntil = 0L;
        paperDollHologramSelf = false;
        paperDollDragDistance = 0;
        draggingPaperDoll = false;
    }

    private void refreshPaperDoll() {
        paperDollTexture = null;
        paperDollCape = null;
        fetchedPaperDoll = null;
        paperDollUuid = "";
        paperDollRequested = false;
        if (dev.msc.auth.SkinFetcher.avatarAssets() != null) {
            fetchedPaperDoll = dev.msc.auth.SkinFetcher.avatarAssets();
            paperDollUuid = "avatar";
            paperDollRequested = true;
        } else if (Account.current() != null) {
            requestPaperDoll(Account.current().uuid());
        }
    }

    private void loadPaperDollSword() {
        String path = dev.msc.config.ItemMountSettings.shared().itemPath();
        if (path == null || path.isBlank()) {
            path = "textures/item/iron_sword.png";
        }
        if (path.equals(paperDollSwordPath) && paperDollSword != null) {
            return;
        }
        paperDollSwordPath = path;
        paperDollSword = path.startsWith("textures/")
                ? dev.msc.ui.UiTextures.texture(path).orElse(null)
                : loadSwordFile(path);
    }

    private Sprite loadSwordFile(String path) {
        try {
            return dev.msc.ui.TextureLoader.fromPng(java.nio.file.Files.readAllBytes(
                    java.nio.file.Path.of(path))).orElse(null);
        } catch (Exception failure) {
            return null;
        }
    }

    private void requestPaperDoll(String uuid) {
        if (uuid == null || uuid.isBlank() || paperDollRequested && uuid.equals(paperDollUuid)) {
            return;
        }
        paperDollUuid = uuid;
        paperDollRequested = true;
        paperDollTexture = null;
        paperDollCape = null;
        paperDollError = "";
        var cached = dev.msc.auth.SkinFetcher.loadCached(uuid);
        if (cached != null) {
            fetchedPaperDoll = cached;
        }
        Thread worker = new Thread(() -> {
            try {
                fetchedPaperDoll = dev.msc.auth.SkinFetcher.fetch(uuid);
            } catch (Throwable failure) {
                paperDollError = failure.getMessage();
                System.err.println("[MSC] 皮肤加载失败: " + failure);
            }
        }, "MSC 皮肤加载");
        worker.setDaemon(true);
        worker.start();
    }

    private void applyFetchedPaperDoll() {
        var assets = fetchedPaperDoll;
        if (assets == null) {
            return;
        }
        fetchedPaperDoll = null;
        try {
            paperDollSlim = assets.slim();
            if (paperDollTexture == null) {
                paperDollTexture = pngSprite(assets.skin());
            }
            byte[] clientCape = dev.msc.auth.SkinFetcher.clientCape();
            if (clientCape != null) {
                paperDollCape = pngSprite(clientCape);
            } else if (paperDollCape == null && assets.cape() != null) {
                paperDollCape = pngSprite(assets.cape());
            }
            System.err.println("[MSC] 皮肤已加载 " + paperDollTexture.width() + "x"
                    + paperDollTexture.height() + " slim=" + paperDollSlim);
        } catch (Throwable failure) {
            paperDollError = failure.getMessage();
            System.err.println("[MSC] 皮肤纹理上传失败: " + failure);
        }
    }

    private static Sprite pngSprite(byte[] png) throws Exception {
        var image = ImageIO.read(new java.io.ByteArrayInputStream(png));
        if (image == null) {
            throw new IllegalStateException("皮肤不是有效 PNG");
        }
        int w = image.getWidth();
        int h = image.getHeight();
        ByteBuffer pixels = BufferUtils.createByteBuffer(w * h * 4);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int argb = image.getRGB(x, y);
                pixels.put((byte) (argb >> 16));
                pixels.put((byte) (argb >> 8));
                pixels.put((byte) argb);
                pixels.put((byte) (argb >> 24));
            }
        }
        pixels.flip();
        return Sprite.rgba(pixels, w, h);
    }

    private void openSkin() {        GlobalSettings settings = GlobalSettings.shared();
        settings.setSkinIndex((settings.skinIndex() + 1) % SKIN_ICONS.length);
        if (skinButton != null) {
            skinButton.setIcon(SKIN_ICONS[settings.skinIndex()]);
        }
        window.push(new SkinScreen());
    }

    /**
     * 六行按钮的起点：默认照原版的比例往下压，窗口矮到装不下时才往上收，
     * 最后一行不能压进底部那两行版权字。
     */
    private int buttonsTop() {
        int rows = 6;
        int lowest = height - FOOTER_BAND - rows * BUTTON_SPACING;
        return Math.max(24, Math.min(height / 4 + 40, lowest));
    }

    /** 退出是结束整个进程的动作，不能一点就走：先弹确认，服务端会在收尾时先被停掉。 */
    private void confirmQuit() {
        window.push(new ConfirmScreen(Lang.t("confirm.quit.title"), Lang.t("confirm.quit.body"),
                Lang.t("confirm.quit.yes"), () -> window.exit()));
    }

    /**
     * 回主界面时看两件事：语言是不是在语言选择页换过了、全景开关变了没有。
     * 语言换了必须重建 —— 按钮、提示、右下的版本行都是 init() 时取的，不重排就留着一屏旧字。
     */
    @Override
    public void onResume() {
        dev.msc.engine.render.ItemRenderer.clearPreview();
        if (paperDollAvatarRevision != dev.msc.auth.SkinFetcher.avatarRevision()
                || paperDollCapeRevision != dev.msc.auth.SkinFetcher.capeRevision()) {
            paperDollAvatarRevision = dev.msc.auth.SkinFetcher.avatarRevision();
            paperDollCapeRevision = dev.msc.auth.SkinFetcher.capeRevision();
            refreshPaperDoll();
        }
        if (!Lang.locale().equals(builtLocale) || panoramaSetting != GlobalSettings.shared().panorama()
                || loggedInAtBuild != (Account.current() != null)
                || skinIndexAtBuild != GlobalSettings.shared().skinIndex()) {
            init();
        }
        noteMainMenuInteraction();
    }

    private void noteMainMenuInteraction() {
        if (Account.current() == null && dev.msc.auth.SkinFetcher.avatarAssets() == null) {
            return;
        }
        if (paperDollAuraActive) {
            // 返回主界面时正在抽风旋转：本次不再播放全息屏
            paperDollHologramWindowUntil = 0L;
            return;
        }
        paperDollHologramWindowUntil = System.currentTimeMillis() + 15_000L;
    }

    private void updatePaperDollHologram() {
        long now = System.currentTimeMillis();
        if (paperDollHologramActive) {
            if (paperDollHologramExiting) {
                if (now - paperDollHologramExitStart >= 4_500L) {
                    paperDollHologramActive = false;
                    paperDollHologramExiting = false;
                    paperDollHologramSelf = false;
                }
            } else {
                if (paperDollHologramSelf && paperDollHologramAutoClicks > 0
                        && now >= paperDollHologramNextAutoClick) {
                    // 角色自己点击：不触发红屏
                    dev.msc.sound.Sounds.shared().playPaperDollClick();
                    paperDollHologramSmashUntil = now + 320L;
                    paperDollHologramAutoClicks--;
                    paperDollHologramNextAutoClick = now + 350L
                            + (long) (Math.random() * 900L);
                }
                if (now >= paperDollHologramUntil) {
                    startPaperDollHologramExit(now, false);
                }
            }
            return;
        }
        if (paperDollHologramWindowUntil > now && !paperDollAuraActive
                && !draggingPaperDoll && paperDollAvailable()) {
            paperDollHologramActive = true;
            paperDollHologramStart = now;
            paperDollHologramUntil = paperDollHologramWindowUntil;
            paperDollHologramRaiseSide = Math.random() < 0.5 ? -1 : 1;
            paperDollHologramBaseYaw = paperDollYaw;
            paperDollHologramSmashUntil = 0L;
            paperDollHologramExiting = false;
            paperDollHologramRed = false;
            paperDollHologramRedUntil = 0L;
            System.out.println("[PaperDoll] hologram active until " + paperDollHologramUntil);
            paperDollIdleActive = false;
        }
    }

    private void startPaperDollHologramExit(long now, boolean red) {
        if (!paperDollHologramActive || paperDollHologramExiting) {
            return;
        }
        paperDollHologramExiting = true;
        paperDollHologramExitStart = now;
        paperDollHologramRed = red;
        if (red) {
            paperDollHologramRedUntil = now + 3_000L;
            // 红屏后动作剩余时间视为 0，不再重新进入全息屏
            paperDollHologramWindowUntil = 0L;
            paperDollHologramUntil = now;
        }
    }

    private void openServerList() {
        if (profileStore == null) {
            open(Lang.t("menu.focusserver"), Lang.t("menu.configdir.note"));
            return;
        }
        window.push(new ServerListScreen(profileStore, server));
    }

    /** 单人游戏：世界列表；数据仍来自本机焦点服务端条目。 */
    private void openSingleplayer() {
        if (profileStore == null) {
            open(Lang.t("menu.singleplayer"), Lang.t("menu.configdir.note"));
            return;
        }
        window.push(new WorldSelectScreen(profileStore, server));
    }

    /** 「多人客户端」= 远程条目列表；目录打不开时同样只让这一个入口降级。 */
    private void openRemoteList() {
        if (remoteStore == null) {
            open(Lang.t("menu.multiplayer"), Lang.t("menu.configdir.note"));
            return;
        }
        window.push(new RemoteServerListScreen(remoteStore));
    }

    /** 配置目录打不开时只让这一个入口降级，别把整个主界面带崩。 */
    private void openStore() {
        try {
            profileStore = ServerProfile.Store.open();
            System.out.println("[MSC] 焦点服务端配置目录 = " + profileStore.directory());
        } catch (RuntimeException unwritable) {
            profileStore = null;
            System.err.println("[MSC] 焦点服务端配置目录不可用: " + unwritable.getMessage());
        }
        try {
            remoteStore = RemoteServerEntry.Store.open();
            System.out.println("[MSC] 远程条目配置目录 = " + remoteStore.directory());
        } catch (RuntimeException unwritable) {
            remoteStore = null;
            System.err.println("[MSC] 远程条目配置目录不可用: " + unwritable.getMessage());
        }
    }

    /** 贴图装载：内置 → 本机官方安装 → 自绘兜底。装载结果喊一行小提示，出处写在上面。 */
    private void loadArt() {
        // panorama 开关是全局设置里的这一项，本次装载按它走
        panoramaSetting = GlobalSettings.shared().panorama();
        // panorama 要成套：内置那套就是 1.12 之前的地形，缺帧也不去混 1.18 的美术
        Sprite[] byFace = panoramaFrames(assets, true);
        String setNote = "bundled 1.12";
        if (count(byFace) == 0) {
            byFace = panoramaFrames(assets, false);
            setNote = "from local install";
        }
        // 缺哪一面由天空盒用镜像补上，补了谁写进 notes，界面上能看出哪面是假的
        panorama = panoramaSetting ? Panorama.of(byFace) : null;
        if (panorama != null) {
            for (String substitution : panorama.notes()) {
                notice(substitution);
            }
        }
        background = firstPresent(byFace).orElseGet(() -> FallbackArt.terrainBackdrop(20261103L));
        logo = load(LOGO_PATH);
        edition = load(EDITION_PATH);
        // 高清的两张图往 200 逻辑宽上画是缩小（1024 墨迹 → 400 设备像素），不三线性就掉描边
        if (logo != null) {
            logo.smoothScaled();
        }
        if (edition != null) {
            edition.smoothScaled();
        }
        logoBox = inkBox(logo);
        editionBox = inkBox(edition);
        logoNote = logo == null ? "logo missing, text title in use"
                : "logo " + shortOrigin(assets.hitOf(LOGO_PATH)) + " ink @" + logoBox[0] + "," + logoBox[1]
                        + " " + logoBox[2] + "x" + logoBox[3]
                        + " of " + logo.width() + "x" + logo.height() + " - drawn "
                        + LOGO_WIDTH + "x" + drawnHeight(logoBox);
        panoramaNote = "panorama " + count(byFace) + "/6 " + setNote
                + (panorama != null ? " - skybox" : panoramaSetting ? " - static" : " - off, static");
        assetNote = logoNote + " | " + panoramaNote + " | " + assets.describe();
    }

    /** 下标就是原版面编号：0..3 四壁、4 顶、5 底，取不到的留 null。 */
    private static Sprite[] panoramaFrames(MinecraftAssets assets, boolean bundleOnly) {
        Sprite[] shots = new Sprite[6];
        for (int index = 0; index < shots.length; index++) {
            String path = String.format(PANORAMA_TEMPLATE, index);
            Optional<Sprite> frame = bundleOnly
                    ? TextureLoader.fromBundle(assets, path)
                    : TextureLoader.fromAsset(assets, path);
            shots[index] = frame.orElse(null);
        }
        return shots;
    }

    private static int count(Sprite[] faces) {
        int loaded = 0;
        for (Sprite face : faces) {
            if (face != null) {
                loaded++;
            }
        }
        return loaded;
    }

    private static Optional<Sprite> firstPresent(Sprite[] faces) {
        for (Sprite face : faces) {
            if (face != null) {
                return Optional.of(face);
            }
        }
        return Optional.empty();
    }

    /** 出处路径很长，调试行只放最能认的那一段。 */
    private static String shortOrigin(String origin) {
        int slash = origin.lastIndexOf('/');
        return slash < 0 ? origin : origin.substring(slash + 1);
    }

    private Sprite load(String logicalPath) {
        Optional<Sprite> loaded = TextureLoader.fromAsset(assets, logicalPath);
        return loaded.orElse(null);
    }

    private void open(String title, String note) {
        window.push(new PlaceholderScreen(title, note));
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        if (paperDollAuraActive || paperDollHologramActive) {
            return true;
        }
        if (draggingPaperDoll) {
            int dx = mouseX - lastPaperDollMouseX;
            if (dx != 0) {
                paperDollLastSpinDirection = dx > 0 ? 1 : -1;
            }
            long now = System.currentTimeMillis();
            long elapsed = Math.max(1L, now - paperDollLastDragAt);
            paperDollYaw += dx * 1.4f;
            paperDollDragDistance += Math.abs(dx);
            float instantSpeed = Math.min(1_200f,
                    Math.abs(dx * 1.4f) * 1_000f / elapsed);
            // 低通一下，避免快速移动时单帧速度尖峰把手臂瞬间弹到顶
            paperDollYawSpeed += (instantSpeed - paperDollYawSpeed) * 0.25f;
            paperDollLastDragAt = now;
            lastPaperDollMouseX = mouseX;
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        if (paperDollDoubleClick) {
            paperDollDoubleClick = false;
            draggingPaperDoll = false;
            return true;
        }
        if (draggingPaperDoll && button == 0) {
            long now = System.currentTimeMillis();
            // 只有“按下-松开”没有明显位移才算点击；拖动过就不触发动作
            if (paperDollDragDistance < 4 && now - paperDollPressAt < 500L) {
                triggerPaperDollAction();
            } else {
                long dragFor = now - paperDollDragStartedAt;
                System.out.println("[PaperDoll] release nearMax=" + paperDollNearMaxMs
                        + "ms drag=" + dragFor + "ms maxInertia=" + paperDollMaxInertia);
                if (paperDollNearMaxMs >= 3_000L
                        || (dragFor >= 3_000L && paperDollMaxInertia >= 55f)) {
                    long duration = Math.max(10_000L, Math.max(paperDollNearMaxMs, dragFor));
                    System.out.println("[PaperDoll] 特殊动画触发 nearMax="
                            + paperDollNearMaxMs + "ms drag=" + dragFor
                            + "ms maxInertia=" + paperDollMaxInertia);
                    startPaperDollAura(duration, now);
                }
            }
        }
        draggingPaperDoll = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    private static float randomBodySway() {
        // 一半概率完全不摆，一半概率在 -1..1（含 0）之间随机
        return Math.random() < 0.5 ? 0f : (float) (Math.random() * 2.0 - 1.0);
    }

    private void startPaperDollAura(long duration, long now) {
        paperDollAuraActive = true;
        paperDollAuraStart = now;
        paperDollAuraDuration = Math.max(10_000L, duration);
        paperDollAuraSpinDirection = paperDollLastSpinDirection;
        paperDollAuraSpinSpeed = Math.max(220f, Math.min(720f, paperDollYawSpeed));
        paperDollAuraSpinSpeed = Math.min(720f, paperDollAuraSpinSpeed);
        paperDollInertia = 90f;
        paperDollNearMaxMs = 0L;
        paperDollNearMaxSample = 0L;
        paperDollMaxInertia = 0f;
        paperDollIdleActive = false;
        paperDollIdleKind = -1;
    }

    private void triggerPaperDollAction() {
        if (paperDollTexture == null || !paperDollAvailable()) {
            return;
        }
        int picked = (int) (Math.random() * 8);
        if (picked == 7) {
            startPaperDollHologramSelf();
            return;
        }
        paperDollIdleKind = picked;
        paperDollIdleDirection = Math.random() < 0.5 ? -1 : 1;
        paperDollRaiseSide = Math.random() < 0.5 ? -1 : 1;
        paperDollBodySway = randomBodySway();
        paperDollIdleActive = true;
        paperDollIdleStart = System.currentTimeMillis();
        paperDollIdleDuration = 2_600L + (long) (Math.random() * 1_800L);
        paperDollNextIdleAt = 0L;
    }

    public void tick() {
        processes.update(server);
        dev.msc.sound.Sounds.shared().updateWhiteNoise();
        applyFetchedPaperDoll();
        updatePaperDollIdle();
        updatePaperDollHologram();
        if (!draggingPaperDoll && paperDollYawSpeed != 0f) {
            paperDollYawSpeed *= 0.86f;
            if (Math.abs(paperDollYawSpeed) < 0.2f) {
                paperDollYawSpeed = 0f;
            }
        }
        long swordNow = System.currentTimeMillis();
        long swordDelta = paperDollSwordSampleAt == 0L ? 0L
                : Math.max(0L, swordNow - paperDollSwordSampleAt);
        paperDollSwordSampleAt = swordNow;
        if (paperDollTexture != null) {
            loadPaperDollSword();
            if (paperDollSword != null) {
            if (paperDollAuraActive) {
        // aura 期间保持铁剑，退出淡出时再随 taper 消失
            } else if (draggingPaperDoll && paperDollInertia >= 85f) {
                paperDollSwordOpacity = Math.min(1f,
                        paperDollSwordOpacity + swordDelta / 5_000f);
            } else if (paperDollInertia < 85f) {
                paperDollSwordOpacity = Math.max(0f,
                        paperDollSwordOpacity - swordDelta / 5_000f);
                if (paperDollInertia < 5f) {
                    paperDollSwordOpacity = 0f;
                }
            }
            }
        }
        // 离心抬臂做二次平滑：速度先变成目标角度，再慢慢追上，避免拖一下就瞬间弹起
        // 上升速度随持续拖拽时间逐渐提高：一开始只轻轻抬，越转越快
        long dragForNow = paperDollDragStartedAt == 0L
                ? 0L : System.currentTimeMillis() - paperDollDragStartedAt;
        float dragRamp = Math.min(1f, dragForNow / 2_500f);
        float inertiaTarget = draggingPaperDoll
                ? Math.min(90f, paperDollYawSpeed * 0.30f * (0.35f + 0.65f * dragRamp)) : 0f;
        float inertiaEase = draggingPaperDoll
                ? 0.008f + 0.045f * dragRamp : 0.045f;
        paperDollInertia += (inertiaTarget - paperDollInertia) * inertiaEase;
        if (paperDollInertia < 0.05f && inertiaTarget == 0f) {
            paperDollInertia = 0f;
        }
        if (inertiaTarget >= 89f && paperDollInertia > 86f) {
            // 指数平滑会无限逼近 90，最后几度直接补上，避免“永远差一点”
            paperDollInertia = Math.min(90f, paperDollInertia + 0.45f);
        }
        if (paperDollAuraActive) {
            long now = System.currentTimeMillis();
            if (now - paperDollAuraStart >= paperDollAuraDuration) {
                paperDollAuraActive = false;
                paperDollSwordOpacity = 0f;
                paperDollNextIdleAt = now + 12_000L + (long) (Math.random() * 20_000L);
            } else {
                // 保持松手前的旋转方向继续转；最后 3 秒平滑减速、手臂下垂
                long remaining = paperDollAuraDuration - (now - paperDollAuraStart);
                float taper = Math.max(0f, Math.min(1f, remaining / 3_000f));
                taper = taper * taper * (3f - 2f * taper);
                paperDollYaw += paperDollAuraSpinDirection * paperDollAuraSpinSpeed
                        * taper * 0.05f;
                paperDollInertia = 90f * taper;
            }
        } else if (draggingPaperDoll) {
            // 累计“手臂接近平举”的时长；正反拖拽都算，短暂掉下去也不清零
            long now = System.currentTimeMillis();
            if (paperDollNearMaxSample == 0L) {
                paperDollNearMaxSample = now;
            }
            paperDollMaxInertia = Math.max(paperDollMaxInertia, paperDollInertia);
            if (paperDollInertia >= 58f) {
                paperDollNearMaxMs += Math.max(0L, now - paperDollNearMaxSample);
            }
            paperDollNearMaxSample = now;
        } else {            paperDollNearMaxMs = 0L;
            paperDollNearMaxSample = 0L;
        }
        if (skinButton != null && System.currentTimeMillis() - lastCarouselSwap > 2_200) {
            carouselIndex = (carouselIndex + 1) % SKIN_ICONS.length;
            skinButton.setIcon(SKIN_ICONS[carouselIndex]);
            lastCarouselSwap = System.currentTimeMillis();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        drawBackground(graphics, seconds);
        graphics.fill(0, 0, width, height, 0x66000000);
        if (paperDollTexture != null && (Account.current() != null
                || dev.msc.auth.SkinFetcher.avatarAssets() != null)) {
            long now = System.currentTimeMillis();
            double clock = now / 1000.0;
            PaperDollPose pose = new PaperDollPose();
            PaperDollAnimations.IDLE_MICRO.apply(pose, clock, 0f, 1f, 1f, 1, 1);
            float hologramFlash = 0f;
            float hologramOpacity = 1f;
            float clickReturn = 1f;
            float staticReturn = 1f;
            if (paperDollHologramActive) {
                // 全息屏姿态：只留头部水平跟随，俯仰锁在低头 45°
                pose.sway = 0f;
                pose.bob = 0f;
                pose.headTilt = 0f;
                pose.armSwing = 0f;
                pose.rightArmSwing = 0f;
                pose.leftArmSwing = 0f;
                pose.armTrail = 0f;
                pose.rightLift = 0f;
                pose.leftLift = 0f;
                pose.capeSwing = 2.5f;
                boolean smash = now < paperDollHologramSmashUntil && !paperDollHologramExiting;
                float raiseAngle = 90f;
                if (paperDollHologramSelf && !paperDollHologramExiting) {
                    float st = (now - paperDollHologramSelfStart) / 1000f;
                    // 先举静息手，再生成屏幕，再弹性举起点击手
                    float s0 = Math.max(0f, Math.min(1f, st / 1.0f));
                    staticReturn = s0 * s0 * (3f - 2f * s0);
                    float s1 = Math.max(0f, Math.min(1f, (st - 0.8f) / 1.2f));
                    hologramOpacity = s1 * s1 * (3f - 2f * s1);
                    float s2 = Math.max(0f, Math.min(1f, (st - 2.2f) / 0.7f));
                    float back = s2 - 1f;
                    clickReturn = 1f + 2.70158f * back * back * back
                            + 1.70158f * back * back;
                    clickReturn = Math.max(0f, clickReturn);
                }
                if (paperDollHologramExiting) {
                    float t = (now - paperDollHologramExitStart) / 1000f;
                    // 1) 点击手先快速落下（0.55s）
                    float clickP = Math.max(0f, Math.min(1f, t / 0.55f));
                    clickP = clickP * clickP * (3f - 2f * clickP);
                    clickReturn = 1f - clickP;
                    // 2) 手落下后屏幕才开始闪 3 下并淡出（0.55s -> 3.0s）
                    float screenP = Math.max(0f, Math.min(1f, (t - 0.55f) / 2.45f));
                    if (t <= 0.55f) {
                        hologramOpacity = 1f;
                        hologramFlash = 0f;
                    } else {
                        hologramOpacity = (1f - screenP)
                                * (0.35f + 0.65f * Math.abs((float) Math.sin(
                                screenP * 3.0 * Math.PI)));
                        hologramFlash = Math.abs((float) Math.sin(
                                screenP * 3.0 * Math.PI));
                    }
                    // 3) 屏幕完全消失后，静息手再快速落下（3.0s -> 3.4s）
                    float staticP = Math.max(0f, Math.min(1f, (t - 3.0f) / 0.4f));
                    staticP = staticP * staticP * (3f - 2f * staticP);
                    staticReturn = 1f - staticP;
                }
                if (smash) {
                    float p = 1f - (paperDollHologramSmashUntil - now) / 320f;
                    raiseAngle = 90f - 15f * (float) Math.sin(Math.PI * p);
                    hologramFlash = (float) Math.sin(Math.PI * p);
                }
                if (paperDollHologramRaiseSide < 0) {
                    // 点击手前举 90° 后再向上 50°，整体再向下 15°
                    pose.leftArmSwing = -(raiseAngle + 35f) * clickReturn;
                    pose.leftLift = -12f * clickReturn;
                    // 静息手前举 90° 后向下 15°
                    pose.rightArmSwing = -75f * staticReturn;
                    pose.rightLift = 12f * staticReturn;
                } else {
                    pose.rightArmSwing = -(raiseAngle + 35f) * clickReturn;
                    pose.rightLift = 12f * clickReturn;
                    pose.leftArmSwing = -75f * staticReturn;
                    pose.leftLift = -12f * staticReturn;
                }
            } else if (paperDollAuraActive) {
                double t = (now - paperDollAuraStart) / 1000.0;
                float progress = Math.max(0f, Math.min(1f,
                        (float) (now - paperDollAuraStart) / paperDollAuraDuration));
                long remaining = paperDollAuraDuration - (now - paperDollAuraStart);
                float taper = Math.max(0f, Math.min(1f, remaining / 3_000f));
                taper = taper * taper * (3f - 2f * taper);
                PaperDollAnimations.AURA.apply(pose, t, progress, taper, 0f, 1,
                        paperDollAuraSpinDirection);
                pose.armTrail += 8f * paperDollAuraSpinDirection * taper;
                // 抽风旋转时披风也吃离心力，最后几秒随 taper 一起落下
                pose.capeSwing += Math.min(55f, paperDollAuraSpinSpeed * 0.08f * taper);
            } else if (paperDollIdleActive && !draggingPaperDoll) {
                double elapsed = (now - paperDollIdleStart) / 1000.0;
                float progress = Math.max(0f, Math.min(1f,
                        (float) (now - paperDollIdleStart) / paperDollIdleDuration));
                float envelope = (float) Math.sin(Math.PI * progress);
                envelope *= envelope;
                PaperDollAnimations.random(paperDollIdleKind).apply(pose, elapsed, progress,
                        envelope, paperDollBodySway, paperDollRaiseSide, paperDollIdleDirection);
            }
            float inertia = paperDollAuraActive || paperDollHologramActive
                    ? 0f : paperDollInertia;
            DragInertiaAnimation.apply(pose, inertia, paperDollLastSpinDirection);
            float headYaw;
            float headPitch;
            if (paperDollHologramActive) {
                float targetYaw = paperDollHologramBaseYaw
                        + Math.max(-45f, Math.min(45f, (mouseX - 56) * 0.45f));
                float diff = (float) Math.IEEEremainder(targetYaw - paperDollYaw, 360.0);
                // 身体带四肢缓动追上头部朝向
                paperDollYaw += diff * 0.06f;
                float local = (float) Math.IEEEremainder(targetYaw - paperDollYaw, 360.0);
                headYaw = Math.max(-45f, Math.min(45f, local));
                headPitch = 35f; // 低头 35°（比 45° 抬高 10°）
                if (paperDollHologramExiting) {
                    // 归位最后一段：俯仰从锁定的 35° 缓动到静息时鼠标高度
                    float t = (now - paperDollHologramExitStart) / 1000f;
                    float blend = Math.max(0f, Math.min(1f, (t - 3.4f) / 1.0f));
                    blend = blend * blend * (3f - 2f * blend);
                    float idlePitch = Math.max(-20f, Math.min(20f, (mouseY - 80) * 0.25f));
                    headPitch = 35f + (idlePitch - 35f) * blend;
                }
            } else {
                headYaw = Math.max(-35f, Math.min(35f, (mouseX - 56) * 0.35f))
                        + pose.headYawOffset;
                headPitch = Math.max(-20f, Math.min(20f, (mouseY - 80) * 0.25f))
                        + pose.headPitchOffset;
            }
            float swordOpacity = paperDollSwordOpacity;
            if (paperDollAuraActive) {
                long remaining = paperDollAuraDuration - (now - paperDollAuraStart);
                float taper = Math.max(0f, Math.min(1f, remaining / 3_000f));
                swordOpacity *= taper * taper;
            }
            PaperDollRenderer.render(8, 36, 96, 170, paperDollTexture, paperDollCape,
                    paperDollSlim, paperDollYaw, headYaw, headPitch, pose.headTilt,
                    pose.armSwing, pose.rightArmSwing, pose.leftArmSwing, pose.armTrail,
                    pose.rightLift, pose.leftLift, pose.capeSwing, paperDollHologramActive,
                    hologramFlash, paperDollHologramRed,
                    -paperDollHologramRaiseSide, hologramOpacity,
                    paperDollSword, paperDollHologramActive ? 0f : swordOpacity,
                    pose.sway, pose.bob, pose.bodyPitch, pose.legSpread, width, height);
            drawPaperDollNameplate(graphics);
        }
        drawTitle(graphics);
        for (GuiButton button : buttons) {
            button.render(graphics, mouseX, mouseY);
        }
        drawFooter(graphics);
        // 「有正在执行的进程」：宽度与「选项...」那枚按钮一致，贴右上角往下长
        int processWidth = GuiButton.FULL_WIDTH - LANGUAGE_WIDTH - 2;
        processes.render(graphics, mouseX, mouseY, seconds,
                width - 8 - processWidth, 8, processWidth);
        renderNotices(graphics, seconds);
        // tips 画在最上面：左边那条空白既是气泡的位置，也是左下角 log 的地盘，谁后画谁读得清
        WidgetTip tip = tipAmong(buttons, mouseX, mouseY);
        if (tip == null) {
            tip = processes.tipAt(mouseX, mouseY);
        }
        renderTooltips(graphics, tip, seconds);
        long now = System.currentTimeMillis();
        if (now < paperDollHologramRedUntil && GlobalSettings.shared().clientEffects()) {
            float pulse = 0.5f + 0.5f * (float) Math.sin(now / 90.0);
            graphics.fill(0, 0, width, height, ((int) (0.18f * 255 * pulse) << 24) | 0x00FF2020);
        }
    }

    private void drawPaperDollNameplate(GuiGraphics graphics) {
        var account = Account.current();
        if ((account == null || account.name() == null || account.name().isBlank())
                && dev.msc.auth.SkinFetcher.avatarAssets() == null) {
            return;
        }
        String online = account == null || account.name() == null || account.name().isBlank()
                ? "" : account.name();
        String first = online.isEmpty() ? "Avatar" : online;
        String offline = dev.msc.config.GlobalSettings.shared().offlineName();
        if (offline == null || offline.isBlank()) {
            offline = "MSC";
        }
        int textSize = 10;
        int centerX = 56;
        int top = 72;
        int bgAlpha = Math.round(dev.msc.config.GlobalSettings.shared().chatOpacity()
                / 100f * 0xD0) << 24;

        int firstWidth = graphics.textWidth(first, textSize);
        int firstLeft = centerX - firstWidth / 2 - 3;
        graphics.fill(firstLeft, top, firstWidth + 6, 14, bgAlpha);
        graphics.textCentered(first, centerX, top + 2, textSize, 0xFFFFFFFF, true);

        var drawer = dev.msc.auth.DrawerAccountStore.current();
        String prefix;
        int prefixColor;
        String value;
        if (drawer != null) {
            prefix = "Drawer:";
            prefixColor = dev.msc.ui.UiColors.HINT;
            value = drawer.displayName();
        } else if (online.isEmpty()) {
            prefix = "Offline:";
            prefixColor = 0xFFFF5555;
            value = offline;
        } else {
            prefix = "MS Online:";
            prefixColor = 0xFF55FF55;
            value = online;
        }
        int prefixWidth = graphics.textWidth(prefix, textSize);
        int gap = graphics.textWidth(" ", textSize);
        int valueWidth = graphics.textWidth(value, textSize);
        int secondWidth = prefixWidth + gap + valueWidth;
        int secondLeft = centerX - secondWidth / 2 - 3;
        int secondTop = top + 14;
        graphics.fill(secondLeft, secondTop, secondWidth + 6, 14, bgAlpha);
        int textX = centerX - secondWidth / 2;
        graphics.textShadow(prefix, textX, secondTop + 2, prefixColor);
        graphics.textShadow(value, textX + prefixWidth + gap, secondTop + 2, 0xFFFFFFFF);
    }

    /** 有成套贴图就转天空盒；四壁凑不齐就退回静态一张（等比铺满、裁掉多余）。 */
    private void drawBackground(GuiGraphics graphics, double seconds) {
        if (panorama != null) {
            // 转速每帧现读：可访问性页滑完回到这里就生效，不需要重建美术
            panorama.render(graphics, seconds, GlobalSettings.shared().panoramaSpeed());
        } else {
            coverStretch(background, graphics, 0xFFFFFFFF);
        }
    }

    /** 等比铺满、多余裁掉，保持贴图纵横比不变形。 */
    private void coverStretch(Sprite sprite, GuiGraphics graphics, int argb) {
        float scale = Math.max((float) width / sprite.width(), (float) height / sprite.height());
        int drawnWidth = Math.round(sprite.width() * scale);
        int drawnHeight = Math.round(sprite.height() * scale);
        graphics.sprite(sprite, (width - drawnWidth) / 2, (height - drawnHeight) / 2,
                drawnWidth, drawnHeight, 0, 0, sprite.width(), sprite.height(), argb);
    }

    private void drawTitle(GuiGraphics graphics) {
        int centerX = width / 2;
        int logoTop = 20;
        if (logo != null && logoBox != null) {
            int logoHeight = drawnHeight(logoBox);
            graphics.sprite(logo, centerX - LOGO_WIDTH / 2, logoTop, LOGO_WIDTH, logoHeight,
                    logoBox[0], logoBox[1], logoBox[2], logoBox[3]);
            if (edition != null && editionBox != null) {
                graphics.sprite(edition, centerX - LOGO_WIDTH / 2, logoTop + logoHeight + LOGO_GAP,
                        LOGO_WIDTH, drawnHeight(editionBox),
                        editionBox[0], editionBox[1], editionBox[2], editionBox[3]);
            }
        } else {
            graphics.textCentered(Lang.t("brand.minecraft"), centerX, logoTop, 16, 0xFFFFFFFF, true);
            graphics.textCentered(Lang.t("brand.subtitle"), centerX, logoTop + 20, 8, 0xFFE0E0E0, true);
        }
    }

    /** 量一次墨迹框：图缺了就没有，调用方按 null 走字面兜底。 */
    private static int[] inkBox(Sprite sprite) {
        return sprite == null ? null : sprite.inkBounds();
    }

    /** 宽钉死成 {@link #LOGO_WIDTH}，高按墨迹自己的宽高比推 —— 两条 logo 因此永远不变形。 */
    private static int drawnHeight(int[] box) {
        return Math.max(1, Math.round((float) LOGO_WIDTH * box[3] / box[2]));
    }

    /** 底部栏：左边两行（上「已更改」下原版版权声明），右边客户端与目标版本，全是最小字号。素材出处走左下角小提示。 */
    private void drawFooter(GuiGraphics graphics) {
        // 这行的长度跟着语言变（英文更短），窗口小就截断，不能爬出画面
        graphics.textShadow(graphics.fit(
                "Copyright Mojang AB: Assets owned by Mojang/Microsoft.", width - 4),
                2, height - 22, 0xFFFFFFFF);
        graphics.textShadow(graphics.fit(
                "Built by MSC(GPL-3.0). *Not official, Do not bundle with Minecraft game files.",
                width - 4), 2, height - 12, 0xFFFFFFFF);
        var target = MinecraftVersions.DEFAULT;
        String right = Lang.t("footer.version", Lang.t("brand.msc"), BuildInfo.VERSION,
                target.id(), target.protocol());
        graphics.textShadow(right, width - graphics.textWidth(right) - 2, height - 12, 0xFFFFFFFF);
    }

    private void startPaperDollHologramSelf() {
        long now = System.currentTimeMillis();
        paperDollHologramActive = true;
        paperDollHologramSelf = true;
        paperDollHologramStart = now;
        paperDollHologramSelfStart = now;
        paperDollHologramUntil = now + 10_000L;
        paperDollHologramWindowUntil = 0L;
        paperDollHologramRaiseSide = Math.random() < 0.5 ? -1 : 1;
        paperDollHologramBaseYaw = paperDollYaw;
        paperDollHologramAutoClicks = 3 + (int) (Math.random() * 18);
        paperDollHologramNextAutoClick = now + 3_000L;
        paperDollHologramExiting = false;
        paperDollHologramRed = false;
        paperDollHologramSmashUntil = 0L;
        paperDollIdleActive = false;
    }

    private boolean canHologramClick(long now) {
        if (!paperDollHologramActive || paperDollHologramExiting) {
            return false;
        }
        if (paperDollHologramSelf) {
            // 等弹性抬手完全结束（约 2.9s）后才允许点击
            return now - paperDollHologramSelfStart >= 2_900L;
        }
        return now - paperDollHologramStart >= 500L;
    }

    private void triggerHologramClick(boolean allowRed) {
        long now = System.currentTimeMillis();
        if (!canHologramClick(now)) {
            return;
        }
        if (allowRed && Math.random() < 0.02) {
            dev.msc.sound.Sounds.shared().playPaperDollAlarm();
            startPaperDollHologramExit(now, true);
        } else {
            dev.msc.sound.Sounds.shared().playPaperDollClick();
            paperDollHologramSmashUntil = now + 320L;
        }
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (paperDollHologramActive) {
            boolean overPaperDoll = paperDollContains(mouseX, mouseY);
            // 点纸娃娃和点屏幕外都触发点击手；按钮仍然继续接收点击
            triggerHologramClick(true);
            if (overPaperDoll) {
                return true;
            }
        }
        if (paperDollTexture != null && paperDollAvailable() && button == 0
                && paperDollContains(mouseX, mouseY)) {
            if (paperDollAuraActive) {
                // 特殊抽动动画一旦触发，本轮不能被再次拖拽打断
                return true;
            }
            long clickNow = System.currentTimeMillis();
            if (clickNow - paperDollLastClickAt < 350L
                    && clickNow - paperDollLastClickAt > 40L) {
                paperDollLastClickAt = clickNow;
                paperDollDoubleClick = true;
                draggingPaperDoll = false;
                refreshPaperDoll();
                return true;
            }
            paperDollLastClickAt = clickNow;
            draggingPaperDoll = true;
            paperDollNearMaxMs = 0L;
            paperDollNearMaxSample = 0L;
            paperDollDragStartedAt = System.currentTimeMillis();
            paperDollMaxInertia = 0f;
            paperDollIdleActive = false;
            paperDollIdleKind = -1;
            lastPaperDollMouseX = mouseX;
            paperDollPressAt = System.currentTimeMillis();
            paperDollPressX = mouseX;
            paperDollPressY = mouseY;
            paperDollDragDistance = 0;
            paperDollYawSpeed = 0f;
            paperDollLastDragAt = paperDollPressAt;
            return true;
        }
        String processAction = processes.actionAt(mouseX, mouseY);
        if ("server".equals(processAction)) {
            window.push(new FocusRunScreen(server));
            return true;
        }
        if ("client".equals(processAction)) {
            window.push(new PlayScreen(server));
            return true;
        }
        WidgetTip underCursor = tipAmong(buttons, mouseX, mouseY);
        for (GuiButton candidate : buttons) {
            if (candidate.click(mouseX, mouseY)) {
                pokeTooltips(underCursor);
                noteMainMenuInteraction();
                return true;
            }
        }
        return false;
    }

    /**
     * 主界面是栈底：在这一页按 ESC，窗口默认的「返回上一层」就等于结束进程。
     * 所以这里拦下来走同一套确认页，和点「退出游戏」一模一样。
     */
    @Override
    public boolean onEscape() {
        confirmQuit();
        return true;
    }

    /** 调试用：把当前资源命中处报出来，别让人猜界面用的是谁的图。 */
    public String assetNote() {
        return assetNote;
    }
}
