package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;

/** 客户端视频设置：遮挡、FOV、粒子、实体距离、亮度、全屏。 */
public final class ClientVideoSettingsScreen extends SettingsPageScreen {
    private final GlobalSettings settings = GlobalSettings.shared();
    private GuiButton occlusionButton;
    private GuiButton particleButton;
    private GuiButton fullscreenButton;

    @Override
    protected void build() {
        occlusionButton = option("-", this::cycleOcclusion);
        particleButton = option("-", this::cycleParticles);
        addPair(occlusionButton, particleButton);

        addFullSlider(Lang.t("video.fov"), 0, 200, 1, settings.fov(),
                value -> String.format(java.util.Locale.ROOT, "%.0f", value),
                settings::setFov);
        addFullSlider(Lang.t("video.entityDistance"), 50, 500, 10,
                settings.entityDistancePercent(),
                value -> String.format(java.util.Locale.ROOT, "%.0f%%", value),
                value -> settings.setEntityDistancePercent((int) Math.round(value)));
        addFullSlider(Lang.t("video.brightness"), 0, 100, 1, settings.brightness() * 100,
                value -> String.format(java.util.Locale.ROOT, "%.0f%%", value),
                value -> settings.setBrightness(value / 100.0));
        fullscreenButton = option("-", this::toggleFullscreen);
        addHalf(fullscreenButton);
        addHalf(option(Lang.t("video.mscRender"), () -> window.push(new RenderSettingsScreen()))
                .setTooltip(Lang.t("video.tip.mscRender")));
    }

    private void cycleOcclusion() {
        settings.setOcclusionMode((settings.occlusionMode() + 1) % 3);
        sync();
    }

    private void cycleParticles() {
        settings.setParticleMode((settings.particleMode() + 1) % 3);
        sync();
    }

    private void toggleFullscreen() {
        settings.setFullscreen(!settings.fullscreen());
        window.setFullscreen(settings.fullscreen());
        sync();
    }

    @Override
    protected void sync() {
        occlusionButton.setLabel(Lang.t("video.occlusion") + ": "
                + Lang.t("video.occlusion." + settings.occlusionMode()));
        particleButton.setLabel(Lang.t("video.particles") + ": "
                + Lang.t("video.particles." + settings.particleMode()));
        fullscreenButton.setLabel(Lang.t("video.fullscreen") + ": "
                + Lang.t(settings.fullscreen() ? "common.on" : "common.off"));
    }

    @Override
    protected String title() {
        return Lang.t("clientvideo.title");
    }
}
