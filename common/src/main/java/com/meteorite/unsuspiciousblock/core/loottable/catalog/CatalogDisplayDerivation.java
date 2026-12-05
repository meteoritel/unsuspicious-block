package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler.UncertaintyLevel;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PathHintAnalyzer;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationScenario;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature.SignatureType;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 只消费固定读快照的展示派生，不访问当代全局状态和 LRU。 */
public final class CatalogDisplayDerivation {
    private CatalogDisplayDerivation() {
    }

    /** 将当前输入的证据投影到目录，保留静态条件及该输入的发现。 */
    public static TableDefinition derive(TableDefinition raw, SimulationConstraintCatalog constraint,
                                         TableDefinition planningTable, SimulationInput input,
                                         SimulationMeasurement reading, EvaluationStatus status, DynamicOps<JsonElement> signatureOps) {
        boolean pathsComplete = raw.projectionCoverage().pathsComplete();
        var discovery = reading.discoveredSignatures();
        SimulationScenario scenario = constraint.buildExecutionScenario(input, planningTable);
        List<ItemDefinition> items = new ArrayList<>(raw.items().size() + discovery.size());
        Set<String> remaining = new LinkedHashSet<>(discovery.keySet());
        for (ItemDefinition item : raw.items()) {
            String key = item.signature().toStoredKey();
            remaining.remove(key);
            var evidence = reading.itemProbabilities().get(key);
            if (status == EvaluationStatus.COMPLETE && item.signature().type() == SignatureType.APPROX_ITEM_ONLY
                    && evidence instanceof Probability.Exact(var probability) && probability == 0
                    && discovery.values().stream().anyMatch(candidate -> item.id().equals(candidate.itemId()))) {
                continue;
            }
            boolean applicable = scenario.applicableSignatures().contains(key)
                    && item.acquisitionPaths().stream().anyMatch(path ->
                            path.active(input.disabledMods())
                                    && ScenarioConditionEvaluator.isLuckSatisfied(path.luckGate(), input.params().luck()));
            List<PathHint> hints = !pathsComplete || applicable || evidence instanceof Probability.Unknown || evidence instanceof Probability.Baseline
                    || evidence != null && !evidence.isZeroHit() && evidence.upperBound() > 0
                    ? List.of() : PathHintAnalyzer.hintsFor(item.acquisitionPaths());
            var activePaths = item.acquisitionPaths().stream().filter(path -> path.active(input.disabledMods())).toList();
            boolean inactive = activePaths.isEmpty() && !item.acquisitionPaths().isEmpty() && pathsComplete
                    && (evidence == null || evidence.upperBound() == 0);
            var paths = new LinkedHashMap<LootAcquisitionPath.Identity, LootAcquisitionPath>();
            activePaths.forEach(path -> paths.put(path.identity(), path));
            appendNewSources(paths, discoveredPaths(reading, key));
            items.add(new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(),
                    inactive ? new Probability.Excluded() : display(evidence, hints),
                    item.signature(), List.copyOf(paths.values()), item.origins(), inactive ? List.of() : hints));
        }

        for (String key : remaining) {
            var signature = discovery.get(key);
            var item = LootTableCatalog.buildDiscoveredDefinition(signature, display(reading.itemProbabilities().get(key), List.of()),
                    Set.of(LootOriginKind.UNKNOWN_RUNTIME), signatureOps);
            items.add(new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(), item.probability(),
                    item.signature(), discoveredPaths(reading, key), item.origins()));
        }

        var world = constraint.worldSelection(input);
        Set<String> enabled = Set.copyOf(input.enabledConditions());
        List<ChildTableProbability> childProbabilities = new ArrayList<>();
        for (ChildTableProbability child : raw.childTableProbabilities()) {
            ResourceLocation id = child.tableId();
            var conditions = child.conditions();
            var evidence = reading.childProbabilities().get(id);
            var gate = constraint.childEntryLuckGates().get(id);
            boolean applicable = scenario.applicableChildTables().contains(id)
                    && ScenarioConditionEvaluator.isLuckSatisfied(gate, input.params().luck())
                    && ScenarioConditionEvaluator.areScenarioConditionsSatisfied(conditions, enabled, world);
            List<PathHint> hints = !pathsComplete || applicable || evidence instanceof Probability.Unknown || evidence instanceof Probability.Baseline
                    || evidence != null && !evidence.isZeroHit() && evidence.upperBound() > 0
                    ? List.of() : PathHintAnalyzer.hintsForChildEntry(
                            childTableConditions(raw, id),
                            gate, constraint.luckAffectedChildren().contains(id));
            childProbabilities.add(new ChildTableProbability(id, display(evidence, hints), conditions, hints));
        }

        Map<String, Probability> groups = new LinkedHashMap<>();
        raw.sourceGroups().keySet().forEach(source -> groups.put(source, display(reading.groupProbabilities().get(source), List.of())));
        boolean possibleUnlisted = reading.possibleUnlisted()
                || status == EvaluationStatus.PENDING && raw.possibleUnlisted();
        return new TableDefinition(raw.id(), raw.displayName(), raw.type(), items,
                status, raw.childTables(), childProbabilities, raw.projectionCoverage(), possibleUnlisted, groups,
                raw.modifierNotices());
    }

    private static Probability display(Probability.Evidence evidence, List<PathHint> hints) {
        if (evidence != null) return evidence;
        return hints.isEmpty() ? Probability.uncovered() : Probability.needsCondition(hints);
    }

    /** 保留停用来源的目录位置，向当前网格投影独占来源的排除状态。 */
    public static TableDefinition excludeSources(TableDefinition table, List<ScenarioBranch> branches,
                                                 Collection<String> disabledMods) {
        if (disabledMods.isEmpty() || !table.projectionCoverage().pathsComplete()) return table;
        var excluded = new Probability.Excluded();
        List<ItemDefinition> items = table.items().stream().map(item -> {
            var paths = item.acquisitionPaths();
            if (paths.isEmpty()) return item;
            var active = paths.stream().filter(path -> path.active(disabledMods)).toList();
            if (active.size() == paths.size()) return item;
            return new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(),
                    active.isEmpty() ? excluded : item.probability(), item.signature(), active, item.origins(),
                    active.isEmpty() ? List.of() : item.adjustmentHints());
        }).toList();
        Map<String, Boolean> activeChildren = new LinkedHashMap<>();
        for (ScenarioBranch branch : branches) {
            if (branch.kind().equals("table")) {
                activeChildren.merge(branch.target(), !disabledMods.contains(branch.sourceKey()), Boolean::logicalOr);
            }
        }
        List<ChildTableProbability> children = table.childTableProbabilities().stream().map(child ->
                Boolean.FALSE.equals(activeChildren.get(child.tableId().toString()))
                        ? new ChildTableProbability(child.tableId(), excluded, child.conditions(), List.of()) : child).toList();
        Map<String, Probability> groups = new LinkedHashMap<>(table.sourceGroups());
        groups.replaceAll((source, probability) -> disabledMods.contains(source) ? excluded : probability);
        return new TableDefinition(table.id(), table.displayName(), table.type(), items, table.evaluationStatus(),
                table.childTables(), children, table.projectionCoverage(), table.possibleUnlisted(), groups, table.modifierNotices());
    }

    private static List<LootAcquisitionPath> discoveredPaths(SimulationMeasurement reading, String signature) {
        List<LootAcquisitionPath> paths = new ArrayList<>();
        if (reading.discoveredDirectly().contains(signature)) {
            paths.add(discoveredPath(null, null));
        }
        for (ResourceLocation childSource : reading.discoveredChildSources().getOrDefault(signature, List.of())) {
            paths.add(discoveredPath(childSource, null));
        }
        for (String source : reading.discoveredInlineSources().getOrDefault(signature, List.of())) {
            paths.add(discoveredPath(null, source));
        }
        return List.copyOf(paths);
    }

    private static LootAcquisitionPath discoveredPath(@Nullable ResourceLocation child,
                                                      @Nullable String source) {
        return new LootAcquisitionPath(child, null, List.of(), List.of(), UncertaintyLevel.RUNTIME,
                false, null, List.of(), List.of(), source, false, source, null);
    }

    private static void appendNewSources(Map<LootAcquisitionPath.Identity, LootAcquisitionPath> paths,
                                         List<LootAcquisitionPath> observed) {
        for (var source : observed) {
            if (paths.values().stream().noneMatch(path -> Objects.equals(path.sourceChildTable(), source.sourceChildTable())
                    && Objects.equals(path.inlineSource(), source.inlineSource()))) {
                paths.put(source.identity(), source);
            }
        }
    }

    private static List<LootConditionInfo> childTableConditions(TableDefinition parent, ResourceLocation childTable) {
        LinkedHashMap<ConditionIdentity, LootConditionInfo> conditions = new LinkedHashMap<>();
        for (ItemDefinition item : parent.items()) {
            for (LootAcquisitionPath path : item.acquisitionPaths()) {
                if (!childTable.equals(path.sourceChildTable())) {
                    continue;
                }
                for (LootConditionInfo condition : path.allConditions()) {
                    conditions.putIfAbsent(ConditionIdentity.of(condition), condition);
                }
            }
        }
        return List.copyOf(conditions.values());
    }
}
