package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.ItemAbilities;
import net.neoforged.neoforge.common.loot.CanItemPerformAbility;
import net.neoforged.neoforge.common.loot.LootModifier;

/** 用原生能力决定追加物，供声明中的等价布尔组合逐项对照。 */
final class AbilityRewards extends LootModifier {
    static final MapCodec<AbilityRewards> CODEC = RecordCodecBuilder.mapCodec(instance ->
            codecStart(instance).apply(instance, AbilityRewards::new));
    private static final CanItemPerformAbility SHEARS = new CanItemPerformAbility(ItemAbilities.SHEARS_DIG);

    private AbilityRewards(LootItemCondition[] conditions) {
        super(conditions);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        if (SHEARS.test(context)) {
            drops.add(new ItemStack(Items.GOLD_INGOT));
        } else {
            drops.add(new ItemStack(Items.EMERALD));
            drops.add(new ItemStack(Items.LAPIS_LAZULI));
            drops.add(new ItemStack(Items.REDSTONE));
        }
        drops.add(new ItemStack(Items.QUARTZ));
        return drops;
    }

    @Override
    public MapCodec<AbilityRewards> codec() {
        return CODEC;
    }
}
