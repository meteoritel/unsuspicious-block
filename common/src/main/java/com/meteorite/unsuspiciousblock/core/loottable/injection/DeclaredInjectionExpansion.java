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
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 构建时展开声明注入；静态展示与约束规划共用同一份路径和条件出处。 */
public final class DeclaredInjectionExpansion {
    private DeclaredInjectionExpansion() {}

    /** 同一声明在父表中的贡献；childTable 保存第一跳，items 保留完整路径。 */
    public record ExpandedContribution(ResourceLocation parent, String source, String mode,
            @Nullable ResourceLocation childTable, List<ItemDefinition> items,
            List<LootConditionInfo> entryConditions) {
        public ExpandedContribution {
            items = List.copyOf(items);
            entryConditions = List.copyOf(entryConditions);
        }
    }

    /** 仅由展开入口构造的当代静态与规划读模型。 */
    public static final class ExpandedTable {
        private final TableDefinition nativeTable;
        private final TableDefinition display;
        private final TableDefinition planning;
        private final List<ExpandedContribution> contributions;
        private final List<ChildEntrance> entrances;
        private ExpandedTable(TableDefinition nativeTable, TableDefinition display, TableDefinition planning,
                List<ExpandedContribution> contributions, List<ChildEntrance> entrances) {
            this.nativeTable = nativeTable;
            this.display = display;
            this.planning = planning;
            this.contributions = List.copyOf(contributions);
            this.entrances = List.copyOf(entrances);
        }

        public TableDefinition nativeTable() { return nativeTable; }
        public TableDefinition display() { return display; }
        public TableDefinition planning() { return planning; }
        public List<ExpandedContribution> contributions() { return contributions; }
        /** 捕获到首个保留表的入口条件与幸运门槛。 */
        public List<ChildEntrance> entrances() { return entrances; }
    }

    /** 原始声明只在这里转换一次；opaque 条件在后续复制中保持原有出处身份。 */
    public static Map<ResourceLocation, ExpandedTable> build(Map<ResourceLocation, TableDefinition> tables,
            Map<ResourceLocation, List<DeclaredLootInjection>> declarations,
            Map<ResourceLocation, List<InjectionEdge>> bySource,
            CatalogTopology topology, Map<ResourceLocation, List<ChildEntrance>> entrances,
            Map<ResourceLocation, ProjectionBudget.Table> budgets,
            Map<ResourceLocation, ProjectionCoverage> inputCoverage, Set<ResourceLocation> excluded,
            HolderLookup.Provider registries) {
        DynamicOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        Map<ResourceLocation, ExpandedTable> result = new LinkedHashMap<>();
        tables.forEach((id, raw) -> {
            if (!topology.retains(id)) return;
            var budget = budgets.get(id);
            List<ExpandedContribution> contributions = new ArrayList<>();
            for (DeclaredLootInjection rule : declarations.getOrDefault(id, List.of())) {
                if (!budget.spend(Stage.VISIT, 1) || !budget.spend(Stage.COPY, rule.conditions().size())
                        || !budget.spend(Stage.OUTPUT, 2)) break;
                contributions.add(expandDeclaration(id, rule, ops));
            }
            List<InjectionEdge> outgoing = bySource.getOrDefault(id, List.of());
            List<ChildEntrance> allEntrances = new ArrayList<>(entrances.get(id));
            ProjectionCoverage coverage = raw.projectionCoverage();
            for (InjectionEdge edge : outgoing) {
                ResourceLocation target = edge.target();
                if (target.equals(id)) continue;
                TableDefinition child = tables.get(target);
                if (child != null) {
                    coverage = coverage.merge(child.projectionCoverage());
                } else if (inputCoverage.containsKey(target)) {
                    coverage = coverage.merge(inputCoverage.get(target));
                } else if (!excluded.contains(target)) {
                    coverage = coverage.merge(new ProjectionCoverage(Set.of(Gap.MISSING_REFERENCE)));
                }
                if (child != null && budget.spend(Stage.VISIT, 1)) {
                    var contribution = expandChild(child, edge, topology.retains(target),
                            entrances.get(target), allEntrances, budget);
                    contributions.add(contribution);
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
                            CatalogProjection.commonConditions(conditions.getOrDefault(child, List.of())),
                            List.of())).toList();
            Map<String, Probability> sourceGroups = CatalogProjection.sourceGroups(items);
            TableDefinition planned = new TableDefinition(id, raw.displayName(), raw.type(), items,
                    raw.evaluationStatus(), childTables, children, coverage.merge(budget.coverage()),
                    raw.possibleUnlisted(), sourceGroups, raw.modifierNotices());
            result.put(id, new ExpandedTable(raw, planned, planned, contributions, allEntrances));
        });
        return Map.copyOf(result);
    }

    private static ExpandedContribution expandDeclaration(ResourceLocation id, DeclaredLootInjection rule,
                                                           DynamicOps<JsonElement> ops) {
        String source = CatalogTopology.modifierSource(rule.source());
        List<LootConditionInfo> conditions = new ArrayList<>(rule.conditions());
        if (rule.chance() < 1.0F) conditions.addAll(LootConditionHandlers.analyzeAll(List.of(
                LootItemRandomChanceCondition.randomChance(rule.chance()).build()), ops, LootConditionDescriptions.EMPTY));
        ItemDefinition item = LootTableCatalog.buildDiscoveredDefinition(rule.signature(),
                Probability.unknown(UnknownReason.NOT_SIMULATED), Set.of(LootOriginKind.MOD_INTEGRATION));
        var uncertainty = rule.unresolved() ? UncertaintyLevel.RUNTIME : UncertaintyLevel.NONE;
        item = withPaths(item, List.of(new LootAcquisitionPath(null, null, conditions, List.of(),
                uncertainty, false)
                .withInlineSource(source)
                .withModifierSource(source)
                .withCompletion(rule.countsForCompletion())));
        return new ExpandedContribution(id, rule.source(), rule.mode(), null, List.of(item), conditions);
    }

    private static ExpandedContribution expandChild(TableDefinition target, InjectionEdge edge, boolean retained,
            List<ChildEntrance> childEntrances, List<ChildEntrance> retainedEntrances, ProjectionBudget.Table budget) {
        ResourceLocation child = target.id();
        List<LootConditionInfo> conditions = edge.conditions();
        String source = CatalogTopology.modifierSource(edge.owner());
        if (retained) {
            if (budget.spend(Stage.COPY, conditions.size()) && budget.spend(Stage.OUTPUT, 1)) {
                retainedEntrances.add(new ChildEntrance(child, conditions, LuckGate.NONE, false, source));
            }
        } else {
            for (ChildEntrance entry : childEntrances) {
                if (!budget.spend(Stage.COPY, (long) conditions.size() + entry.conditions().size())
                        || !budget.spend(Stage.OUTPUT, 1)) break;
                retainedEntrances.add(new ChildEntrance(entry.id(),
                        CatalogProjection.mergeConditions(conditions, entry.conditions()),
                        entry.luck(), entry.luckAffected(), source));
            }
        }
        List<ItemDefinition> items = new ArrayList<>();
        for (ItemDefinition item : target.items()) {
            if (!budget.spend(Stage.VISIT, 1) || !budget.spend(Stage.OUTPUT, 1)) break;
            List<LootAcquisitionPath> paths = new ArrayList<>();
            for (LootAcquisitionPath path : item.acquisitionPaths()) {
                long copies = (long) conditions.size() + path.inheritedConditions().size()
                        + path.entryConditions().size() + path.luckRequirements().size() + path.functions().size();
                if (!budget.spend(Stage.COPY, copies) || !budget.spend(Stage.OUTPUT, 1)) break;
                paths.add(new LootAcquisitionPath(retained ? child : path.sourceChildTable(),
                        path.sourceItemTag(), path.entryConditions(),
                        CatalogProjection.mergeConditions(conditions, path.inheritedConditions()),
                        path.functionUncertainty(), path.luckAffected(), path.luckGate(),
                        path.luckRequirements(), path.functions(),
                        retained || path.sourceChildTable() != null ? null
                                : source != null ? source : path.inlineSource(), path.countsForCompletion(), source));
            }
            if (!paths.isEmpty() || item.acquisitionPaths().isEmpty()) items.add(withPaths(item, paths));
        }
        return new ExpandedContribution(edge.source(), edge.owner(), edge.mode(),
                retained ? child : null, items, conditions);
    }

    private static List<ItemDefinition> merge(TableDefinition table, List<ExpandedContribution> contributions) {
        Map<LootResultSignature, ItemDefinition> items = new LinkedHashMap<>();
        Map<LootResultSignature, MergedItem> merged = new LinkedHashMap<>();
        table.items().forEach(item -> items.put(item.signature(), item));
        for (ExpandedContribution contribution : contributions) {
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
                    base.signature(), List.copyOf(paths.values()), origins, base.adjustmentHints());
        }
    }

    private static ItemDefinition withPaths(ItemDefinition item, List<LootAcquisitionPath> paths) {
        return new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                item.signature(), paths, Set.of(LootOriginKind.MOD_INTEGRATION),
                item.adjustmentHints());
    }
}
