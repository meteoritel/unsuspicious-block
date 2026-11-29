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
import net.neoforged.neoforge.common.loot.LootModifier;

/** 以独立类型和字段名复现同上下文 raw 追加。 */
public class RenamedDraw extends LootModifier {
    static final MapCodec<RenamedDraw> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(ResourceKey.codec(Registries.LOOT_TABLE).fieldOf("source").forGetter(value -> value.source))
            .apply(instance, RenamedDraw::new));
    protected final ResourceKey<LootTable> source;

    RenamedDraw(LootItemCondition[] conditions, ResourceKey<LootTable> source) {
        super(conditions);
        this.source = source;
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
