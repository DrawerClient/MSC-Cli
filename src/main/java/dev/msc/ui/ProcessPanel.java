package dev.msc.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import dev.msc.i18n.Lang;
import dev.msc.server.FocusGateway;
import dev.msc.server.FocusTarget;
import dev.msc.server.ServerInstance;

/**
 * 主界面右上角的「有正在执行的进程」面板：服务端与焦点客户端各自一行。
 *
 * 只显示真的在跑（含启动/停止中）的进程；跑完/失败后留一会儿再消失，
 * 让「刚刚中止」「刚刚失败」有一个能被看见的瞬间，而不是一帧之间就没了。
 * 每行左侧是原版服务器列表那颗朝右三角（悬停换蓝色那帧），右侧是警告/故障图标，
 * 刚发生状态变化时在状态图标边上轮播 trial_available 的六帧。
 */
public final class ProcessPanel {
    private static final String NEWS = "textures/gui/news.png";
    private static final String TRIANGLE = "textures/gui/world_selection.png";
    private static final String CHECK = "textures/gui/checkmark.png";
    private static final String TRIAL = "textures/gui/trial_available.png";
    private static final String WARN = "textures/gui/warn.png";
    private static final String ERROR = "textures/gui/error.png";

    private static final int HEADER_HEIGHT = 22;
    private static final int ROW_HEIGHT = 36;
    private static final int PAD = 4;
    /** 状态变化后轮播亮多久。 */
    private static final long FLASH_MS = 2_500;
    /** 停下来的进程再留一会儿。 */
    private static final long STOP_LINGER_MS = 6_000;
    /** 失败的进程留久一点，避免启动失败一闪而过。 */
    private static final long FAIL_LINGER_MS = 20_000;

    private enum Kind { RUNNING, LOADING, STOPPED, FAILED }

    private static final class Item {
        private final String id;
        private String name = "";
        private String detail = "";
        private String warning;
        private String error;
        private Kind kind = Kind.STOPPED;
        private double progress;
        private long changedAt;
        private long goneAt;
        private boolean gone;
        private int rowY;

        private Item(String id) {
            this.id = id;
        }
    }

    private final Map<String, Item> items = new LinkedHashMap<>();
    private ServerInstance.Phase lastPhase;
    private long failedAt;
    private int panelX;
    private int panelY;
    private int panelWidth;

    /** 每帧调一次：把当前状态并进列表，并把消失的进程标成「已停止」留一会儿。 */
    public void update(ServerInstance server) {
        long now = System.currentTimeMillis();
        ServerInstance.Status status = server.status();
        ServerInstance.Phase phase = status.phase();
        Map<String, Item> current = new LinkedHashMap<>();

        if (phase == ServerInstance.Phase.PREPARING || phase == ServerInstance.Phase.STARTING
                || phase == ServerInstance.Phase.READY || phase == ServerInstance.Phase.STOPPING) {
            Item item = new Item("server");
            item.name = "—".equals(status.profileName())
                    ? Lang.t("process.server.name") : status.profileName();
            item.kind = phase == ServerInstance.Phase.READY ? Kind.RUNNING : Kind.LOADING;
            item.progress = status.progress();
            item.detail = Lang.t(phase.key()) + (status.port() > 0 ? " - " + status.port() : "");
            if (phase == ServerInstance.Phase.READY && !status.exitPatchArmed()) {
                item.warning = Lang.t("process.warn.exitpatch");
            }
            current.put(item.id, item);
        } else if (phase == ServerInstance.Phase.FAILED) {
            if (lastPhase != ServerInstance.Phase.FAILED) {
                failedAt = now;
            }
            if (now - failedAt < FAIL_LINGER_MS) {
                Item item = new Item("server");
                item.name = "—".equals(status.profileName())
                        ? Lang.t("process.server.name") : status.profileName();
                item.kind = Kind.FAILED;
                item.error = status.headline();
                item.detail = Lang.t("phase.failed");
                current.put(item.id, item);
            }
        }

        FocusGateway gateway = server.focusGateway();
        if (gateway.attached()) {
            Item item = new Item("client");
            item.name = Lang.t("process.client.name");
            FocusTarget target = server.focusTarget();
            if (target != null) {
                item.name += " - " + target.playerName();
            }
            item.kind = phase == ServerInstance.Phase.STOPPING ? Kind.LOADING : Kind.RUNNING;
            item.progress = phase == ServerInstance.Phase.STOPPING ? status.progress() : 1.0;
            item.detail = phase == ServerInstance.Phase.STOPPING
                    ? Lang.t("process.state.closing") : gateway.describe();
            current.put(item.id, item);
        }

        for (Item next : current.values()) {
            Item old = items.get(next.id);
            if (old == null) {
                next.changedAt = now;
                items.put(next.id, next);
            } else {
                next.changedAt = old.kind == next.kind && Objects.equals(old.detail, next.detail)
                        ? old.changedAt : now;
                next.goneAt = 0;
                next.gone = false;
                items.put(next.id, next);
            }
        }
        for (Item old : items.values()) {
            if (current.containsKey(old.id) || old.gone) {
                continue;
            }
            old.gone = true;
            old.goneAt = now;
            old.changedAt = now;
            if (old.kind == Kind.RUNNING || old.kind == Kind.LOADING) {
                old.kind = Kind.STOPPED;
                old.detail = Lang.t("process.state.stopped");
            }
        }
        items.values().removeIf(item -> item.gone
                && now - item.goneAt > (item.error != null ? FAIL_LINGER_MS : STOP_LINGER_MS));
        lastPhase = phase;
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    public void render(GuiGraphics graphics, int mouseX, int mouseY, double seconds,
                       int x, int y, int width) {
        this.panelX = x;
        this.panelY = y;
        this.panelWidth = width;
        if (items.isEmpty()) {
            return;
        }
        int height = HEADER_HEIGHT + items.size() * ROW_HEIGHT + PAD;
        graphics.fill(x, y, width, height, 0xC8000000);
        graphics.outline(x, y, width, height, UiColors.EDGE);
        UiTextures.texture(NEWS)
                .ifPresent(sprite -> graphics.sprite(sprite, x + 4, y + 4, sprite.width(), sprite.height()));
        graphics.textCentered(Lang.t("process.title"), x + width / 2, y + 7, 8, UiColors.GOLD, true);

        long now = System.currentTimeMillis();
        int rowY = y + HEADER_HEIGHT;
        for (Item item : items.values()) {
            int rowTop = rowY;
            item.rowY = rowTop;
            boolean hoverArrow = mouseX >= x + 4 && mouseX < x + 20
                    && mouseY >= rowTop + 6 && mouseY < rowTop + 22;
            UiTextures.texture(TRIANGLE).ifPresent(sprite -> graphics.sprite(sprite,
                    x + 4, rowTop + 6, 16, 16, 0, hoverArrow ? 32 : 0, 32, 32));
            graphics.textShadow(graphics.fit(item.name, width - 46), x + 24, rowTop + 4, UiColors.WHITE);
            graphics.text(graphics.fit(item.detail, width - 46), x + 24, rowTop + 15, UiColors.DIM);

            if (item.kind == Kind.RUNNING) {
                UiTextures.texture(CHECK).ifPresent(sprite -> graphics.sprite(sprite,
                        x + 24, rowTop + 25, sprite.width(), sprite.height()));
            } else if (item.kind == Kind.LOADING) {
                graphics.progressBar(x + 24, rowTop + 27, width - 56, 6, item.progress);
            }

            if (now - item.changedAt < FLASH_MS) {
                int frame = (int) ((now / 120) % 6);
                int flashX = item.kind == Kind.RUNNING ? x + 38 : x + width - 26;
                UiTextures.texture(TRIAL).ifPresent(sprite -> graphics.sprite(sprite,
                        flashX, rowTop + 24, 8, 8, 0, frame * 8, 8, 8));
            }

            String tip = item.error != null ? item.error : item.warning;
            if (tip != null) {
                String path = item.error != null ? ERROR : WARN;
                // 原 12x24 的叹号太大，缩到 0.75 倍；黄/红同一处绘制，一起变小
                UiTextures.texture(path).ifPresent(sprite -> graphics.sprite(sprite,
                        x + width - 13, rowTop + 7, 9, 18, 0, 0, sprite.width(), sprite.height()));
            }
            rowY += ROW_HEIGHT;
        }
    }

    /** 警告/故障图标上的气泡；其它位置返回 null。 */
    public WidgetTip tipAt(int mouseX, int mouseY) {
        for (Item item : items.values()) {
            if (item.rowY == 0) {
                continue;
            }
            if (mouseX >= panelX + panelWidth - 13 && mouseX < panelX + panelWidth - 4
                    && mouseY >= item.rowY + 7 && mouseY < item.rowY + 25) {
                String text = item.error != null ? item.error : item.warning;
                if (text != null) {
                    return new WidgetTip(item, text, mouseX, mouseY, item.error != null);
                }
            }
        }
        return null;
    }

    /**
     * 三角按钮的用途：服务端进控制台，客户端进世界画面。
     * 只认 16x16 的三角区域；没在跑的服务端也允许进控制台看日志。
     */
    public String actionAt(int mouseX, int mouseY) {
        for (Item item : items.values()) {
            if (item.rowY == 0) {
                continue;
            }
            boolean onTriangle = mouseX >= panelX + 4 && mouseX < panelX + 20
                    && mouseY >= item.rowY + 6 && mouseY < item.rowY + 22;
            if (!onTriangle) {
                continue;
            }
            if ("server".equals(item.id)) {
                return "server";
            }
            if ("client".equals(item.id) && item.kind == Kind.RUNNING) {
                return "client";
            }
        }
        return null;
    }
}
