package dev.msc.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.msc.item.ItemTable;
import dev.msc.protocol.packet.PacketBuffer;
import dev.msc.protocol.play.PlayWire;

/**
 * 点击预测：{@code container_click} 的改动表是 MSC 对服务端的<b>声明</b>，
 * 每条规则都对着 {@code AbstractContainerMenu.doClick} 的分支抄（{@code build-out/acm.txt}），
 * 算不出的必须<b>拒答并留下原因</b>，不许猜。
 *
 * 声明错了服务端只是补发一包 {@code container_set_slot}（{@code RemoteSlot$Synchronized.matches}
 * 不成立 → {@code broadcastChanges} 回正），所以这里既测「算得出的格」，也测「回正计数」。
 */
class OpenMenuPredictionTest {
    private static final PlayWire.WireItem EMPTY =
            new PlayWire.WireItem(0, -1, "", List.of(), List.of(), PlayWire.STOPPED_CLEAN, 0);

    /** 造一个已经收到整屏槽位 + 光标的容器（服务端就是这么发的，MSC 不猜槽数）。 */
    private static OpenMenu menuWith(PlayWire.WireItem cursor, PlayWire.WireItem... slots) {
        OpenMenu menu = new OpenMenu(0, 0, "测试容器");
        menu.apply(new PlayWire.SetContent(0, 7, List.of(slots), cursor));
        return menu;
    }

    private static PlayWire.WireItem stack(String name, int count) {
        ItemTable.Entry entry = ItemTable.byName(name);
        assertNotNull(entry, "物品表里得有 " + name + "，否则这条测试没有意义");
        return new PlayWire.WireItem(count, entry.id(), entry.name(), List.of(), List.of(),
                PlayWire.STOPPED_CLEAN, 0);
    }

    /** 服务端编码器写出来的帧，照 MSC 的读法读回来 —— 带补丁的栈要用真帧，别手搓。 */
    private static PlayWire.WireItem read(String hex) {
        return PlayWire.readItemStack(PacketBuffer.wrap(bytes(hex)));
    }

    private static byte[] bytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int at = 0; at < out.length; at++) {
            out[at] = (byte) Integer.parseInt(hex.substring(at * 2, at * 2 + 2), 16);
        }
        return out;
    }

    /** 左键整拿：光标的来源就是那一格，槽清空。 */
    @Test
    void leftPickupMovesTheWholeStackToTheCursor() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 10));
        OpenMenu.Prediction prediction = menu.predict(0, 0, PlayWire.CLICK_PICKUP, false);
        assertNull(prediction.refusal());
        assertEquals(1, prediction.claims().size());
        assertEquals(0, prediction.claims().get(0).slot());
        assertTrue(prediction.claims().get(0).after().isEmpty());
        assertEquals(10, prediction.cursor().count());
        assertEquals("minecraft:stone", prediction.cursor().id());
    }

    /** 右键拿一半，除不尽的归光标：原版 {@code (count + 1) / 2}（{@code build-out/acm.txt} 偏移 1150–1158）。 */
    @Test
    void rightPickupTakesHalfRoundingUp() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 7));
        OpenMenu.Prediction prediction = menu.predict(0, 1, PlayWire.CLICK_PICKUP, false);
        assertEquals(4, prediction.cursor().count());
        assertEquals(3, prediction.claims().get(0).after().count());
    }

    /** 右键往空格放一个：槽里留一份，光标减一，补丁原样跟着走。 */
    @Test
    void rightPickupPlacesExactlyOneIntoEmptySlot() {
        OpenMenu menu = menuWith(read("05a30701000303"), EMPTY);
        OpenMenu.Prediction prediction = menu.predict(0, 1, PlayWire.CLICK_PICKUP, false);
        assertEquals(1, prediction.claims().get(0).after().count());
        assertEquals(4, prediction.cursor().count());
        assertEquals(3, prediction.claims().get(0).after().added().get(0).value());
        assertEquals(3, prediction.cursor().added().get(0).value());
    }

    /** 左键同类合并，超出上限的部分留在光标上（上限问 {@link ItemTable}，不拿 64 兜底）。 */
    @Test
    void leftPickupMergesSameItemUpToMaxStackSize() {
        int max = ItemTable.byName("minecraft:stone").maxStack();
        OpenMenu menu = menuWith(stack("minecraft:stone", max / 2), stack("minecraft:stone", max - 4));
        OpenMenu.Prediction prediction = menu.predict(0, 0, PlayWire.CLICK_PICKUP, false);
        assertEquals(max, prediction.claims().get(0).after().count());
        assertEquals(max / 2 - 4, prediction.cursor().count());
    }

    /** 目标格已经满了：这一格与光标都不该声明变化。 */
    @Test
    void mergeIntoAFullSlotIsANoOp() {
        int max = ItemTable.byName("minecraft:stone").maxStack();
        OpenMenu menu = menuWith(stack("minecraft:stone", 5), stack("minecraft:stone", max));
        OpenMenu.Prediction prediction = menu.predict(0, 0, PlayWire.CLICK_PICKUP, false);
        assertNull(prediction.refusal());
        assertEquals(List.of(), prediction.claims());
        assertNull(prediction.cursor());
    }

    /** 不同物 = 整格互换（服务端还要求 {@code carried.count <= slot.getMaxStackSize(carried)}）。 */
    @Test
    void differentItemsSwapAsWholeStacks() {
        OpenMenu menu = menuWith(stack("minecraft:dirt", 3), stack("minecraft:stone", 5));
        OpenMenu.Prediction prediction = menu.predict(0, 0, PlayWire.CLICK_PICKUP, false);
        assertEquals(3, prediction.claims().get(0).after().count());
        assertEquals("minecraft:dirt", prediction.claims().get(0).after().id());
        assertEquals(5, prediction.cursor().count());
        assertEquals("minecraft:stone", prediction.cursor().id());
    }

    /** 拆出来的两半共用同一份组件补丁（原版 {@code split} 就是复制），声明里两边都得带上。 */
    @Test
    void splitKeepsTheSamePatchOnBothHalves() {
        OpenMenu menu = menuWith(EMPTY, read("02a30701000303"));
        OpenMenu.Prediction prediction = menu.predict(0, 1, PlayWire.CLICK_PICKUP, false);
        assertEquals(1, prediction.cursor().count());
        assertEquals(List.of(3), prediction.cursor().added().stream()
                .map(PlayWire.Component::typeId).toList());
        assertEquals(3, prediction.cursor().added().get(0).value());
        assertEquals(1, prediction.claims().get(0).after().count());
        assertEquals(3, prediction.claims().get(0).after().added().get(0).value());
    }

    /** 组件覆写过 {@code max_stack_size} 时以覆写值为准（补丁里带了就用它，不查表）。 */
    @Test
    void overriddenMaxStackSizeBeatsTheItemTable() {
        assertEquals(1, ItemTable.byId(931).maxStack(), "铁剑表内上限是 1，所以这条走得通全靠补丁里的覆写值");
        OpenMenu menu = menuWith(read("0aa30701000110"), read("0aa30701000110"));
        OpenMenu.Prediction prediction = menu.predict(0, 0, PlayWire.CLICK_PICKUP, false);
        assertEquals(16, prediction.claims().get(0).after().count());
        assertEquals(4, prediction.cursor().count());
    }

    /**
     * 同物判定要比组件补丁，而补丁里带 MSC 没量过宽度的项就读不尽 ——
     * 这时「读得出的部分相同」不等于「组件相同」，必须<b>拒答</b>而不是猜。
     */
    @Test
    void refusesWhenThePatchIsNotFullyRead() {
        OpenMenu menu = menuWith(read("01a30701000b00"), read("01a30701000b00"));
        assertFalse(menu.slots().get(0).complete());
        OpenMenu.Prediction prediction = menu.predict(0, 0, PlayWire.CLICK_PICKUP, false);
        assertNotNull(prediction.refusal());
        assertTrue(prediction.refusal().contains("没读尽"), prediction.refusal());
    }

    /** 三种点击要按菜单布局才知道落到哪：槽位归属 MSC 不猜，原因原样带回去。 */
    @Test
    void refusesClicksThatNeedTheMenuLayout() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 4));
        assertTrue(menu.predict(0, 0, PlayWire.CLICK_QUICK_MOVE, false).refusal().contains("槽位归属"));
        assertTrue(menu.predict(0, 3, PlayWire.CLICK_SWAP, false).refusal().contains("快捷栏"));
        assertTrue(menu.predict(0, 0, PlayWire.CLICK_QUICK_CRAFT, false).refusal().contains("状态机"));
        assertTrue(menu.predict(0, 0, 99, false).refusal().contains("99"));
    }

    /** 服务端没发过槽表／光标之前，一格都不知，什么都不声明。 */
    @Test
    void refusesBeforeTheServerSentAnything() {
        OpenMenu empty = new OpenMenu(0, 0, "刚开的容器");
        assertTrue(empty.predict(0, 0, PlayWire.CLICK_PICKUP, false).refusal().contains("槽表"));

        OpenMenu noCursor = new OpenMenu(0, 0, "只发了单格的容器");
        noCursor.apply(new PlayWire.SetSlot(0, 3, 5, stack("minecraft:stone", 2)));
        assertTrue(noCursor.predict(5, 0, PlayWire.CLICK_PICKUP, false).refusal().contains("光标"));
    }

    /** 槽号越界：服务端只会 {@code LOGGER.debug} 一句，MSC 直接拒答，别把越界号写进 short 字段。 */
    @Test
    void refusesASlotTheServerNeverSent() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 4));
        assertTrue(menu.predict(1, 0, PlayWire.CLICK_PICKUP, false).refusal().contains("0..0"));
        assertTrue(menu.predict(-2, 0, PlayWire.CLICK_PICKUP, false).refusal().contains("0..0"));
    }

    /** {@code THROW}：按钮 0 丢 1 个、按钮 1 丢整栈（服务端 {@code amount = button==0?1:count}）；光标不动。 */
    @Test
    void throwPredictsOnlyTheSlotAndDependsOnTheButton() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 5));
        OpenMenu.Prediction one = menu.predict(0, 0, PlayWire.CLICK_THROW, false);
        assertEquals(4, one.claims().get(0).after().count());
        assertNull(one.cursor());

        OpenMenu again = menuWith(EMPTY, stack("minecraft:stone", 5));
        OpenMenu.Prediction whole = again.predict(0, 1, PlayWire.CLICK_THROW, false);
        assertTrue(whole.claims().get(0).after().isEmpty());

        // 光标有东西时服务端根本不走「从格子里丢」这条分支
        OpenMenu held = menuWith(stack("minecraft:stone", 2), stack("minecraft:stone", 5));
        assertTrue(held.predict(0, 0, PlayWire.CLICK_THROW, false).refusal().contains("光标"));
    }

    /** 槽号 -999 是「动光标」：左键丢整份、右键丢一个。 */
    @Test
    void carriedSentinelDropsFromTheCursor() {
        OpenMenu menu = menuWith(stack("minecraft:stone", 3), stack("minecraft:stone", 1));
        OpenMenu.Prediction whole = menu.predict(PlayWire.SLOT_CARRIED, 0, PlayWire.CLICK_PICKUP, false);
        assertTrue(whole.claims().isEmpty());
        assertTrue(whole.cursor().isEmpty());

        OpenMenu again = menuWith(stack("minecraft:stone", 3), stack("minecraft:stone", 1));
        OpenMenu.Prediction one = again.predict(PlayWire.SLOT_CARRIED, 1, PlayWire.CLICK_PICKUP, false);
        assertEquals(2, one.cursor().count());
    }

    /** {@code CLONE}（中键取整组）：服务端只在创造且光标为空时执行，取到物品自己的上限。 */
    @Test
    void cloneNeedsCreativeAndFillsToTheItemMaxStackSize() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 5));
        assertTrue(menu.predict(0, 0, PlayWire.CLICK_CLONE, false).refusal().contains("创造"));

        OpenMenu.Prediction creative = menu.predict(0, 0, PlayWire.CLICK_CLONE, true);
        assertEquals(ItemTable.byName("minecraft:stone").maxStack(), creative.cursor().count());
        assertEquals(List.of(), creative.claims());

        OpenMenu held = menuWith(stack("minecraft:dirt", 1), stack("minecraft:stone", 5));
        assertTrue(held.predict(1, 0, PlayWire.CLICK_CLONE, true).refusal().contains("光标"));
    }

    /**
     * {@code PICKUP_ALL}（双击收集）：服务端两遍扫描、光标满为止，改动表因此<b>多格</b> ——
     * 这条最能验证「改动条数 + 每格 short 槽号 + HashedStack」的摆法。
     */
    @Test
    void pickupAllCollectsAcrossSlotsUntilTheCursorIsFull() {
        int max = ItemTable.byName("minecraft:stone").maxStack();
        OpenMenu menu = menuWith(stack("minecraft:stone", max - 4),
                stack("minecraft:stone", 2), stack("minecraft:stone", max), stack("minecraft:dirt", 1));
        OpenMenu.Prediction prediction = menu.predict(2, 0, PlayWire.CLICK_PICKUP_ALL, false);
        assertEquals(max, prediction.cursor().count());
        assertEquals(2, prediction.claims().size());
        assertEquals(0, prediction.claims().get(0).slot());
        assertTrue(prediction.claims().get(0).after().isEmpty());
        assertEquals(1, prediction.claims().get(1).slot());
        assertEquals(max - 2, prediction.claims().get(1).after().count());
    }

    /** 按钮 1 是从表尾往前扫，改动表就按扫到的顺序摆：先高槽号、后低槽号。 */
    @Test
    void pickupAllScansBackwardsWithButtonOne() {
        int max = ItemTable.byName("minecraft:stone").maxStack();
        OpenMenu menu = menuWith(stack("minecraft:stone", max - 8),
                stack("minecraft:stone", 3), stack("minecraft:stone", 4));
        OpenMenu.Prediction prediction = menu.predict(0, 1, PlayWire.CLICK_PICKUP_ALL, false);
        assertEquals(max - 1, prediction.cursor().count());
        assertEquals(List.of(1, 0), prediction.claims().stream().map(OpenMenu.Claim::slot).toList());
        assertTrue(prediction.claims().get(0).after().isEmpty());
        assertTrue(prediction.claims().get(1).after().isEmpty());
    }

    /** 声明落到本地账上；服务端回真值时按一致/不一致分别计「确认」与「回正」。 */
    @Test
    void claimsSettleWhenTheServerAnswers() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 10));
        OpenMenu.Prediction prediction = menu.predict(0, 0, PlayWire.CLICK_PICKUP, false);
        menu.applyPrediction(prediction);
        assertEquals(1, menu.predictions());
        assertEquals(2, menu.outstandingClaims(), "一格 + 光标");
        assertEquals(0, menu.slots().get(0).count(), "乐观更新：本地先按声明走");
        assertEquals(10, menu.cursor().count());

        // 服务端若同意就不该再发这一格；发了且一致 → 只清账，不算回正
        menu.apply(new PlayWire.SetSlot(0, 8, 0, EMPTY));
        assertEquals(0, menu.corrections());
        assertEquals(1, menu.outstandingClaims());

        // 服务端回正光标（例如合成限制让它只拿到 9 个）
        menu.apply(new PlayWire.SetSlot(0, 9, -1, stack("minecraft:stone", 9)));
        assertEquals(1, menu.corrections());
        assertEquals(0, menu.outstandingClaims());
        assertTrue(menu.describe().contains("回正 1 次"), menu.describe());
    }

    /** 整屏 {@code set_content}（状态号不符时服务端走 {@code broadcastFullState}）把账全结掉。 */
    @Test
    void fullContentSettlesEveryOutstandingClaim() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 10), stack("minecraft:stone", 10));
        OpenMenu.Prediction prediction = menu.predict(0, 0, PlayWire.CLICK_PICKUP, false);
        menu.applyPrediction(prediction);
        assertEquals(2, menu.outstandingClaims());

        // 服务端说两格都还有东西：这一轮回正了 1 格（光标那份一致）
        menu.apply(new PlayWire.SetContent(0, 12,
                List.of(stack("minecraft:stone", 10), stack("minecraft:stone", 10)),
                stack("minecraft:stone", 10)));
        assertEquals(1, menu.corrections());
        assertEquals(0, menu.outstandingClaims());
        assertEquals(10, menu.slots().get(0).count());
    }

    /** 一行声明摘要要能把「报了哪几格、光标怎么变、为什么不报」原样带到日志里。 */
    @Test
    void describeShowsTheClaimAndTheRefusal() {
        OpenMenu menu = menuWith(EMPTY, stack("minecraft:stone", 2));
        assertTrue(menu.predict(0, 0, PlayWire.CLICK_PICKUP, false).describe().startsWith("声明 1 格"));
        assertTrue(menu.predict(0, 0, PlayWire.CLICK_QUICK_MOVE, false)
                .describe().startsWith("不预测："), menu.predict(0, 0, PlayWire.CLICK_QUICK_MOVE, false).describe());
    }
}
