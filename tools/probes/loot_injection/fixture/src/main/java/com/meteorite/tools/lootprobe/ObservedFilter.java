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

/** 验证读取与删除使用不同物品，且只影响前序列表中匹配的栈。 */
public final class ObservedFilter extends LootModifier {
    static final MapCodec<ObservedFilter> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("marker").forGetter(value -> value.marker))
            .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("rejected").forGetter(value -> value.rejected))
            .apply(instance, ObservedFilter::new));
    private final Item marker;
    private final Item rejected;

    private ObservedFilter(LootItemCondition[] conditions, Item marker, Item rejected) {
        super(conditions);
        this.marker = marker;
        this.rejected = rejected;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        Item observed = this.marker;
        Item removed = this.rejected;
        if (drops.stream().anyMatch(stack -> stack.is(observed))) drops.removeIf(stack -> stack.is(removed));
        return drops;
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }
}
