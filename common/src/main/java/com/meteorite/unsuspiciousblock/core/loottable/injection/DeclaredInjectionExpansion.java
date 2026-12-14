package com.meteorite.unsuspiciousblock.core.loottable.injection;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler.UncertaintyLevel;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogProjection;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootOriginKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.NormalizedRulePool;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionBudget;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionBudget.Stage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage.Gap;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection.ChildEntrance;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 构建时展开声明注入；静态展示与约束规划共用同一份路径和条件出处。 */
public final class DeclaredInjectionExpansion {
    private DeclaredInjectionExpansion() {}

    /** 场景分支保留声明来源和路径见证，共用静态目录的签名与规则。 */
    public record Contribution(String source, String mode, List<ContributionPath> paths) {
        public Contribution {
            paths = List.copyOf(paths);
        }
    }

    /** 将获取路径关联到分支实际产出的物品。 */
    public record ContributionPath(LootResultSignature signature, LootAcquisitionPath path) {}

    /** 子表产出可由多条入口路径解释，混合路径保留来源歧义。 */
    public enum NativePathReadability {
        READABLE, UNREADABLE, MIXED
    }

    /** 查询实际子表产出时使用该表的原生路径投影。 */
    public record NativeInjection(String owner, Map<ResourceLocation, NativePathReadability> unreadableOutputs) {
        public NativeInjection {
            unreadableOutputs = Map.copyOf(unreadableOutputs);
        }
    }

    /** 宿主的权威静态表与原生调用、注入分支各自需要的差异。 */
    public static final class ExpandedTable {
        private final TableDefinition table;
        private final int nativeItemCount;
        private final Map<Integer, NativeItem> nativeOverrides;
        private final ProjectionCoverage nativeCoverage;
        private final List<Contribution> contributions;
        private final List<ChildEntrance> entrances;
        private final List<ChildEntrance> nativeEntrances;

        private ExpandedTable(TableDefinition raw, TableDefinition table, List<PendingContribution> contributions,
                              List<ChildEntrance> entrances, List<ChildEntrance> nativeEntrances) {
            this.table = table;
            this.nativeItemCount = raw.items().size();
            Map<Integer, NativeItem> overrides = new LinkedHashMap<>();
            for (int i = 0; i < nativeItemCount; i++) {
                ItemDefinition original = raw.items().get(i);
                if (original != table.items().get(i)) {
                    overrides.put(i, new NativeItem(original.acquisitionPaths(), original.origins()));
                }
            }
            this.nativeOverrides = Map.copyOf(overrides);
            this.nativeCoverage = raw.projectionCoverage();
            this.contributions = contributions.stream().map(PendingContribution::branches).toList();
            this.entrances = List.copyOf(entrances);
            this.nativeEntrances = List.copyOf(nativeEntrances);
        }

        /** 完整调用使用已合并声明与原生投影的静态表。 */
        public TableDefinition table() {
            return table;
        }

        /** 原生调用从静态表前缀读取条目，仅恢复被注入合并过的路径与来源。 */
        public List<ItemDefinition> nativeItems() {
            var prefix = table.items().subList(0, nativeItemCount);
            if (nativeOverrides.isEmpty()) return prefix;
            List<ItemDefinition> items = new ArrayList<>(prefix);
            nativeOverrides.forEach((index, original) -> {
                var item = items.get(index);
                items.set(index, new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                        item.signature(), original.paths(), original.origins(), item.adjustmentHints(), item.removal()));
            });
            return List.copyOf(items);
        }

        /** 建立按物品 ID 查询的不可读路径集合，保留同名混合路径的歧义。 */
        public Map<ResourceLocation, NativePathReadability> unreadableNativeOutputs() {
            Map<ResourceLocation, NativePathReadability> outputs = new LinkedHashMap<>();
            for (var item : nativeItems()) {
                if (item.acquisitionPaths().isEmpty()) {
                    outputs.merge(item.id(), NativePathReadability.READABLE, ExpandedTable::mergeReadability);
                }
                for (var path : item.acquisitionPaths()) {
                    var readability = hasUnreadableCondition(path)
                            ? NativePathReadability.UNREADABLE : NativePathReadability.READABLE;
                    outputs.merge(item.id(), readability, ExpandedTable::mergeReadability);
                }
            }
            outputs.values().removeIf(state -> state == NativePathReadability.READABLE);
            return Map.copyOf(outputs);
        }

        private static NativePathReadability mergeReadability(NativePathReadability first, NativePathReadability second) {
            return first == second ? first : NativePathReadability.MIXED;
        }

        /** 详情按静态条目顺序记录原生路径范围，支持不同物理调用复用同一详情。 */
        public List<Integer> nativePathCounts() {
            List<Integer> counts = new ArrayList<>(table.items().size());
            for (int i = 0; i < table.items().size(); i++) {
                var original = nativeOverrides.get(i);
                counts.add(i >= nativeItemCount ? -1 : original == null
                        ? table.items().get(i).acquisitionPaths().size() : original.paths().size());
            }
            return List.copyOf(counts);
        }

        /** 原生调用的覆盖只受原生表体与引用影响。 */
        public ProjectionCoverage nativeCoverage() {
            return nativeCoverage;
        }

        /** 分支规划保留合并前的注入路径归属与声明顺序。 */
        public List<Contribution> contributions() {
            return contributions;
        }

        /** 捕获到首个保留表的入口条件与幸运门槛。 */
        public List<ChildEntrance> entrances() {
            return entrances;
        }

        /** 原生调用出口仅继承表体的入口条件。 */
        public List<ChildEntrance> nativeEntrances() {
            return nativeEntrances;
        }
    }

    private record NativeItem(List<LootAcquisitionPath> paths, Set<LootOriginKind> origins) {}

    private record PendingContribution(String source, String mode, List<ItemDefinition> items) {
        private Contribution branches() {
            return new Contribution(source, mode, items.stream()
                    .flatMap(item -> item.acquisitionPaths().stream()
                            .map(path -> new ContributionPath(item.signature(), path)))
                    .toList());
        }
    }

    /** 原始声明只在这里转换一次；opaque 条件在后续复制中保持原有出处身份。 */
    public static Map<ResourceLocation, ExpandedTable> build(Map<ResourceLocation, TableDefinition> tables,
            Map<ResourceLocation, List<DeclaredLootInjection>> declarations,
            Map<ResourceLocation, List<InjectionEdge>> bySource,
            CatalogTopology topology, Map<ResourceLocation, List<ChildEntrance>> entrances,
            Map<ResourceLocation, ProjectionBudget.Table> budgets,
            Map<ResourceLocation, ProjectionCoverage> inputCoverage, Set<ResourceLocation> excluded,
            HolderLookup.Provider registries, NormalizedRulePool.Builder rules) {
        DynamicOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        Map<ResourceLocation, ExpandedTable> result = new LinkedHashMap<>();
        // 注入沿用原生投影的表 ID 顺序，共享额度按同一顺序分配。
        for (ResourceLocation id : tables.keySet().stream().sorted(Comparator.comparing(ResourceLocation::toString)).toList()) {
            if (!topology.retains(id)) continue;
            TableDefinition raw = tables.get(id);
            var budget = budgets.get(id);
            List<PendingContribution> contributions = new ArrayList<>();
            Set<PathSource> pathSources = new HashSet<>();
            for (DeclaredLootInjection rule : declarations.getOrDefault(id, List.of())) {
                if (!budget.spend(Stage.VISIT, 1)) break;
                String source = CatalogTopology.injectionSource(rule.source());
                var route = new PathSource(rule.signature(), null, source, rule.source(), rule.countsForCompletion());
                long references = rule.conditions().size() + (rule.chance() < 1.0F ? 1L : 0L);
                if (!keepPath(pathSources, route, budget, references, 2)) continue;
                contributions.add(expandDeclaration(rule, source, ops, rules));
            }
            var pending = new ArrayDeque<ChildCall>();
            for (var edge : bySource.getOrDefault(id, List.of())) {
                pending.addLast(new ChildCall(edge, edge.owner(), null, Set.of(id)));
            }
            List<ChildEntrance> allEntrances = new ArrayList<>(entrances.get(id));
            Set<EntranceSource> entranceSources = new HashSet<>();
            ProjectionCoverage coverage = raw.projectionCoverage();
            boolean possibleUnlisted = raw.possibleUnlisted();
            while (!pending.isEmpty()) {
                var call = pending.removeFirst();
                var edge = call.edge();
                ResourceLocation target = edge.target();
                if (call.ancestors().contains(target)) continue;
                if (!budget.spend(Stage.VISIT, 1)) break;
                TableDefinition child = tables.get(target);
                if (child != null) {
                    coverage = coverage.merge(child.projectionCoverage());
                } else if (inputCoverage.containsKey(target)) {
                    coverage = coverage.merge(inputCoverage.get(target));
                } else if (!excluded.contains(target)) {
                    coverage = coverage.merge(new ProjectionCoverage(Set.of(Gap.MISSING_REFERENCE)));
                }
                if (child != null) {
                    var retained = call.retained() != null ? call.retained() : topology.retains(target) ? target : null;
                    var items = child.items();
                    if (edge.call().kind().runsModifiers()) {
                        possibleUnlisted |= child.possibleUnlisted();
                        var injected = new ArrayList<>(items);
                        for (var declaration : declarations.getOrDefault(target, List.of())) {
                            if (!budget.spend(Stage.VISIT, 1)) break;
                            injected.addAll(expandDeclaration(declaration, CatalogTopology.injectionSource(declaration.source()),
                                    ops, rules).items());
                        }
                        items = injected;
                        if (call.ancestors().size() < LootInvocationAddress.MAX_PATH) {
                            var ancestors = new HashSet<>(call.ancestors());
                            ancestors.add(target);
                            var visited = Set.copyOf(ancestors);
                            for (var nested : bySource.getOrDefault(target, List.of()).reversed()) {
                                var inherited = rules.mergeConditions(edge.conditions(), nested.conditions());
                                String unreadableSource = edge.unreadableSource() == null
                                        ? nested.unreadableSource() : edge.unreadableSource();
                                var nestedEdge = new InjectionEdge(nested.call(), edge.modifier(), edge.owner(), edge.mode(), inherited,
                                        unreadableSource);
                                pending.addFirst(new ChildCall(nestedEdge, nested.owner(), retained, visited));
                            }
                        }
                    }
                    var contribution = expandChild(items, edge, call.outputOwner(), retained, entrances.get(target),
                            allEntrances, entranceSources, pathSources, budget, ops, rules);
                    if (contribution != null) contributions.add(contribution);
                }
            }
            List<ItemDefinition> items = merge(raw, contributions);
            List<ResourceLocation> childTables = raw.childTables();
            Map<ResourceLocation, List<List<LootConditionInfo>>> conditions = new LinkedHashMap<>();
            for (ChildEntrance entry : allEntrances) {
                conditions.computeIfAbsent(entry.id(), ignored -> new ArrayList<>()).add(entry.conditions());
            }
            List<ChildTableProbability> children = childTables.stream().map(child ->
                    new ChildTableProbability(child, Probability.unknown(UnknownReason.NOT_SIMULATED),
                            rules.conditions(CatalogProjection.commonConditions(conditions.getOrDefault(child, List.of()))),
                            List.of())).toList();
            Map<String, Probability> sourceGroups = CatalogProjection.sourceGroups(items);
            TableDefinition planned = new TableDefinition(id, raw.displayName(), raw.type(), items,
                    raw.evaluationStatus(), childTables, children, coverage.merge(budget.coverage()),
                    possibleUnlisted, sourceGroups, raw.modifierNotices());
            result.put(id, new ExpandedTable(raw, planned, contributions, allEntrances, entrances.get(id)));
        }
        return Collections.unmodifiableMap(result);
    }

    private static PendingContribution expandDeclaration(DeclaredLootInjection rule, @Nullable String source,
                                                          DynamicOps<JsonElement> ops, NormalizedRulePool.Builder rules) {
        List<LootConditionInfo> conditions = new ArrayList<>(rule.conditions());
        if (rule.chance() < 1.0F) conditions.addAll(LootConditionHandlers.analyzeAll(List.of(
                LootItemRandomChanceCondition.randomChance(rule.chance()).build()), ops, LootConditionDescriptions.EMPTY));
        ItemDefinition item = LootTableCatalog.buildDiscoveredDefinition(rule.signature(),
                Probability.unknown(UnknownReason.NOT_SIMULATED), Set.of(LootOriginKind.MOD_INTEGRATION), ops);
        var uncertainty = rule.unresolved() ? UncertaintyLevel.RUNTIME : UncertaintyLevel.NONE;
        item = withPaths(item, List.of(new LootAcquisitionPath(null, null, rules.conditions(conditions), List.of(),
                uncertainty, false, null, List.of(), List.of(), source,
                rule.countsForCompletion(), source, rule.quantity())));
        return new PendingContribution(rule.source(), rule.mode(), List.of(item));
    }

    private record ChildCall(InjectionEdge edge, String outputOwner, @Nullable ResourceLocation retained,
                             Set<ResourceLocation> ancestors) {}

    private static @Nullable PendingContribution expandChild(List<ItemDefinition> targetItems, InjectionEdge edge, String outputOwner,
            @Nullable ResourceLocation retained, List<ChildEntrance> childEntrances, List<ChildEntrance> retainedEntrances,
            Set<EntranceSource> entranceSources, Set<PathSource> pathSources, ProjectionBudget.Table budget,
            DynamicOps<JsonElement> ops, NormalizedRulePool.Builder rules) {
        List<LootConditionInfo> conditions = edge.conditions();
        String source = CatalogTopology.injectionSource(edge.owner());
        boolean keptEntrance = false;
        if (retained != null && retained.equals(edge.target())) {
            var route = new EntranceSource(retained, edge.owner());
            keptEntrance = keepPath(entranceSources, route, budget, conditions.size(), 1);
            if (keptEntrance) {
                retainedEntrances.add(new ChildEntrance(retained, rules.conditions(conditions), LuckGate.NONE, false, source));
            }
        } else if (retained == null) {
            for (ChildEntrance entry : childEntrances) {
                if (!budget.spend(Stage.VISIT, 1)) break;
                var route = new EntranceSource(entry.id(), edge.owner());
                long references = (long) conditions.size() + entry.conditions().size();
                if (!keepPath(entranceSources, route, budget, references, 1)) continue;
                retainedEntrances.add(new ChildEntrance(entry.id(),
                        rules.mergeConditions(conditions, entry.conditions()),
                        entry.luck(), entry.luckAffected(), source));
            }
        }
        List<ItemDefinition> items = new ArrayList<>();
        for (ItemDefinition item : targetItems) {
            if (!budget.spend(Stage.VISIT, 1)) break;
            if (item.acquisitionPaths().isEmpty()) {
                if (!budget.spend(Stage.OUTPUT, 1)) break;
                items.add(injectedItem(item, edge.unreadableSource(), List.of(), ops));
                continue;
            }
            Map<LootResultSignature, List<LootAcquisitionPath>> paths = new LinkedHashMap<>();
            for (LootAcquisitionPath path : item.acquisitionPaths()) {
                if (!budget.spend(Stage.VISIT, 1)) break;
                ResourceLocation childSource = retained != null ? retained : path.sourceChildTable();
                String inlineSource = childSource != null ? null : source != null ? source : path.inlineSource();
                String unreadableSource = edge.unreadableSource();
                if (unreadableSource == null) {
                    unreadableSource = item.signature().similarInjectionSource();
                }
                if (unreadableSource == null && hasUnreadableCondition(path)) {
                    unreadableSource = outputOwner;
                }
                var signature = unreadableSource == null ? item.signature()
                        : LootResultSignature.similarInjection(item.id(), unreadableSource);
                boolean countsForCompletion = unreadableSource == null && path.countsForCompletion();
                var route = new PathSource(signature, childSource, inlineSource, edge.owner(), countsForCompletion);
                long references = (long) conditions.size() + path.inheritedConditions().size()
                        + path.entryConditions().size() + path.luckRequirements().size() + path.functions().size();
                if (!keepPath(pathSources, route, budget, references, paths.containsKey(signature) ? 1 : 2)) continue;
                paths.computeIfAbsent(signature, ignored -> new ArrayList<>()).add(new LootAcquisitionPath(
                        childSource, path.sourceItemTag(), path.entryConditions(),
                        rules.mergeConditions(conditions, path.inheritedConditions()),
                        path.functionUncertainty(), path.luckAffected(), path.luckGate(),
                        path.luckRequirements(), path.functions(), inlineSource, countsForCompletion,
                        source, path.quantity()));
            }
            paths.forEach((signature, matchedPaths) ->
                    items.add(injectedItem(item, signature.similarInjectionSource(), matchedPaths, ops)));
        }
        if (items.isEmpty() && !keptEntrance) return null;
        return new PendingContribution(edge.owner(), edge.mode(), items);
    }

    private static boolean hasUnreadableCondition(LootAcquisitionPath path) {
        return path.entryConditions().stream().anyMatch(LootConditionInfo::hasUnreadableCondition)
                || path.inheritedConditions().stream().anyMatch(LootConditionInfo::hasUnreadableCondition);
    }

    private static ItemDefinition injectedItem(ItemDefinition item, @Nullable String unreadableSource,
                                                List<LootAcquisitionPath> paths, DynamicOps<JsonElement> ops) {
        if (unreadableSource == null) {
            return withPaths(item, paths);
        }
        var signature = LootResultSignature.similarInjection(item.id(), unreadableSource);
        return withPaths(LootTableCatalog.buildDiscoveredDefinition(signature, item.probability(),
                Set.of(LootOriginKind.MOD_INTEGRATION), ops), paths);
    }

    // 首条路径保留来源和完成资格，同一来源的后续说明使用额外路径额度。
    private static <T> boolean keepPath(Set<T> sources, T route, ProjectionBudget.Table budget,
                                        long references, long outputs) {
        if (sources.contains(route) && !budget.spendExtraPath(1 + references)) return false;
        if (!budget.spend(Stage.RULE_REFERENCES, references) || !budget.spend(Stage.OUTPUT, outputs)) return false;
        sources.add(route);
        return true;
    }

    private record PathSource(LootResultSignature signature, @Nullable ResourceLocation child,
                              @Nullable String inlineSource, String owner, boolean countsForCompletion) {}

    private record EntranceSource(ResourceLocation child, String owner) {}

    private static List<ItemDefinition> merge(TableDefinition table, List<PendingContribution> contributions) {
        Map<LootResultSignature, ItemDefinition> items = new LinkedHashMap<>();
        Map<LootResultSignature, MergedItem> merged = new LinkedHashMap<>();
        table.items().forEach(item -> items.put(item.signature(), item));
        for (PendingContribution contribution : contributions) {
            for (ItemDefinition added : contribution.items()) {
                LootResultSignature signature = added.signature();
                ItemDefinition previous = items.putIfAbsent(signature, added);
                if (previous != null) {
                    merged.computeIfAbsent(signature, ignored -> new MergedItem(previous)).add(added);
                }
            }
        }
        merged.forEach((signature, item) -> items.put(signature, item.build()));
        return List.copyOf(items.values());
    }

    private static final class MergedItem {
        private final ItemDefinition base;
        private final Map<LootAcquisitionPath.Identity, LootAcquisitionPath> paths = new LinkedHashMap<>();
        private final Set<LootOriginKind> origins = new LinkedHashSet<>();

        private MergedItem(ItemDefinition base) {
            this.base = base;
            this.origins.addAll(base.origins());
            this.origins.add(LootOriginKind.MOD_INTEGRATION);
            add(base);
        }

        private void add(ItemDefinition item) {
            for (LootAcquisitionPath path : item.acquisitionPaths()) {
                paths.putIfAbsent(path.identity(), path);
            }
        }

        private ItemDefinition build() {
            return new ItemDefinition(base.id(), base.displayName(), base.tooltipHint(), base.probability(),
                    base.signature(), List.copyOf(paths.values()), origins, base.adjustmentHints(), base.removal());
        }
    }

    private static ItemDefinition withPaths(ItemDefinition item, List<LootAcquisitionPath> paths) {
        return new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                item.signature(), paths, Set.of(LootOriginKind.MOD_INTEGRATION),
                item.adjustmentHints(), item.removal());
    }
}
