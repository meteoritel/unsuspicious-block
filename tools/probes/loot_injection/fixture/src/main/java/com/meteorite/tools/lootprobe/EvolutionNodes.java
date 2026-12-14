package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryType;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctionType;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 同一类 Codec 在不同注册命名空间产生真实条目与栈变换。 */
final class EvolutionNodes {
    private EvolutionNodes() {}

    static void register(String namespace, BiConsumer<String, LootPoolEntryType> entries,
                         BiConsumer<String, LootItemFunctionType<?>> functions) {
        for (String kind : List.of("open", "child")) {
            var id = ResourceLocation.fromNamespaceAndPath(namespace, kind);
            MapCodec<Output> codec = ResourceLocation.CODEC.fieldOf("target").xmap(
                    target -> new Output(id, target), output -> output.target);
            entries.accept(kind, new LootPoolEntryType(codec));
        }
        for (String kind : List.of("count", "preserve", "replace", "drift", "unidentified")) {
            var id = ResourceLocation.fromNamespaceAndPath(namespace, kind);
            MapCodec<Transform> codec = RecordCodecBuilder.mapCodec(instance -> instance.group(
                    Codec.INT.fieldOf("amount").forGetter(Transform::amount),
                    ResourceLocation.CODEC.fieldOf("loot_table").forGetter(Transform::table)
            ).apply(instance, (amount, table) -> new Transform(id, amount, table)));
            functions.accept(kind, new LootItemFunctionType<>(codec));
        }
    }

    private static List<ItemStack> draw(ResourceLocation table, LootContext context) {
        var key = ResourceKey.create(Registries.LOOT_TABLE, table);
        var child = context.getLevel().getServer().reloadableRegistries().getLootTable(key);
        var items = new ArrayList<ItemStack>();
        child.getRandomItemsRaw(context, items::add);
        return items;
    }

    private static final class Output extends LootPoolSingletonContainer {
        private final ResourceLocation id;
        private final ResourceLocation target;

        Output(ResourceLocation id, ResourceLocation target) {
            super(1, 0, List.of(), List.of());
            this.id = id;
            this.target = target;
        }

        @Override
        public LootPoolEntryType getType() {
            return BuiltInRegistries.LOOT_POOL_ENTRY_TYPE.get(id);
        }

        @Override
        protected void createItemStack(Consumer<ItemStack> output, LootContext context) {
            if (id.getPath().equals("open")) {
                output.accept(new ItemStack(BuiltInRegistries.ITEM.get(target)));
            } else {
                draw(target, context).forEach(output);
            }
        }
    }

    private record Transform(ResourceLocation id, int amount, ResourceLocation table) implements LootItemFunction {
        @Override
        public LootItemFunctionType<?> getType() {
            return BuiltInRegistries.LOOT_FUNCTION_TYPE.get(id);
        }

        @Override
        public ItemStack apply(ItemStack stack, LootContext context) {
            if (id.getPath().equals("replace")) {
                var items = draw(table, context);
                return items.isEmpty() ? stack : items.getFirst();
            }
            if (id.getPath().equals("count")) stack.setCount(amount);
            return stack;
        }
    }
}
