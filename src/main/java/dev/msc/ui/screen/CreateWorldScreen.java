package dev.msc.ui.screen;

import dev.msc.i18n.Lang;
import dev.msc.server.ServerProfile;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 创建新的世界：三页签表格，按钮沿用现有材质；版本/启动方式以后再接。 */
public final class CreateWorldScreen extends Screen {
    private static final String[] MODES = {"survival", "creative", "adventure", "spectator"};
    private static final String[] DIFFICULTIES = {"peaceful", "easy", "normal", "hard"};

    private final ServerProfile.Store store;
    private final ServerProfile existing;
    private int tab;
    private GuiTextField name;
    private GuiTextField seed;
    private GuiButton modeButton;
    private GuiButton difficultyButton;
    private GuiButton commandButton;
    private GuiButton structuresButton;
    private GuiButton bonusButton;
    private GuiButton createButton;
    private GuiButton cancelButton;
    private int modeIndex;
    private int difficultyIndex = 2;
    private boolean allowCommands;
    private boolean structures = true;
    private boolean bonusChest;

    public CreateWorldScreen(ServerProfile.Store store) {
        this(store, null);
    }

    /** 传入现有条目就是编辑，字段从条目和它的 server.properties 选项里预填。 */
    public CreateWorldScreen(ServerProfile.Store store, ServerProfile existing) {
        this.store = store;
        this.existing = existing;
    }

    @Override
    protected void init() {
        if (existing != null) {
            modeIndex = Math.max(0, indexOf(MODES, existing.gameMode()));
            difficultyIndex = Math.max(0, indexOf(DIFFICULTIES,
                    existing.option("difficulty", "normal")));
            allowCommands = Boolean.parseBoolean(existing.option("allow-commands", "false"));
            structures = !"false".equalsIgnoreCase(
                    existing.option("generate-structures", "true"));
            bonusChest = Boolean.parseBoolean(existing.option("bonus-chest", "false"));
        }
        int panel = Math.max(300, width * 3 / 5);
        int left = (width - panel) / 2;
        int fieldLeft = width / 2 - 150;
        name = new GuiTextField(fieldLeft, 66, 300,
                existing == null ? Lang.t("create.defaultName") : existing.name());
        seed = new GuiTextField(fieldLeft, 104, 300,
                existing == null ? "" : existing.option("level-seed", ""));
        modeButton = new GuiButton(fieldLeft, 96, 300, "", this::cycleMode);
        difficultyButton = new GuiButton(fieldLeft, 122, 300, "", this::cycleDifficulty);
        commandButton = new GuiButton(fieldLeft, 148, 300, "", () -> allowCommands = !allowCommands);
        int half = (300 - 2) / 2;
        structuresButton = new GuiButton(fieldLeft + 150, 176, 96, "", () -> structures = !structures);
        bonusButton = new GuiButton(fieldLeft + 150, 202, 96, "", () -> bonusChest = !bonusChest);
        int bottom = height - 50;
        createButton = new GuiButton(left, bottom, (panel - 2) / 2,
                Lang.t(existing == null ? "create.create" : "create.save"), this::create);
        cancelButton = new GuiButton(left + (panel - 2) / 2 + 2, bottom,
                (panel - 2) / 2, Lang.t("create.cancel"), () -> window.pop());
    }

    private static int indexOf(String[] values, String wanted) {
        for (int index = 0; index < values.length; index++) {
            if (values[index].equalsIgnoreCase(wanted)) {
                return index;
            }
        }
        return 0;
    }

    private void cycleMode() {
        modeIndex = (modeIndex + 1) % MODES.length;
    }

    private void cycleDifficulty() {
        difficultyIndex = (difficultyIndex + 1) % DIFFICULTIES.length;
    }

    private void create() {
        if (store == null) {
            noticeWarn(Lang.t("menu.configdir.note"));
            return;
        }
        String worldName = name.value().trim();
        if (worldName.isEmpty()) {
            worldName = Lang.t("create.defaultName");
        }
        ServerProfile profile = new ServerProfile();
        profile.setName(worldName);
        profile.setGameMode(MODES[modeIndex]);
        profile.setOption("difficulty", DIFFICULTIES[difficultyIndex]);
        if (!seed.value().trim().isEmpty()) {
            profile.setOption("level-seed", seed.value().trim());
        }
        profile.setOption("generate-structures", Boolean.toString(structures));
        profile.setOption("bonus-chest", Boolean.toString(bonusChest));
        profile.setOption("allow-commands", Boolean.toString(allowCommands));
        profile.setEulaAccepted(false);
        try {
            store.save(profile);
            notice(Lang.t("create.saved", worldName));
            window.pop();
        } catch (RuntimeException unwritable) {
            noticeWarn(unwritable.getMessage());
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        int panel = Math.max(300, width * 3 / 5);
        int left = (width - panel) / 2;
        int tabWidth = panel / 3;
        for (int index = 0; index < 3; index++) {
            int x = left + index * tabWidth;
            graphics.fill(x, 4, tabWidth, 24, index == tab ? 0xFF565656 : 0xFF303030);
            graphics.outline(x, 4, tabWidth, 24, 0xFF202020);
            graphics.textCentered(Lang.t("create.tab." + index), x + tabWidth / 2, 12, 8,
                    index == tab ? UiColors.WHITE : UiColors.DIM, true);
            if (index == tab) {
                graphics.fill(x + 4, 27, tabWidth - 8, 2, 0xFFFFFFFF);
            }
        }
        graphics.fill(left, 29, panel, 1, 0xFF3A3A3A);

        if (tab == 0) {
            drawGameTab(graphics);
        } else if (tab == 1) {
            drawWorldTab(graphics);
        } else {
            drawMoreTab(graphics);
        }

        createButton.render(graphics, mouseX, mouseY);
        cancelButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    private void drawGameTab(GuiGraphics graphics) {
        graphics.textShadow(Lang.t("create.name"), width / 2 - 150, 56, UiColors.WHITE);
        name.render(graphics, 0, 0);
        modeButton.setLabel(Lang.t("create.mode") + ": " + Lang.t("create.mode." + modeIndex));
        difficultyButton.setLabel(Lang.t("create.difficulty") + ": "
                + Lang.t("create.difficulty." + difficultyIndex));
        commandButton.setLabel(Lang.t("create.commands") + ": "
                + Lang.t(allowCommands ? "common.on" : "common.off"));
        modeButton.render(graphics, 0, 0);
        difficultyButton.render(graphics, 0, 0);
        commandButton.render(graphics, 0, 0);
    }

    private void drawWorldTab(GuiGraphics graphics) {
        int fieldLeft = width / 2 - 150;
        GuiButton type = new GuiButton(fieldLeft, 66, 150, Lang.t("create.worldType") + ": "
                + Lang.t("create.worldType.default"), null);
        type.setEnabled(false);
        GuiButton custom = new GuiButton(fieldLeft + 152, 66, 148, Lang.t("create.custom"), null);
        custom.setEnabled(false);
        type.render(graphics, 0, 0);
        custom.render(graphics, 0, 0);
        graphics.textShadow(Lang.t("create.seed"), fieldLeft, 94, UiColors.WHITE);
        seed.render(graphics, 0, 0);
        graphics.textShadow(Lang.t("create.structures"), fieldLeft, 180, UiColors.WHITE);
        graphics.textShadow(Lang.t("create.bonus"), fieldLeft, 206, UiColors.WHITE);
        structuresButton.setLabel(Lang.t(structures ? "common.on" : "common.off"));
        bonusButton.setLabel(Lang.t(bonusChest ? "common.on" : "common.off"));
        structuresButton.render(graphics, 0, 0);
        bonusButton.render(graphics, 0, 0);
    }

    private void drawMoreTab(GuiGraphics graphics) {
        int fieldLeft = width / 2 - 150;
        GuiButton rules = new GuiButton(fieldLeft, 66, 300, Lang.t("create.rules"), null);
        rules.setEnabled(false);
        GuiButton experimental = new GuiButton(fieldLeft, 94, 300,
                Lang.t("create.experimental"), null);
        experimental.setEnabled(false);
        GuiButton datapacks = new GuiButton(fieldLeft, 122, 300,
                Lang.t("create.datapacks"), null);
        datapacks.setEnabled(false);
        rules.render(graphics, 0, 0);
        experimental.render(graphics, 0, 0);
        datapacks.render(graphics, 0, 0);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        int panel = Math.max(300, width * 3 / 5);
        int left = (width - panel) / 2;
        int tabWidth = panel / 3;
        if (mouseY >= 4 && mouseY < 29) {
            int index = (mouseX - left) / tabWidth;
            if (mouseX >= left && index >= 0 && index < 3) {
                tab = index;
                return true;
            }
        }
        if (createButton.click(mouseX, mouseY) || cancelButton.click(mouseX, mouseY)) {
            return true;
        }
        return switch (tab) {
            case 0 -> name.mouseClicked(mouseX, mouseY) || modeButton.click(mouseX, mouseY)
                    || difficultyButton.click(mouseX, mouseY)
                    || commandButton.click(mouseX, mouseY);
            case 1 -> seed.mouseClicked(mouseX, mouseY) || structuresButton.click(mouseX, mouseY)
                    || bonusButton.click(mouseX, mouseY);
            default -> false;
        };
    }

    @Override
    public boolean keyPressed(int key) {
        return tab == 0 ? name.keyPressed(key) : tab == 1 && seed.keyPressed(key);
    }

    @Override
    public boolean keyChar(char value) {
        if (tab == 0) {
            name.charTyped(value);
            return name.focused();
        }
        if (tab == 1) {
            seed.charTyped(value);
            return seed.focused();
        }
        return false;
    }
}
