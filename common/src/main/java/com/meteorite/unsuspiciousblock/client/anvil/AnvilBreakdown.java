package com.meteorite.unsuspiciousblock.client.anvil;

import com.meteorite.unsuspiciousblock.core.inventory.anvil.AnvilCosts;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.enchantment.Enchantment;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 菜单给出的总费用，以及输入目标与实际产物之间的可观察差值。 */
public record AnvilBreakdown(int total, @Nullable AnvilCosts costs, int oldRepairCost, int newRepairCost,
                             int restoredDurability, @Nullable Component newName, List<EnchantChange> changes) {

    /** 记录一个附魔在结算前后的级别，零级表示该栈没有该附魔。 */
    public record EnchantChange(Holder<Enchantment> enchantment, int before, int after) {}
}
