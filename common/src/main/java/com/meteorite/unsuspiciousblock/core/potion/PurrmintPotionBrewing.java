package com.meteorite.unsuspiciousblock.core.potion;

import com.meteorite.unsuspiciousblock.core.item.ModItems;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.alchemy.Potions;

/** 灵猫药水在原版酿造表中的配方声明。 */
public final class PurrmintPotionBrewing {
    private PurrmintPotionBrewing() {
    }

    /** 在物品和药水注册完成后，把三条药水转换加入当前酿造表。 */
    public static void register(PotionBrewing.Builder builder) {
        builder.addMix(Potions.AWKWARD, ModItems.PURRMINT, ModPotions.PURRMINT);
        builder.addMix(ModPotions.PURRMINT, Items.REDSTONE, ModPotions.LONG_PURRMINT);
        builder.addMix(ModPotions.PURRMINT, Items.GLOWSTONE_DUST, ModPotions.STRONG_PURRMINT);
    }
}
