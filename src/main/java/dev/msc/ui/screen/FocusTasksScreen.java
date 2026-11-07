package dev.msc.ui.screen;

import java.util.ArrayList;
import java.util.List;

import dev.msc.i18n.Lang;
import dev.msc.server.FocusGateway;
import dev.msc.server.ServerInstance;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/**
 * Focus 任务：查看这个服务端进程里正在跑的焦点客户端，结束它们，或查看一条的详细信息。
 * 目前 ServerInstance 只注册一个 FocusGateway，所以列表最多一行；多客户端管理需要先
 * 把服务端那份单例改成注册表，界面上不假装已经有了。
 */
public final class FocusTasksScreen extends Screen {
    private final ServerInstance instance;
    private final List<FocusGateway> clients = new ArrayList<>();
    private GuiButton addButton;
    private GuiButton endButton;
    private GuiButton editButton;
    private GuiButton backButton;
    private int selected;

    public FocusTasksScreen(ServerInstance instance) {
        this.instance = instance;
    }

    @Override
    protected void init() {
        clients.clear();
        FocusGateway gateway = instance == null ? null : instance.focusGateway();
        if (gateway != null && gateway.attached()) {
            clients.add(gateway);
        }
        int row = height - 52;
        int column = (GuiButton.FULL_WIDTH - 6) / 4;
        int left = width / 2 - GuiButton.FULL_WIDTH / 2;
        addButton = new GuiButton(left, row, column, Lang.t("focustasks.add"), this::add);
        endButton = new GuiButton(left + column + 2, row, column, Lang.t("focustasks.end"),
                this::end);
        editButton = new GuiButton(left + (column + 2) * 2, row, column,
                Lang.t("focustasks.edit"), this::edit);
        backButton = new GuiButton(left + (column + 2) * 3, row, column,
                Lang.t("common.back"), () -> window.pop());
        sync();
    }

    private void sync() {
        boolean hasTarget = instance != null && instance.focusTarget() != null;
        addButton.setEnabled(hasTarget && !instance.focusGateway().attached());
        endButton.setEnabled(!clients.isEmpty());
        editButton.setEnabled(hasTarget);
    }

    private void add() {
        notice(instance.reattachFocusClient());
        init();
    }

    private void end() {
        if (clients.isEmpty()) {
            return;
        }
        FocusGateway gateway = clients.get(0);
        notice(gateway.detach());
        init();
    }

    private void edit() {
        if (instance == null) {
            return;
        }
        window.push(new FocusClientEditScreen(instance));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("focustasks.title"), width / 2, 14, 8, UiColors.WHITE, true);
        int left = 8;
        int top = 34;
        int width = this.width - 16;
        int bottom = height - 64;
        graphics.fill(left, top, width, bottom - top, UiColors.PANEL);
        graphics.outline(left, top, width, bottom - top, UiColors.EDGE);
        if (clients.isEmpty()) {
            graphics.textCentered(Lang.t("focustasks.empty"), this.width / 2, top + 20, 8,
                    UiColors.DIM, false);
        } else {
            int rowY = top + 6;
            for (int index = 0; index < clients.size(); index++) {
                FocusGateway gateway = clients.get(index);
                boolean chosen = index == selected;
                if (chosen) {
                    graphics.fill(left + 3, rowY, width - 6, 26, UiColors.ROW_SELECTED);
                }
                graphics.textShadow(gateway.name(), left + 8, rowY + 4, UiColors.WHITE);
                graphics.text(graphics.fit(gateway.describe(), width - 20), left + 8, rowY + 15,
                        UiColors.DIM);
                rowY += 28;
            }
        }
        int feedbackY = top + 44;
        if (instance != null && instance.avatarEnabled()) {
            graphics.textShadow(String.format("Avatar 代理：HP %.1f / 20   饱食 %d   饱和度 %.1f   受击 %d",
                    instance.avatarHealth(), instance.avatarFood(), instance.avatarSaturation(),
                    instance.avatarHurt()), left + 8, feedbackY, UiColors.WHITE);
            feedbackY += 12;
            for (String event : instance.avatarEvents()) {
                graphics.text(event, left + 12, feedbackY, UiColors.DIM);
                feedbackY += 10;
            }
            for (String line : instance.avatarLogs()) {
                graphics.text(graphics.fit("交互: " + line, width - 24), left + 12, feedbackY,
                        UiColors.DIM);
                feedbackY += 9;
            }
        } else {
            graphics.text("Avatar 代理：未开启", left + 8, feedbackY, UiColors.DIM);
        }
        addButton.render(graphics, mouseX, mouseY);
        endButton.render(graphics, mouseX, mouseY);
        editButton.render(graphics, mouseX, mouseY);
        backButton.render(graphics, mouseX, mouseY);
        graphics.textCentered(Lang.t("focustasks.hint"), this.width / 2, height - 74, 8,
                UiColors.DIM, false);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (addButton.click(mouseX, mouseY) || endButton.click(mouseX, mouseY)
                || editButton.click(mouseX, mouseY) || backButton.click(mouseX, mouseY)) {
            return true;
        }
        return false;
    }
}
