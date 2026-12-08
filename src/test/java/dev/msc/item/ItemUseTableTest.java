package dev.msc.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * 「右键按住会怎样」这张表只认普查跑出来的数：断言里的 id、tick 数、动画名、消耗品前缀的十六进制，
 * 都是 {@code ProtocolProbe#itemUseCensus} 在活服务端进程里反射 {@code BuiltInRegistries.ITEM}
 * 逐件量到的原值（1.21.11 / 协议 774 / 普查 1504 件 / 「按住有用」78 件，见 {@code build-out/shape-probe18.log}）。
 *
 * 这些断言刻意不用「消耗品 32 tick」这类印象值：干海带 16、蜂蜜瓶 40、收纳袋 200、望远镜 1200 ——
 * 时长在 1.21.11 里完全数据驱动（{@code build-out/use-itemduration.txt}），写死一个数就等于把一半道具按错。
 */
class ItemUseTableTest {

    @Test
    void loadsTheMeasuredCensus() {
        assertTrue(ItemUseTable.loaded(), "按住表没读上：" + ItemUseTable.failure());
        assertNull(ItemUseTable.failure());
        assertEquals("1.21.11", ItemUseTable.version());
        assertEquals(774, ItemUseTable.protocol());
        assertEquals(1504, ItemUseTable.censusSize(), "表头 items = 普查跑过的件数");
        assertEquals(78, ItemUseTable.size());
        assertEquals(78, ItemUseTable.entries().size());
    }

    /** 表按网络序号升序，且名字查回来的是同一条 —— 界面翻页靠这个顺序。 */
    @Test
    void idsRunAscendingAndNamesRoundTrip() {
        int previous = -1;
        for (ItemUseTable.Entry entry : ItemUseTable.entries()) {
            assertTrue(entry.id() > previous, "序号 " + entry.id() + " 没有排在 " + previous + " 之后");
            previous = entry.id();
            assertNotNull(ItemUseTable.byId(entry.id()), entry.name() + " 的序号查不回行");
            assertEquals(entry.id(), ItemUseTable.byName(entry.name()).id());
            assertEquals(entry.id(), ItemUseTable.byName(entry.name().replace("minecraft:", "")).id(),
                    "省略 minecraft: 前缀也要认");
            assertFalse(entry.animation().isEmpty(), entry.name() + " 的动画名来自枚举，不该空着");
        }
        assertNull(ItemUseTable.byName(null));
        assertNull(ItemUseTable.byName("  "));
        assertNull(ItemUseTable.byName("minecraft:definitely_not_an_item"));
    }

    /**
     * 消耗品的三档时长：苹果 32、干海带 16、蜂蜜瓶 40 —— 全部由 {@code consume_seconds x 20} 截断得来，
     * {@code consumable_hex} 是服务端自己写进 {@code set_slot} 的那段原样字节。
     */
    @Test
    void consumablesCarryTheirOwnHoldLengthAndWirePrefix() {
        ItemUseTable.Entry apple = ItemUseTable.byName("minecraft:apple");
        assertEquals(893, apple.id());
        assertEquals(32, apple.durationTicks());
        assertEquals("eat", apple.animation());
        assertTrue(apple.settlesOnHold(), "苹果按满 32 tick 服务端自己结算");
        assertFalse(apple.settlesOnRelease());
        assertFalse(apple.holdsUntilRelease());
        assertEquals(32, ItemUseTable.holdTicks(893));
        assertTrue(apple.hasConsumable());
        assertEquals(1.6f, apple.consumable().seconds());
        assertEquals(32, apple.consumable().ticks());
        assertTrue(apple.consumable().particles());
        assertEquals("minecraft:entity.generic.eat", apple.consumable().sound());
        assertEquals(667, apple.consumable().soundId());
        assertEquals("", apple.consumable().effectClasses(), "苹果的效果列表是空的，才读得尽");
        assertEquals("3fcccccd019c050100", apple.consumable().wireHex());
        assertEquals(4, apple.food().nutrition());
        assertEquals(2.4f, apple.food().saturation());
        assertFalse(apple.food().canAlwaysEat());

        ItemUseTable.Entry kelp = ItemUseTable.byName("minecraft:dried_kelp");
        assertEquals(16, kelp.durationTicks(), "干海带只按 16 tick，不是 32");
        assertEquals(16, ItemUseTable.holdTicks(kelp.id()));
        assertEquals(0.8f, kelp.consumable().seconds());
        assertEquals("3f4ccccd019c050100", kelp.consumable().wireHex());
        assertEquals(1, kelp.food().nutrition());

        ItemUseTable.Entry honey = ItemUseTable.byName("minecraft:honey_bottle");
        assertEquals(40, honey.durationTicks(), "蜂蜜瓶按 40 tick");
        assertEquals(40, ItemUseTable.holdTicks(honey.id()));
        assertEquals("drink", honey.animation());
        assertEquals(807, honey.consumable().soundId());
        assertEquals("RemoveStatusEffectsConsumeEffect", honey.consumable().effectClasses());
        assertTrue(honey.food().canAlwaysEat());
    }

    /** 每一条带消耗品前缀的行，{@code consume_seconds x 20} 都等于普查的 {@code duration_ticks} —— 表自己前后一致。 */
    @Test
    void everyConsumableAgreesWithItsOwnDuration() {
        int withConsumable = 0;
        for (ItemUseTable.Entry entry : ItemUseTable.entries()) {
            if (!entry.hasConsumable()) {
                continue;
            }
            withConsumable++;
            assertEquals(entry.durationTicks(), entry.consumable().ticks(),
                    entry.name() + " 的前缀 tick 数与按住时长对不上");
            assertFalse(entry.consumable().wireHex().isEmpty(), entry.name() + " 该有线上原样字节");
        }
        assertEquals(43, withConsumable, "普查里带 minecraft:consumable 的件数");
    }

    /** 四款桶装鱼：{@code duration_ticks=0} —— 右键立刻结算，压根没有「按住」这一段。 */
    @Test
    void bucketFoodsSettleWithoutHolding() {
        ItemUseTable.Entry cod = ItemUseTable.byName("minecraft:cod_bucket");
        assertEquals(0, cod.durationTicks());
        assertEquals("none", cod.animation());
        assertFalse(cod.hasConsumable(), "桶装鱼没有 minecraft:consumable，只有 food");
        assertFalse(cod.settlesOnHold());
        assertFalse(cod.holdsUntilRelease());
        assertEquals(0, ItemUseTable.holdTicks(cod.id()));
        assertEquals(2, cod.food().nutrition());
        assertTrue(ItemUseTable.describe(cod.id()).contains("按住 0 tick"));
        assertTrue(ItemUseTable.describe(cod.id()).contains("食物 2 饱食"));
    }

    /**
     * 蓄力类两档分开看：弓箭量到 72000（按满一小时才自己结算，实际是松手结算），
     * 弩是 {@code ItemStack.useOnRelease} 唯一的 true —— 服务端字节码里 {@code updateUsingItem} 减到 0
     * 时正是靠这一位决定要不要调 {@code completeUsingItem}（{@code build-out/use-living.txt}）。
     */
    @Test
    void chargeItemsSettleOnReleaseNotOnHold() {
        ItemUseTable.Entry bow = ItemUseTable.byName("minecraft:bow");
        assertEquals(72000, bow.durationTicks());
        assertEquals("bow", bow.animation());
        assertFalse(bow.settlesOnRelease(), "弓没量到 useOnRelease，只有 72000 这个上限");
        assertTrue(bow.holdsUntilRelease());
        assertFalse(bow.settlesOnHold(), "按到 72000 tick 之前不会自己结算");
        assertFalse(bow.hasConsumable());
        assertEquals(ItemUseTable.HOLD_UNTIL_RELEASE, ItemUseTable.holdTicks(bow.id()));

        ItemUseTable.Entry crossbow = ItemUseTable.byName("minecraft:crossbow");
        assertTrue(crossbow.settlesOnRelease(), "弩是全表唯一量到 use_on_release=true 的一件");
        assertTrue(crossbow.holdsUntilRelease());
        assertFalse(crossbow.settlesOnHold());
        assertEquals(ItemUseTable.HOLD_UNTIL_RELEASE, ItemUseTable.holdTicks(crossbow.id()));

        int releaseSettles = 0;
        for (ItemUseTable.Entry entry : ItemUseTable.entries()) {
            if (entry.settlesOnRelease()) {
                releaseSettles++;
            }
        }
        assertEquals(1, releaseSettles, "普查里 use_on_release 为 true 的件数就是 1，多出来说明表变了");
    }

    /** 山羊角：反射 {@code getUseDuration} 直接抛 —— 这是一条状态，界面要看到「抛异常」而不是「按住 0 tick」。 */
    @Test
    void aRowThatThrewStaysAStatusRatherThanAZero() {
        ItemUseTable.Entry horn = ItemUseTable.byName("minecraft:goat_horn");
        assertEquals(-1, horn.durationTicks());
        assertNotNull(horn.failure());
        assertTrue(horn.failure().contains("getUseDuration"));
        assertFalse(horn.settlesOnHold());
        assertFalse(horn.hasConsumable());
        assertEquals(ItemUseTable.UNKNOWN_DURATION, ItemUseTable.holdTicks(horn.id()),
                "问不出的给 -1，不是 0");
        assertEquals(horn.failure(), ItemUseTable.describe(horn.id()));
    }

    /** 表里没有 = 普查量过「按住不结算」；不给兜底值，界面据此说「按住不结算」。 */
    @Test
    void aRowMissingFromTheCensusMeansNoHold() {
        assertNull(ItemUseTable.byId(1), "石头按住不结算，压根没进这 78 行");
        assertEquals(0, ItemUseTable.holdTicks(1));
        assertEquals("按住不结算", ItemUseTable.describe(1));
    }

    /** 望远镜 1200 tick：既不是 32 也不是 72000，摆在这儿专门挡住「消耗品一律 32」那种写法。 */
    @Test
    void longHoldsAreNotFoldedIntoTheConsumableDefault() {
        ItemUseTable.Entry spyglass = ItemUseTable.byName("minecraft:spyglass");
        assertEquals(1200, spyglass.durationTicks());
        assertEquals("spyglass", spyglass.animation());
        assertEquals(1200, ItemUseTable.holdTicks(spyglass.id()));
        assertFalse(spyglass.holdsUntilRelease());
        assertTrue(spyglass.settlesOnHold());
    }

    @Test
    void describeAndSummarySayWhatWasMeasured() {
        String apple = ItemUseTable.describe(893);
        assertTrue(apple.contains("按住 32 tick"), apple);
        assertTrue(apple.contains("动画 eat"), apple);
        assertTrue(apple.contains("消耗 1.6s"), apple);
        assertTrue(apple.contains("食物 4 饱食 + 2.4"), apple);

        String golden = ItemUseTable.describe(986);
        assertTrue(golden.contains("带效果：ApplyStatusEffectsConsumeEffect"), golden);

        assertTrue(ItemUseTable.describe(894).contains("按住 72000 tick"), "弓要说清是按到松手为止");

        assertEquals("78 条 / 普查 1504 件 / 协议 774", ItemUseTable.summary());
        assertFalse(ItemUseTable.summary().contains("未读入"));
    }

    /** 全表自检：除 goat_horn 那一条状态，每行都要给得出一个说得清的档位。 */
    @Test
    void everyRowFallsIntoExactlyOneDocumentedBucket() {
        List<ItemUseTable.Entry> rows = ItemUseTable.entries();
        for (ItemUseTable.Entry entry : rows) {
            if (entry.failure() != null) {
                assertEquals(ItemUseTable.UNKNOWN_DURATION, ItemUseTable.holdTicks(entry.id()), entry.name());
                continue;
            }
            boolean holds = entry.settlesOnHold();
            boolean until = entry.holdsUntilRelease();
            boolean instant = entry.durationTicks() == 0;
            assertEquals(1, (holds ? 1 : 0) + (until ? 1 : 0) + (instant ? 1 : 0),
                    entry.name() + " 恰好落进「按满结算 / 松手结算 / 不用按住」之一");
            int tick = ItemUseTable.holdTicks(entry.id());
            if (entry.settlesOnRelease()) {
                assertEquals(ItemUseTable.HOLD_UNTIL_RELEASE, tick, entry.name());
            } else {
                assertEquals(entry.durationTicks(), tick, entry.name() + " 界面读的数不是普查的数");
            }
        }
        assertEquals(78, rows.size());
    }
}
