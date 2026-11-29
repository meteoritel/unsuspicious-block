package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 平台已验证的修改器语义，未知实现也占据实际执行顺序中的位置。 */
public record LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, Operation operation,
                               float chance, List<ItemStack> items, @Nullable ResourceLocation child) {
    public LootModifierRule {
        conditions = List.copyOf(conditions);
        items = List.copyOf(items);
    }

    /** 修改器对产物的操作及子表的输出方式。 */
    public enum Operation {
        APPEND, REPLACE, APPEND_RAW_TABLE, APPEND_SPLIT_TABLE, UNKNOWN
    }
}
