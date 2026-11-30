package com.meteorite.unsuspiciousblock.core.loottable.injection;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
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
import java.util.Arrays;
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
            Map<ResourceLocation, List<DeclaredLootInjection>> declarations, List<InjectionEdge> edges,
            CatalogTopology topology, Map<ResourceLocation, List<ChildEntrance>> entrances,
            HolderLookup.Provider registries) {
        DynamicOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        Map<ResourceLocation, List<ExpandedContribution>> direct = new LinkedHashMap<>();
        declarations.forEach((id, rules) -> {
            List<ExpandedContribution> contributions = new ArrayList<>();
            for (DeclaredLootInjection rule : rules) {
                List<LootConditionInfo> conditions = new ArrayList<>(rule.conditions());
                if (rule.chance() < 1.0F) conditions.addAll(LootConditionHandlers.analyzeAll(List.of(
                        LootItemRandomChanceCondition.randomChance(rule.chance()).build()), ops, LootConditionDescriptions.EMPTY));
                ItemDefinition item = LootTableCatalog.buildDiscoveredDefinition(rule.signature(),
                        Probability.unknown(UnknownReason.NOT_SIMULATED), Set.of(LootOriginKind.MOD_INTEGRATION));
                item = withPaths(item, List.of(new LootAcquisitionPath(null, conditions, List.of())
                        .withInlineSource(CatalogTopology.modifierSource(rule.source()))
                        .withCompletion(rule.countsForCompletion())));
                contributions.add(new ExpandedContribution(id, rule.source(), rule.mode(), null,
                        List.of(item), conditions));
            }
            direct.put(id, List.copyOf(contributions));
        });
        Map<ResourceLocation, List<InjectionEdge>> bySource = new LinkedHashMap<>();
        for (InjectionEdge edge : edges) {
            if (topology.retains(edge.source()) && !edge.source().equals(edge.target()) && tables.containsKey(edge.target())) {
                bySource.computeIfAbsent(edge.source(), ignored -> new ArrayList<>()).add(edge);
            }
        }
        Map<ResourceLocation, ExpandedTable> result = new LinkedHashMap<>();
        tables.forEach((id, raw) -> {
            if (!topology.retains(id)) return;
            List<ExpandedContribution> contributions = new ArrayList<>(direct.getOrDefault(id, List.of()));
            List<InjectionEdge> outgoing = bySource.getOrDefault(id, List.of());
            List<ChildEntrance> allEntrances = new ArrayList<>(entrances.get(id));
            expandChildren(tables, outgoing, topology, entrances, contributions, allEntrances);
            TableDefinition planning = merge(raw, contributions);
            TableDefinition display = planning;
            List<ResourceLocation> childTables = raw.childTables();
            List<ChildTableProbability> children = childTables.stream().map(child ->
                    new ChildTableProbability(child, Probability.unknown(UnknownReason.NOT_SIMULATED),
                            CatalogProjection.commonConditions(allEntrances.stream().filter(entry -> entry.id().equals(child))
                                    .map(ChildEntrance::conditions).toList()), List.of())).toList();
            Map<String, Probability> sourceGroups = CatalogProjection.sourceGroups(planning.items());
            display = new TableDefinition(id, raw.displayName(), raw.type(), display.items(),
                    raw.evaluationStatus(), childTables, children, false, sourceGroups, raw.modifierNotices());
            TableDefinition planned = new TableDefinition(id, raw.displayName(), raw.type(), planning.items(),
                    raw.evaluationStatus(), childTables, children, false, sourceGroups, raw.modifierNotices());
            result.put(id, new ExpandedTable(raw, display, planned, contributions, allEntrances));
        });
        return Map.copyOf(result);
    }

    private static void expandChildren(Map<ResourceLocation, TableDefinition> tables,
            List<InjectionEdge> outgoing, CatalogTopology topology, Map<ResourceLocation, List<ChildEntrance>> entrances,
            List<ExpandedContribution> result, List<ChildEntrance> retainedEntrances) {
        for (InjectionEdge edge : outgoing) {
            ResourceLocation child = edge.target();
            boolean retained = topology.retains(child);
            List<LootConditionInfo> conditions = edge.conditions();
            String source = CatalogTopology.modifierSource(edge.owner());
            if (retained) {
                retainedEntrances.add(new ChildEntrance(child, conditions, LuckGate.NONE, false));
            } else {
                for (ChildEntrance entry : entrances.get(child)) {
                    retainedEntrances.add(new ChildEntrance(entry.id(),
                            CatalogProjection.mergeConditions(conditions, entry.conditions()), entry.luck(), entry.luckAffected()));
                }
            }
            TableDefinition target = tables.get(child);
            List<ItemDefinition> items = target.items().stream().map(item -> withPaths(item,
                    item.acquisitionPaths().stream().map(path -> new LootAcquisitionPath(
                            retained ? child : path.sourceChildTable(),
                            path.sourceItemTag(), path.entryConditions(),
                            CatalogProjection.mergeConditions(conditions, path.inheritedConditions()),
                            path.functionUncertainty(), path.luckAffected(), path.luckGate(),
                            path.luckRequirements(), path.functions(),
                            retained || path.sourceChildTable() != null ? null
                                    : source != null ? source : path.inlineSource(), path.countsForCompletion())).toList())).toList();
            result.add(new ExpandedContribution(edge.source(), edge.owner(), edge.mode(),
                    retained ? child : null, items, conditions));
        }
    }

    private static TableDefinition merge(TableDefinition table, List<ExpandedContribution> contributions) {
        Map<LootResultSignature, ItemDefinition> items = new LinkedHashMap<>();
        table.items().forEach(item -> items.put(item.signature(), item));
        for (ExpandedContribution contribution : contributions) for (ItemDefinition added : contribution.items()) {
            ItemDefinition previous = items.get(added.signature());
            if (previous == null) { items.put(added.signature(), added); continue; }
            Map<Object, LootAcquisitionPath> paths = new LinkedHashMap<>();
            previous.acquisitionPaths().forEach(path -> paths.put(pathKey(path), path));
            added.acquisitionPaths().forEach(path -> paths.putIfAbsent(pathKey(path), path));
            Set<LootOriginKind> origins = new LinkedHashSet<>(previous.origins());
            origins.add(LootOriginKind.MOD_INTEGRATION);
            items.put(previous.signature(), new ItemDefinition(previous.id(), previous.displayName(), previous.tooltipHint(),
                    previous.probability(), previous.signature(), List.copyOf(paths.values()), origins,
                    previous.adjustmentHints()));
        }
        return new TableDefinition(table.id(), table.displayName(), table.type(), List.copyOf(items.values()),
                table.evaluationStatus(), table.childTables(), table.childTableProbabilities(),
                table.possibleUnlisted(), table.sourceGroups(), table.modifierNotices());
    }

    private static Object pathKey(LootAcquisitionPath path) {
        return Arrays.asList(path.sourceChildTable(), path.sourceItemTag(), path.inlineSource(), path.countsForCompletion(),
                path.entryConditions().stream().map(LootConditionInfo::identity).toList(),
                path.inheritedConditions().stream().map(LootConditionInfo::identity).toList(),
                path.functionUncertainty(), path.luckAffected(), path.luckGate(), path.luckRequirements(),
                path.functions().stream().map(DeclaredInjectionExpansion::functionKey).toList());
    }

    private static Object functionKey(LootFunctionInfo function) {
        return List.of(function.functionType(), function.description(), function.effect(), function.fidelity(),
                function.conditions().stream().map(LootConditionInfo::identity).toList(),
                function.children().stream().map(DeclaredInjectionExpansion::functionKey).toList(), function.metadata());
    }

    private static ItemDefinition withPaths(ItemDefinition item, List<LootAcquisitionPath> paths) {
        return new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                item.signature(), paths, Set.of(LootOriginKind.MOD_INTEGRATION),
                item.adjustmentHints());
    }
}
