package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import java.util.AbstractMap;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 持有当代的静态表与完成资格，奖励查询可直接读取构代时的候选。 */
public final class CatalogQueryIndex extends AbstractMap<ResourceLocation, TableDefinition> {
    private final Map<ResourceLocation, TableDefinition> tables;
    private final Map<ResourceLocation, Completion> completions;

    /** 冻结静态表索引，并保留每个签名在子树中首次出现的条目。 */
    public CatalogQueryIndex(Map<ResourceLocation, TableDefinition> tables,
                             Function<ResourceLocation, Set<ResourceLocation>> permanentRemovals) {
        this.tables = Collections.unmodifiableMap(new LinkedHashMap<>(tables));
        Map<ResourceLocation, Completion> indexed = new LinkedHashMap<>();
        this.tables.keySet().forEach(id -> indexed.put(id, indexCompletion(id, permanentRemovals.apply(id))));
        this.completions = Map.copyOf(indexed);
    }

    /** 供奖励检查和目录索引编码共用同一签名集合及覆盖标记。 */
    public Completion completion(ResourceLocation tableId) {
        return completions.getOrDefault(tableId, Completion.MISSING);
    }

    /** 保留首次出现的展示条目，并提供去重后的签名集合。 */
    public record Completion(List<ItemDefinition> items, Set<LootResultSignature> signatures, boolean candidatesComplete,
                             Set<ResourceLocation> removedItems) {
        private static final Completion MISSING = new Completion(List.of(), Set.of(), false, Set.of());

        public Completion {
            items = List.copyOf(items);
            signatures = Collections.unmodifiableSet(new LinkedHashSet<>(signatures));
        }
    }

    /** 让静态目录的 Map 读取与完成索引使用同一份表定义。 */
    @Override
    public @NotNull Set<Entry<ResourceLocation, TableDefinition>> entrySet() {
        return tables.entrySet();
    }

    /** 以表 ID 定位静态目录成员。 */
    @Override
    public TableDefinition get(Object key) {
        return tables.get(key);
    }

    /** 入口校验只读取静态目录成员关系。 */
    @Override
    public boolean containsKey(Object key) {
        return tables.containsKey(key);
    }

    private Completion indexCompletion(ResourceLocation tableId, Set<ResourceLocation> removed) {
        var subtree = collectSubtree(tables, tableId, item -> countsForCompletion(item) && !removed.contains(item.id()));
        return new Completion(List.copyOf(subtree.items().values()), subtree.items().keySet(), subtree.complete(), removed);
    }

    /** 返回表及后代的展示条目，含运行时发现的物品。 */
    public static List<ItemDefinition> subtreeItems(Map<ResourceLocation, TableDefinition> tables,
                                                    ResourceLocation tableId) {
        return subtreeItems(tables, tableId, item -> true);
    }

    /** 无路径的候选和有直属路径的物品都属于当前表的网格与搜索。 */
    public static boolean hasDirectSource(ItemDefinition item) {
        return item.signature().similarInjectionSource() != null || item.acquisitionPaths().isEmpty()
                || item.acquisitionPaths().stream().anyMatch(path -> path.sourceChildTable() == null);
    }

    /** 返回表及后代的已声明签名，用于完成度和一次性奖励。 */
    public static List<ItemDefinition> completionItems(Map<ResourceLocation, TableDefinition> tables,
                                                       ResourceLocation tableId) {
        if (tables instanceof CatalogQueryIndex index) return index.completion(tableId).items();
        return subtreeItems(tables, tableId, CatalogQueryIndex::countsForCompletion);
    }

    /** 统一索引摘要与完成奖励的单条静态资格。 */
    public static boolean countsForCompletion(ItemDefinition item) {
        if (item.acquisitionPaths().isEmpty()) return item.origins().contains(LootOriginKind.STATIC);
        return (item.origins().contains(LootOriginKind.STATIC) || item.origins().contains(LootOriginKind.MOD_INTEGRATION))
                && item.acquisitionPaths().stream().anyMatch(LootAcquisitionPath::countsForCompletion);
    }

    /** 目录子树候选齐全时，已知签名集合可用于首次完成奖励。 */
    public static boolean completionCandidatesComplete(Map<ResourceLocation, TableDefinition> tables,
                                                        ResourceLocation tableId) {
        if (tables instanceof CatalogQueryIndex index) return index.completion(tableId).candidatesComplete();
        if (!tables.containsKey(tableId)) return false;
        Set<ResourceLocation> visited = new LinkedHashSet<>();
        ArrayDeque<ResourceLocation> pending = new ArrayDeque<>();
        pending.add(tableId);
        while (!pending.isEmpty()) {
            ResourceLocation id = pending.removeLast();
            if (!visited.add(id)) continue;
            TableDefinition table = tables.get(id);
            if (table == null || !table.projectionCoverage().candidatesComplete()) return false;
            pending.addAll(table.childTables());
        }
        return true;
    }

    private static List<ItemDefinition> subtreeItems(Map<ResourceLocation, TableDefinition> tables,
                                                     ResourceLocation tableId, Predicate<ItemDefinition> include) {
        return List.copyOf(collectSubtree(tables, tableId, include).items().values());
    }

    private static Subtree collectSubtree(Map<ResourceLocation, TableDefinition> tables, ResourceLocation tableId,
                                           Predicate<ItemDefinition> include) {
        Map<LootResultSignature, ItemDefinition> items = new LinkedHashMap<>();
        Set<ResourceLocation> visited = new LinkedHashSet<>();
        ArrayDeque<ResourceLocation> pending = new ArrayDeque<>();
        pending.add(tableId);
        boolean complete = true;
        while (!pending.isEmpty()) {
            ResourceLocation id = pending.removeLast();
            if (!visited.add(id)) continue;
            TableDefinition table = tables.get(id);
            if (table == null) {
                complete = false;
                continue;
            }
            complete &= table.projectionCoverage().candidatesComplete();
            for (ItemDefinition item : table.items()) {
                if (include.test(item)) items.putIfAbsent(item.signature(), item);
            }
            pending.addAll(table.childTables().reversed());
        }
        return new Subtree(items, complete);
    }

    private record Subtree(Map<LootResultSignature, ItemDefinition> items, boolean complete) {}
}
