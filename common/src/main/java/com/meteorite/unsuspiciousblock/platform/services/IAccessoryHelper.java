package com.meteorite.unsuspiciousblock.platform.services;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.component.DataComponentMap;
import java.util.List;
import java.util.Optional;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.stream.Stream;

/**
 * 饰品栏查询 SPI--平台中立接口。
 * 由各平台实现：NeoForge 端走 Curios API，Fabric 端走 Trinkets API。
 * 便携携带查询在适配器缺失时返回空，佩戴资格与观测准入保留不可读状态。
 */
public interface IAccessoryHelper {
    /** 装备必要条件依赖完整功能槽位查询。 */
    enum Equipped { PRESENT, ABSENT, UNAVAILABLE }

    /** 功能槽的只读组件副本，槽地址用于区分多枚同种饰品。 */
    record WornSlot(String address, DataComponentMap components) {
        /** 在服务端同步脱离原栈，组件按 Minecraft 的不可变值约定读取。 */
        public static WornSlot capture(String address, ItemStack stack) {
            return new WornSlot(address, DataComponentMap.builder().addAll(stack.getComponents()).build());
        }
    }

    /** 仅查询有效功能槽。外层空表示库存不可读，空列表表示确认未佩戴。 */
    Optional<List<WornSlot>> wornSlots(String provider, Player player, ResourceLocation item);

    /** 按注册表 ID 核实直接佩戴，排除容器代理。 */
    default Equipped equipped(String provider, Player player, ResourceLocation item) {
        return wornSlots(provider, player, item)
                .map(slots -> slots.isEmpty() ? Equipped.ABSENT : Equipped.PRESENT)
                .orElse(Equipped.UNAVAILABLE);
    }

    /** 观测准入按全部常规槽查询，包括可能仍被外部效果读取的停用槽。 */
    Equipped presence(String provider, Player player, ResourceLocation item);

    // 判断玩家是否在饰品栏中装备了考古笔记；未安装饰品模组时返回 false
    boolean isJournalEquipped(Player player);

    // 判断玩家饰品栏是否装备了指定物品；未安装饰品模组时返回 false
    boolean isPresent(Player player, Item item);

    // 返回饰品栏所有已装备物品栈流，供 CarriedItems 统一扫描便携容器第一层
    Stream<ItemStack> streamEquippedStacks(Player player);
}
