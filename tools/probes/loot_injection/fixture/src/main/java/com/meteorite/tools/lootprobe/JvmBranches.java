package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;

/** 用固定字段计算和一次有界抽取交叉核对 JVM 分支与实际掉落。 */
final class JvmBranches extends LootModifier {
    static final MapCodec<JvmBranches> CODEC = RecordCodecBuilder.mapCodec(instance ->
            codecStart(instance).apply(instance, JvmBranches::new));
    private static int selector;
    private int counter;

    private JvmBranches(LootItemCondition[] conditions) {
        super(conditions);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        counter = 5;
        counter = counter + 2;
        selector = counter * 3;
        switch (selector) {
            case 7 -> drops.add(new ItemStack(Items.BRICK));
            case 21 -> {
                switch (context.getRandom().nextInt(4)) {
                    case 0, 1 -> drops.add(new ItemStack(Items.APPLE));
                    case 2 -> drops.add(new ItemStack(Items.EMERALD));
                    default -> { }
                }
            }
            case 900 -> drops.add(new ItemStack(Items.GOLD_INGOT));
            default -> drops.add(new ItemStack(Items.DIAMOND));
        }
        return drops;
    }

    @Override
    public MapCodec<JvmBranches> codec() {
        return CODEC;
    }
}
