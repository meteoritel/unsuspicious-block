package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.ChildGroup;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.Collectors;

/**
 * 目录的网络传输形态，承载表级结构、概率与场景约束。
 *
 * @param excludedEntries 是否有规则因资格、权重或产出无法确定而从当前输入的概率计算中省略
 */
public record CatalogTableDto(
        ResourceLocation id,
        String hash,
        Component displayName,
        String type,
        EvaluationStatus evaluationStatus,
        List<ResourceLocation> childTables,
        List<ItemEntry> items,
        List<ChildTableEntry> childProbabilities,
        @Nullable SimulationOptions options,
        List<ScenarioBranch> branches, ProjectionCoverage projectionCoverage, boolean possibleUnlisted,
        Map<String, Probability> sourceGroups,
        ModifierNotice.Summary modifierNotices,
        @Nullable LootInvocationCatalog.Entries invocations,
        Map<String, List<ObservationCause>> causes,
        Map<ResourceLocation, Probability> identities,
        boolean excludedEntries) {

    public CatalogTableDto {
        if (options == null && !branches.isEmpty()) {
            throw new IllegalArgumentException("Scenario branches require simulation options");
        }
        childTables = List.copyOf(childTables);
        items = List.copyOf(items);
        childProbabilities = List.copyOf(childProbabilities);
        branches = List.copyOf(branches);
        sourceGroups = Map.copyOf(sourceGroups);
        var indexedCauses = new LinkedHashMap<String, List<ObservationCause>>();
        causes.forEach((key, reasons) -> indexedCauses.put(key, List.copyOf(reasons)));
        causes = Map.copyOf(indexedCauses);
        identities = Map.copyOf(identities);
    }

    /** 当前目录为该表签发了可用的模拟输入。 */
    public boolean isSimulatable() {
        return options != null && !options.tools().isEmpty();
    }

    /** 子表卡对应可读调用，其余产出沿原路径留在父表。 */
    public CatalogTableDto visibleCalls(Descriptor descriptor) {
        var visibleTables = descriptor.children().stream().map(ChildGroup::tableId).collect(Collectors.toSet());
        var visibleAddresses = descriptor.children().stream().flatMap(group -> group.calls().stream()).map(LootInvocationRef::address)
                .collect(Collectors.toSet());
        var children = childProbabilities.stream().filter(child -> visibleTables.contains(child.tableId())).map(child -> {
            var calls = new LinkedHashMap<>(child.calls());
            calls.keySet().retainAll(visibleAddresses);
            return new ChildTableEntry(child.tableId(), child.probability(), child.conditions(), child.adjustmentHints(), calls);
        }).toList();
        var visibleCauses = new LinkedHashMap<>(causes);
        childTables.stream().filter(child -> !visibleTables.contains(child)).forEach(child -> visibleCauses.remove(child.toString()));
        var visibleItems = items.stream().map(item -> {
            var paths = atVisibleSource(item.acquisitionPaths(), visibleTables);
            return paths == item.acquisitionPaths() ? item : new ItemEntry(item.id(), item.displayName(),
                    item.tooltipHint(), item.probability(), item.signature(), paths, item.origins(), item.adjustmentHints());
        }).toList();
        return new CatalogTableDto(id, hash, displayName, type, evaluationStatus,
                childTables.stream().filter(visibleTables::contains).toList(), visibleItems, children, options,
                options == null ? List.of() : descriptor.branches(),
                projectionCoverage, possibleUnlisted, sourceGroups, modifierNotices, invocations, visibleCauses, identities,
                excludedEntries);
    }

    private static List<LootAcquisitionPath> atVisibleSource(List<LootAcquisitionPath> paths,
                                                              Set<ResourceLocation> visibleChildren) {
        if (paths.stream().noneMatch(path -> path.sourceChildTable() != null
                && !visibleChildren.contains(path.sourceChildTable()))) return paths;
        var projected = new LinkedHashMap<LootAcquisitionPath.Identity, LootAcquisitionPath>();
        for (var path : paths) {
            var visible = path.sourceChildTable() == null || visibleChildren.contains(path.sourceChildTable())
                    ? path : path.atParent();
            projected.putIfAbsent(visible.identity(), visible);
        }
        return List.copyOf(projected.values());
    }

    /** 已发布输入中的证据覆盖，独立于请求和计算状态。 */
    public String coverage() {
        if (evaluationStatus != EvaluationStatus.COMPLETE) return "";
        var probabilities = Stream.concat(sourceGroups.values().stream(), Stream.concat(items.stream().map(ItemEntry::probability),
                childProbabilities.stream().map(ChildTableEntry::probability))).toList();
        boolean candidatesUnknown = excludedEntries || possibleUnlisted || !projectionCoverage.candidatesComplete();
        if (probabilities.isEmpty()) return candidatesUnknown ? "unknown" : "empty";
        boolean numeric = probabilities.stream().anyMatch(value -> value.upperBound() >= 0 || value instanceof Probability.Baseline);
        if (!numeric) return "unknown";
        boolean incomplete = probabilities.stream().anyMatch(value -> value.upperBound() < 0
                || value instanceof Probability.Interval);
        return incomplete || candidatesUnknown ? "partial" : "full";
    }

    /** 物品的目录证据与规则。 */
    public record ItemEntry(ResourceLocation id, Component displayName, @Nullable Component tooltipHint,
                            Probability probability, LootResultSignature signature,
                            List<LootAcquisitionPath> acquisitionPaths, Set<LootOriginKind> origins,
                            List<PathHint> adjustmentHints) {
        public ItemEntry {
            acquisitionPaths = List.copyOf(acquisitionPaths);
            origins = Set.copyOf(origins);
            adjustmentHints = List.copyOf(adjustmentHints);
        }
    }

    /** 直接子表的入口概率与条件。 */
    public record ChildTableEntry(ResourceLocation tableId, Probability probability,
                                  List<LootConditionInfo> conditions, List<PathHint> adjustmentHints,
                                  Map<LootInvocationAddress, Probability> calls) {
        public ChildTableEntry {
            conditions = NormalizedRulePool.freeze(conditions);
            adjustmentHints = List.copyOf(adjustmentHints);
            calls = Map.copyOf(calls);
        }
    }

    /** 将内部表定义装配为网络 DTO。 */
    public static CatalogTableDto assemble(TableDefinition table, String hash,
                                           @Nullable SimulationConstraintCatalog constraints,
                                           @Nullable ExpandedTable expansion,
                                           Map<String, String> sourceNames, long generation,
                                           @Nullable LootInvocationCatalog.Entries invocations,
                                           Map<ResourceLocation, Map<LootInvocationAddress, Probability>> callReadings,
                                           Map<String, List<ObservationCause>> causes,
                                           Map<ResourceLocation, Probability> identities,
                                           boolean excludedEntries) {
        List<ItemEntry> items = new ArrayList<>(table.items().size());
        for (ItemDefinition item : table.items()) {
            items.add(new ItemEntry(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                    item.signature(), item.acquisitionPaths(), item.origins(), item.adjustmentHints()));
        }

        List<ChildTableEntry> children = new ArrayList<>(table.childTableProbabilities().size());
        for (ChildTableProbability child : table.childTableProbabilities()) {
            children.add(new ChildTableEntry(child.tableId(), child.probability(),
                    child.conditions(), child.adjustmentHints(), callReadings.getOrDefault(child.tableId(), Map.of())));
        }

        return new CatalogTableDto(table.id(), hash, table.displayName(), table.type(),
                table.evaluationStatus(), table.childTables(), items, children,
                constraints == null ? null : SimulationOptions.from(generation, constraints),
                constraints == null ? List.of() : ScenarioBranchCatalog.plan(table, expansion, sourceNames, "",
                        Set.copyOf(table.childTables()), constraints.entrances()).branches(),
                table.projectionCoverage(), table.possibleUnlisted(), table.sourceGroups(), table.modifierNotices(), invocations, causes,
                identities, excludedEntries);
    }

    /** 还原为内部表定义。 */
    public TableDefinition toTableDefinition() {
        List<ItemDefinition> items = new ArrayList<>(this.items.size());
        for (ItemEntry item : this.items) {
            items.add(new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                    item.signature(), item.acquisitionPaths(), item.origins(), item.adjustmentHints()));
        }

        List<ChildTableProbability> children = new ArrayList<>(this.childProbabilities.size());
        for (ChildTableEntry child : this.childProbabilities) {
            children.add(new ChildTableProbability(child.tableId(), child.probability(),
                    child.conditions(), child.adjustmentHints()));
        }

        return new TableDefinition(this.id, this.displayName, this.type(), items,
                this.evaluationStatus, this.childTables, children, this.projectionCoverage, this.possibleUnlisted,
                this.sourceGroups, this.modifierNotices);
    }

}
