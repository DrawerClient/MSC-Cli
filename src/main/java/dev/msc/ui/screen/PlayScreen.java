package dev.msc.ui.screen;

import java.util.ArrayDeque;
import java.util.Deque;

import dev.msc.engine.BlockParticles;
import dev.msc.engine.NmsWorld;
import dev.msc.engine.WorldRenderer;
import dev.msc.engine.WorldSnapshot;
import dev.msc.ui.Backdrop;
import dev.msc.i18n.Lang;
import dev.msc.server.FocusGateway;
import dev.msc.server.ServerInstance;
import dev.msc.item.ClientInventory;
import dev.msc.item.ItemRegistry;
import dev.msc.item.ItemStack;
import dev.msc.ui.GuiGraphics;
import dev.msc.ui.GuiTextField;
import dev.msc.ui.Screen;
import dev.msc.ui.UiColors;
import dev.msc.ui.UiTextures;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

/**
 * 世界画面：第一版「看得见、飞得动」的闭环。
 *
 * 数据走 {@link NmsWorld}（焦点服务端同进程，直接读服务端区块，见那边的说明），
 * 画面是平面色方块 + 面明暗，不贴纹理；操控是飞行，不做碰撞 —— 碰撞与纹理各自是下一阶段。
 *
 * 每 50ms 把「客户端认为的位置与视角」排给焦点客户端发出去，服务端纠正后（停着不动时）
 * 把镜头拉回服务端记的那一份；两边读数都摆在 HUD 上，不拿客户端自己报的数冒充服务端的。
 */
public final class PlayScreen extends Screen {
    private static final float EYE_HEIGHT = 1.62f;
    /** 鼠标每一设备像素转多少度；比原版略慢一点，调试时不容易转过头。 */
    private static final double SENSITIVITY = 0.11;
    private static final double WALK_SPEED = 9.0;
    private static final double FAST_SPEED = 22.0;
    private static final int SNAPSHOT_RADIUS = 2;
    /** 站住不动不再定时重建世界；只有挪动超过这个距离或动作后才重拍。 */
    private static final double SNAPSHOT_MOVE = 0.75;
    private static final long SNAPSHOT_MIN_INTERVAL_MS = 1_000;
    private static final long PACKET_INTERVAL_MS = 50;

    private final ServerInstance instance;
    private final WorldRenderer renderer = new WorldRenderer();
    private final BlockParticles particles = new BlockParticles();
    private NmsWorld world;
    private double x;
    private double y = 80;
    private double z;
    private float yaw;
    private float pitch;
    private double vy;
    private boolean onGround;
    private boolean flying = true;
    private boolean flyKeyWasDown;
    private boolean sprinting;
    /** 服务端游戏模式：0/2 画生存状态条，1/3 不画。 */
    private int gameMode = -1;
    private int health = 20;
    private int food = 20;
    private int armor;
    private long lastStatus;
    private int hotbarSlot;
    private boolean chatOpen;
    private final GuiTextField chatField = new GuiTextField(0, 0, 100, "").transparentChrome();
    private boolean suppressChatChar;
    private long chatFeedbackUntil;
    private int chatFeedbackCursor;
    private boolean chatFeedbackFromServerLog;
    private final Deque<String> chatLog = new ArrayDeque<>();
    private long lastPacket;
    private long lastSnapshot;
    private long lastEntitySnapshot;
    private double snapshotX;
    private double snapshotY;
    private double snapshotZ;
    private int snapshotChunkX;
    private int snapshotChunkZ;
    private long lastTick = System.currentTimeMillis();
    private boolean cursorCaptured;
    /** 准星指向的方块（x,y,z）；null 表示六格内没有实心块。 */
    private int[] target;
    /** 准星命中的是方块哪一面：法线方向，放置时严格沿这一面往外延。 */
    private int[] targetFace = {0, 1, 0};
    private double fpsWindow;
    private int fpsFrames;
    private int fps;

    public PlayScreen(ServerInstance instance) {
        this.instance = instance;
    }

    @Override
    public String titleSuffix() {
        var target = instance.focusTarget();
        String name = target == null ? "" : target.playerName();
        return name.isBlank() ? " *Focus-" : " *Focus- " + name;
    }

    @Override
    protected void init() {
        if (world != null) {
            // 改 GUI 缩放/窗口大小也会走到 init：这时候镜头不能重置到出生点
            return;
        }
        world = new NmsWorld(instance.serverLoader(), instance.nmsServer(), instance::log);
        FocusGateway gateway = instance.focusGateway();
        double[] state = gateway.playerState();
        if (state != null) {
            x = state[0];
            y = state[1];
            z = state[2];
            yaw = (float) state[3];
            pitch = (float) state[4];
        } else {
            noticeWarn(Lang.t("play.nostate"));
        }
        if (!window.hidden()) {
            window.setCursorCaptured(true);
            cursorCaptured = true;
        }
        requestSnapshot();
        notice(Lang.t("notice.play.enter"));
    }

    private void requestSnapshot() {
        FocusGateway gateway = instance.focusGateway();
        if (!gateway.attached() || instance.nmsServer() == null) {
            return;
        }
        world.request(floorDiv((int) Math.floor(x), 16), floorDiv((int) Math.floor(z), 16),
                SNAPSHOT_RADIUS);
        lastSnapshot = System.currentTimeMillis();
        snapshotX = x;
        snapshotY = y;
        snapshotZ = z;
        snapshotChunkX = floorDiv((int) Math.floor(x), 16);
        snapshotChunkZ = floorDiv((int) Math.floor(z), 16);
    }

    private static int floorDiv(int value, int divisor) {
        return Math.floorDiv(value, divisor);
    }

    @Override
    public void tick() {
        long now = System.currentTimeMillis();
        double delta = Math.min(0.1, (now - lastTick) / 1000.0);
        lastTick = now;
        particles.update(delta);

        double sensitivity = SENSITIVITY * dev.msc.config.GlobalSettings.shared().mouseSensitivity();
        double[] mouse = window.takeMouseDelta();
        yaw += mouse[0] * sensitivity;
        double vertical = dev.msc.config.GlobalSettings.shared().invertMouse() ? -1 : 1;
        pitch = clamp((float) (pitch + vertical * mouse[1] * sensitivity));
        if (yaw > 180) {
            yaw -= 360;
        } else if (yaw < -180) {
            yaw += 360;
        }

        double forward = (window.keyDown(dev.msc.config.GlobalSettings.shared().key("forward")) ? 1 : 0)
                - (window.keyDown(dev.msc.config.GlobalSettings.shared().key("back")) ? 1 : 0);
        double strafe = (window.keyDown(dev.msc.config.GlobalSettings.shared().key("right")) ? 1 : 0)
                - (window.keyDown(dev.msc.config.GlobalSettings.shared().key("left")) ? 1 : 0);
        boolean jump = window.keyDown(
                dev.msc.config.GlobalSettings.shared().key("jump"));
        boolean moving = forward != 0 || strafe != 0 || jump;
        sprinting = !flying && (forward != 0 || strafe != 0)
                && window.keyDown(dev.msc.config.GlobalSettings.shared().key("sprint"));

        boolean flyKey = window.keyDown(
                dev.msc.config.GlobalSettings.shared().key("fly"));
        if (flyKey && !flyKeyWasDown) {
            flying = !flying;
            vy = 0;
        }
        flyKeyWasDown = flyKey;
        // 快照还没到时按飞行处理：脚下没有方块可站，重力只会把人拽进虚空
        boolean hasWorld = !world.latest().isEmpty();
        if (!hasWorld) {
            flying = true;
        }

        double radians = Math.toRadians(yaw);
        double forwardX = -Math.sin(radians);
        double forwardZ = Math.cos(radians);
        double rightX = -Math.cos(radians);
        double rightZ = -Math.sin(radians);
        if (flying) {
            double up = (jump ? 1 : 0) - (window.keyDown(
                    dev.msc.config.GlobalSettings.shared().key("sneak")) ? 1 : 0);
            if (forward != 0 || strafe != 0 || up != 0) {
                double speed = window.keyDown(dev.msc.config.GlobalSettings.shared().key("sprint"))
                        ? FAST_SPEED : WALK_SPEED;
                double length = Math.sqrt(forward * forward + strafe * strafe + up * up);
                x += (forwardX * forward + rightX * strafe) / length * speed * delta;
                z += (forwardZ * forward + rightZ * strafe) / length * speed * delta;
                y += up / length * speed * delta;
            }
        } else {
            double speed = window.keyDown(dev.msc.config.GlobalSettings.shared().key("sprint"))
                    ? 5.6 : 4.3;
            if (window.keyDown(dev.msc.config.GlobalSettings.shared().key("sneak"))) {
                speed *= 0.3;
            }
            double length = Math.sqrt(forward * forward + strafe * strafe);
            double dx = 0;
            double dz = 0;
            if (length > 0) {
                dx = (forwardX * forward + rightX * strafe) / length * speed * delta;
                dz = (forwardZ * forward + rightZ * strafe) / length * speed * delta;
            }
            vy -= 28.0 * delta;
            if (jump && onGround) {
                vy = 8.4;
                onGround = false;
            }
            move(dx, vy * delta, dz);
        }

        FocusGateway gateway = instance.focusGateway();
        gameMode = gateway.gameMode();
        if (now - lastStatus >= 1_000) {
            lastStatus = now;
            int[] status = gateway.playerStatus();
            if (status != null) {
                health = Math.max(0, Math.min(20, status[0]));
                food = Math.max(0, Math.min(20, status[1]));
                armor = Math.max(0, Math.min(20, status[2]));
            }
        }
        // 不做服务端位置回拉：焦点玩家的读数本来就是客户端报上去的，
        // 停下来时拿它当权威会把已经走到的地方一把拽回出生点。
        if (now - lastPacket >= PACKET_INTERVAL_MS && gateway.attached()) {
            lastPacket = now;
            gateway.moveTo(x, y, z, yaw, pitch);
        }
        int chunkX = floorDiv((int) Math.floor(x), 16);
        int chunkZ = floorDiv((int) Math.floor(z), 16);
        boolean crossedChunk = chunkX != snapshotChunkX || chunkZ != snapshotChunkZ;
        if (now - lastSnapshot >= 2_000
                && (world.latest().isEmpty() || crossedChunk)) {
            requestSnapshot();
        }
        if (now - lastEntitySnapshot >= 200) {
            lastEntitySnapshot = now;
            world.requestEntities(x, z);
        }
        instance.noteFocusPose(x, y, z, yaw, pitch);
        target = raycast(world.latest());
    }

    /** 准星射线：从眼睛沿视线每 0.05 格采样一次，最多六格；打到实心块就返回坐标。 */
    private int[] raycast(WorldSnapshot snapshot) {
        if (snapshot.isEmpty()) {
            return null;
        }
        double eyeY = y + eyeHeight();
        double yawRadians = Math.toRadians(yaw);
        double pitchRadians = Math.toRadians(pitch);
        double cosPitch = Math.cos(pitchRadians);
        double dx = -Math.sin(yawRadians) * cosPitch;
        double dy = -Math.sin(pitchRadians);
        double dz = Math.cos(yawRadians) * cosPitch;
        double reach = dev.msc.config.GlobalSettings.shared().reach();
        int previousX = (int) Math.floor(x);
        int previousY = (int) Math.floor(eyeY);
        int previousZ = (int) Math.floor(z);
        for (double distance = 0; distance <= reach; distance += 0.05) {
            int blockX = (int) Math.floor(x + dx * distance);
            int blockY = (int) Math.floor(eyeY + dy * distance);
            int blockZ = (int) Math.floor(z + dz * distance);
            if (snapshot.solidAt(blockX, blockY, blockZ)) {
                if (previousX != blockX) {
                    targetFace = new int[]{Integer.compare(previousX, blockX), 0, 0};
                } else if (previousY != blockY) {
                    targetFace = new int[]{0, Integer.compare(previousY, blockY), 0};
                } else if (previousZ != blockZ) {
                    targetFace = new int[]{0, 0, Integer.compare(previousZ, blockZ)};
                } else {
                    targetFace = dominantFace(dx, dy, dz);
                }
                return new int[]{blockX, blockY, blockZ};
            }
            previousX = blockX;
            previousY = blockY;
            previousZ = blockZ;
        }
        return null;
    }

    private static int[] dominantFace(double dx, double dy, double dz) {
        double ax = Math.abs(dx);
        double ay = Math.abs(dy);
        double az = Math.abs(dz);
        if (ax >= ay && ax >= az) {
            return new int[]{dx > 0 ? -1 : 1, 0, 0};
        }
        if (ay >= az) {
            return new int[]{0, dy > 0 ? -1 : 1, 0};
        }
        return new int[]{0, 0, dz > 0 ? -1 : 1};
    }

    /** 潜行时视点下移；碰撞盒仍是 1.8，和原版一致。 */
    private double eyeHeight() {
        boolean sneaking = window.keyDown(
                dev.msc.config.GlobalSettings.shared().key("sneak"));
        return sneaking ? 1.27 : EYE_HEIGHT;
    }

    /** 世界画面拿鼠标：左键破坏准星方块，右键在看着的那一面放一块石头。 */
    @Override
    public boolean mouseButton(int button, int action) {
        if (action != GLFW.GLFW_PRESS) {
            return true;
        }
        var settings = dev.msc.config.GlobalSettings.shared();
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE
                && settings.key("hotbarCycle") == 1000 + button) {
            selectHotbar((hotbarSlot + 1) % 9);
            return true;
        }
        target = raycast(world.latest());
        if (target == null) {
            return true;
        }
        var settings2 = dev.msc.config.GlobalSettings.shared();
        if (settings2.key("attack") == 1000 + button
                || settings2.key("break") == 1000 + button) {
            attackBlock();
        }
        if (settings2.key("use") == 1000 + button
                || settings2.key("place") == 1000 + button) {
            useBlock();
        }
        return true;
    }

    private void attackBlock() {
        if (target == null) {
            notice(Lang.t("play.no_target"));
            return;
        }
        FocusGateway gateway = instance.focusGateway();
        int blockId = world.latest().blockIdAt(target[0], target[1], target[2]);
        String result = gateway.breakBlock(target[0], target[1], target[2]);
        instance.noteFocusAction("破坏 " + target[0] + "," + target[1] + "," + target[2]);
        System.out.println("[交互] " + result);
        notice(result);
        if (result.startsWith("已破坏")) {
            world.applyLocalAir(target[0], target[1], target[2]);
            particles.spawn(target[0], target[1], target[2], blockId);
        }
    }

    private void useBlock() {
        if (target == null) {
            notice(Lang.t("play.no_target"));
            return;
        }
        int[] place = adjacent();
        if (world.latest().colorAt(place[0], place[1], place[2]) != WorldSnapshot.AIR) {
            notice(Lang.t("play.no_room"));
            return;
        }
        FocusGateway gateway = instance.focusGateway();
        String result = gateway.placeBlock(place[0], place[1], place[2]);
        instance.noteFocusAction("放置 " + place[0] + "," + place[1] + "," + place[2]);
        System.out.println("[交互] " + result);
        notice(result);
        world.requestChunk(floorDiv(place[0], 16), floorDiv(place[2], 16));
    }

    /** 沿着视线穿出目标方块的那一面，放相邻的一格。 */
    private int[] adjacent() {
        return new int[]{target[0] + targetFace[0], target[1] + targetFace[1],
                target[2] + targetFace[2]};
    }

    private double distanceSquared(double[] server) {
        double dx = server[0] - x;
        double dy = server[1] - y;
        double dz = server[2] - z;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * 逐轴移动 + AABB 碰撞：x、z、y 各试一次，撞上就停在那根轴上。
     * 玩家盒 0.6×1.8×0.6，方块只要 {@link WorldSnapshot#solidAt} 为真就挡人（水、草不挡）。
     */
    private void move(double dx, double dy, double dz) {
        WorldSnapshot snapshot = world.latest();
        // 潜行且站在地上时不许走出支撑面：原版按四角找脚下有没有方块
        if (!flying && onGround && window.keyDown(
                dev.msc.config.GlobalSettings.shared().key("sneak"))) {
            if (!supported(snapshot, x + dx, z)) {
                dx = 0;
            }
            if (!supported(snapshot, x, z + dz)) {
                dz = 0;
            }
        }
        if (!collides(snapshot, x + dx, y, z)) {
            x += dx;
        }
        if (!collides(snapshot, x, y, z + dz)) {
            z += dz;
        }
        if (!collides(snapshot, x, y + dy, z)) {
            y += dy;
            onGround = false;
        } else {
            if (dy < 0) {
                onGround = true;
            }
            vy = 0;
        }
    }

    /** 四角下方 0.05 格内有没有实心块；用于潜行防坠。 */
    private boolean supported(WorldSnapshot snapshot, double px, double pz) {
        int minX = (int) Math.floor(px - 0.3);
        int maxX = (int) Math.floor(px + 0.3);
        int minZ = (int) Math.floor(pz - 0.3);
        int maxZ = (int) Math.floor(pz + 0.3);
        int below = (int) Math.floor(y - 0.05);
        for (int blockX = minX; blockX <= maxX; blockX++) {
            for (int blockZ = minZ; blockZ <= maxZ; blockZ++) {
                if (snapshot.solidAt(blockX, below, blockZ)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean collides(WorldSnapshot snapshot, double px, double py, double pz) {
        double minX = px - 0.3;
        double maxX = px + 0.3;
        double minY = py;
        double maxY = py + 1.8;
        double minZ = pz - 0.3;
        double maxZ = pz + 0.3;
        for (int blockX = (int) Math.floor(minX); blockX <= (int) Math.floor(maxX); blockX++) {
            for (int blockY = (int) Math.floor(minY); blockY <= (int) Math.floor(maxY); blockY++) {
                for (int blockZ = (int) Math.floor(minZ); blockZ <= (int) Math.floor(maxZ); blockZ++) {
                    if (snapshot.solidAt(blockX, blockY, blockZ)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static float clamp(float pitch) {
        return Math.max(-89f, Math.min(89f, pitch));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds) {
        renderer.update(world.latest());
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        // 先写俯角、后写方位角：和 panorama 同一个顺序，地平线不会跟着转歪
        float fov = (float) dev.msc.config.GlobalSettings.shared().fov();
        graphics.begin3d(Math.max(1f, fov), 0.05f, 512f);
        GL11.glRotatef(pitch, 1, 0, 0);
        GL11.glRotatef(180f + yaw, 0, 1, 0);
        GL11.glTranslatef((float) -x, (float) -(y + eyeHeight()), (float) -z);
        renderer.render();
        renderer.renderEntities(world.latest(), x, y + eyeHeight(), z, yaw, pitch);
        particles.render(yaw);
        if (target != null) {
            renderer.renderHighlight(target[0], target[1], target[2]);
        }
        graphics.end3d();
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        double brightness = dev.msc.config.GlobalSettings.shared().brightness();
        if (brightness < 0.99) {
            int alpha = (int) Math.round((1.0 - brightness) * 255);
            graphics.fill(0, 0, width, height, alpha << 24);
        }
        drawHud(graphics, seconds);
        drawChat(graphics);
        renderNotices(graphics, seconds);
    }

    private void openChat(String prefix) {
        chatOpen = true;
        chatField.setBounds(2, height - 44, width - 12);
        chatField.setValue(prefix);
        chatField.setFocused(true);
        suppressChatChar = true;
        if (window != null) {
            window.setCursorCaptured(false);
        }
    }

    private void closeChat(boolean capture) {
        chatOpen = false;
        chatField.setFocused(false);
        chatField.setValue("");
        if (capture && window != null) {
            window.setCursorCaptured(true);
        }
    }

    private void sendChat() {
        String line = chatField.value().trim();
        if (!line.isEmpty()) {
            String result;
            int identity = dev.msc.config.GlobalSettings.shared().focusIdentity();
            if (identity >= 2) {
                if (line.startsWith("/")) {
                    result = identity == 3
                            ? runFocusCommand(line.substring(1))
                            : instance.console(line.substring(1));
                } else {
                    String prefix = identity == 3 ? "[FOCUS] " : "[Console] ";
                    String json = "{\"text\":\"" + (prefix + line)
                            .replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
                    result = instance.console("tellraw @a " + json);
                }
            } else {
                FocusGateway gateway = instance.focusGateway();
                String prefix = identity == 0 ? "[MSC] " : "[Avatar] ";
                result = line.startsWith("/")
                        ? gateway.sendCommand(line.substring(1)) : gateway.sendChat(prefix + line);
            }
            if (line.startsWith("/")) {
                chatFeedbackFromServerLog = identity >= 2;
                chatFeedbackCursor = chatFeedbackFromServerLog
                        ? instance.tail(200).size()
                        : instance.focusGateway().recentChat().size();
                chatFeedbackUntil = System.currentTimeMillis() + 4_000L;
            }
            if (!line.startsWith("/")) {
                chatLog.addLast(line);
                while (chatLog.size() > 100) {
                    chatLog.removeFirst();
                }
            }
            if (result != null && !result.isBlank()) {
                chatLog.addLast(result);
                while (chatLog.size() > 100) {
                    chatLog.removeFirst();
                }
            }
        }
        closeChat(true);
    }

    /** Focus 身份：命令在焦点视角坐标执行；/tp 只移动 Focus 窗口视野。 */
    private String runFocusCommand(String command) {
        if (command.startsWith("tp ")) {
            String handled = focusTeleportCommand(command.substring(3).trim());
            if (handled != null) {
                return handled;
            }
        }
        var target = instance.focusTarget();
        if (target == null || target.playerName() == null || target.playerName().isBlank()) {
            return instance.console(command);
        }
        return instance.console("execute at " + target.playerName() + " run " + command);
    }

    private String focusTeleportCommand(String args) {
        String[] parts = args.trim().split("\\s+");
        if (parts.length == 0) {
            return "用法：/tp <x> <y> <z> 或 /tp <玩家>";
        }
        double[] target = null;
        if (parts.length == 1) {
            target = instance.playerPosition(parts[0]);
            if (target == null) {
                return "未找到在线玩家：" + parts[0];
            }
        } else if (parts.length >= 3) {
            int base = parts.length - 3;
            try {
                target = new double[]{coordinate(parts[base], x), coordinate(parts[base + 1], y),
                        coordinate(parts[base + 2], z)};
            } catch (NumberFormatException ignored) {
                return "坐标格式无效：" + args;
            }
        }
        if (target == null) {
            return "用法：/tp <x> <y> <z> 或 /tp <玩家>";
        }
        x = target[0];
        y = target[1];
        z = target[2];
        instance.noteFocusPose(x, y, z, yaw, pitch);
        world.requestChunk(floorDiv((int) Math.floor(x), 16), floorDiv((int) Math.floor(z), 16));
        return String.format("Focus 视野已传送至 (%.2f, %.2f, %.2f)", x, y, z);
    }

    private static double coordinate(String token, double current) {
        if (token.startsWith("~")) {
            return token.length() == 1 ? current : current + Double.parseDouble(token.substring(1));
        }
        return Double.parseDouble(token);
    }

    private void pollCommandFeedback() {
        if (chatFeedbackUntil == 0L) {
            return;
        }
        if (System.currentTimeMillis() > chatFeedbackUntil) {
            chatFeedbackUntil = 0L;
            return;
        }
        java.util.List<String> lines = chatFeedbackFromServerLog
                ? instance.tail(200) : instance.focusGateway().recentChat();
        if (lines.size() < chatFeedbackCursor) {
            chatFeedbackCursor = 0;
        }
        while (chatFeedbackCursor < lines.size()) {
            String line = lines.get(chatFeedbackCursor++);
            if (line != null && !line.isBlank()) {
                chatLog.addLast(line);
                while (chatLog.size() > 100) {
                    chatLog.removeFirst();
                }
            }
        }
    }

    private void drawChat(GuiGraphics graphics) {
        var settings = dev.msc.config.GlobalSettings.shared();
        int keep = settings.chatKeepCount();
        int opacity = Math.round(settings.chatOpacity() / 100f * 0xD0);
        int base = height - 52;
        java.util.List<String> lines = new java.util.ArrayList<>(chatLog);
        int shown = chatOpen ? lines.size() : Math.min(keep, lines.size());
        for (int i = 0; i < shown; i++) {
            String line = lines.get(lines.size() - 1 - i);
            String fitted = graphics.fit(line, width - 20);
            int textWidth = graphics.textWidth(fitted);
            int left = 6;
            int y = base - (i + 1) * 10 - (chatOpen ? 12 : 0);
            graphics.fill(left - 2, y - 1, textWidth + 6, 10, (opacity << 24));
            graphics.text(fitted, left, y, 0xFFFFFFFF);
        }
        if (chatOpen) {
            int y = height - 44;
            graphics.fill(4, y - 2, width - 8, 18, opacity << 24);
            chatField.render(graphics, System.nanoTime() / 1_000_000_000.0);
        }
    }


    private void drawHud(GuiGraphics graphics, double seconds) {
        int centerX = width / 2;
        int centerY = height / 2;
        // 准星：icons.png 左上角 15x15 的官方准星，中心就在图心，不用 16x16
        var hudIcons = dev.msc.ui.UiTextures.texture("textures/gui/icons.png");
        if (hudIcons.isPresent()) {
            graphics.sprite(hudIcons.get(), centerX - 7, centerY - 7, 15, 15,
                    0, 0, 15, 15);
        } else {
            graphics.fill(centerX - 4, centerY, 3, 1, 0xCCFFFFFF);
            graphics.fill(centerX + 2, centerY, 3, 1, 0xCCFFFFFF);
            graphics.fill(centerX, centerY - 4, 1, 3, 0xCCFFFFFF);
            graphics.fill(centerX, centerY + 2, 1, 3, 0xCCFFFFFF);
        }

        drawHotbar(graphics);
        if (gameMode == 0 || gameMode == 2) {
            drawStatusBars(graphics);
        }

        fpsFrames++;
        if (fpsWindow == 0) {
            fpsWindow = seconds;
        }
        if (seconds - fpsWindow >= 1.0) {
            fps = fpsFrames;
            fpsFrames = 0;
            fpsWindow = seconds;
        }
        var hudSettings = dev.msc.config.GlobalSettings.shared();
        boolean debug = hudSettings.debugInfoVisible();
        int line = 4;
        if (debug || hudSettings.coordinateAlwaysVisible()) {
            graphics.textShadow(Lang.t("play.hud.position", fmt(x), fmt(y), fmt(z)), 4, line,
                    UiColors.WHITE);
            line += 10;
        }
        if (debug) {
            graphics.textShadow(Lang.t("play.hud.view", fmt(yaw), fmt(pitch)), 4, line,
                    UiColors.DIM);
            line += 10;
            graphics.textShadow(Lang.t("play.hud.world", world.note()), 4, line, UiColors.DIM);
            line += 10;
            graphics.textShadow(Lang.t("play.hud.chunks", fps, renderer.chunkCount()), 4, line,
                    UiColors.DIM);
            String server = instance.focusGateway().serverPosition();
            graphics.textShadow(graphics.fit(server, width - 8), 4, height - 14,
                    UiColors.LOG_TEXT);
        }
    }

    /** 9 格物品栏：贴正式 hotbar/selected，0 号选中；物品图标仍是占位色。 */
    private void drawHotbar(GuiGraphics graphics) {
        int hotbarWidth = 182;
        int hotbarHeight = 22;
        int left = width / 2 - hotbarWidth / 2;
        int top = height - hotbarHeight;
        var hotbar = dev.msc.ui.UiTextures.texture("textures/gui/game/hotbar/hotbar.png");
        if (hotbar.isPresent()) {
            graphics.sprite(hotbar.get(), left, top, hotbarWidth, hotbarHeight);
        } else {
            graphics.fill(left, top, hotbarWidth, hotbarHeight, 0xCC101010);
            graphics.outline(left, top, hotbarWidth, hotbarHeight, 0xFF555555);
        }
        var selected = dev.msc.ui.UiTextures.texture("textures/gui/game/hotbar/selected.png");
        int selectedSlot = ClientInventory.shared().selected();
        if (selected.isPresent()) {
            graphics.sprite(selected.get(), left - 1 + selectedSlot * 20, top - 1, 24, 24);
        } else {
            graphics.outline(left + selectedSlot * 20, top, 22, hotbarHeight, 0xFFFFFFFF);
        }
        for (int index = 0; index < 9; index++) {
            ItemStack stack = ClientInventory.shared().get(index);
            if (stack.isEmpty()) {
                continue;
            }
            int x = left + 3 + index * 20;
            int y = top + 3;
            UiTextures.texture(ItemRegistry.definition(stack.id()).texture())
                    .ifPresent(sprite -> graphics.sprite(sprite, x, y, 16, 16));
            if (stack.count() > 1) {
                String count = Integer.toString(stack.count());
                graphics.textShadow(count, x + 17 - graphics.textWidth(count), y + 10,
                        0xFFFFFFFF);
            }
        }
    }

    private void selectHotbar(int slot) {
        hotbarSlot = Math.max(0, Math.min(8, slot));
        ClientInventory.shared().select(hotbarSlot);
    }

    /** 滚轮换选中格；1-9 直接选。 */
    @Override
    public boolean mouseScrolled(int mouseX, int mouseY, double amount) {
        if (amount == 0) {
            return false;
        }
        selectHotbar((hotbarSlot - (int) Math.signum(amount) + 9) % 9);
        return true;
    }

    @Override
    public boolean mouseClicked(int mouseX, int mouseY, int button) {
        if (chatOpen) {
            chatField.mouseClicked(mouseX, mouseY);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(int mouseX, int mouseY, int button) {
        if (chatOpen) {
            chatField.drag(mouseX, mouseY, button);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseReleased(int mouseX, int mouseY, int button) {
        if (chatOpen) {
            chatField.release(button);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyChar(char value) {
        if (suppressChatChar) {
            suppressChatChar = false;
            return true;
        }
        if (chatOpen) {
            chatField.charTyped(value);
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key) {
        var settings = dev.msc.config.GlobalSettings.shared();
        if (chatOpen) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                closeChat(true);
            } else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                sendChat();
            } else {
                chatField.keyPressed(key);
            }
            return true;
        }
        if (key == settings.key("command")) {
            openChat("/");
            suppressChatChar = key >= 32 && key <= 126;
            return true;
        }
        if (key == settings.key("chat")) {
            openChat("");
            suppressChatChar = key >= 32 && key <= 126;
            return true;
        }
        if (key == settings.key("debugInfo")) {
            settings.setDebugInfoVisible(!settings.debugInfoVisible());
            notice(Lang.t(settings.debugInfoVisible() ? "notice.debug.on" : "notice.debug.off"));
            return true;
        }
        if (key == settings.key("avatarManager")) {
            var shot = dev.msc.ui.Backdrop.capture(window);
            if (cursorCaptured) {
                window.setCursorCaptured(false);
                cursorCaptured = false;
            }
            window.push(new AvatarManagerScreen(shot, instance));
            return true;
        }
        if (key == settings.key("inventory")) {
            window.push(new InventoryScreen(gameMode, dev.msc.ui.Backdrop.capture(window)));
            return true;
        }
        if (key == settings.key("attack") || key == settings.key("break")
                || key == settings.key("use") || key == settings.key("place")) {
            target = raycast(world.latest());
            if (key == settings.key("attack") || key == settings.key("break")) {
                attackBlock();
            } else {
                useBlock();
            }
            return true;
        }
        for (int slot = 1; slot <= 9; slot++) {
            if (key == settings.key("hotbar" + slot)) {
                selectHotbar(slot - 1);
                return true;
            }
        }
        if (key == settings.key("hotbarCycle")) {
            selectHotbar((hotbarSlot + 1) % 9);
            return true;
        }
        return false;
    }

    /** 生命/饱食/护甲：icons.png 里每个图标 9x9，紧挨着排。 */
    private void drawStatusBars(GuiGraphics graphics) {
        var icons = dev.msc.ui.UiTextures.texture("textures/gui/icons.png");
        if (icons.isEmpty()) {
            return;
        }
        int left = width / 2 - 91;
        int rowTop = height - 40;
        for (int index = 0; index < 10; index++) {
            int x = left + index * 8;
            drawHudIcon(graphics, icons.get(), x, rowTop, 0, 0);
            int amount = health - index * 2;
            if (amount >= 2) {
                drawHudIcon(graphics, icons.get(), x, rowTop, 4, 0);
            } else if (amount == 1) {
                drawHudIcon(graphics, icons.get(), x, rowTop, 5, 0);
            }
        }
        int hungerLeft = width / 2 + 11;
        for (int index = 0; index < 10; index++) {
            int x = hungerLeft + index * 8;
            drawHudIcon(graphics, icons.get(), x, rowTop, 0, 3);
            int amount = food - index * 2;
            if (amount >= 2) {
                drawHudIcon(graphics, icons.get(), x, rowTop, 4, 3);
            } else if (amount == 1) {
                drawHudIcon(graphics, icons.get(), x, rowTop, 5, 3);
            }
        }
        if (armor > 0) {
            for (int index = 0; index < 10; index++) {
                int x = left + index * 8;
                drawHudIcon(graphics, icons.get(), x, rowTop - 9, 0, 1);
                int amount = armor - index * 2;
                if (amount >= 2) {
                    drawHudIcon(graphics, icons.get(), x, rowTop - 9, 2, 1);
                } else if (amount == 1) {
                    drawHudIcon(graphics, icons.get(), x, rowTop - 9, 1, 1);
                }
            }
        }
    }

    private static void drawHudIcon(GuiGraphics graphics, dev.msc.ui.Sprite sprite,
                                    int x, int y, int column, int row) {
        graphics.sprite(sprite, x, y, 9, 9, 16 + column * 9, row * 9, 9, 9);
    }

    private static String fmt(double value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    @Override
    public void onResume() {
        if (!window.hidden()) {
            window.setCursorCaptured(true);
            cursorCaptured = true;
        }
    }

    @Override
    public boolean onEscape() {
        if (chatOpen) {
            closeChat(true);
            return true;
        }
        var shot = Backdrop.capture(window);
        if (cursorCaptured) {
            window.setCursorCaptured(false);
            cursorCaptured = false;
        }
        window.push(new PauseScreen(shot, instance));
        return true;
    }
}
