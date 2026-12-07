package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.ItemSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.TableSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.stream.Collectors;

/** 将一次目录提交的摘要与本地查询索引绑定，所有查询共享同一批摘要对象。 */
final class JournalCatalogIndex {
    static final JournalCatalogIndex EMPTY = new JournalCatalogIndex(new CatalogIndexData(List.of(), CatalogStructure.empty(), Map.of()));

    private final CatalogIndexData data;
    private final SequencedMap<ResourceLocation, TableSummary> tables;
    private final Map<ResourceLocation, List<ItemSummary>> directItems;
    private final Map<ResourceLocation, Map<ResourceLocation, List<LootResultSignature>>> itemTables;
    private final Map<ResourceLocation, Set<LootResultSignature>> completion;

    JournalCatalogIndex(CatalogIndexData data) {
        this.data = data;
        var byId = new LinkedHashMap<ResourceLocation, TableSummary>();
        var direct = new HashMap<ResourceLocation, List<ItemSummary>>();
        var byItem = new HashMap<ResourceLocation, Map<ResourceLocation, List<LootResultSignature>>>();
        for (var table : data.catalog()) {
            byId.put(table.id(), table);
            var items = table.items().stream().filter(ItemSummary::hasDirectSource).toList();
            direct.put(table.id(), items);
            for (var item : items) {
                byItem.computeIfAbsent(item.itemId(), ignored -> new HashMap<>())
                        .computeIfAbsent(table.id(), ignored -> new ArrayList<>()).add(item.signature());
            }
        }
        tables = Collections.unmodifiableSequencedMap(byId);
        directItems = Map.copyOf(direct);
        byItem.replaceAll((item, candidates) -> {
            candidates.replaceAll((table, signatures) -> List.copyOf(signatures));
            return Map.copyOf(candidates);
        });
        itemTables = Map.copyOf(byItem);
        var required = new HashMap<ResourceLocation, Set<LootResultSignature>>();
        for (var id : tables.keySet()) {
            required.put(id, CatalogIndexData.completionItems(tables, id).stream()
                    .map(ItemSummary::signature).collect(Collectors.toUnmodifiableSet()));
        }
        completion = Map.copyOf(required);
    }

    CatalogStructure structure() {
        return data.structure();
    }

    SequencedMap<ResourceLocation, TableSummary> tables() {
        return tables;
    }

    List<ItemSummary> directItems(ResourceLocation table) {
        return directItems.getOrDefault(table, List.of());
    }

    Map<ResourceLocation, List<LootResultSignature>> itemTables(ResourceLocation item) {
        return itemTables.getOrDefault(item, Map.of());
    }

    Set<LootResultSignature> completion(ResourceLocation table) {
        return completion.getOrDefault(table, Set.of());
    }

    List<ItemSummary> subtreeItems(ResourceLocation table) {
        var items = new LinkedHashMap<LootResultSignature, ItemSummary>();
        var visited = new HashSet<ResourceLocation>();
        var pending = new ArrayDeque<ResourceLocation>();
        pending.add(table);
        while (!pending.isEmpty()) {
            var id = pending.removeLast();
            if (!visited.add(id)) continue;
            var summary = tables.get(id);
            if (summary == null) continue;
            for (var item : summary.items()) items.putIfAbsent(item.signature(), item);
            pending.addAll(summary.childTables().reversed());
        }
        return List.copyOf(items.values());
    }
}
