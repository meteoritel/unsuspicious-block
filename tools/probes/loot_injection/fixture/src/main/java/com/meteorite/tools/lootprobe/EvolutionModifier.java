package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.ArrayList;

/** 真实掉落和声明各自独立实现删除、补回和按资格选一。 */
final class EvolutionModifier extends LootModifier {
    static final MapCodec<EvolutionModifier> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
            .and(Codec.STRING.fieldOf("action").forGetter(modifier -> modifier.action))
            .apply(instance, EvolutionModifier::new));
    private final String action;

    private EvolutionModifier(LootItemCondition[] conditions, String action) {
        super(conditions);
        this.action = action;
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        var random = context.getRandom();
        switch (action) {
            case "remove", "restore" -> {
                drops.removeIf(stack -> stack.is(Items.APPLE));
                if (action.equals("restore")) drops.add(new ItemStack(Items.APPLE));
            }
            case "fixed" -> drops.add(new ItemStack(random.nextFloat() < 0.5F && random.nextInt(4) != 0
                    ? Items.APPLE : Items.BONE));
            case "sparse" -> {
                int apple = random.nextBoolean() ? 2 : 0;
                int quartz = random.nextBoolean() ? 3 : 0;
                int ticket = random.nextInt(1 + apple + quartz);
                drops.add(new ItemStack(ticket < apple ? Items.APPLE : ticket < apple + quartz ? Items.QUARTZ : Items.BONE));
            }
            case "equal" -> {
                var candidates = new ArrayList<ItemStack>();
                for (int i = 0; i < 20; i++) {
                    if (random.nextFloat() < 0.5F) candidates.add(new ItemStack(i == 0 ? Items.APPLE : Items.BONE));
                }
                if (!candidates.isEmpty()) drops.add(candidates.get(random.nextInt(candidates.size())));
            }
            default -> throw new IllegalArgumentException(action);
        }
        return drops;
    }

    @Override
    public MapCodec<EvolutionModifier> codec() {
        return CODEC;
    }
}
