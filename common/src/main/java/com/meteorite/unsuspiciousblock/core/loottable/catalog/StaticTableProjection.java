package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * 单张战利品表展开引用后的原生静态候选，供目录构建时合并声明注入。
 *
 * @param items       展平后的物品条目，按物品 id 与签名稳定排序
 */
public record StaticTableProjection(String declaredType, List<ItemDefinition> items, Set<ResourceLocation> foldedItems,
                                    List<ChildEntrance> entrances, ProjectionCoverage coverage) {
    public StaticTableProjection {
        items = List.copyOf(items);
        foldedItems = Set.copyOf(foldedItems);
        entrances = List.copyOf(entrances);
    }

    /** 从宿主到首个保留子表的一条调用链，保留完整入口门槛。 */
    public record ChildEntrance(ResourceLocation id, List<LootConditionInfo> conditions, LuckGate luck, boolean luckAffected,
                                @Nullable String modifierSource) {
        public ChildEntrance {
            conditions = List.copyOf(conditions);
        }

        public ChildEntrance(ResourceLocation id, List<LootConditionInfo> conditions, LuckGate luck, boolean luckAffected) {
            this(id, conditions, luck, luckAffected, null);
        }
    }
}
