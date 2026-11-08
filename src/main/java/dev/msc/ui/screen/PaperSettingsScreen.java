package dev.msc.ui.screen;

import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.HeadlessException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.server.ServerLayout;
import dev.msc.server.ServerProfile;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.RowLabel;
import dev.msc.ui.UiColors;

/**
 * 服务端设置：某**一台**焦点服务端的 server.properties 配置项，改的是它的配置文件，
 * 和「设置」里那套全局偏好分开 —— 全局的管整个程序，这里的只管这个条目。
 *
 * 每一项都是 server.properties 里真实的一行：键名照文件原文，取值照服务端认的 wire value，
 * 界面只翻名字、不改写法。开服时由 ServerPropertiesTuner 逐行写下去，
 * 左下角报的条数就是这一面挂上去的条数。
 *
 * 输入框留空等于这一行不写，服务端用自己的默认值：界面宁可空着，也不摆一个看着像真值的假数字。
 * 值改动落在条目对象上，要回上一面点「保存」才进磁盘。
 */
public final class PaperSettingsScreen extends SettingsPageScreen {
    /** 按钮上括号里那一段是 wire value，文件里真写的就是它，不随语言翻。 */
    private static final String[] GAME_MODES = {"survival", "creative", "adventure", "spectator"};
    private static final String[] DIFFICULTIES = {"peaceful", "easy", "normal", "hard"};
    private static final String[] OP_LEVELS = {"1", "2", "3", "4"};
    /** 世界存储那一行在 server.properties 里的键名。 */
    private static final String LEVEL_NAME = "level-name";

    /** 一枚开关按钮和它对应的键。 */
    private record Toggle(String key, String label, GuiButton button) {
    }

    /** 一枚取值按钮：在 values 里循环，显示名查 nameKey + "." + wire，没设过的时候用 fallback。 */
    private record Cycle(String key, String label, String nameKey, String[] values, String fallback,
                         GuiButton button) {
    }

    /** 一枚输入框和它对应的键。 */
    private record Field(String key, GuiTextField field) {
    }

    private final ServerProfile profile;
    private final List<Toggle> toggles = new ArrayList<>();
    private final List<Cycle> cycles = new ArrayList<>();
    private final List<Field> fields = new ArrayList<>();
    private GuiButton storageButton;
    private GuiButton storageClearButton;
    private GuiButton focusIdentityButton;

    public PaperSettingsScreen(ServerProfile profile) {
        this.profile = profile;
    }

    @Override
    protected void build() {
        toggles.clear();
        cycles.clear();
        fields.clear();

        addPair(cycle("gamemode", Lang.t("paper.gamemode"), "gamemode.name", GAME_MODES, "creative"),
                toggle("force-gamemode", Lang.t("paper.forcegamemode")));
        addPair(cycle("difficulty", Lang.t("paper.difficulty"), "difficulty.name", DIFFICULTIES, "normal"),
                toggle("hardcore", Lang.t("paper.hardcore")));
        addPair(label(Lang.t("paper.seed")),
                field("level-seed", "", false).setTooltip(Lang.t("paper.tip.seed")));
        addPair(label(Lang.t("paper.maxplayers")),
                field("max-players", "20", true).setTooltip(Lang.t("paper.tip.maxplayers")));
        addPair(label(Lang.t("paper.viewdistance")),
                field("view-distance", "10", true).setTooltip(Lang.t("paper.tip.viewdistance")));
        addPair(label(Lang.t("paper.simulationdistance")),
                field("simulation-distance", "10", true).setTooltip(Lang.t("paper.tip.simulationdistance")));
        addPair(label(Lang.t("paper.spawnprotection")),
                field("spawn-protection", "16", true).setTooltip(Lang.t("paper.tip.spawnprotection")));
        addPair(label(Lang.t("paper.maxworldsize")),
                field("max-world-size", "29734848", true).setTooltip(Lang.t("paper.tip.maxworldsize")));
        addPair(label(Lang.t("paper.compression")),
                field("network-compression-threshold", "256", true)
                        .setTooltip(Lang.t("paper.tip.compression")));
        addPair(label(Lang.t("paper.broadcastrange")),
                field("entity-broadcast-range-percentage", "100", true)
                        .setTooltip(Lang.t("paper.tip.broadcastrange")));
        addPair(label(Lang.t("paper.resourcepack")),
                field("resource-pack", "", false).setTooltip(Lang.t("paper.tip.resourcepack")));
        storageButton = option(Lang.t("paper.storage"), this::chooseStorage)
                .setTooltip(Lang.t("paper.tip.storage", profile.option(LEVEL_NAME, "world")));
        storageClearButton = option(Lang.t("paper.storage.clear"),
                () -> window.push(ConfirmScreen.danger(() -> profile.setOption(LEVEL_NAME, ""))))
                .setDangerTooltip(Lang.t("paper.tip.storage.clear"));
        addPair(storageButton, storageClearButton);
        addPair(toggle("pvp", Lang.t("paper.pvp")), toggle("allow-nether", Lang.t("paper.allownether")));
        addPair(toggle("generate-structures", Lang.t("paper.generatestructures")),
                toggle("enable-command-block", Lang.t("paper.commandblock")));
        addPair(toggle("spawn-monsters", Lang.t("paper.spawnmonsters")),
                toggle("spawn-animals", Lang.t("paper.spawnanimals")));
        addPair(toggle("spawn-npcs", Lang.t("paper.spawnnpcs")),
                toggle("hide-online-players", Lang.t("paper.hideonline")));
        addPair(toggle("white-list", Lang.t("paper.whitelist")),
                toggle("enforce-whitelist", Lang.t("paper.enforcelist")));
        addPair(toggle("use-native-transport", Lang.t("paper.nativetransport")),
                toggle("sync-chunk-writes", Lang.t("paper.syncchunkwrites")));
        addPair(toggle("prevent-proxy-connections", Lang.t("paper.preventproxy")),
                toggle("broadcast-console-to-ops", Lang.t("paper.broadcastconsole")));
        addHalf(cycle("op-permission-level", Lang.t("paper.oplevel"), "oplevel.name", OP_LEVELS, "4"));
        focusIdentityButton = option("-", () -> {
            GlobalSettings.shared().setFocusIdentity(
                    (GlobalSettings.shared().focusIdentity() + 1) % 4);
            sync();
        }).setTooltip(Lang.t("paper.tip.focusIdentity"));
        addHalf(focusIdentityButton);
        notice(Lang.t("notice.paper.options", profile.options().size()));
    }

    @Override
    protected void sync() {
        for (Toggle toggle : toggles) {
            boolean on = "true".equals(profile.option(toggle.key(), "false"));
            toggle.button().setLabel(Lang.t("paper.bool", toggle.label(),
                    Lang.t(on ? "common.on" : "common.off")));
        }
        for (Cycle cycle : cycles) {
            String wire = profile.option(cycle.key(), cycle.fallback());
            cycle.button().setLabel(Lang.t("paper.choice", cycle.label(),
                    Lang.t(cycle.nameKey() + "." + wire), wire));
        }
        // 输入框每帧同步回条目：中途切界面、点完成都不该把刚敲进去的几个字丢掉
        for (Field field : fields) {
            profile.setOption(field.key(), field.field().value().trim());
        }
        String level = profile.option(LEVEL_NAME, "world");
        storageButton.setLabel(Lang.t("paper.storage.value", nameOf(level)));
        storageButton.setTooltip(Lang.t("paper.tip.storage", level));
        storageClearButton.setEnabled(profile.options().containsKey(LEVEL_NAME));
        focusIdentityButton.setLabel(Lang.t("paper.focusIdentity",
                Lang.t("paper.focusIdentity." + GlobalSettings.shared().focusIdentity())));
    }

    /** 项名那一格：输入框自己不写字，靠左边的名字说明这一栏填什么。 */
    private RowLabel label(String text) {
        return new RowLabel(text, UiColors.TEXT);
    }

    /** 开关键：server.properties 里写的就是 true / false 两个字。 */
    private GuiButton toggle(String key, String label) {
        GuiButton button = option("-", () -> profile.setOption(key,
                "true".equals(profile.option(key, "false")) ? "false" : "true"))
                .setTooltip(Lang.t("paper.tip." + key));
        toggles.add(new Toggle(key, label, button));
        return button;
    }

    /** 循环键：点一次换下一个取值，按钮上同时摆显示名和 wire value。 */
    private GuiButton cycle(String key, String label, String nameKey, String[] values, String fallback) {
        GuiButton button = option("-", () -> {
            String current = profile.option(key, fallback);
            int index = 0;
            for (int candidate = 0; candidate < values.length; candidate++) {
                if (values[candidate].equals(current)) {
                    index = candidate;
                }
            }
            profile.setOption(key, values[(index + 1) % values.length]);
        }).setTooltip(Lang.t("paper.tip." + key));
        cycles.add(new Cycle(key, label, nameKey, values, fallback, button));
        return button;
    }

    /** 输入框：digits 为真时只收数字，免得把 view-distance 填成一句话。 */
    private GuiTextField field(String key, String fallback, boolean digits) {
        GuiTextField box = new GuiTextField(0, 0, 160, profile.option(key, fallback));
        if (digits) {
            box.onlyDigits();
        }
        fields.add(new Field(key, box));
        return box;
    }

    /**
     * 自定义世界存储：调起系统自己的文件夹选择框（java.awt 那一层，Windows 上就是原生那一个），
     * 起始位置落在本程序的服务端运行目录 —— 世界就在那底下。
     *
     * 选完把绝对路径原样写进 level-name：服务端按工作目录解这一行，绝对路径同样认。
     * 取消、或这台机器没有图形会话时只在左下角说一句，不动条目。
     */
    private void chooseStorage() {
        try {
            FileDialog dialog = new FileDialog((Frame) null, Lang.t("paper.storage.dialog"), FileDialog.LOAD);
            dialog.setDirectory(startDir().toString());
            // JDK 认这一串为「选文件夹」：Windows 与 GTK 都由它走原生的目录选择
            dialog.setFile("*/");
            dialog.setVisible(true);
            String directory = dialog.getDirectory();
            String picked = dialog.getFile();
            if (directory == null) {
                notice(Lang.t("notice.paper.storage.cancel"));
                return;
            }
            Path path = Path.of(directory, picked == null ? "" : picked).toAbsolutePath().normalize();
            profile.setOption(LEVEL_NAME, path.toString());
            notice(Lang.t("notice.paper.storage", path));
        } catch (HeadlessException unavailable) {
            notice(Lang.t("notice.paper.storage.fail", String.valueOf(unavailable)));
        }
    }

    /** 起始目录：优先服务端运行目录（世界在那儿底下），拿不到就落回当前工作目录。 */
    private static Path startDir() {
        Path server = ServerLayout.discover().serverDir();
        return Files.isDirectory(server) ? server : Path.of(System.getProperty("user.dir"));
    }

    /** 按钮上只报最后一段目录名：整条绝对路径太宽，界面上会把字截成一截看不懂的尾巴。 */
    private static String nameOf(String level) {
        Path path = Path.of(level);
        Path name = path.getFileName();
        return name == null ? level : name.toString();
    }

    @Override
    public boolean keyChar(char value) {
        for (Field field : fields) {
            field.field().charTyped(value);
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key) {
        for (Field field : fields) {
            if (field.field().keyPressed(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected String title() {
        return Lang.t("paper.title");
    }
}
