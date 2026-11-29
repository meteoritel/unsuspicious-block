package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.List;
import java.util.Random;

/** 验证固定种子在命中门槛后使用同一随机流选择有序候选。 */
public final class SeededSelection extends LootModifier {
    static final MapCodec<SeededSelection> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(Codec.LONG.fieldOf("seed").forGetter(rule -> rule.seed))
            .and(Codec.FLOAT.fieldOf("threshold").forGetter(rule -> rule.threshold))
            .and(ResourceLocation.CODEC.listOf().fieldOf("tables").forGetter(rule -> rule.tables))
            .and(BuiltInRegistries.ITEM.byNameCodec().listOf().fieldOf("candidates").forGetter(rule -> rule.candidates))
            .apply(instance, SeededSelection::new));

    private final long seed;
    private final float threshold;
    private final List<ResourceLocation> tables;
    private final List<Item> candidates;

    private SeededSelection(LootItemCondition[] conditions, long seed, float threshold,
                            List<ResourceLocation> tables, List<Item> candidates) {
        super(conditions);
        this.seed = seed;
        this.threshold = threshold;
        this.tables = List.copyOf(tables);
        this.candidates = List.copyOf(candidates);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        ResourceLocation table = context.getQueriedLootTableId();
        if (!accepts(table) || !tables.contains(table)) return drops;
        if (context.getParamOrNull(LootContextParams.ORIGIN) == null
                || context.getParamOrNull(LootContextParams.DAMAGE_SOURCE) != null
                || context.getParamOrNull(LootContextParams.THIS_ENTITY) instanceof FishingHook) return drops;
        Item selected = select(seed, threshold);
        if (selected == null) return drops;
        drops.clear();
        drops.add(new ItemStack(selected));
        return drops;
    }

    private static boolean accepts(ResourceLocation table) {
        return table.getPath().startsWith("archaeology/seeded_");
    }

    private Item select(long seed, float threshold) {
        var random = new Random(seed);
        if (random.nextFloat() >= threshold || candidates.isEmpty()) return null;
        return candidates.get(random.nextInt(candidates.size()));
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
