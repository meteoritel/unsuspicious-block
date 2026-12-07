package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Entries;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress.Kind;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 目录首屏的拓扑、搜索与完成资格，可以在详情到达前独立读取。 */
public record CatalogIndexData(List<TableSummary> catalog, CatalogStructure structure,
                               Map<ResourceLocation, List<ResourceLocation>> itemVariants) {
    public CatalogIndexData {
        catalog = List.copyOf(catalog);
        itemVariants = Map.copyOf(itemVariants);
    }

    /** 单表导航、签发入口及静态详情的内容寻址键。 */
    public record TableSummary(ResourceLocation id, String type, ProjectionCoverage projectionCoverage,
                               boolean possibleUnlisted, boolean candidatesComplete, List<ResourceLocation> childTables,
                               @Nullable ResourceLocation initialEntry, String detailHash, List<ItemSummary> items) {
        public TableSummary {
            childTables = List.copyOf(childTables);
            items = List.copyOf(items);
        }

        /** 用当前公告恢复调用引用，索引正文可以按摘要跨代复用。 */
        public Entries invocations(long generation) {
            var preview = LootInvocationRef.forGeneration(generation, new LootInvocationAddress(Kind.PREVIEW, id, id, List.of()));
            var first = initialEntry == null ? preview : LootInvocationRef.forGeneration(
                    generation, new LootInvocationAddress(Kind.ENTRY, initialEntry, id, List.of()));
            return new Entries(first, preview, List.of());
        }

        /** 向现有目录视图提供只含静态摘要的占位条目。 */
        public TableDefinition preview() {
            return new TableDefinition(id, Component.translatableWithFallback(
                    LootTableNames.translationKey(id), LootTableNames.fallbackName(id)), type,
                    items.stream().map(ItemSummary::preview).toList(), EvaluationStatus.PENDING,
                    childTables, childTables.stream().map(ChildTableProbability::pending).toList(),
                    projectionCoverage, possibleUnlisted, Map.of(), new ModifierNotice.Summary(List.of(), 0));
        }

        /** 从权威静态候选派生标记及默认名称差异。 */
        public static TableSummary from(TableDefinition table, @Nullable ResourceLocation initialEntry,
                                        String detailHash, boolean candidatesComplete) {
            var items = table.items().stream().map(item -> new ItemSummary(item.signature(),
                    CatalogQueryIndex.hasDirectSource(item), CatalogQueryIndex.countsForCompletion(item),
                    item.origins(), customName(item.id(), item.displayName()))).toList();
            return new TableSummary(table.id(), table.type(), table.projectionCoverage(), table.possibleUnlisted(),
                    candidatesComplete, table.childTables(), initialEntry, detailHash, items);
        }
    }

    /** 签名包含物品 ID，一并用于搜索、显示与完成资格。 */
    public record ItemSummary(LootResultSignature signature, boolean hasDirectSource, boolean countsForCompletion,
                              Set<LootOriginKind> origins, @Nullable Component customName) {
        public ItemSummary {
            origins = Set.copyOf(origins);
        }

        /** 搜索及 JEI 反查使用签名关联的注册表 ID。 */
        public ResourceLocation itemId() {
            return signature.itemId();
        }

        /** 索引和详情统一从注册表派生默认名称。 */
        public ItemDefinition preview() {
            return new ItemDefinition(itemId(), displayName(itemId(), customName), null,
                    Probability.unknown(UnknownReason.NOT_SIMULATED), signature, List.of(), origins);
        }
    }

    /** 仅传输偏离默认物品名称的组件。 */
    public static @Nullable Component customName(ResourceLocation id, Component name) {
        return name.equals(displayName(id, null)) ? null : name;
    }

    /** 默认名在客户端按注册表读取，保留服务端提供的覆写名称。 */
    public static Component displayName(ResourceLocation id, @Nullable Component customName) {
        return customName == null ? BuiltInRegistries.ITEM.get(id).getDescription() : customName;
    }

    /** 无需静态详情即可按服务端的子树遍历顺序计算完成分母。 */
    public static List<ItemSummary> completionItems(Map<ResourceLocation, TableSummary> tables, ResourceLocation root) {
        var items = new LinkedHashMap<LootResultSignature, ItemSummary>();
        var seen = new HashSet<ResourceLocation>();
        var pending = new ArrayDeque<ResourceLocation>();
        pending.push(root);
        while (!pending.isEmpty()) {
            var id = pending.removeLast();
            if (!seen.add(id)) continue;
            var table = tables.get(id);
            if (table == null) continue;
            for (var item : table.items()) {
                if (item.countsForCompletion()) items.putIfAbsent(item.signature(), item);
            }
            pending.addAll(table.childTables().reversed());
        }
        return List.copyOf(items.values());
    }
}
