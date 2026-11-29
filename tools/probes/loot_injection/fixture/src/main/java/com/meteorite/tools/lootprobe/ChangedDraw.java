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

/** 磁盘行为与改名夹具相同，Mixin 改写运行行为。 */
public final class ChangedDraw extends RenamedDraw {
    static final MapCodec<ChangedDraw> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(ResourceKey.codec(Registries.LOOT_TABLE).fieldOf("source").forGetter(value -> value.source))
            .apply(instance, ChangedDraw::new));

    ChangedDraw(LootItemCondition[] conditions, ResourceKey<LootTable> source) {
        super(conditions, source);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        var table = context.getResolver().lookupOrThrow(Registries.LOOT_TABLE).getOrThrow(source).value();
        table.getRandomItemsRaw(context, drops::add);
        return drops;
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
