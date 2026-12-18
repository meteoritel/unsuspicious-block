package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges.Edge;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootDebugMode;
import com.meteorite.unsuspiciousblock.core.loottable.LootTrackingRules;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable.ReferenceSite;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootTableCompiler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionPreviewContext;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionBudget;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage.Gap;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.NormalizedRulePool;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableNames;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableProjector;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootTableReferenceGraph;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.ResourceAnalysis;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ModifierProjection.Candidate;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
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
                           LootSignaturePolicy signatureExclusions, List<Edge> discoveries) {
        LootTableSourceSnapshot sourceSnapshot = resources.sources();
        LootRuleSet lootRules = resources.rules();
        var discovered = new LinkedHashMap<ResourceLocation, List<InjectionEdge>>();
        var dynamicSites = new LinkedHashSet<LootCallSite>();
        var disabled = new LinkedHashSet<LootCallSite>();
        for (var edge : discoveries) {
            if (edge.cycle()) disabled.add(edge.site());
            if (!edge.admitted()) continue;
            dynamicSites.add(edge.site());
            discovered.computeIfAbsent(edge.slot().host(), ignored -> new ArrayList<>()).add(edge.injection());
        }
        Set<ResourceLocation> trackedRoots = new LinkedHashSet<>();
        Set<ResourceLocation> excluded = new LinkedHashSet<>();
        for (ResourceLocation tableId : sourceSnapshot.tableIds()) {
            if (!LootDebugMode.allows(tableId)) {
                excluded.add(tableId);
            } else if (rules.isRootCandidate(tableId)) {
                trackedRoots.add(tableId);
            }
        }

        // 表体和修改器分别去重。先经 RAW 抵达的表，仍可能从另一条完整调用激活修改器。
        Set<ResourceLocation> independent = new LinkedHashSet<>(trackedRoots);
        resources.entries().values().forEach(entry -> independent.add(entry.table()));
        Set<ResourceLocation> initialClosure = new LinkedHashSet<>();
        Set<ResourceLocation> activated = new LinkedHashSet<>();
        Set<ResourceLocation> frontier = new LinkedHashSet<>();
        for (ResourceLocation root : trackedRoots) {
            if (!excluded.contains(root) && sourceSnapshot.tableIds().contains(root)) {
                frontier.add(root);
            }
        }
        Map<ResourceLocation, List<InjectionEdge>> injectionsBySource = new LinkedHashMap<>();
        Set<ResourceLocation> fullCalls = new LinkedHashSet<>(independent);
        while (!frontier.isEmpty()) {
            Set<ResourceLocation> batch = new LinkedHashSet<>();
            ArrayDeque<ResourceLocation> nativeQueue = new ArrayDeque<>(frontier);
            while (!nativeQueue.isEmpty()) {
                ResourceLocation current = nativeQueue.removeFirst();
                if (excluded.contains(current) || !sourceSnapshot.tableIds().contains(current)) continue;
                if (fullCalls.contains(current) && activated.add(current)) batch.add(current);
                if (!initialClosure.add(current)) continue;
                for (LootCallSite call : sourceSnapshot.shape(current).calls()) {
                    ResourceLocation child = call.target();
                    if (!excluded.contains(child) && !child.equals(current)
                            && sourceSnapshot.tableIds().contains(child) && !initialClosure.contains(child)) {
                        nativeQueue.addLast(child);
                    }
                }
            }
            frontier.clear();
            if (batch.isEmpty()) break;
            lootRules.ensureScope(batch);
            for (ResourceLocation tableId : batch) {
                var edges = lootRules.edgesFor(tableId);
                if (discovered.containsKey(tableId)) {
                    edges = new ArrayList<>(edges);
                    edges.addAll(discovered.get(tableId));
                }
                if (!edges.isEmpty()) injectionsBySource.put(tableId, edges);
                for (InjectionEdge edge : edges) {
                    ResourceLocation child = edge.target();
                    if (child.equals(tableId)) continue;
                    if (edge.call().kind().runsModifiers()) fullCalls.add(child);
                    if (!initialClosure.contains(child) || fullCalls.contains(child) && !activated.contains(child)) frontier.add(child);
                }
            }
        }

        List<InjectionEdge> closureInjectionEdges = new ArrayList<>();
        injectionsBySource.values().forEach(closureInjectionEdges::addAll);
        LootTableReferenceGraph referenceGraph = LootTableReferenceGraph.build(sourceSnapshot, closureInjectionEdges);
        disabled.addAll(referenceGraph.dynamicCycleEdges(initialClosure, dynamicSites));
        if (!disabled.isEmpty()) {
            closureInjectionEdges.removeIf(edge -> disabled.contains(edge.call()));
            injectionsBySource.replaceAll((id, edges) -> discovered.containsKey(id)
                    ? edges.stream().filter(edge -> !disabled.contains(edge.call())).toList() : edges);
            referenceGraph = LootTableReferenceGraph.build(sourceSnapshot, closureInjectionEdges);
        }
        List<Set<ResourceLocation>> nativeCycleComponents = referenceGraph.nativeCyclesIn(initialClosure);
        Set<ResourceLocation> cycleTables = new LinkedHashSet<>();
        nativeCycleComponents.forEach(cycleTables::addAll);
        excluded.addAll(cycleTables);
        Set<ResourceLocation> validClosure = referenceGraph.reachableFrom(trackedRoots, excluded);

        // 编译每张表的上下文无关语义，再由投影器沿 JSON 引用把它们链接成静态投影；
        // 安装只读预览上下文使编译期和注入声明期也能展开数据包中的 reference 条件
        var batch = LootFunctionDescriptions.withPreviewContext(previewContext,
                () -> resources.compiler().compile(validClosure));
        var compiledTables = batch.tables();
        independent.retainAll(validClosure);
        CatalogTopology topology = CatalogTopology.build(independent, compiledTables.keySet(),
                referenceGraph, sourceSnapshot, closureInjectionEdges);
        injectionsBySource.keySet().removeIf(id -> !topology.runsModifiers(id));
        Map<ResourceLocation, ProjectionCoverage> inputCoverage = nativeCoverage(
                referenceGraph, sourceSnapshot, batch, excluded, cycleTables);
        var rulePool = new NormalizedRulePool.Builder();
        LootTableProjector projector = new LootTableProjector(sourceSnapshot, compiledTables, excluded, inputCoverage,
                topology, registries,
                previewContext, signatureExclusions, lootRules, rulePool);

        // 仅原生折叠且没有修改器入边的非保留子表已在宿主投影时展开，跳过重复独立投影。
        Set<ResourceLocation> injectionTargets = new LinkedHashSet<>();
        for (InjectionEdge edge : closureInjectionEdges) {
            if (topology.runsModifiers(edge.source()) && validClosure.contains(edge.target())) {
                injectionTargets.add(edge.target());
            }
        }

        // 按表 id 排序遍历，保持与原解析路径一致的展示名登记顺序
        List<ResourceLocation> orderedTables = new ArrayList<>(validClosure);
        orderedTables.sort(Comparator.comparing(ResourceLocation::toString));

        long projectionStart = System.nanoTime();
        LinkedHashMap<ResourceLocation, TableDefinition> tables = new LinkedHashMap<>();
        var generationBudget = new ProjectionBudget(ProjectionBudget.DEFAULT);
        Map<ResourceLocation, ProjectionBudget.Table> budgets = new LinkedHashMap<>();
        Map<ResourceLocation, List<StaticTableProjection.ChildEntrance>> entrances = new LinkedHashMap<>();
        for (ResourceLocation tableId : orderedTables) {
            if (!topology.retains(tableId) && !injectionTargets.contains(tableId)) continue;
            var budget = generationBudget.startTable();
            StaticTableProjection projection = projector.project(tableId, budget);
            if (projection == null) continue;
            budgets.put(tableId, budget);
            Component displayName = Component.translatableWithFallback(
                    LootTableNames.translationKey(tableId), LootTableNames.fallbackName(tableId));
            entrances.put(tableId, projection.entrances());
            var children = topology.view(tableId).children();
            boolean full = topology.runsModifiers(tableId);
            tables.put(tableId, new TableDefinition(tableId, displayName, projection.declaredType(),
                    projection.items(), EvaluationStatus.PENDING, children,
                    children.stream().map(ChildTableProbability::pending).toList(), projection.coverage(),
                    full && lootRules.hasOpenOutputs(tableId), Map.of(),
                    full ? rulePool.notices(lootRules.notices(tableId)) : new ModifierNotice.Summary(List.of(), 0)));
        }
        Map<ResourceLocation, List<Candidate>> declarations = new LinkedHashMap<>();
        tables.keySet().forEach(id -> {
            if (topology.runsModifiers(id)) {
                declarations.put(id, lootRules.items(id, signatureExclusions));
            }
        });
        Map<ResourceLocation, ExpandedTable> expansions = DeclaredInjectionExpansion.build(
                tables, declarations, injectionsBySource, topology, entrances, budgets, inputCoverage, excluded, registries, rulePool);
        Map<ResourceLocation, TableDefinition> collected = new LinkedHashMap<>();
        expansions.forEach((id, expansion) -> {
            if (topology.retains(id)) collected.put(id, expansion.table());
        });
        if (Constants.LOG.isDebugEnabled()) {
            Map<Gap, Integer> coverage = new EnumMap<>(Gap.class);
            for (var table : collected.values()) {
                table.projectionCoverage().gaps().forEach(gap -> coverage.merge(gap, 1, Integer::sum));
            }
            Constants.LOG.debug("{}Loot catalog projection: generation={} work={} extra_path_work={} elapsed_us={} coverage={}",
                    Constants.LOG_TAG, generation, generationBudget.workSpent(), generationBudget.pathsSpent(),
                    (System.nanoTime() - projectionStart) / 1_000, coverage);
        }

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
        return new LoadResult(session, topology, structure, Collections.unmodifiableMap(collected),
                Map.copyOf(defaultTools), expansions, rulePool.build(),
                Map.copyOf(declarations), Map.copyOf(parents), nativeCycleComponents, Set.copyOf(disabled));
    }

    // 保留实际发出的调用位点，让入口短路与权重筛选同样约束覆盖传播。
    private static Map<ResourceLocation, ProjectionCoverage> nativeCoverage(LootTableReferenceGraph graph,
            LootTableSourceSnapshot sources, LootTableCompiler.Batch batch, Set<ResourceLocation> excluded,
            Set<ResourceLocation> cycles) {
        Map<ResourceLocation, EnumSet<Gap>> gaps = new LinkedHashMap<>();
        Map<ResourceLocation, Set<ResourceLocation>> callers = new LinkedHashMap<>();
        batch.failures().keySet().forEach(id -> gaps.put(id, EnumSet.of(Gap.COMPILATION_FAILED)));
        cycles.forEach(id -> gaps.put(id, EnumSet.of(Gap.CYCLIC_REFERENCE)));
        batch.tables().forEach((id, table) -> {
            var local = gaps.computeIfAbsent(id, ignored -> EnumSet.noneOf(Gap.class));
            if (sources.hasPartialEncoding(id)) local.add(Gap.PARTIAL_ENCODING);
            if (table.opaqueEntries()) local.add(Gap.OPAQUE_ENTRY);
            if (sources.shape(id).depthLimited()) local.add(Gap.ENTRY_DEPTH);
            for (var event : table.events()) {
                if (!(event instanceof ReferenceSite site)) continue;
                ResourceLocation target = site.call().target();
                if (cycles.contains(target)) {
                    local.add(Gap.CYCLIC_REFERENCE);
                } else if (!excluded.contains(target)) {
                    if (!graph.contains(target)) {
                        local.add(Gap.MISSING_REFERENCE);
                    } else {
                        callers.computeIfAbsent(target, ignored -> new LinkedHashSet<>()).add(id);
                    }
                }
            }
        });
        ArrayDeque<ResourceLocation> pending = new ArrayDeque<>();
        gaps.forEach((id, reasons) -> {
            if (!reasons.isEmpty()) pending.addLast(id);
        });
        while (!pending.isEmpty()) {
            ResourceLocation target = pending.removeFirst();
            for (ResourceLocation caller : callers.getOrDefault(target, Set.of())) {
                if (gaps.get(caller).addAll(gaps.get(target))) pending.addLast(caller);
            }
        }
        Map<ResourceLocation, ProjectionCoverage> result = new LinkedHashMap<>();
        gaps.forEach((id, reasons) -> {
            if (!reasons.isEmpty()) result.put(id, new ProjectionCoverage(reasons));
        });
        return result;
    }

    /** 正式目录与规则预览共用的静态候选、分类与引用关系。 */
    public record LoadResult(LootTableAnalysisSession session, CatalogTopology topology, CatalogStructure structure,
                             Map<ResourceLocation, TableDefinition> staticTables,
                             Map<ResourceLocation, ResourceLocation> defaultTools,
                             Map<ResourceLocation, ExpandedTable> expansions, NormalizedRulePool rulePool,
                             Map<ResourceLocation, List<Candidate>> declarations,
                             Map<ResourceLocation, List<ResourceLocation>> parents,
                             List<Set<ResourceLocation>> nativeCycleComponents, Set<LootCallSite> disabled) {
    }
}
