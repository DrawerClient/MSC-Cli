package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.server.FocusTarget;
import dev.msc.server.ServerInstance;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 编辑一个焦点客户端的部署信息：昵称、UUID、模式、生命值、权限。 */
public final class FocusClientEditScreen extends Screen {
    private static final int FORM_WIDTH = 200;
    private static final int ROW = 26;
    private static final String[] MODES = {"survival", "creative", "adventure", "spectator"};

    private final ServerInstance instance;
    private GuiTextField name;
    private GuiTextField uuid;
    private GuiTextField health;
    private GuiTextField avatarName;
    private GuiButton modeButton;
    private GuiButton opButton;
    private GuiButton avatarButton;
    private GuiButton saveButton;
    private GuiButton cancelButton;
    private int modeIndex;
    private int opLevel;
    private boolean avatarEnabled;

    public FocusClientEditScreen(ServerInstance instance) {
        this.instance = instance;
    }

    @Override
    protected void init() {
        FocusTarget target = instance.focusTarget();
        String playerName = target == null ? "MSC" : target.playerName();
        String gameMode = target == null ? "creative" : target.gameMode();
        modeIndex = Math.max(0, indexOf(gameMode));
        opLevel = instance.focusClientOp();
        int left = width / 2 - FORM_WIDTH / 2;
        int top = height / 2 - 76;
        name = new GuiTextField(left, top, FORM_WIDTH, playerName);
        uuid = new GuiTextField(left, top + ROW, FORM_WIDTH, instance.focusClientUuid());
        health = new GuiTextField(left, top + ROW * 3, FORM_WIDTH,
                Integer.toString(instance.focusClientHealth())).onlyDigits();
        modeButton = new GuiButton(left, top + ROW * 2, FORM_WIDTH, modeLabel(),
                this::cycleMode);
        opButton = new GuiButton(left, top + ROW * 4, FORM_WIDTH, opLabel(), this::cycleOp);
        avatarName = new GuiTextField(left, top + ROW * 5, FORM_WIDTH,
                GlobalSettings.shared().avatarName());
        avatarEnabled = GlobalSettings.shared().avatarEnabled();
        avatarButton = new GuiButton(left, top + ROW * 6, FORM_WIDTH, avatarLabel(),
                this::toggleAvatar);
        int half = (FORM_WIDTH - 2) / 2;
        saveButton = new GuiButton(left, top + ROW * 7 + 4, half, Lang.t("common.done"),
                this::save);
        cancelButton = new GuiButton(left + half + 2, top + ROW * 7 + 4, half,
                Lang.t("common.cancel"), () -> window.pop());
    }

    private static int indexOf(String mode) {
        for (int index = 0; index < MODES.length; index++) {
            if (MODES[index].equalsIgnoreCase(mode)) {
                return index;
            }
        }
        return 1;
    }

    private String modeLabel() {
        return Lang.t("focusedit.mode") + ": " + MODES[modeIndex];
    }

    private String opLabel() {
        return Lang.t("focusedit.op") + ": " + opLevel;
    }

    private void cycleMode() {
        modeIndex = (modeIndex + 1) % MODES.length;
        modeButton.setLabel(modeLabel());
    }

    private void cycleOp() {
        opLevel = (opLevel + 1) % 5;
        opButton.setLabel(opLabel());
    }

    private String avatarLabel() {
        return Lang.t("focusedit.avatar") + ": "
                + Lang.t(avatarEnabled ? "common.on" : "common.off");
    }

    private void toggleAvatar() {
        avatarEnabled = !avatarEnabled;
        avatarButton.setLabel(avatarLabel());
    }

    private void save() {
        int hp;
        try {
            hp = Integer.parseInt(health.value().trim());
        } catch (NumberFormatException malformed) {
            noticeWarn(Lang.t("focusedit.badHealth"));
            return;
        }
        String result = instance.reattachFocusClient(name.value().trim(), uuid.value().trim(),
                MODES[modeIndex], hp, opLevel);
        GlobalSettings.shared().setAvatarName(avatarName.value());
        GlobalSettings.shared().setAvatarEnabled(avatarEnabled);
        instance.setAvatarEnabled(false);
        instance.setAvatarEnabled(avatarEnabled);
        notice(result);
        window.pop();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("focusedit.title"), width / 2, 16, 8, UiColors.WHITE, true);
        graphics.textShadow(Lang.t("focusedit.name"), name.x(), name.y() - 10, UiColors.WHITE);
        graphics.textShadow(Lang.t("focusedit.uuid"), uuid.x(), uuid.y() - 10, UiColors.WHITE);
        graphics.textShadow(Lang.t("focusedit.health"), health.x(), health.y() - 10,
                UiColors.WHITE);
        graphics.textShadow(Lang.t("focusedit.avatarName"), avatarName.x(),
                avatarName.y() - 10, UiColors.WHITE);
        name.render(graphics, mouseX, mouseY);
        uuid.render(graphics, mouseX, mouseY);
        modeButton.render(graphics, mouseX, mouseY);
        health.render(graphics, mouseX, mouseY);
        opButton.render(graphics, mouseX, mouseY);
        avatarName.render(graphics, mouseX, mouseY);
        avatarButton.render(graphics, mouseX, mouseY);
        saveButton.render(graphics, mouseX, mouseY);
        cancelButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (name.mouseClicked(mouseX, mouseY) || uuid.mouseClicked(mouseX, mouseY)
                || health.mouseClicked(mouseX, mouseY)
                || avatarName.mouseClicked(mouseX, mouseY)) {
            return true;
        }
        return modeButton.click(mouseX, mouseY) || opButton.click(mouseX, mouseY)
                || avatarButton.click(mouseX, mouseY) || saveButton.click(mouseX, mouseY)
                || cancelButton.click(mouseX, mouseY);
    }

    @Override
    public boolean keyPressed(int key) {
        return name.keyPressed(key) || uuid.keyPressed(key) || health.keyPressed(key)
                || avatarName.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        name.charTyped(value);
        uuid.charTyped(value);
        health.charTyped(value);
        avatarName.charTyped(value);
        return true;
    }
}
