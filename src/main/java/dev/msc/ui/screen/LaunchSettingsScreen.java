package dev.msc.ui.screen;

import java.nio.file.Files;
import java.nio.file.Path;

import javax.swing.JFileChooser;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiSlider;
import dev.msc.ui.GuiTextField;

/** 原版客户端启动设置：Java、内存、性能选项与窗口模式。 */
public final class LaunchSettingsScreen extends SettingsPageScreen {
    private final GlobalSettings settings = GlobalSettings.shared();
    private GuiTextField javaField;
    private GuiButton performanceButton;
    private GuiButton windowButton;

    @Override
    protected void build() {
        javaField = new GuiTextField(0, 0, 100, settings.launchJava());
        javaField.setTooltip(Lang.t("launch.tip.java"));
        rows.wide(javaField);
        addButton(Lang.t("launch.browseJava"), this::browseJava);
        addFullSlider(Lang.t("launch.memory"), 512, 16384, 256,
                settings.launchMemoryMb(), value -> (int) Math.round(value) + " MB",
                value -> settings.setLaunchMemoryMb((int) Math.round(value)))
                .setTooltip(Lang.t("launch.tip.memory"));
        performanceButton = option("-", () -> {
            settings.setLaunchPerformance((settings.launchPerformance() + 1) % 3);
            sync();
        }).setTooltip(Lang.t("launch.tip.performance"));
        windowButton = option("-", () -> {
            settings.setLaunchWindow((settings.launchWindow() + 1) % 2);
            sync();
        }).setTooltip(Lang.t("launch.tip.window"));
        addPair(performanceButton, windowButton);
    }

    private void browseJava() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            Path chosen = chooser.getSelectedFile().toPath();
            javaField.setValue(chosen.toString());
            settings.setLaunchJava(chosen.toString());
        }
    }

    @Override
    protected void sync() {
        if (javaField != null && !javaField.value().equals(settings.launchJava())) {
            settings.setLaunchJava(javaField.value().trim());
        }
        performanceButton.setLabel(Lang.t("launch.performance",
                Lang.t("launch.performance." + settings.launchPerformance())));
        windowButton.setLabel(Lang.t("launch.window",
                Lang.t("launch.window." + settings.launchWindow())));
    }

    @Override
    protected String title() {
        return Lang.t("launch.title");
    }
}
