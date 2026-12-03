package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.ArrayList;
import java.util.List;

/** 在真实 GLM 中对照同一筛选条件及权重的两种写法。 */
final class WeightedChoices extends LootModifier {
    static final MapCodec<WeightedChoices> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(Codec.BOOL.fieldOf("stream").forGetter(rule -> rule.stream))
            .and(ResourceLocation.CODEC.listOf().fieldOf("tables").forGetter(rule -> rule.tables))
            .and(Codec.INT.optionalFieldOf("copies", 1).forGetter(rule -> rule.copies))
            .apply(instance, WeightedChoices::new));

    private final boolean stream;
    private final List<ResourceLocation> tables;
    private final int copies;
    private final List<Reward> rewards;

    private WeightedChoices(LootItemCondition[] conditions, boolean stream, List<ResourceLocation> tables, int copies) {
        super(conditions);
        this.stream = stream;
        this.tables = List.copyOf(tables);
        this.copies = copies;
        var entries = new ArrayList<Reward>();
        for (int index = 0; index < copies * 2; index++) entries.add(new Reward(Items.APPLE, 1));
        entries.add(new Reward(Items.EMERALD, copies * 2));
        this.rewards = entries;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        var table = context.getQueriedLootTableId();
        boolean matches = stream ? tables.stream().anyMatch(id -> id.equals(table)) : containsTable(table);
        if (!matches) return drops;

        List<Reward> enabled = new ArrayList<>();
        for (Reward reward : rewards) {
            if (reward.weight() > 0) enabled.add(reward);
        }
        if (enabled.isEmpty()) return drops;

        double total = enabled.stream().mapToDouble(Reward::weight).sum();
        double roll = context.getRandom().nextDouble() * total;
        for (Reward reward : enabled) {
            roll -= reward.weight();
            if (roll < 0) {
                drops.add(new ItemStack(reward.item));
                break;
            }
        }
        return drops;
    }

    private boolean containsTable(ResourceLocation queried) {
        for (var id : tables) {
            if (id.equals(queried)) return true;
        }
        return false;
    }

    void setEmeraldWeight(double weight) {
        rewards.getLast().weight = weight;
    }

    @Override
    public MapCodec<WeightedChoices> codec() {
        return CODEC;
    }

    private static final class Reward {
        private final Item item;
        private double weight;

        private Reward(Item item, double weight) {
            this.item = item;
            this.weight = weight;
        }

        private double weight() {
            return weight;
        }
    }
}
