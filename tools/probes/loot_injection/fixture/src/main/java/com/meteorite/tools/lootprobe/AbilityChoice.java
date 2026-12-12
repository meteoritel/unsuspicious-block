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

/** 只有铜锭受工具条件限制，铁锭始终参与抽取。 */
final class AbilityChoice extends LootModifier {
    static final MapCodec<AbilityChoice> CODEC = RecordCodecBuilder.mapCodec(instance ->
            codecStart(instance).apply(instance, AbilityChoice::new));
    private static final CanItemPerformAbility SHEARS = new CanItemPerformAbility(ItemAbilities.SHEARS_DIG);
    private static final int COPPER_WEIGHT = 1;
    private static final int IRON_WEIGHT = 3;

    private AbilityChoice(LootItemCondition[] conditions) {
        super(conditions);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        boolean copper = !SHEARS.test(context) && context.getRandom().nextInt(COPPER_WEIGHT + IRON_WEIGHT) < COPPER_WEIGHT;
        drops.add(new ItemStack(copper ? Items.COPPER_INGOT : Items.IRON_INGOT));
        return drops;
    }

    @Override
    public MapCodec<AbilityChoice> codec() {
        return CODEC;
    }
}
