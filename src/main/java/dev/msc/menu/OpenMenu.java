package dev.msc.menu;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.msc.item.ItemTable;
import dev.msc.protocol.play.ItemComponents;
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
 * 点击预测（{@link #predict}）是<b>另一层东西</b>，和服务端发来的账分开记：
 * 原版 {@code container_click} 的改动表与光标不是「请求」而是<b>声明</b> —— 服务端把它写进自己的
 * {@code RemoteSlot}（{@code build-out/acm.txt} 里 {@code RemoteSlot$Synchronized.receive}），
 * 之后 {@code broadcastChanges} 只在 {@code matches} 不成立时才补发 {@code container_set_slot}。
 * 所以声明<b>猜错不会出事</b>：服务端发现自己补了一格，MSC 下一次 {@code apply(SetSlot)} 就看到真值；
 * 声明猜对才省那一包。{@link #predictions()} 与 {@link #corrections()} 把这两条计数摆出来，
 * 界面上能看到「MSC 的预测有几回被服务端回正」，而不是把乐观状态当成服务端确认过的状态。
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
    /** MSC 报上去、服务端还没回话的格子（线上槽号 → 当时报的栈）；服务端一发真值就清账。 */
    private final Map<Integer, PlayWire.WireItem> claims = new LinkedHashMap<>();
    /** 同上，光标那一份（{@code container_click} 末尾必带的 {@code HashedStack}）。 */
    private PlayWire.WireItem carriedClaim;
    private int predictions;
    private int corrections;
    /** 空栈：线上就是 {@code count<=0} 那一个字节，服务端不写物品号。 */
    private static final PlayWire.WireItem EMPTY_ITEM =
            new PlayWire.WireItem(0, -1, "", List.of(), List.of(), PlayWire.STOPPED_CLEAN, 0);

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
            List<PlayWire.WireItem> incoming = content.slots();
            for (Map.Entry<Integer, PlayWire.WireItem> claim : claims.entrySet()) {
                int index = claim.getKey();
                PlayWire.WireItem truth = index >= 0 && index < incoming.size() ? incoming.get(index) : null;
                if (!sameState(claim.getValue(), truth)) {
                    corrections++;
                }
            }
            claims.clear();
            if (content.cursor() != null) {
                settleCarried(content.cursor());
                cursor = content.cursor();
            }
            slots.clear();
            slots.addAll(incoming);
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
                settleCarried(slot.item());
                cursor = slot.item();
                return;
            }
            settle(slot.slot(), slot.item());
            while (slots.size() <= slot.slot()) {
                slots.add(EMPTY_ITEM);
            }
            slots.set(slot.slot(), slot.item());
        }
    }

    /** 服务端报了某一格的真值：结掉 MSC 对这一格的声明，不一致就算一次回正。 */
    private void settle(int slot, PlayWire.WireItem truth) {
        PlayWire.WireItem claimed = claims.remove(slot);
        if (claimed != null && !sameState(claimed, truth)) {
            corrections++;
        }
    }

    private void settleCarried(PlayWire.WireItem truth) {
        PlayWire.WireItem claimed = carriedClaim;
        carriedClaim = null;
        if (claimed != null && !sameState(claimed, truth)) {
            corrections++;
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

    /**
     * 算一次点击点完之后 MSC 认为哪些格变了。这是<b>声明</b>，不是请求：服务端拿它去填自己的
     * {@code RemoteSlot}，只有对不上时才补发 {@code container_set_slot}（见类注释），所以
     * <b>算不出就别说</b> —— {@link Prediction#refusal()} 会把「为什么不说」原样带回去给日志与界面。
     *
     * 每条规则都对着 {@code AbstractContainerMenu.doClick} 的分支抄（{@code build-out/acm.txt}），
     * 但 MSC 不知道 {@code Slot} 的子类规则（{@code mayPickup}/{@code mayPlace}/
     * {@code canTakeItemForPickAll}）与菜单布局，所以只在<b>数量与归属算得死</b>的几种点击上声明。
     *
     * @param creative MSC 认出来的创造模式（来自 {@code login}，中途 {@code /gamemode} 不重读）
     */
    public Prediction predict(int slot, int button, int clickType, boolean creative) {
        synchronized (lock) {
            if (closed) {
                return Prediction.refused("容器已关");
            }
            if (slots.isEmpty()) {
                return Prediction.refused("服务端还没发槽表（没收到 set_content，一格都不知）");
            }
            if (cursor == null) {
                return Prediction.refused("服务端还没发过光标");
            }
            return switch (clickType) {
                case PlayWire.CLICK_PICKUP -> predictPickup(slot, button);
                case PlayWire.CLICK_THROW -> predictThrow(slot, button);
                case PlayWire.CLICK_CLONE -> predictClone(slot, creative);
                case PlayWire.CLICK_PICKUP_ALL -> predictPickupAll(button);
                case PlayWire.CLICK_QUICK_MOVE -> Prediction.refused(
                        "shift 连投要按槽位归属找落点（哪几格属于容器、哪几格属于背包），MSC 不按菜单类型猜布局");
                case PlayWire.CLICK_SWAP -> Prediction.refused(
                        "换手是「按钮号 → 快捷栏槽号」，映射在菜单布局里，MSC 没量过这张表");
                case PlayWire.CLICK_QUICK_CRAFT -> Prediction.refused(
                        "配方书批量合成是 quick_craft 0/1/2 三段状态机，MSC 不模拟");
                default -> Prediction.refused("点击类型 " + clickType + " 不在 MSC 已量的表里");
            };
        }
    }

    /** {@code PICKUP}：按钮 0 = 左键（整拿/整放），按钮 1 = 右键（拿一半/放一个）；槽号 -999 = 丢光标。 */
    private Prediction predictPickup(int slot, int button) {
        if (slot == PlayWire.SLOT_CARRIED) {
            if (cursor.isEmpty()) {
                return new Prediction(List.of(), null, null);
            }
            // doClick 的 -999 分支：PRIMARY 整份清空光标丢掉，SECONDARY 只 split(1)
            return new Prediction(List.of(), button == 0 ? EMPTY_ITEM : withCount(cursor, cursor.count() - 1), null);
        }
        String bounds = bounds(slot);
        if (bounds != null) {
            return Prediction.refused(bounds);
        }
        if (button != 0 && button != 1) {
            return Prediction.refused("PICKUP 的按钮只认 0（左）/1（右），来的是 " + button);
        }
        PlayWire.WireItem inSlot = slots.get(slot);
        if (inSlot.isEmpty()) {
            if (cursor.isEmpty()) {
                return new Prediction(List.of(), null, null);
            }
            int move = button == 0 ? cursor.count() : 1;
            return new Prediction(List.of(new Claim(slot, withCount(cursor, move))),
                    withCount(cursor, cursor.count() - move), null);
        }
        if (cursor.isEmpty()) {
            // slot.tryRemove(count 或 (count+1)/2, Integer.MAX_VALUE)
            int take = button == 0 ? inSlot.count() : (inSlot.count() + 1) / 2;
            return new Prediction(List.of(new Claim(slot, withCount(inSlot, inSlot.count() - take))),
                    withCount(inSlot, take), null);
        }
        Boolean same = sameItemAndComponents(inSlot, cursor);
        if (same == null) {
            return Prediction.refused("槽 " + slot + " 与光标同物要组件补丁判，而补丁 MSC 没读尽");
        }
        if (same) {
            Integer max = maxStackSize(cursor);
            if (max == null) {
                return Prediction.refused("合并要知道 " + cursor.id() + " 的堆叠上限，物品表里没这条");
            }
            int move = Math.min(button == 0 ? cursor.count() : 1, Math.max(0, max - inSlot.count()));
            if (move == 0) {
                return new Prediction(List.of(), null, null);
            }
            return new Prediction(List.of(new Claim(slot, withCount(inSlot, inSlot.count() + move))),
                    withCount(cursor, cursor.count() - move), null);
        }
        // 不同物 → 整格互换；服务端这一步还要 carried.count <= slot.getMaxStackSize(carried)
        Integer max = maxStackSize(cursor);
        if (max == null) {
            return Prediction.refused("交换要知道 " + cursor.id() + " 的堆叠上限，物品表里没这条");
        }
        if (cursor.count() > max) {
            return Prediction.refused("光标 " + cursor.count() + " 个 " + cursor.id()
                    + " 超过堆叠上限 " + max + "，服务端不换位");
        }
        return new Prediction(List.of(new Claim(slot, cursor)), inSlot, null);
    }

    /** {@code THROW}：只在光标为空时动格子；按钮 0 = 丢 1 个，按钮 1 = 丢整栈（服务端 {@code amount = button==0?1:count}）。 */
    private Prediction predictThrow(int slot, int button) {
        if (!cursor.isEmpty()) {
            return Prediction.refused("THROW 分支要求光标为空，现在光标有 " + cursor.count() + " 个");
        }
        String bounds = bounds(slot);
        if (bounds != null) {
            return Prediction.refused(bounds);
        }
        if (button != 0 && button != 1) {
            return Prediction.refused("THROW 的按钮只认 0（丢 1 个）/1（丢整栈），来的是 " + button);
        }
        PlayWire.WireItem inSlot = slots.get(slot);
        if (inSlot.isEmpty()) {
            return new Prediction(List.of(), null, null);
        }
        int amount = button == 0 ? 1 : inSlot.count();
        return new Prediction(List.of(new Claim(slot, withCount(inSlot, inSlot.count() - amount))), null, null);
    }

    /** {@code CLONE}（中键取一整组）：服务端只在 {@code hasInfiniteMaterials()} 且光标为空时执行。 */
    private Prediction predictClone(int slot, boolean creative) {
        if (!creative) {
            return Prediction.refused("CLONE 只在创造生效（服务端查 hasInfiniteMaterials）；MSC 的模式读自 login，中途改过要重连才算准");
        }
        if (!cursor.isEmpty()) {
            return Prediction.refused("CLONE 要求光标为空，现在光标有 " + cursor.count() + " 个");
        }
        String bounds = bounds(slot);
        if (bounds != null) {
            return Prediction.refused(bounds);
        }
        PlayWire.WireItem inSlot = slots.get(slot);
        if (inSlot.isEmpty()) {
            return new Prediction(List.of(), null, null);
        }
        Integer max = maxStackSize(inSlot);
        if (max == null) {
            return Prediction.refused("中键取整组要知道 " + inSlot.id() + " 的堆叠上限，物品表里没这条");
        }
        return new Prediction(List.of(), withCount(inSlot, max), null);
    }

    /**
     * {@code PICKUP_ALL}（双击收集）：服务端扫两遍整张槽表，第一遍连整组的格一起收，第二遍只收没满的。
     * 槽表 MSC 有（{@code set_content} 发过），所以这条能算 —— 算不出的只有 {@code canTakeItemForPickAll}
     * 那种 {@code Slot} 子类规则（合成输出格不给收），撞上就由服务端回正。
     */
    private Prediction predictPickupAll(int button) {
        if (cursor.isEmpty()) {
            return new Prediction(List.of(), null, null);
        }
        if (button != 0 && button != 1) {
            return Prediction.refused("PICKUP_ALL 的按钮只认 0（从头扫）/1（从尾扫），来的是 " + button);
        }
        Integer max = maxStackSize(cursor);
        if (max == null) {
            return Prediction.refused("双击收集要知道 " + cursor.id() + " 的堆叠上限，物品表里没这条");
        }
        Map<Integer, PlayWire.WireItem> next = new LinkedHashMap<>();
        PlayWire.WireItem held = cursor;
        int step = button == 0 ? 1 : -1;
        for (int stage = 0; stage < 2 && held.count() < max; stage++) {
            for (int index = button == 0 ? 0 : slots.size() - 1;
                    index >= 0 && index < slots.size() && held.count() < max; index += step) {
                PlayWire.WireItem inSlot = next.getOrDefault(index, slots.get(index));
                if (inSlot.isEmpty()) {
                    continue;
                }
                Boolean same = sameItemAndComponents(inSlot, cursor);
                if (same == null) {
                    return Prediction.refused("槽 " + index + " 与光标同物要组件补丁判，而补丁 MSC 没读尽");
                }
                if (!same) {
                    continue;
                }
                if (stage != 0 && inSlot.count() >= max) {
                    continue;
                }
                int take = Math.min(inSlot.count(), max - held.count());
                if (take <= 0) {
                    continue;
                }
                held = withCount(held, held.count() + take);
                next.put(index, withCount(inSlot, inSlot.count() - take));
            }
        }
        if (next.isEmpty()) {
            return new Prediction(List.of(), held.count() == cursor.count() ? null : held, null);
        }
        List<Claim> claims = new ArrayList<>();
        for (Map.Entry<Integer, PlayWire.WireItem> entry : next.entrySet()) {
            claims.add(new Claim(entry.getKey(), entry.getValue()));
        }
        return new Prediction(claims, held, null);
    }

    /** 槽号合不合服务端发来的表；合就返回 null。 */
    private String bounds(int slot) {
        if (slot < 0 || slot >= slots.size()) {
            return "槽号 " + slot + " 不在服务端发来的槽表（0.." + (slots.size() - 1) + "）里";
        }
        return null;
    }

    /** 改数量、不动补丁：原版 {@code ItemStack.split/safeTake} 就是把同一份组件复制给两半。 */
    private static PlayWire.WireItem withCount(PlayWire.WireItem item, int count) {
        if (item == null || count <= 0) {
            return EMPTY_ITEM;
        }
        return new PlayWire.WireItem(count, item.itemId(), item.id(), item.added(), item.removed(),
                item.stoppedAtComponent(), item.unparsedBytes());
    }

    /**
     * 两栈是不是原版 {@code ItemStack.isSameItemSameComponents}：
     * 物品号不同 → 一定不同；相同则要比补丁，而补丁没读尽时「读得出的部分相同」不等于「组件相同」——
     * 那种情况返回 null，让调用方<b>拒答</b>而不是猜。
     */
    private static Boolean sameItemAndComponents(PlayWire.WireItem a, PlayWire.WireItem b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.isEmpty() || b.isEmpty()) {
            return a.isEmpty() && b.isEmpty();
        }
        if (a.itemId() != b.itemId()) {
            return Boolean.FALSE;
        }
        if (!a.complete() || !b.complete()) {
            return null;
        }
        return patchEquals(a, b);
    }

    /** 补丁等不等：项序不参与语义（服务端 {@code HashedPatchMap} 走 {@code IdentityHashMap} 遍历序），所以按类型号比。 */
    private static boolean patchEquals(PlayWire.WireItem a, PlayWire.WireItem b) {
        if (a.added().size() != b.added().size() || a.removed().size() != b.removed().size()) {
            return false;
        }
        Map<Integer, Object> left = new LinkedHashMap<>();
        for (PlayWire.Component component : a.added()) {
            left.put(component.typeId(), component.value());
        }
        Map<Integer, Object> right = new LinkedHashMap<>();
        for (PlayWire.Component component : b.added()) {
            right.put(component.typeId(), component.value());
        }
        if (!Objects.equals(left, right)) {
            return false;
        }
        List<Integer> removedLeft = new ArrayList<>(a.removed());
        List<Integer> removedRight = new ArrayList<>(b.removed());
        removedLeft.sort(Integer::compareTo);
        removedRight.sort(Integer::compareTo);
        return removedLeft.equals(removedRight);
    }

    /** 两栈算不算同一个状态（服务端回正判定用）：物品、数量、补丁一致，且读尽标记一致。 */
    private static boolean sameState(PlayWire.WireItem a, PlayWire.WireItem b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.isEmpty() || b.isEmpty()) {
            return a.isEmpty() && b.isEmpty();
        }
        return a.itemId() == b.itemId() && a.count() == b.count()
                && a.complete() == b.complete() && patchEquals(a, b);
    }

    /**
     * 这一格的堆叠上限：补丁里带了 {@code minecraft:max_stack_size} 就用它（服务端为该栈覆写过），
     * 否则查 MSC 从 jar 倒出来的物品表；表里没这条返回 <b>null</b>，调用方要把它当成状态拒答，
     * 不许拿 64 兜底 —— 工具类物品全是 1。
     */
    private static Integer maxStackSize(PlayWire.WireItem item) {
        if (item == null || item.isEmpty()) {
            return null;
        }
        for (PlayWire.Component component : item.added()) {
            if (component.typeId() == ItemComponents.MAX_STACK_SIZE.id()
                    && component.value() instanceof Number number) {
                return number.intValue();
            }
        }
        ItemTable.Entry entry = ItemTable.byId(item.itemId());
        return entry == null ? null : entry.maxStack();
    }

    /** 一次点击里 MSC 对某一格的声明（线上槽号 → 点完该是什么）。 */
    public record Claim(int slot, PlayWire.WireItem after) {
    }

    /** 一次点击的预测结果（见 {@link #predict}）。 */
    public record Prediction(List<Claim> claims, PlayWire.WireItem cursor, String refusal) {
        /** MSC 算得出这次点击吗；false 时改动表就只剩「没变」这一种声明。 */
        public boolean predicted() {
            return refusal == null;
        }

        static Prediction refused(String reason) {
            return new Prediction(List.of(), null, reason);
        }

        /** 一行给日志：声明了哪几格 + 光标 + 不声明的原因。 */
        public String describe() {
            if (refusal != null) {
                return "不预测：" + refusal;
            }
            StringBuilder text = new StringBuilder("声明 ").append(claims.size()).append(" 格");
            for (Claim claim : claims) {
                text.append(" [").append(claim.slot()).append("→")
                        .append(OpenMenu.summary(claim.after())).append(']');
            }
            text.append(cursor == null ? " 光标不变" : " 光标→" + summary(cursor));
            return text.toString();
        }
    }

    /** 把预测落到这份账上（乐观更新），并把声明留档等服务端核对。 */
    public void applyPrediction(Prediction prediction) {
        synchronized (lock) {
            if (prediction == null || !prediction.predicted() || closed) {
                return;
            }
            predictions++;
            for (Claim claim : prediction.claims()) {
                while (slots.size() <= claim.slot()) {
                    slots.add(EMPTY_ITEM);
                }
                slots.set(claim.slot(), claim.after());
                claims.put(claim.slot(), claim.after());
            }
            if (prediction.cursor() != null) {
                cursor = prediction.cursor();
                carriedClaim = prediction.cursor();
            }
        }
    }

    /** MSC 报过预测的点击数。 */
    public int predictions() {
        synchronized (lock) {
            return predictions;
        }
    }

    /** 其中被服务端 {@code set_slot}/{@code set_content} 回正的次数 —— 预测错了多少次。 */
    public int corrections() {
        synchronized (lock) {
            return corrections;
        }
    }

    /** 报了 yet 没被服务端回话的声明有几格。 */
    public int outstandingClaims() {
        synchronized (lock) {
            return claims.size() + (carriedClaim == null ? 0 : 1);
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
            if (predictions > 0) {
                text.append(" 预测 ").append(predictions).append(" 次（服务端回正 ").append(corrections)
                        .append(" 次，待回话 ").append(claims.size()).append(" 格）");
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
