package com.meteorite.tools.lootprobe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;

/** 在未知的世界条件后检查查询表，再尝试修改原掉落列表。 */
final class ScopeRecovery extends LootModifier {
    static final MapCodec<ScopeRecovery> CODEC = RecordCodecBuilder.mapCodec(
            instance -> codecStart(instance).apply(instance, ScopeRecovery::new));
    private static final String BLOCK_TABLE = "archaeology/scope_block";

    private ScopeRecovery(LootItemCondition[] conditions) {
        super(conditions);
    }

    @Override
    protected ObjectArrayList<ItemStack> doApply(ObjectArrayList<ItemStack> drops, LootContext context) {
        if (context.getLevel().isRaining()) return drops;
        ResourceLocation table = context.getQueriedLootTableId();
        if (!Tables.matches(table)) return drops;

        BlockState state = context.getParamOrNull(LootContextParams.BLOCK_STATE);
        if (table.getPath().startsWith(BLOCK_TABLE) && state == null) return drops;

        drops.set(0, new ItemStack(Items.EMERALD));
        return drops;
    }

    @Override
    public MapCodec<? extends IGlobalLootModifier> codec() {
        return CODEC;
    }

    private static final class Tables {
        private static final String TARGET_PREFIX = "archaeology/scope_";

        static boolean matches(ResourceLocation table) {
            return table.getPath().startsWith(TARGET_PREFIX);
        }
    }
}
