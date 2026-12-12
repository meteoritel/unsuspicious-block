package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.util.Optional;

/** 子表使用独立上下文，声明只提供调用方式，模拟时工具保持未绑定。 */
final class FreshDraw extends RenamedDraw {
    static final MapCodec<FreshDraw> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(ResourceKey.codec(Registries.LOOT_TABLE).fieldOf("source").forGetter(draw -> draw.source))
            .apply(instance, FreshDraw::new));

    private FreshDraw(LootItemCondition[] conditions, ResourceKey<LootTable> source) {
        super(conditions, source);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        var params = new LootParams.Builder(context.getLevel()).create(LootContextParamSets.EMPTY);
        var fresh = new LootContext.Builder(params).withOptionalRandomSource(context.getRandom()).create(Optional.empty());
        return super.doApply(drops, fresh);
    }

    @Override
    public MapCodec<FreshDraw> codec() {
        return CODEC;
    }
}
