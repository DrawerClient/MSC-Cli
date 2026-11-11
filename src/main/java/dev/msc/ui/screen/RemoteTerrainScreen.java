package dev.msc.ui.screen;

import org.lwjgl.opengl.GL11;

import dev.msc.bridge.RemoteConnection;
import dev.msc.engine.WorldRenderer;
import dev.msc.engine.WorldSnapshot;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;

/** 远程房主高度图预览；先只渲染最高层，完整区块解析后续替换。 */
public final class RemoteTerrainScreen extends Screen {
    private final RemoteConnection connection;
    private final WorldRenderer renderer = new WorldRenderer();
    private GuiButton backButton;
    private WorldSnapshot snapshot;
    private long version = -1;

    public RemoteTerrainScreen(RemoteConnection connection) {
        this.connection = connection;
    }

    @Override
    protected void init() {
        window.setCursorCaptured(false);
        backButton = new GuiButton(width - 8 - 80, height - 26, 80,
                Lang.t("common.back"), () -> window.pop());
        connection.requestWorld();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        graphics.fill(0, 0, width, height, 0xFF8CB8E8);
        if (connection.terrain().version() != version) {
            version = connection.terrain().version();
            snapshot = connection.terrain().snapshot();
            renderer.update(snapshot);
        }
        if (snapshot != null) {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
            float fov = (float) dev.msc.config.GlobalSettings.shared().fov();
            graphics.begin3d(Math.max(1f, fov), 0.05f, 512f);
            GL11.glRotatef(connection.claimedPitch(), 1, 0, 0);
            GL11.glRotatef(180f + connection.claimedYaw(), 0, 1, 0);
            GL11.glTranslatef((float) -connection.claimedX(),
                    (float) -(connection.claimedY() + 1.62),
                    (float) -connection.claimedZ());
            renderer.render();
            graphics.end3d();
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glEnable(GL11.GL_BLEND);
        }
        graphics.fill(0, 0, width, 22, 0x88000000);
        graphics.textCentered(Lang.t("remote.terrain.title"), width / 2, 7, 8,
                UiColors.WHITE, true);
        String state = snapshot == null ? Lang.t("remote.terrain.loading")
                : Lang.t("remote.terrain.loaded");
        graphics.text(state, 8, height - 20, UiColors.HINT);
        backButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        return backButton.click(mouseX, mouseY);
    }

    @Override
    public boolean keyPressed(int key) {
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            window.pop();
            return true;
        }
        return false;
    }

    @Override
    public boolean onEscape() {
        window.pop();
        return true;
    }
}
