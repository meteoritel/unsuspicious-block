package com.meteorite.unsuspiciousblock.client.tooltip;

import com.meteorite.unsuspiciousblock.core.effect.ModEffects;
import com.meteorite.unsuspiciousblock.core.potion.ModPotions;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PotionItem;
import net.minecraft.world.item.alchemy.PotionContents;

import java.util.List;

/** 在原版灵猫药水的效果提示后补充静音说明。 */
public final class PurrmintPotionTooltip {
    private static final int STRONG_AMPLIFIER = 1;
    private static final String KEY_SILENCE_BASE = "item.unsuspiciousblock.purrmint_potion.tooltip.silence_base";
    private static final String KEY_SILENCE_STRONG = "item.unsuspiciousblock.purrmint_potion.tooltip.silence_strong";

    private PurrmintPotionTooltip() {
    }

    /** 按当前药水栈包含的喵步等级追加对应的静音与防幽匿提示行。 */
    public static void appendSilenceHint(ItemStack stack, List<Component> tooltipComponents) {
        if (!(stack.getItem() instanceof PotionItem)) {
            return;
        }

        PotionContents contents = stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
        if (!ModPotions.isPurrmint(contents)) {
            return;
        }

        TooltipBuilder tooltip = new TooltipBuilder(tooltipComponents);
        for (MobEffectInstance effect : contents.getAllEffects()) {
            if (effect.is(ModEffects.CATFOOTED) && effect.getAmplifier() >= STRONG_AMPLIFIER) {
                tooltip.bullet(KEY_SILENCE_STRONG, TooltipBuilder.ACCENT);
                return;
            }
        }
        tooltip.bullet(KEY_SILENCE_BASE, TooltipBuilder.POSITIVE);
    }
}
