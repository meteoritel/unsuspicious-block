package com.meteorite.unsuspiciousblock.client.anvil;

import com.meteorite.unsuspiciousblock.client.anvil.AnvilBreakdown.EnchantChange;
import com.meteorite.unsuspiciousblock.core.inventory.anvil.AnvilCosts;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.world.item.enchantment.Enchantment;

import java.util.ArrayList;
import java.util.List;

/** 将铁砧实际结算投影为猫之瞳的 Tooltip。 */
public final class AnvilBreakdownTooltipBuilder {
    private static final String TEXT = "unsuspiciousblock.container.anvil.reveal.";
    private static final Component COST_SEPARATOR = Component.literal(" · ");

    private AnvilBreakdownTooltipBuilder() {}

    /** 生成对应结果槽产物的总费用与可观察变更。 */
    public static List<Component> build(AnvilBreakdown breakdown) {
        var lines = new ArrayList<Component>();
        lines.add(Component.empty());
        lines.add(Component.translatable(TEXT + "header").withStyle(TooltipBuilder.TITLE));
        lines.add(Component.translatable(TEXT + "total", breakdown.total()).withStyle(TooltipBuilder.TITLE));
        if (breakdown.costs() != null) {
            appendCosts(lines, breakdown.costs());
        }

        if (breakdown.oldRepairCost() != breakdown.newRepairCost()) {
            lines.add(Component.translatable(TEXT + "repair_cost_change", breakdown.oldRepairCost(), breakdown.newRepairCost())
                    .withStyle(TooltipBuilder.LABEL));
        }
        if (breakdown.restoredDurability() > 0) {
            lines.add(Component.translatable(TEXT + "restored_durability", breakdown.restoredDurability())
                    .withStyle(TooltipBuilder.LABEL));
        }
        if (breakdown.newName() != null) {
            lines.add(Component.translatable(TEXT + "result_name", breakdown.newName()).withStyle(TooltipBuilder.LABEL));
        }
        if (!breakdown.changes().isEmpty()) {
            lines.add(Component.empty());
            lines.add(Component.translatable(TEXT + "enchant_changes").withStyle(TooltipBuilder.LABEL));
            for (var change : breakdown.changes()) {
                lines.add(enchantmentLine(change));
            }
        }
        return lines;
    }

    private static void appendCosts(List<Component> lines, AnvilCosts costs) {
        var parts = new ArrayList<Component>();
        if (costs.priorWork() != 0) {
            parts.add(Component.translatable(TEXT + "cost.prior_work", costs.priorWork()));
        }
        if (costs.rename() != 0) {
            parts.add(Component.translatable(TEXT + "cost.rename", costs.rename()));
        }
        if (costs.repair() != 0) {
            parts.add(Component.translatable(TEXT + "cost.repair", costs.repair()));
        }
        if (costs.enchantments() != 0) {
            parts.add(Component.translatable(TEXT + "cost.enchantments", costs.enchantments()));
        }
        long adjustment = costs.adjustment();
        if (adjustment != 0) {
            String signedAmount = (adjustment > 0 ? "+" : "−") + Math.abs(adjustment);
            parts.add(Component.translatable(TEXT + "cost.adjustment", signedAmount));
        }
        if (!parts.isEmpty()) {
            lines.add(ComponentUtils.formatList(parts, COST_SEPARATOR, part -> part).withStyle(TooltipBuilder.LABEL));
        }
    }

    private static Component enchantmentLine(EnchantChange change) {
        if (change.before() == 0) {
            return Component.literal("  + ").withStyle(TooltipBuilder.POSITIVE)
                    .append(Enchantment.getFullname(change.enchantment(), change.after()));
        }
        if (change.after() == 0) {
            return Component.literal("  − ").withStyle(TooltipBuilder.NEGATIVE)
                    .append(Enchantment.getFullname(change.enchantment(), change.before()));
        }
        var changeColor = change.after() > change.before() ? TooltipBuilder.POSITIVE : TooltipBuilder.NEGATIVE;
        return Component.literal("  ").append(change.enchantment().value().description().copy())
                .append(" ").append(Component.translatable("enchantment.level." + change.before()))
                .append(Component.literal(" → ").withStyle(changeColor))
                .append(Component.translatable("enchantment.level." + change.after()));
    }
}
