package dev.msc.ui.screen;

import java.awt.FileDialog;
import java.awt.Frame;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;

import javax.imageio.ImageIO;

import org.lwjgl.BufferUtils;

import dev.msc.config.ItemMountSettings;
import dev.msc.i18n.Lang;
import dev.msc.ui.GuiButton;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiSlider;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.PaperDollRenderer;
import dev.msc.ui.Screen;
import dev.msc.ui.Sprite;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;
import dev.msc.engine.render.ItemRenderer;

/** 物品模型挂载编辑器：预览、挂点切换、旋转/位移滑条与输入框。 */
public final class ItemMountScreen extends Screen {
    private static final ItemMountSettings.Mount[] MOUNTS = {
            ItemMountSettings.Mount.HEAD, ItemMountSettings.Mount.BODY,
            ItemMountSettings.Mount.LEFT_HAND, ItemMountSettings.Mount.RIGHT_HAND,
            ItemMountSettings.Mount.LEG, ItemMountSettings.Mount.FOOT};
    private static final String[] LABELS = {"render.mount.head", "render.mount.body",
            "render.mount.leftHand", "render.mount.rightHand", "render.mount.leg",
            "render.mount.foot"};
    private static final String[] AXES = {"render.xRot", "render.yRot", "render.zRot",
            "render.xPos", "render.yPos", "render.zPos"};

    private final ItemMountSettings settings = ItemMountSettings.shared();
    private final Deque<ItemMountSettings.Pose> undo = new ArrayDeque<>();
    private final GuiSlider[] sliders = new GuiSlider[6];
    private final GuiTextField[] fields = new GuiTextField[6];
    private final GuiButton[] mountButtons = new GuiButton[MOUNTS.length];

    private ItemMountSettings.Mount mount = ItemMountSettings.Mount.RIGHT_HAND;
    private ItemMountSettings.Pose pose;
    private float[] values = new float[6];
    private Sprite skin;
    private Sprite item;
    private String itemPath;
    private GuiButton chooseButton;
    private GuiButton undoButton;
    private GuiButton submitButton;
    private GuiButton exitButton;
    private boolean restoring;
    private int previewLeft;
    private int previewTop;
    private int previewWidth = 112;
    private int previewHeight = 126;
    private float previewYaw = 25f;
    private boolean draggingPreview;
    private int lastMouseX;

    @Override
    protected void init() {
        itemPath = settings.itemPath();
        if (itemPath == null || itemPath.isBlank()) {
            itemPath = "textures/item/iron_sword.png";
        }
        mount = ItemMountSettings.Mount.RIGHT_HAND;
        applyPose(settings.pose(mount));
        skin = UiTextures.texture("textures/entity/steve.png").orElse(null);
        loadItem();

        int rightX = width - 94;
        for (int i = 0; i < MOUNTS.length; i++) {
            final ItemMountSettings.Mount target = MOUNTS[i];
            mountButtons[i] = new GuiButton(rightX, 26 + i * 17, 88, 15,
                    Lang.t(LABELS[i]), () -> switchMount(target));
        }
        chooseButton = new GuiButton(width - 94, 6, 88, 15, Lang.t("render.chooseItem"),
                this::chooseItem);

        int top = 152;
        for (int i = 0; i < 6; i++) {
            final int index = i;
            boolean rotation = i < 3;
            double min = rotation ? -180 : -8;
            double max = rotation ? 180 : 8;
            double step = rotation ? 1 : 0.01;
            int column = i / 3;
            int row = i % 3;
            int left = 6 + column * (width / 2 - 2);
            int y = top + row * 21;
            sliders[i] = new GuiSlider("", min, max, step, values[i],
                    value -> rotation ? String.format(java.util.Locale.ROOT, "%.0f", value)
                            : String.format(java.util.Locale.ROOT, "%.2f", value),
                    value -> onSlider(index, value));
            sliders[i].setBounds(left + 47, y, 96);
            fields[i] = new GuiTextField(left + 149, y, 47,
                    format(values[i], rotation));
            fields[i].onSubmit(() -> readField(index));
        }
        int bottom = height - 24;
        undoButton = new GuiButton(6, bottom, 78, Lang.t("render.undo"), this::undo);
        submitButton = new GuiButton(88, bottom, 78, Lang.t("render.submit"), this::submit);
        exitButton = new GuiButton(width - 90, bottom, 84, Lang.t("render.exit"),
                () -> window.pop());
    }

    private void switchMount(ItemMountSettings.Mount target) {
        mount = target;
        applyPose(settings.pose(target));
    }

    private void applyPose(ItemMountSettings.Pose next) {
        restoring = true;
        pose = next;
        float[] wanted = {next.rx(), next.ry(), next.rz(), next.tx(), next.ty(), next.tz()};
        for (int i = 0; i < 6; i++) {
            values[i] = wanted[i];
            if (sliders[i] != null) {
                sliders[i].setValue(wanted[i]);
                fields[i].setValue(format(wanted[i], i < 3));
            }
        }
        restoring = false;
    }

    private void onSlider(int index, double value) {
        if (restoring) {
            return;
        }
        pushUndo();
        values[index] = (float) value;
        fields[index].setValue(format(values[index], index < 3));
        rebuildPose();
    }

    private void readField(int index) {
        try {
            float value = Float.parseFloat(fields[index].value().trim());
            pushUndo();
            values[index] = value;
            sliders[index].setValue(value);
            rebuildPose();
        } catch (NumberFormatException ignored) {
            fields[index].setValue(format(values[index], index < 3));
        }
    }

    private void rebuildPose() {
        pose = new ItemMountSettings.Pose(values[0], values[1], values[2],
                values[3], values[4], values[5], settings.pose(mount).scale());
    }

    private void pushUndo() {
        undo.push(pose);
        while (undo.size() > 40) {
            undo.removeLast();
        }
    }

    private void undo() {
        if (undo.isEmpty()) {
            return;
        }
        applyPose(undo.pop());
    }

    private void submit() {
        settings.setPose(mount, pose);
        settings.setItemPath(itemPath);
        notice(Lang.t("render.saved"));
    }

    private void chooseItem() {
        FileDialog dialog = new FileDialog((Frame) null, Lang.t("render.chooseItem"),
                FileDialog.LOAD);
        dialog.setFile("*.png");
        dialog.setVisible(true);
        String file = dialog.getFile();
        String dir = dialog.getDirectory();
        if (file == null || dir == null) {
            return;
        }
        itemPath = new File(dir, file).getAbsolutePath();
        loadItem();
    }

    private void loadItem() {
        try {
            if (itemPath.startsWith("textures/")) {
                item = UiTextures.texture(itemPath).orElse(null);
            } else {
                item = sprite(Files.readAllBytes(Path.of(itemPath)));
            }
        } catch (Exception failure) {
            noticeWarn(Lang.t("render.itemFailed", failure.getMessage()));
        }
    }

    private static Sprite sprite(byte[] png) throws Exception {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        if (image == null) {
            throw new IllegalStateException("not PNG");
        }
        ByteBuffer pixels = BufferUtils.createByteBuffer(image.getWidth() * image.getHeight() * 4);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                pixels.put((byte) (argb >> 16));
                pixels.put((byte) (argb >> 8));
                pixels.put((byte) argb);
                pixels.put((byte) (argb >> 24));
            }
        }
        pixels.flip();
        return Sprite.rgba(pixels, image.getWidth(), image.getHeight());
    }

    private static String format(float value, boolean rotation) {
        return rotation ? String.format(java.util.Locale.ROOT, "%.0f", value)
                : String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderDirtBackground(graphics);
        graphics.textCentered(Lang.t("render.itemMount.title"), width / 2, 4, 8,
                UiColors.WHITE, true);
        previewLeft = width / 2 - previewWidth / 2 + 22;
        previewTop = 10;
        graphics.fill(previewLeft, previewTop, previewWidth, previewHeight, 0x60000000);
        graphics.outline(previewLeft, previewTop, previewWidth, previewHeight, UiColors.EDGE);

        boolean hand = mount == ItemMountSettings.Mount.LEFT_HAND
                || mount == ItemMountSettings.Mount.RIGHT_HAND;
        float rightSwing = mount == ItemMountSettings.Mount.RIGHT_HAND ? -90f : 0f;
        float leftSwing = mount == ItemMountSettings.Mount.LEFT_HAND ? -90f : 0f;
        ItemRenderer.setPreview(mount, pose);
        if (skin != null) {
            PaperDollRenderer.render(previewLeft + 4, previewTop - 48, previewWidth - 8, previewHeight - 8,
                    skin, null, false, previewYaw, 0f, 0f, 0f, 0f,
                    rightSwing, leftSwing, 0f, 0f, 0f, 0f, false, 0f, false, 1, 1f,
                    hand ? item : null, hand ? 1f : 0f, 0f, 0f, 0f, 0f, width, height);
        }
        ItemRenderer.clearPreview();
        graphics.text(previewYawLabel(), previewLeft + 4, previewTop + previewHeight - 10,
                UiColors.HINT);

        for (GuiButton button : mountButtons) {
            button.render(graphics, mouseX, mouseY);
        }
        chooseButton.render(graphics, mouseX, mouseY);
        for (int i = 0; i < 6; i++) {
            graphics.text(Lang.t(AXES[i]) + ":", 6 + (i / 3) * (width / 2 - 2), 158 + (i % 3) * 21, UiColors.WHITE);
            sliders[i].render(graphics, mouseX, mouseY);
            fields[i].render(graphics, mouseX, mouseY);
        }
        undoButton.render(graphics, mouseX, mouseY);
        submitButton.render(graphics, mouseX, mouseY);
        exitButton.render(graphics, mouseX, mouseY);
        renderNotices(graphics, seconds);
    }

    private String previewYawLabel() {
        return Lang.t("render.previewHint") + "  " + Math.round(previewYaw) + "°";
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        for (int i = 0; i < MOUNTS.length; i++) {
            if (mountButtons[i].click(mouseX, mouseY)) {
                return true;
            }
        }
        if (chooseButton.click(mouseX, mouseY)) {
            return true;
        }
        for (int i = 0; i < 6; i++) {
            if (sliders[i].click(mouseX, mouseY)) {
                return true;
            }
            if (fields[i].click(mouseX, mouseY)) {
                return true;
            }
        }
        if (undoButton.click(mouseX, mouseY) || submitButton.click(mouseX, mouseY)
                || exitButton.click(mouseX, mouseY)) {
            return true;
        }
        if (mouseX >= previewLeft && mouseX < previewLeft + previewWidth
                && mouseY >= previewTop && mouseY < previewTop + previewHeight) {
            draggingPreview = true;
            lastMouseX = mouseX;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        for (GuiSlider slider : sliders) {
            slider.drag(mouseX, mouseY, button);
        }
        for (GuiTextField field : fields) {
            field.drag(mouseX, mouseY, button);
        }
        if (draggingPreview) {
            previewYaw += (mouseX - lastMouseX) * 0.8f;
            lastMouseX = mouseX;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        for (GuiSlider slider : sliders) {
            slider.release(button);
        }
        for (GuiTextField field : fields) {
            field.release(button);
        }
        draggingPreview = false;
        return false;
    }

    @Override
    public boolean keyPressed(int key) {
        for (GuiTextField field : fields) {
            if (field.focused() && field.keyPressed(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyChar(char value) {
        for (GuiTextField field : fields) {
            if (field.focused()) {
                field.charTyped(value);
                return true;
            }
        }
        return false;
    }
}
