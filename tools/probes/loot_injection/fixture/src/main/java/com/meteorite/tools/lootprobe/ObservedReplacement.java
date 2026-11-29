package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;

/** 复核前序列表判断与非空替换的组合。 */
public final class ObservedReplacement extends LootModifier {
    static final MapCodec<ObservedReplacement> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(value -> value.item))
            .and(ResourceKey.codec(Registries.LOOT_TABLE).fieldOf("source").forGetter(value -> value.source))
            .apply(instance, ObservedReplacement::new));

    private final Item item;
    private final ResourceKey<LootTable> source;

    private ObservedReplacement(LootItemCondition[] conditions, Item item, ResourceKey<LootTable> source) {
        super(conditions);
        this.item = item;
        this.source = source;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        if (!context.hasParam(LootContextParams.ORIGIN) || context.hasParam(LootContextParams.DAMAGE_SOURCE)) return drops;
        if (drops.stream().noneMatch(stack -> stack.is(this.item))) return drops;
        var replacement = new ObjectArrayList<ItemStack>();
        var table = context.getResolver().lookupOrThrow(Registries.LOOT_TABLE).getOrThrow(source).value();
        table.getRandomItemsRaw(context, replacement::add);
        return replacement.isEmpty() ? drops : replacement;
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
