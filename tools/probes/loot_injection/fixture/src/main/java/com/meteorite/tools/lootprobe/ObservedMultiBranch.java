package com.meteorite.tools.lootprobe;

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

/** 验证同一输入上的多个列表读取与互斥结果路径。 */
public final class ObservedMultiBranch extends LootModifier {
    static final MapCodec<ObservedMultiBranch> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("first").forGetter(value -> value.first))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("second").forGetter(value -> value.second))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("both").forGetter(value -> value.both))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("firstOnly").forGetter(value -> value.firstOnly))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("secondOnly").forGetter(value -> value.secondOnly))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("neither").forGetter(value -> value.neither))
            .apply(instance, ObservedMultiBranch::new));

    private final Item first;
    private final Item second;
    private final Item both;
    private final Item firstOnly;
    private final Item secondOnly;
    private final Item neither;

    private ObservedMultiBranch(LootItemCondition[] conditions, Item first, Item second,
                                Item both, Item firstOnly, Item secondOnly, Item neither) {
        super(conditions);
        this.first = first;
        this.second = second;
        this.both = both;
        this.firstOnly = firstOnly;
        this.secondOnly = secondOnly;
        this.neither = neither;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        if (drops.stream().anyMatch(stack -> stack.is(this.first))) {
            if (drops.stream().anyMatch(stack -> stack.is(this.second))) {
                drops.clear();
                drops.add(new ItemStack(this.both));
            } else {
                drops.clear();
                drops.add(new ItemStack(this.firstOnly));
            }
        } else if (drops.stream().anyMatch(stack -> stack.is(this.second))) {
            drops.clear();
            drops.add(new ItemStack(this.secondOnly));
        } else {
            drops.clear();
            drops.add(new ItemStack(this.neither));
        }
        return drops;
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
