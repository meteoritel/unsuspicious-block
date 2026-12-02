package com.meteorite.unsuspiciousblock.platform.services;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.stream.Stream;

/**
 * 饰品栏查询 SPI--平台中立接口。
 * 由各平台实现：NeoForge 端走 Curios API，Fabric 端走 Trinkets API。
 * 当对应饰品模组未安装时，实现应让所有查询返回 false / 空流。
 */
public interface IAccessoryHelper {
    /** 装备必要条件依赖完整功能槽位查询。 */
    enum Equipped { PRESENT, ABSENT, UNAVAILABLE }

    /** 查询指定提供者的功能槽位，适配器缺失时保留未知。 */
    default Equipped equipped(String provider, Player player, Item item) {
        return Equipped.UNAVAILABLE;
    }


    // 判断玩家是否在饰品栏中装备了考古笔记；未安装饰品模组时返回 false
    boolean isJournalEquipped(Player player);

    // 判断玩家饰品栏是否装备了指定物品；未安装饰品模组时返回 false
    boolean isPresent(Player player, Item item);

    // 返回饰品栏所有已装备物品栈流，供 CarriedItems 统一扫描便携容器第一层
    Stream<ItemStack> streamEquippedStacks(Player player);
}
