package dev.msc.ui.screen;

import dev.msc.config.GlobalSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;

/**
 * 视频设置（全局）：主界面用不用 panorama 天空盒、界面按几倍像素画。
 *
 * GUI 缩放改完是立刻生效的 —— Window 每帧都重新读这个值，不需要重开程序。
 * 全景背景要等回到主界面才换（主界面在 onResume 里发现这个值变了才重建美术，免得每帧重探盘）。
 * 转速不在这一页：那是「可访问性」里的滑条。
 */
public final class VideoSettingsScreen extends SettingsPageScreen {
    private GuiButton panoramaButton;
    private GuiButton scaleButton;
    private GuiButton fullscreenButton;

    @Override
    protected void build() {
        panoramaButton = option("-", () -> {
            GlobalSettings shared = GlobalSettings.shared();
            shared.setPanorama(!shared.panorama());
        }).setTooltip(Lang.t("video.tip.panorama"));
        scaleButton = option("-", this::cycleScale).setTooltip(Lang.t("video.tip.scale"));
        addPair(panoramaButton, scaleButton);

        addFullSlider(Lang.t("video.uiBrightness"), 0, 100, 1,
                GlobalSettings.shared().uiBrightness() * 100,
                value -> String.format(java.util.Locale.ROOT, "%.0f%%", value),
                value -> GlobalSettings.shared().setUiBrightness(value / 100.0));
        fullscreenButton = option("-", this::toggleFullscreen);
        addHalf(fullscreenButton);
        notice(Lang.t("notice.video.scale"));
    }

    private void toggleFullscreen() {
        GlobalSettings shared = GlobalSettings.shared();
        shared.setFullscreen(!shared.fullscreen());
        window.setFullscreen(shared.fullscreen());
        sync();
    }

    private void cycleScale() {
        GlobalSettings shared = GlobalSettings.shared();
        String[] options = GlobalSettings.GUI_SCALES;
        String current = shared.guiScale();
        for (int index = 0; index < options.length; index++) {
            if (options[index].equals(current)) {
                shared.setGuiScale(options[(index + 1) % options.length]);
                return;
            }
        }
        // 设置文件里被手改成一个不认识的值：直接回到第一档，别卡在这个值上
        shared.setGuiScale(options[0]);
    }

    @Override
    protected String title() {
        return Lang.t("video.title");
    }

    @Override
    protected void sync() {
        GlobalSettings shared = GlobalSettings.shared();
        panoramaButton.setLabel(Lang.t("video.panorama",
                Lang.t(shared.panorama() ? "common.on" : "common.off")));
        scaleButton.setLabel(Lang.t("video.scale", scaleLabel(shared.guiScale())));
        fullscreenButton.setLabel(Lang.t("video.fullscreen") + ": "
                + Lang.t(shared.fullscreen() ? "common.on" : "common.off"));
    }

    private static String scaleLabel(String value) {
        return "auto".equals(value) ? Lang.t("video.scale.auto") : value;
    }
}
