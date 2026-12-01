package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.Collections;

/** 使用外层条件约束的未知操作验证声明作用域。 */
final class DeclarationScope extends LootModifier {
    static final MapCodec<DeclarationScope> CODEC =
            RecordCodecBuilder.mapCodec(instance -> codecStart(instance).apply(instance, DeclarationScope::new));

    private DeclarationScope(LootItemCondition[] conditions) {
        super(conditions);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        Collections.reverse(drops);
        drops.add(new ItemStack(Items.APPLE));
        return drops;
    }

    @Override
    public MapCodec<DeclarationScope> codec() {
        return CODEC;
    }
}
