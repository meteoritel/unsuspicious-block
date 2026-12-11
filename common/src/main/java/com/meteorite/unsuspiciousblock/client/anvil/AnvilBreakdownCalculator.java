package com.meteorite.unsuspiciousblock.client.anvil;

import com.meteorite.unsuspiciousblock.client.anvil.AnvilBreakdown.EnchantChange;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/** 从已同步的菜单结果读取铁砧结算预览。 */
public final class AnvilBreakdownCalculator {
    private AnvilBreakdownCalculator() {}

    /** 结果槽非空时，从菜单费用和槽位差值生成预览。 */
    public static AnvilBreakdown calculate(AnvilMenu menu) {
        var target = menu.getSlot(AnvilMenu.INPUT_SLOT).getItem();
        var result = menu.getSlot(AnvilMenu.RESULT_SLOT).getItem();

        var before = EnchantmentHelper.getEnchantmentsForCrafting(target);
        var after = EnchantmentHelper.getEnchantmentsForCrafting(result);
        var enchantments = new LinkedHashSet<>(before.keySet());
        enchantments.addAll(after.keySet());
        var ordered = new ArrayList<>(enchantments);
        ordered.sort(Comparator.comparing(Holder<Enchantment>::getRegisteredName));

        var changes = new ArrayList<EnchantChange>();
        for (var enchantment : ordered) {
            int oldLevel = before.getLevel(enchantment);
            int newLevel = after.getLevel(enchantment);
            if (oldLevel != newLevel) {
                changes.add(new EnchantChange(enchantment, oldLevel, newLevel));
            }
        }

        int oldRepairCost = target.getOrDefault(DataComponents.REPAIR_COST, 0);
        int newRepairCost = result.getOrDefault(DataComponents.REPAIR_COST, 0);
        int restored = result.is(target.getItem()) && result.isDamageableItem()
                ? Math.max(0, target.getDamageValue() - result.getDamageValue()) : 0;
        var newName = Objects.equals(target.get(DataComponents.CUSTOM_NAME), result.get(DataComponents.CUSTOM_NAME))
                ? null : result.getHoverName();
        return new AnvilBreakdown(menu.getCost(), oldRepairCost, newRepairCost, restored, newName, List.copyOf(changes));
    }
}
