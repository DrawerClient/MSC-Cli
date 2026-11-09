package dev.msc.ui.screen;

import java.awt.Desktop;
import java.net.URI;

import dev.msc.auth.Account;
import dev.msc.auth.DrawerAccountStore;
import dev.msc.auth.MicrosoftAuth;
import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.RowBlock;
import dev.msc.ui.RowLabel;
import dev.msc.ui.RowWidget;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;
import dev.msc.ui.WidgetTip;

/**
 * 「登录选项」：四个身份方式在黑框**外面**一排互斥按钮，黑框只装当前方式的内容，
 * 高度固定到「完成」上方，内容多了走框内滚动条，不再随元素忽长忽短。
 *
 * 正版验证接 Microsoft 设备码：点「打开登录页」→ 后台线程拿 code、开浏览器、轮询令牌 →
 * 拿到 Minecraft 档案后按钮变「已登录」、字变绿、带对号，下面出现「注销」。
 * 离线模式固定一个 1..16 字符的昵称；皮肤站/本机连接先留说明。
 */
public final class LoginOptionsScreen extends Screen {
    private static final String CHECKMARK = "textures/gui/checkmark.png";
    private static final int PANEL_WIDTH = 464;
    private static final int MODE_Y = 32;
    private static final int PANEL_TOP = 60;
    private static final int DONE_BOTTOM = 26;

    private final RowBlock rows = new RowBlock();
    private GuiButton verifyButton;
    private GuiButton offlineButton;
    private GuiButton skinButton;
    private GuiButton drawerButton;
    private GuiButton authButton;
    private GuiButton copyCodeButton;
    private GuiButton logoutButton;
    private GuiButton submitButton;
    private GuiButton offlineConfirm;
    private GuiButton doneButton;
    private GuiTextField activeField;

    private boolean offlineConfirmed;
    private boolean drawerRegister;
    private GuiTextField drawerUser;
    private GuiTextField drawerPassword;
    private GuiTextField drawerConfirm;
    private GuiTextField drawerEmail;
    private String drawerStatus = "";
    private volatile boolean onlineConfirmed;
    private volatile String authStatus = "";
    private volatile String authName = "";
    private volatile String deviceCode = "";
    private volatile String pendingLink;
    private Thread authThread;
    private Thread deviceThread;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelBottom;

    @Override
    protected void init() {
        String mode = GlobalSettings.shared().loginMode();
        MicrosoftAuth.Profile saved = Account.current();
        if (saved != null) {
            onlineConfirmed = true;
            authName = saved.name();
            authStatus = Lang.t("login.auth.done", saved.name());
            Account.refreshIfNeeded(text -> authStatus = text, null);
        }
        verifyButton = modeButton(Lang.t("login.verify"), "verify");
        offlineButton = modeButton(Lang.t("login.offline"), "offline");
        skinButton = modeButton(Lang.t("login.skin"), "skin");
        drawerButton = modeButton(Lang.t("login.drawer"), "drawer");
        doneButton = new GuiButton(0, 0, RowBlock.WIDE_WIDTH, Lang.t("common.done"), () -> window.pop());

        rows.clear();
        activeField = null;
        switch (mode) {
            case "verify" -> buildVerify();
            case "offline" -> buildOffline();
            case "skin" -> rows.full(new RowLabel(Lang.t("login.skin.note"), UiColors.DIM));
            default -> buildDrawer();
        }
        layout();
    }

    private GuiButton modeButton(String label, String mode) {
        return new GuiButton(0, 0, 100, label, () -> {
            GlobalSettings.shared().setLoginMode(mode);
            init();
        });
    }

    private void buildVerify() {
        authButton = addWide(Lang.t(onlineConfirmed ? "login.refresh" : "login.openPage"),
                onlineConfirmed ? this::refreshLogin : this::openLoginPage);
        copyCodeButton = addWide(Lang.t("login.copyCode"), this::copyDeviceCode);
        GuiTextField token = new GuiTextField(0, 0, 0, "");
        submitButton = new GuiButton(0, 0, 80, Lang.t("login.submit"), this::submitCode);
        rows.full(new InputRow(token, submitButton));
        activeField = token;
        logoutButton = addWide(Lang.t("login.logout"), this::logout);
        logoutButton.setEnabled(onlineConfirmed);
        logoutButton.setVisible(onlineConfirmed);
    }

    private void buildOffline() {
        GuiTextField name = new GuiTextField(0, 0, 0, GlobalSettings.shared().offlineName());
        offlineConfirm = new GuiButton(0, 0, 80, Lang.t("login.ok"), this::confirmOffline);
        rows.full(new InputRow(name, offlineConfirm));
        activeField = name;
    }

    private void buildDrawer() {
        DrawerAccountStore.Account account = DrawerAccountStore.current();
        if (account != null) {
            rows.full(new RowLabel(Lang.t("drawer.loggedIn", account.displayName()),
                    UiColors.GREEN));
            rows.full(new RowLabel(Lang.t("drawer.uuid", account.uuid()), UiColors.DIM));
            addWide(Lang.t("drawer.logout"), () -> {
                DrawerAccountStore.logout();
                init();
            });
            return;
        }
        if (!drawerRegister) {
            drawerUser = field("drawer.username");
            drawerPassword = field("drawer.password").password();
            addWide(Lang.t("drawer.login"), this::doDrawerLogin);
            addWide(Lang.t("drawer.noAccount"), () -> {
                drawerRegister = true;
                init();
            });
            addWide(Lang.t("drawer.microsoft"), this::drawerMicrosoft);
        } else {
            drawerUser = field("drawer.username");
            drawerPassword = field("drawer.password").password();
            drawerConfirm = field("drawer.confirm").password();
            drawerEmail = field("drawer.email");
            addWide(Lang.t("drawer.register"), this::doDrawerRegister);
            addWide(Lang.t("drawer.hasAccount"), () -> {
                drawerRegister = false;
                init();
            });
            addWide(Lang.t("drawer.microsoft"), this::drawerMicrosoft);
        }
        if (!drawerStatus.isEmpty()) {
            rows.full(new RowLabel(drawerStatus, UiColors.HINT));
        }
    }

    private GuiTextField field(String labelKey) {
        rows.full(new RowLabel(Lang.t(labelKey), UiColors.TEXT));
        GuiTextField field = new GuiTextField(0, 0, 0, "");
        rows.full(field);
        return field;
    }

    private void doDrawerLogin() {
        String error = DrawerAccountStore.login(drawerUser.value(), drawerPassword.value());
        if (!error.isEmpty()) {
            drawerStatus = error;
            init();
        } else {
            drawerStatus = "";
            init();
        }
    }

    private void doDrawerRegister() {
        if (!drawerPassword.value().equals(drawerConfirm.value())) {
            drawerStatus = Lang.t("drawer.passwordMismatch");
            init();
            return;
        }
        String error = DrawerAccountStore.register(drawerUser.value(), drawerPassword.value(),
                drawerEmail.value());
        if (!error.isEmpty()) {
            drawerStatus = error;
            init();
        } else {
            drawerStatus = "";
            init();
        }
    }

    private void drawerMicrosoft() {
        drawerStatus = Lang.t("drawer.microsoftStarting");
        Thread worker = new Thread(() -> {
            try {
                MicrosoftAuth.DeviceCode code = MicrosoftAuth.startDeviceCode(text -> drawerStatus = text);
                pendingLink = code.verificationUri();
                MicrosoftAuth.Profile profile = MicrosoftAuth.pollDeviceCode(code,
                        text -> drawerStatus = text);
                String error = DrawerAccountStore.loginMicrosoft(profile.accessToken(),
                        profile.name());
                if (!error.isEmpty()) {
                    drawerStatus = error;
                } else {
                    drawerStatus = "";
                    init();
                }
            } catch (Throwable failure) {
                drawerStatus = Lang.t("drawer.microsoftFailed", failure.getMessage());
            }
        }, "MSC Drawer 微软注册");
        worker.setDaemon(true);
        worker.start();
    }

    private GuiButton addWide(String label, Runnable action) {
        GuiButton button = new GuiButton(0, 0, RowBlock.OPTION_WIDTH, label, action);
        rows.wide(button);
        return button;
    }

    // ------------------------------------------------------------------ 正版

    private void refreshLogin() {
        Account.refreshNow(text -> authStatus = text, null);
    }

    private void copyDeviceCode() {
        String code = deviceCode;
        if (code == null || code.isBlank()) {
            noticeWarn(Lang.t("login.copy.empty"));
            return;
        }
        try {
            java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new java.awt.datatransfer.StringSelection(code), null);
            notice(Lang.t("login.copy.done", code));
        } catch (Throwable unavailable) {
            noticeWarn(Lang.t("login.copy.failed"));
        }
    }

    private void openLoginPage() {
        if (deviceThread != null && deviceThread.isAlive()) {
            return;
        }
        authStatus = "正在向 Microsoft 申请设备代码…";
        deviceThread = new Thread(() -> {
            try {
                MicrosoftAuth.DeviceCode code = MicrosoftAuth.startDeviceCode(
                        text -> authStatus = text);
                deviceCode = code.userCode();
                authStatus = "在浏览器输入代码 " + code.userCode() + "（" + code.verificationUri() + "）";
                pendingLink = code.verificationUri();
                MicrosoftAuth.Profile profile = MicrosoftAuth.pollDeviceCode(code,
                        text -> authStatus = text);
                authName = profile.name();
                onlineConfirmed = true;
                Account.set(profile);
                authStatus = Lang.t("login.auth.done", profile.name());
            } catch (Throwable failure) {
                authStatus = Lang.t("login.auth.failed", failure.getMessage());
            }
        }, "MSC 微软设备登录");
        deviceThread.setDaemon(true);
        deviceThread.start();
    }

    private void submitCode() {
        if (activeField == null || (authThread != null && authThread.isAlive())) {
            return;
        }
        String pasted = activeField.value().trim();
        if (pasted.isEmpty()) {
            noticeWarn(Lang.t("login.token.empty"));
            return;
        }
        authStatus = Lang.t("login.auth.starting");
        authThread = new Thread(() -> {
            try {
                MicrosoftAuth.Profile profile = MicrosoftAuth.completeWithCode(pasted,
                        text -> authStatus = text);
                authName = profile.name();
                onlineConfirmed = true;
                Account.set(profile);
                authStatus = Lang.t("login.auth.done", profile.name());
            } catch (Throwable failure) {
                authStatus = Lang.t("login.auth.failed", failure.getMessage());
            }
        }, "MSC 正版登录");
        authThread.setDaemon(true);
        authThread.start();
    }

    private void logout() {
        // 清的是存下来的正版会话：这一步回不去，重新登录得再走一遍授权页
        window.push(ConfirmScreen.danger(() -> {
            onlineConfirmed = false;
            authName = "";
            authStatus = Lang.t("login.note.logout");
            Account.clear();
            init();
        }));
    }

    private void confirmOffline() {
        if (activeField == null) {
            return;
        }
        if (!GlobalSettings.shared().setOfflineName(activeField.value())) {
            noticeWarn(Lang.t("login.nick.invalid"));
            return;
        }
        offlineConfirmed = true;
        notice(Lang.t("login.note.offlineFixed", GlobalSettings.shared().offlineName()));
        init();
    }

    // ------------------------------------------------------------------ 布局

    private void layout() {
        panelWidth = Math.min(PANEL_WIDTH, width - 8);
        panelLeft = width / 2 - panelWidth / 2;
        panelTop = PANEL_TOP;
        panelBottom = height - DONE_BOTTOM - 10;

        int gap = 6;
        int each = (panelWidth - gap * 3) / 4;
        verifyButton.setBounds(panelLeft, MODE_Y, each);
        offlineButton.setBounds(panelLeft + each + gap, MODE_Y, each);
        skinButton.setBounds(panelLeft + (each + gap) * 2, MODE_Y, each);
        drawerButton.setBounds(panelLeft + (each + gap) * 3, MODE_Y, each);

        // 黑框顶上留两行给设备码/状态，下面全部是可滚内容
        int contentTop = panelTop + 28;
        rows.layout(panelLeft + 6, contentTop, panelWidth - 12,
                Math.max(0, panelBottom - contentTop - 6));
        int doneWidth = Math.min(RowBlock.WIDE_WIDTH, panelWidth);
        doneButton.setBounds(panelLeft + (panelWidth - doneWidth) / 2, height - DONE_BOTTOM, doneWidth);
    }

    // ------------------------------------------------------------------ 绘制

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        layout();
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("login.title"), width / 2, 16, 8, UiColors.WHITE, true);
        for (GuiButton button : modeButtons()) {
            button.render(graphics, mouseX, mouseY);
        }
        // 黑框只装内容，高度固定
        graphics.fill(panelLeft, panelTop, panelWidth, panelBottom - panelTop, 0xC8000000);
        graphics.outline(panelLeft, panelTop, panelWidth, panelBottom - panelTop, UiColors.EDGE);
        drawAuthStatus(graphics);
        rows.render(graphics, mouseX, mouseY);
        doneButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
        WidgetTip tip = tipAt(mouseX, mouseY);
        renderTooltips(graphics, tip, seconds);
    }

    private void drawAuthStatus(GuiGraphics graphics) {
        String mode = GlobalSettings.shared().loginMode();
        String first;
        String second = "";
        if ("verify".equals(mode)) {
            first = authStatus.isEmpty() ? Lang.t("login.auth.idle") : authStatus;
            second = "";
        } else if ("offline".equals(mode)) {
            first = Lang.t("login.offline.hint");
            second = offlineConfirmed
                    ? Lang.t("login.offline.fixed", GlobalSettings.shared().offlineName()) : "";
        } else {
            first = Lang.t("login.title");
        }
        graphics.textCentered(graphics.fit(first, panelWidth - 12), width / 2, panelTop + 5, 8,
                UiColors.HINT, false);
        if (!second.isEmpty()) {
            graphics.textCentered(graphics.fit(second, panelWidth - 12), width / 2, panelTop + 15, 8,
                    UiColors.DIM, false);
        }
    }

    @Override
    public void tick() {
        sync();
        String link = pendingLink;
        if (link != null) {
            pendingLink = null;
            window.push(new LinkConfirmScreen(link));
        }
    }

    private void sync() {
        String mode = GlobalSettings.shared().loginMode();
        for (GuiButton button : modeButtons()) {
            button.setPressed(false);
        }
        switch (mode) {
            case "verify" -> verifyButton.setPressed(true);
            case "offline" -> offlineButton.setPressed(true);
            case "skin" -> skinButton.setPressed(true);
            default -> drawerButton.setPressed(true);
        }
        paint(verifyButton, onlineConfirmed);
        paint(offlineButton, offlineConfirmed);
        paint(skinButton, false);
        paint(drawerButton, false);
        if (authButton != null) {
            authButton.setLabel(Lang.t(onlineConfirmed ? "login.refresh" : "login.openPage"));
            paint(authButton, onlineConfirmed);
        }
        if (copyCodeButton != null) {
            copyCodeButton.setEnabled(deviceCode != null && !deviceCode.isBlank());
        }
        if (logoutButton != null) {
            logoutButton.setEnabled(onlineConfirmed);
            logoutButton.setVisible(onlineConfirmed);
        }
        if (offlineConfirm != null) {
            paint(offlineConfirm, offlineConfirmed);
        }
    }

    private static void paint(GuiButton button, boolean confirmed) {
        button.setLabelColor(confirmed ? UiColors.GREEN : 0);
        button.setSuffix(confirmed ? CHECKMARK : null);
    }

    private java.util.List<GuiButton> modeButtons() {
        return java.util.List.of(verifyButton, offlineButton, skinButton, drawerButton);
    }

    private WidgetTip tipAt(int mouseX, int mouseY) {
        for (GuiButton button : modeButtons()) {
            WidgetTip tip = button.tipAt(mouseX, mouseY);
            if (tip != null) {
                return tip;
            }
        }
        WidgetTip tip = doneButton.tipAt(mouseX, mouseY);
        return tip != null ? tip : rows.tipAt(mouseX, mouseY);
    }

    // ------------------------------------------------------------------ 输入

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        layout();
        for (GuiButton candidate : modeButtons()) {
            if (candidate.click(mouseX, mouseY)) {
                return true;
            }
        }
        if (doneButton.click(mouseX, mouseY)) {
            return true;
        }
        return rows.click(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        return rows.drag(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        rows.release(button);
        return false;
    }

    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        if (mouseX < panelLeft || mouseX >= panelLeft + panelWidth
                || mouseY < panelTop || mouseY >= panelBottom) {
            return false;
        }
        return rows.wheel(mouseY, amount);
    }

    @Override
    public boolean keyPressed(int key) {
        return rows.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        return rows.keyChar(value);
    }

    /** 输入框 + 右侧确认按钮。 */
    private static final class InputRow implements RowWidget {
        private static final int BUTTON_WIDTH = 80;
        private final GuiTextField field;
        private final GuiButton button;

        private InputRow(GuiTextField field, GuiButton button) {
            this.field = field;
            this.button = button;
        }

        @Override
        public void setBounds(int x, int y, int width) {
            field.setBounds(x, y, Math.max(40, width - BUTTON_WIDTH - 6));
            button.setBounds(x + width - BUTTON_WIDTH, y, BUTTON_WIDTH);
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY) {
            field.render(graphics, 0);
            button.render(graphics, mouseX, mouseY);
        }

        @Override
        public boolean click(int mouseX, int mouseY) {
            return field.mouseClicked(mouseX, mouseY) || button.click(mouseX, mouseY);
        }

        @Override
        public WidgetTip tipAt(int mouseX, int mouseY) {
            WidgetTip tip = field.tipAt(mouseX, mouseY);
            return tip != null ? tip : button.tipAt(mouseX, mouseY);
        }
    }
}
