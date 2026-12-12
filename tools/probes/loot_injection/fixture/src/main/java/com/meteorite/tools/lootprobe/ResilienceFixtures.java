package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.Collections;
import java.util.function.Supplier;

/** 在已知表范围内分别验证未知追加、破坏和结构部件条件。 */
final class ResilienceFixtures {
    private ResilienceFixtures() {}

    static final class Append extends LootModifier {
        static final MapCodec<Append> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
                .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(rule -> rule.item))
                .apply(instance, Append::new));
        private final Item item;

        private Append(LootItemCondition[] conditions, Item item) {
            super(conditions);
            this.item = item;
        }

        @Override
        protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
            if (CompatibilityCondition.TABLE.equals(context.getQueriedLootTableId())) {
                CompatibilityCondition.count("apply");
            }
            ObjectArrayList<ItemStack> alias = drops;
            if (context.getLevel().getGameTime() >= 0) append(alias);
            return drops;
        }

        private void append(ObjectArrayList<ItemStack> drops) {
            Supplier<Item> supplier = () -> item;
            drops.add(new ItemStack(supplier.get()));
        }

        @Override
        public MapCodec<Append> codec() { return CODEC; }
    }

    static final class Rewrite extends LootModifier {
        static final MapCodec<Rewrite> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
                .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(rule -> rule.item))
                .apply(instance, Rewrite::new));
        private final Item item;

        private Rewrite(LootItemCondition[] conditions, Item item) {
            super(conditions);
            this.item = item;
        }

        @Override
        protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
            Collections.reverse(drops);
            drops.clear();
            drops.add(new ItemStack(item));
            return drops;
        }

        @Override
        public MapCodec<Rewrite> codec() { return CODEC; }
    }

    static final class Piece extends LootModifier {
        static final MapCodec<Piece> CODEC = RecordCodecBuilder.mapCodec(instance -> codecStart(instance)
                .and(BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(rule -> rule.item))
                .apply(instance, Piece::new));
        private final Item item;

        private Piece(LootItemCondition[] conditions, Item item) {
            super(conditions);
            this.item = item;
        }

        @Override
        protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
            var origin = context.getParamOrNull(LootContextParams.ORIGIN);
            if (origin != null && context.getLevel().structureManager()
                    .getStructureWithPieceAt(BlockPos.containing(origin), StructureTags.VILLAGE).isValid()) {
                drops.add(new ItemStack(item));
            }
            return drops;
        }

        @Override
        public MapCodec<Piece> codec() { return CODEC; }
    }

    static final class WorldReplacement extends LootModifier {
        static final MapCodec<WorldReplacement> CODEC = RecordCodecBuilder.mapCodec(
                instance -> codecStart(instance).apply(instance, WorldReplacement::new));

        private WorldReplacement(LootItemCondition[] conditions) {
            super(conditions);
        }

        @Override
        protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
            if (!context.getLevel().isRaining()) {
                drops.clear();
                drops.add(new ItemStack(Items.DIAMOND));
            }
            return drops;
        }

        @Override
        public MapCodec<WorldReplacement> codec() { return CODEC; }
    }
}
