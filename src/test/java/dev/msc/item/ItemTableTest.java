package dev.msc.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * 物品表的验收只认 jar 自己吐出来的数：这些断言里的 id、堆叠上限、实现类名，
 * 都是 {@code tools/RegistryDump.java} 跑 {@code Bootstrap.bootStrap()} 后从
 * {@code BuiltInRegistries.ITEM} 读出来的原值（1.21.11 / 协议 774 / 1505 条）。
 * 换版本重导表以后这些断言会红，那是有意的 —— 说明界面显示的读数跟着变了。
 */
class ItemTableTest {

    @Test
    void loadsTheDumpedVanillaTable() {
        assertTrue(ItemTable.loaded(), "物品表没读上：" + ItemTable.failure());
        assertEquals("1.21.11", ItemTable.version());
        assertEquals(774, ItemTable.protocol());
        assertEquals(1505, ItemTable.size());
    }

    /** 网络序号 = 注册序号，前几条就是 jar 里 register 的先后。 */
    @Test
    void idsComeFromTheRegistryOrder() {
        assertEquals("minecraft:air", ItemTable.byId(0).name());
        assertEquals("minecraft:stone", ItemTable.byId(1).name());
        assertEquals("minecraft:granite", ItemTable.byId(2).name());
        assertEquals("minecraft:diamond", ItemTable.byId(898).name());
        assertEquals(1504, ItemTable.entries().get(ItemTable.size() - 1).id());
        for (ItemTable.Entry entry : ItemTable.entries()) {
            assertNotNull(ItemTable.byName(entry.name()), entry.name() + " 的名字查不回同一条");
            assertEquals(entry.id(), ItemTable.byName(entry.name()).id());
        }
    }

    /** 堆叠上限是实测值：桶 16、水桶 1、钻石 64 —— 不是「物品一律 64」那种猜法。 */
    @Test
    void maxStackSizesAreMeasuredNotAssumed() {
        assertEquals(16, ItemTable.byName("minecraft:bucket").maxStack());
        assertEquals(1, ItemTable.byName("minecraft:water_bucket").maxStack());
        assertEquals(16, ItemTable.byName("minecraft:snowball").maxStack());
        assertEquals(1, ItemTable.byName("minecraft:bow").maxStack());
        assertEquals(64, ItemTable.byName("minecraft:diamond").maxStack());
        assertEquals(1, ItemTable.byName("minecraft:potion").maxStack());
    }

    /** 方块物品的判定来自 {@code instanceof BlockItem}，刷怪蛋的类名来自实现类本身。 */
    @Test
    void blockItemFlagAndClassComeFromTheJar() {
        assertTrue(ItemTable.byName("minecraft:stone").blockItem());
        assertTrue(ItemTable.byName("minecraft:grass_block").blockItem());
        assertEquals("BlockItem", ItemTable.byName("minecraft:stone").itemClass());
        assertFalse(ItemTable.byName("minecraft:diamond").blockItem(),
                "钻石不是 BlockItem，标成方块就错了");
        assertEquals("SpawnEggItem", ItemTable.byName("minecraft:zombie_spawn_egg").itemClass());
        long blocks = ItemTable.entries().stream().filter(ItemTable.Entry::blockItem).count();
        assertEquals(1025, blocks);
    }

    /** 输入框那条路：纯数字先当网络序号，其余先撞完整名，再前缀，再包含。 */
    @Test
    void matchHandlesIdsNamesAndPrefixes() {
        assertEquals(List.of("minecraft:diamond"), ItemTable.match("898", 5).stream()
                .map(ItemTable.Entry::name).toList());
        assertEquals("minecraft:diamond_block", ItemTable.match("minecraft:diamond_block", 5)
                .get(0).name());
        assertEquals("minecraft:diamond_block", ItemTable.match("diamond_block", 5).get(0).name());
        assertEquals(List.of("minecraft:diamond"), ItemTable.match("diamond", 5).stream()
                .map(ItemTable.Entry::name).toList(), "完整名字命中就不该再铺前缀结果");
        assertEquals("minecraft:netherite_sword", ItemTable.match("netherite_sw", 5).get(0).name());
        assertTrue(ItemTable.match("golden_", 5).stream()
                .allMatch(entry -> entry.path().startsWith("golden_")));
        assertTrue(ItemTable.match("zzz_no_such_item", 5).isEmpty());
        assertTrue(ItemTable.match("", 5).isEmpty());
        assertTrue(ItemTable.match("   ", 5).isEmpty());
    }

    /** 命中数要有上限，且大于一页时也真给得出这么多条（界面只铺一页）。 */
    @Test
    void matchStaysBounded() {
        List<ItemTable.Entry> capped = ItemTable.match("minecraft:", 10);
        assertEquals(10, capped.size());
        assertTrue(ItemTable.match("minecraft:", 500).size() <= 500);
    }

    /** 越界序号与不存在的名字都返回空，不返回「猜一条」。 */
    @Test
    void unknownLookupsYieldNothingInsteadOfAGuess() {
        assertNull(ItemTable.byId(-1));
        assertNull(ItemTable.byId(999_999));
        assertNull(ItemTable.byName("not_an_item"));
        assertNull(ItemTable.byName(""));
        assertNull(ItemTable.byName(null));
    }

    /** 界面读的那份 definition 现在跟着表走：堆叠上限是表里的，不再手写。 */
    @Test
    void itemRegistryDefinitionFollowsTheTable() {
        assertEquals(16, ItemRegistry.definition("minecraft:bucket").maxStack());
        assertEquals(1, ItemRegistry.definition("minecraft:water_bucket").maxStack());
        assertEquals("textures/item/diamond.png", ItemRegistry.definition("minecraft:diamond").texture());
        assertEquals("Iron Pickaxe", ItemRegistry.definition("minecraft:iron_pickaxe").displayName());
        // 表里没有的（mod 服的自定义物品）仍然能显示，只是按 64 摆着
        assertEquals(64, ItemRegistry.definition("mymod:custom_thing").maxStack());
    }

    /** ItemStack 的堆叠裁剪同样读表：往水桶里塞 8 个应当被削回 1。 */
    @Test
    void itemStackCutsToTheMeasuredLimit() {
        assertEquals(1, new ItemStack("minecraft:water_bucket", 8).count());
        assertEquals(64, new ItemStack("minecraft:diamond", 999).count());
        assertEquals(8, new ItemStack("minecraft:diamond", 8).count());
    }

    /** 回车添物品走的那条路：按顺序占第一个空槽。 */
    @Test
    void addFirstFreeTakesTheFirstEmptySlot() {
        PlayerInventory bag = new PlayerInventory();
        assertEquals(0, bag.addFirstFree(new ItemStack("minecraft:diamond", 4)));
        assertEquals(1, bag.addFirstFree(new ItemStack("minecraft:stone", 8)));
        bag.set(2, new ItemStack("minecraft:apple", 3));
        assertEquals(3, bag.addFirstFree(new ItemStack("minecraft:gold_ingot", 1)));
        assertEquals("minecraft:stone", bag.get(1).id());
    }

    /** 0-35 占满就说不下了，护甲与副手不会被悄悄用掉。 */
    @Test
    void addFirstFreeRefusesToTouchArmorOrOffhand() {
        PlayerInventory bag = new PlayerInventory();
        for (int index = PlayerInventory.HOTBAR_START; index <= PlayerInventory.MAIN_END; index++) {
            bag.set(index, new ItemStack("minecraft:stone", 1));
        }
        assertEquals(-1, bag.addFirstFree(new ItemStack("minecraft:dirt", 1)));
        assertTrue(bag.get(PlayerInventory.ARMOR_START).isEmpty());
        assertTrue(bag.get(PlayerInventory.OFFHAND).isEmpty());
    }
}
