package dev.msc.menu;

import java.util.ArrayList;
import java.util.List;

import dev.msc.protocol.play.PlayWire;

/**
 * 一个开着的容器（箱子/背包/村民交易台…）在客户端这一侧的样子。
 *
 * 里面只放<b>服务端告诉过我的东西</b>：
 * <ul>
 *   <li>{@code open_screen} 给容器号、菜单类型号、标题；</li>
 *   <li>{@code container_set_content} 一次性给整屏槽位 + 光标；</li>
 *   <li>{@code container_set_slot} 逐格覆盖（也用来推状态号 {@code stateId}， {@code container_click} 要带它）；</li>
 *   <li>{@code container_data} 给属性（熔烧燃料、附魔台层级那种）；</li>
 *   <li>{@code close_container}（两个方向都有）把这份丢掉。</li>
 * </ul>
 * 槽数<b>不按菜单类型猜</b>：{@code generic_9x3} 该有几格这种表是原版界面代码里的常量，
 * MSC 只照服务端 {@code set_content} 实际发来的条数记账；没收到内容前 {@link #slots()} 是空的，
 * 界面据此显示「等待服务端发内容」而不是画一排假格子。
 *
 * 网络线程写、界面线程读，所以公开方法都在 {@code lock} 上同步。
 */
public final class OpenMenu {
    private final Object lock = new Object();
    private final int containerId;
    private final int menuTypeId;
    private String menuName;
    private String title;
    private int stateId;
    private final List<PlayWire.WireItem> slots = new ArrayList<>();
    private PlayWire.WireItem cursor;
    private final List<PlayWire.ContainerData> data = new ArrayList<>();
    private boolean closed;

    public OpenMenu(int containerId, int menuTypeId, String title) {
        this.containerId = containerId;
        this.menuTypeId = menuTypeId;
        this.title = title == null ? "" : title;
        MenuTypes.Entry entry = MenuTypes.byId(menuTypeId);
        this.menuName = entry == null ? null : entry.name();
    }

    public int containerId() {
        return containerId;
    }

    public int menuTypeId() {
        return menuTypeId;
    }

    /** 菜单类型的原名；{@code MenuTypes} 表里没这个号时为 null（界面要把它当成状态显示）。 */
    public String menuName() {
        synchronized (lock) {
            return menuName;
        }
    }

    public String title() {
        synchronized (lock) {
            return title;
        }
    }

    /** 服务端最近一次报的状态号；{@code container_click} 要照它回。 */
    public int stateId() {
        synchronized (lock) {
            return stateId;
        }
    }

    /** 已收到的槽位，下标就是线上槽号；服务端还没发内容时是空表。 */
    public List<PlayWire.WireItem> slots() {
        synchronized (lock) {
            return List.copyOf(slots);
        }
    }

    public PlayWire.WireItem cursor() {
        synchronized (lock) {
            return cursor;
        }
    }

    public List<PlayWire.ContainerData> data() {
        synchronized (lock) {
            return List.copyOf(data);
        }
    }

    public boolean closed() {
        synchronized (lock) {
            return closed;
        }
    }

    public void markClosed() {
        synchronized (lock) {
            closed = true;
        }
    }

    /** {@code container_set_content}：整屏覆盖，顺带把状态号与光标钉下来。 */
    public void apply(PlayWire.SetContent content) {
        synchronized (lock) {
            stateId = content.stateId();
            slots.clear();
            slots.addAll(content.slots());
            if (content.cursor() != null) {
                cursor = content.cursor();
            }
        }
    }

    /**
     * {@code container_set_slot}：单格覆盖。槽号 -1 是光标（{@code CONTAINER_ID_OUT_OF_BOUNDS}），
     * 服务端在丢物/拾物时会用它；其余按表下标写，超出当前槽数就扩容 —— 服务端先发单格后发整屏也算见过。
     */
    public void apply(PlayWire.SetSlot slot) {
        synchronized (lock) {
            stateId = slot.stateId();
            if (slot.slot() < 0) {
                cursor = slot.item();
                return;
            }
            while (slots.size() <= slot.slot()) {
                slots.add(new PlayWire.WireItem(0, -1, "", List.of(), List.of(),
                        PlayWire.STOPPED_CLEAN, 0));
            }
            slots.set(slot.slot(), slot.item());
        }
    }

    /** {@code open_screen} 之后服务端可能只补标题（重开同一容器号时不发新包），这里只做记录。 */
    public void retitle(String newTitle) {
        synchronized (lock) {
            if (newTitle != null && !newTitle.isBlank()) {
                title = newTitle;
            }
        }
    }

    public void apply(PlayWire.ContainerData entry) {
        synchronized (lock) {
            data.add(entry);
        }
    }

    /** 有几格还没读尽（组件宽度未量）—— 界面要把它当成状态显示，别只报「9 格」。 */
    public int incompleteSlots() {
        synchronized (lock) {
            int count = 0;
            for (PlayWire.WireItem item : slots) {
                if (!item.complete()) {
                    count++;
                }
            }
            return count;
        }
    }

    /** 一行汇总，给调试面板与界面标题用。 */
    public String describe() {
        synchronized (lock) {
            StringBuilder text = new StringBuilder();
            text.append("容器 #").append(containerId).append(" 类型=").append(menuName == null
                    ? "#" + menuTypeId + "（菜单表里没有）" : menuName);
            text.append(" 标题=").append(title.isBlank() ? "（空）" : title);
            text.append(" 状态号=").append(stateId);
            text.append(" 槽位=").append(slots.size());
            int partial = 0;
            int filled = 0;
            for (PlayWire.WireItem item : slots) {
                if (!item.isEmpty()) {
                    filled++;
                }
                if (!item.complete()) {
                    partial++;
                }
            }
            text.append("（有物 ").append(filled).append("，未读尽 ").append(partial).append('）');
            text.append(" 光标=").append(cursor == null ? "未收到" : summary(cursor));
            if (!data.isEmpty()) {
                text.append(" 属性 ").append(data.size()).append(" 条");
            }
            return text.toString();
        }
    }

    /** 一个栈的一行：空栈、有物、有没有读尽补丁，都写出来。 */
    public static String summary(PlayWire.WireItem item) {
        if (item == null || item.isEmpty()) {
            return "空";
        }
        StringBuilder text = new StringBuilder();
        text.append(item.id()).append(" x").append(item.count());
        if (!item.added().isEmpty()) {
            text.append(" 加").append(item.added().size());
        }
        if (!item.removed().isEmpty()) {
            text.append(" 去").append(item.removed().size());
        }
        if (!item.complete()) {
            text.append("（停在组件 #").append(item.stoppedAtComponent() == PlayWire.STOPPED_TRUNCATED
                    ? "帧已读尽" : item.stoppedAtComponent()).append("，剩 ")
                    .append(item.unparsedBytes()).append(" 字节）");
        }
        return text.toString();
    }
}
