package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;

/** 验证同一随机值和独立随机值经过两个门槛时的互斥效果。 */
public final class RandomBranches extends LootModifier {
    static final MapCodec<RandomBranches> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(Codec.BOOL.fieldOf("independent").forGetter(rule -> rule.independent))
            .and(Codec.BOOL.optionalFieldOf("use_game_time", false).forGetter(rule -> rule.useGameTime))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("replacement").forGetter(rule -> rule.replacement))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("alternate").forGetter(rule -> rule.alternate))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("middle").forGetter(rule -> rule.middle))
            .apply(instance, RandomBranches::new));

    private final boolean independent;
    private final boolean useGameTime;
    private final Item replacement;
    private final Item alternate;
    private final Item middle;

    private RandomBranches(LootItemCondition[] conditions, boolean independent, boolean useGameTime, Item replacement,
                           Item alternate, Item middle) {
        super(conditions);
        this.independent = independent;
        this.useGameTime = useGameTime;
        this.replacement = replacement;
        this.alternate = alternate;
        this.middle = middle;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        double first = context.getRandom().nextDouble();
        if (first < 0.25) {
            double second = independent ? context.getRandom().nextDouble() : first;
            if (second < 0.75) {
                drops.clear();
                drops.add(new ItemStack(replacement));
            } else {
                drops.add(new ItemStack(alternate));
            }
        } else if (first < 0.75) {
            if (useGameTime && context.getLevel().getGameTime() < 0) return drops;
            drops.add(new ItemStack(middle));
        }
        return drops;
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
