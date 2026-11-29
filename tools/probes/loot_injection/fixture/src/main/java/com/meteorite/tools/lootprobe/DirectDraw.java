package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;

/** 直接实现 GLM，由 apply 决定条件和列表变换。 */
public record DirectDraw(LootItemCondition[] constraints, ResourceKey<LootTable> target) implements IGlobalLootModifier {
    static final MapCodec<DirectDraw> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            LOOT_CONDITIONS_CODEC.fieldOf("conditions").forGetter(DirectDraw::constraints),
            ResourceKey.codec(Registries.LOOT_TABLE).fieldOf("source").forGetter(DirectDraw::target)
    ).apply(instance, DirectDraw::new));

    @Override
    public ObjectArrayList<ItemStack> apply(ObjectArrayList<ItemStack> drops, LootContext context) {
        for (LootItemCondition condition : constraints) if (!condition.test(context)) return drops;
        var child = context.getResolver().lookupOrThrow(Registries.LOOT_TABLE).getOrThrow(target).value();
        child.getRandomItemsRaw(context, drops::add);
        return drops;
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
