package com.meteorite.unsuspiciousblock.core.item;

import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * 勉强粘好的胡萝卜——由上下两半胡萝卜与蜂蜜瓶拼合而成的彩蛋食物。
 * 食用后提供可观饱食度，满饱食度下亦可食用并附带短时幸运、急迫与生命恢复增益。
 */
public class BarelyGluedCarrotItem extends Item {

    private static final int NUTRITION = 6;
    private static final float SATURATION_MODIFIER = 0.6F;
    private static final int LUCK_DURATION_TICKS = 1200;
    private static final int HASTE_DURATION_TICKS = 300;
    private static final int REGEN_DURATION_TICKS = 300;
    private static final float GUARANTEED_EFFECT_CHANCE = 1.0F;

    private static final String DESC_KEY = "item.unsuspiciousblock.barely_glued_carrot.tooltip.desc";
    private static final String ALWAYS_EDIBLE_KEY = "item.unsuspiciousblock.barely_glued_carrot.tooltip.always_edible";

    /** 6 饥饿 / 7.2 饱和，满饱食度可食用，附带幸运 I、急迫 I 与生命恢复 I。 */
    public static final FoodProperties FOOD_PROPERTIES = new FoodProperties.Builder()
            .nutrition(NUTRITION)
            .saturationModifier(SATURATION_MODIFIER)
            .alwaysEdible()
            .effect(new MobEffectInstance(MobEffects.LUCK, LUCK_DURATION_TICKS, 0), GUARANTEED_EFFECT_CHANCE)
            .effect(new MobEffectInstance(MobEffects.DIG_SPEED, HASTE_DURATION_TICKS, 0), GUARANTEED_EFFECT_CHANCE)
            .effect(new MobEffectInstance(MobEffects.REGENERATION, REGEN_DURATION_TICKS, 0), GUARANTEED_EFFECT_CHANCE)
            .build();

    /** 构造勉强粘好的胡萝卜物品。 */
    public BarelyGluedCarrotItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(@NotNull ItemStack stack, @NotNull TooltipContext context,
                                @NotNull List<Component> tooltipLines, @NotNull TooltipFlag flag) {
        super.appendHoverText(stack, context, tooltipLines, flag);
        TooltipBuilder tooltip = new TooltipBuilder(tooltipLines);
        tooltip.intro(DESC_KEY);
        tooltip.bullet(ALWAYS_EDIBLE_KEY, TooltipBuilder.POSITIVE);
        tooltip.blank();
        tooltip.foodEffects(stack, context);
    }
}
