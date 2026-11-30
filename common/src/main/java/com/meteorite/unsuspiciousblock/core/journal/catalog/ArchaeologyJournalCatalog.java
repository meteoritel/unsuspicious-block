package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootDebugMode;
import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingRules;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionPreviewContext;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableNames;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableProjector;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootTableReferenceGraph;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.ResourceAnalysis;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.signature.SignatureExcludedComponents;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 考古笔记目录加载器——基于引用图构建收录闭包与引用层级，并按声明类型分类。
 * <p>
 * 引用关系的唯一权威是 {@link LootTableReferenceGraph}：直接子表、可达集、循环集合
 * 与子树遍历都从图取出，本类不再自行扫描 JSON 或实现环检测。
 */
public final class ArchaeologyJournalCatalog {

    private ArchaeologyJournalCatalog() {
    }

    /** 沿收录根表投影生效表，保留收录根表的独立分类入口。 */
    static LoadResult load(long generation, ResourceAnalysis resources, HolderLookup.Provider registries,
                           LootFunctionPreviewContext previewContext, LootTrackingRules rules,
                           SignatureExcludedComponents signatureExclusions) {
        LootTableReferenceGraph referenceGraph = resources.graph();
        LootTableSourceSnapshot sourceSnapshot = resources.sources();
        Set<ResourceLocation> trackedRoots = new LinkedHashSet<>();
        Set<ResourceLocation> excluded = new LinkedHashSet<>();
        for (ResourceLocation tableId : referenceGraph.nodes()) {
            if (!LootDebugMode.allows(tableId)) {
                excluded.add(tableId);
            } else if (rules.isRootCandidate(tableId)) {
                trackedRoots.add(tableId);
            }
        }

        Set<ResourceLocation> initialClosure = referenceGraph.reachableFrom(trackedRoots, excluded);
        Set<ResourceLocation> cycleTables = new LinkedHashSet<>();
        for (var component : referenceGraph.nativeCyclesIn(initialClosure)) {
            cycleTables.addAll(component);
        }
        excluded.addAll(cycleTables);
        Set<ResourceLocation> validClosure = referenceGraph.reachableFrom(trackedRoots, excluded);

        // 编译每张表的上下文无关语义，再由投影器沿 JSON 引用把它们链接成静态投影；
        // 安装只读预览上下文使编译期和注入声明期也能展开数据包中的 reference 条件
        var batch = LootFunctionDescriptions.withPreviewContext(previewContext,
                () -> resources.compiler().compile(validClosure));
        var compiledTables = batch.tables();
        CatalogTopology topology = CatalogTopology.build(trackedRoots, compiledTables.keySet(),
                referenceGraph, sourceSnapshot, resources.injectionEdges());
        LootTableProjector projector = new LootTableProjector(compiledTables, excluded, batch.failures().keySet(),
                topology, registries,
                previewContext, signatureExclusions, resources.conditionDescriptions());

        // 按表 id 排序遍历，保持与原解析路径一致的展示名登记顺序
        List<ResourceLocation> orderedTables = new ArrayList<>(validClosure);
        orderedTables.sort(Comparator.comparing(ResourceLocation::toString));

        LinkedHashMap<ResourceLocation, TableDefinition> tables = new LinkedHashMap<>();
        Map<ResourceLocation, Set<ResourceLocation>> foldedItems = new LinkedHashMap<>();
        Map<ResourceLocation, List<StaticTableProjection.ChildEntrance>> entrances = new LinkedHashMap<>();
        for (ResourceLocation tableId : orderedTables) {
            if (!compiledTables.containsKey(tableId)) continue;
            Component displayName = Component.translatableWithFallback(
                    LootTableNames.translationKey(tableId), LootTableNames.fallbackName(tableId));
            StaticTableProjection projection = projector.project(tableId);
            entrances.put(tableId, projection.entrances());
            if (!projection.foldedItems().isEmpty()) foldedItems.put(tableId, projection.foldedItems());
            var children = topology.view(tableId).children();
            tables.put(tableId, new TableDefinition(tableId, displayName, projection.declaredType(),
                    projection.items(), EvaluationStatus.PENDING, children,
                    children.stream().map(ChildTableProbability::pending).toList(), false, Map.of(),
                    resources.rules().notices(tableId)));
        }
        Map<ResourceLocation, List<DeclaredLootInjection>> declarations = new LinkedHashMap<>();
        tables.keySet().forEach(id -> declarations.put(id, resources.rules().items(id, signatureExclusions)));
        Map<ResourceLocation, ExpandedTable> expansions = DeclaredInjectionExpansion.build(
                tables, declarations, resources.injectionsBySource(), topology, entrances, registries);
        Map<ResourceLocation, TableDefinition> collected = new LinkedHashMap<>();
        expansions.forEach((id, expansion) -> collected.put(id, expansion.display()));

        JournalCategoryLoader.CategorySet categories = resources.categories();
        Map<ResourceLocation, List<ResourceLocation>> parents = new LinkedHashMap<>();
        collected.values().forEach(table -> table.childTables().forEach(child ->
                parents.computeIfAbsent(child, ignored -> new ArrayList<>()).add(table.id())));
        Map<ResourceLocation, ResourceLocation> rootCategories = new LinkedHashMap<>();
        Map<ResourceLocation, ResourceLocation> defaultTools = new LinkedHashMap<>();
        collected.forEach((id, table) -> {
            ResourceLocation category = categories.classify(id, table.type());
            if (trackedRoots.contains(id)) {
                rootCategories.put(id, category);
            }
            defaultTools.put(id, categories.defaultTool(category));
        });
        parents.replaceAll((id, ids) -> ids.stream().sorted().toList());
        CatalogStructure structure = new CatalogStructure(categories.definitions(), rootCategories);
        LootTableAnalysisSession session = new LootTableAnalysisSession(generation, sourceSnapshot,
                referenceGraph, compiledTables, batch.failures());
        return new LoadResult(session, topology, structure, Map.copyOf(collected), Map.copyOf(tables),
                Map.copyOf(defaultTools), expansions,
                Map.copyOf(declarations), Map.copyOf(parents), Set.copyOf(cycleTables), Map.copyOf(foldedItems));
    }

    /** 正式目录与规则预览共用的静态候选、分类与引用关系。 */
    public record LoadResult(LootTableAnalysisSession session, CatalogTopology topology, CatalogStructure structure,
                             Map<ResourceLocation, TableDefinition> staticTables,
                             Map<ResourceLocation, TableDefinition> nativeTables,
                             Map<ResourceLocation, ResourceLocation> defaultTools,
                             Map<ResourceLocation, ExpandedTable> expansions,
                             Map<ResourceLocation, List<DeclaredLootInjection>> declarations,
                             Map<ResourceLocation, List<ResourceLocation>> parents,
                             Set<ResourceLocation> cyclicTables,
                             Map<ResourceLocation, Set<ResourceLocation>> foldedItems) {
    }
}
