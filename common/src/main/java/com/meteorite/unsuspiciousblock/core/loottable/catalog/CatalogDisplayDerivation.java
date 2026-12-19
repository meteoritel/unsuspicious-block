package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler.UncertaintyLevel;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PathHintAnalyzer;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.ChildGroup;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta.ChildReading;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta.Discovery;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta.ItemReading;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature.SignatureType;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 将当前测量转成阅读增量，并将增量与静态详情组合为显示模型。 */
public final class CatalogDisplayDerivation {
    private static final Probability PENDING = Probability.unknown(UnknownReason.NOT_SIMULATED);

    private CatalogDisplayDerivation() {}

    /** 共享基准的管理读取与单播场景使用相同的测量派生。 */
    public static TableDefinition derive(TableDefinition table, SimulationConstraintCatalog constraint,
                                         SimulationInput input, SimulationMeasurement reading,
                                         EvaluationStatus status, DynamicOps<JsonElement> signatureOps) {
        var delta = delta(table, table, constraint, input, reading, Set.of(), status, signatureOps);
        return apply(table, table, null, delta, input.disabledMods());
    }

    /** 将求值证据转为增量，合法的静态签名直接引用详情。 */
    public static ScenarioMeasurementDelta delta(TableDefinition catalog, TableDefinition scope,
                                                  SimulationConstraintCatalog constraint, SimulationInput input,
                                                  SimulationMeasurement reading, Set<LootResultSignature> enchanted,
                                                  EvaluationStatus status,
                                                  DynamicOps<JsonElement> signatureOps) {
        var scenario = constraint.buildExecutionScenario(input, scope);
        var discovered = reading.discoveredSignatures();
        var remaining = new LinkedHashMap<>(discovered);
        boolean candidatesComplete = scope.projectionCoverage().candidatesComplete();
        boolean pathsComplete = scope.projectionCoverage().pathsComplete();
        Map<LootResultSignature, ItemReading> items = new LinkedHashMap<>();
        for (var item : scope.items()) {
            String key = item.signature().toStoredKey();
            remaining.remove(key);
            var evidence = reading.itemProbabilities().get(key);
            if (status == EvaluationStatus.COMPLETE && item.signature().type() == SignatureType.APPROX_ITEM_ONLY
                    && evidence instanceof Probability.Exact(var value) && value == 0
                    && discovered.values().stream().anyMatch(candidate -> candidate.similarInjectionSource() == null
                            && item.id().equals(candidate.itemId()))) continue;
            boolean applicable = scenario.applicableSignatures().contains(key)
                    && item.acquisitionPaths().stream().anyMatch(path -> path.active(input.disabledMods())
                            && ScenarioConditionEvaluator.isLuckSatisfied(path.luckGate(), input.params().luck()));
            boolean allPathsDisabled = !item.acquisitionPaths().isEmpty()
                    && item.acquisitionPaths().stream().noneMatch(path -> path.active(input.disabledMods()));
            boolean inactive = allPathsDisabled && isInactiveEvidence(evidence, candidatesComplete);
            String owner = item.signature().similarInjectionSource();
            boolean disabled = owner != null && input.disabledMods().contains(owner);
            var hints = owner != null || inactive
                    || !shouldSuggest(pathsComplete, applicable, evidence)
                    ? List.<PathHint>of() : PathHintAnalyzer.hintsFor(item.acquisitionPaths());
            var probability = inactive || disabled
                    ? new Probability.Excluded(disabledOwners(item, input.disabledMods()))
                    : display(evidence, hints);
            items.put(item.signature(), itemReading(reading, key, probability, hints, null, enchanted.contains(item.signature())));
        }
        var published = catalog.items().stream().map(ItemDefinition::signature).collect(Collectors.toSet());
        remaining.forEach((key, signature) -> {
            String owner = signature.similarInjectionSource();
            var probability = owner != null && input.disabledMods().contains(owner)
                    ? new Probability.Excluded(List.of(owner)) : display(reading.itemProbabilities().get(key), List.of());
            Discovery discovery = null;
            if (!published.contains(signature)) {
                var item = LootTableCatalog.buildDiscoveredDefinition(signature, probability,
                        Set.of(LootOriginKind.UNKNOWN_RUNTIME), signatureOps);
                discovery = new Discovery(CatalogIndexData.customName(item.id(), item.displayName()), item.tooltipHint());
            }
            items.put(signature, itemReading(reading, key, probability, List.of(), discovery, enchanted.contains(signature)));
        });
        Map<ResourceLocation, ChildReading> children = new LinkedHashMap<>();
        for (var child : scope.childTableProbabilities()) {
            var id = child.tableId();
            var evidence = reading.childProbabilities().get(id);
            var hints = shouldSuggest(pathsComplete, scenario.applicableChildTables().contains(id), evidence)
                    ? PathHintAnalyzer.hintsForChildEntry(child.conditions(), constraint.childEntryLuckGates().get(id),
                            constraint.luckAffectedChildren().contains(id)) : List.<PathHint>of();
            children.put(id, new ChildReading(display(evidence, hints), hints, reading.callProbabilities().getOrDefault(id, Map.of())));
        }
        Map<String, Probability> groups = new LinkedHashMap<>();
        Map<LootResultSignature, ItemDefinition> groupedCandidates = new LinkedHashMap<>();
        for (var item : scope.items()) {
            if (items.containsKey(item.signature())) {
                groupedCandidates.put(item.signature(), item);
            }
        }
        for (var signature : items.keySet()) {
            if (signature.similarInjectionSource() != null && !groupedCandidates.containsKey(signature)) {
                groupedCandidates.put(signature, LootTableCatalog.buildDiscoveredDefinition(signature, PENDING,
                        Set.of(LootOriginKind.MOD_INTEGRATION), signatureOps));
            }
        }
        CatalogProjection.sourceGroups(List.copyOf(groupedCandidates.values())).keySet().forEach(source ->
                groups.put(source, input.disabledMods().contains(source) ? new Probability.Excluded(List.of(source))
                        : display(reading.groupProbabilities().get(source), List.of())));
        return new ScenarioMeasurementDelta(status, reading.possibleUnlisted() || status == EvaluationStatus.PENDING && scope.possibleUnlisted(),
                reading.excludedEntries(), false, items, children, groups, new LinkedHashMap<>(reading.identityProbabilities()), reading.causes(), reading.removals());
    }

    private static boolean shouldSuggest(boolean pathsComplete, boolean applicable, @Nullable Probability.Evidence evidence) {
        return pathsComplete && !applicable && !(evidence instanceof Probability.Unknown)
                && (evidence == null || !(evidence.primaryReading() instanceof Probability.Baseline))
                && (evidence == null || evidence.isZeroHit() || evidence.upperBound() <= 0);
    }

    private static ItemReading itemReading(SimulationMeasurement reading, String key, Probability probability,
                                           List<PathHint> hints, @Nullable Discovery discovery, boolean enchanted) {
        return new ItemReading(probability, hints, reading.discoveredDirectly().contains(key),
                reading.discoveredChildSources().getOrDefault(key, List.of()),
                reading.discoveredInlineSources().getOrDefault(key, List.of()), discovery, enchanted);
    }

    /** 打开物理调用时应用原生范围及可见入口，随后叠加当前输入的测量。 */
    public static TableDefinition overlay(TableDetailData detail, @Nullable Descriptor descriptor,
                                          @Nullable ScenarioMeasurementDelta delta, Collection<String> disabledMods) {
        var table = detail.definition();
        if (descriptor == null) return table;
        boolean full = descriptor.ref().address().mode().runsModifiers();
        TableDefinition scoped = table;
        if (!full) {
            var items = new ArrayList<ItemDefinition>();
            for (int i = 0; i < table.items().size(); i++) {
                int count = detail.nativePathCounts().get(i);
                if (count < 0) continue;
                var item = table.items().get(i);
                items.add(new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(), PENDING,
                        item.signature(), item.acquisitionPaths().subList(0, count), Set.of(LootOriginKind.STATIC)));
            }
            scoped = new TableDefinition(table.id(), table.displayName(), table.type(), items, EvaluationStatus.PENDING,
                    table.childTables(), table.childTableProbabilities(), detail.nativeCoverage(), false,
                    CatalogProjection.sourceGroups(items), new ModifierNotice.Summary(List.of(), 0));
        }
        var applied = apply(table, scoped, descriptor, delta, disabledMods);
        return excludeSources(applied, descriptor.branches(), disabledMods);
    }

    private static TableDefinition apply(TableDefinition catalog, TableDefinition scope, @Nullable Descriptor descriptor,
                                         @Nullable ScenarioMeasurementDelta delta, Collection<String> disabledMods) {
        var visible = descriptor == null ? Set.copyOf(scope.childTables())
                : descriptor.childConditions().keySet();
        var remaining = delta == null ? Map.<LootResultSignature, ItemReading>of() : new LinkedHashMap<>(delta.items());
        List<ItemDefinition> items = new ArrayList<>();
        for (var item : scope.items()) {
            ItemReading measured = delta == null ? null : remaining.remove(item.signature());
            if (delta != null && measured == null) continue;
            List<LootAcquisitionPath> paths = item.acquisitionPaths();
            if (measured != null) {
                paths = paths.stream().filter(path -> path.active(disabledMods)).toList();
            }
            if (descriptor != null || measured != null) {
                var indexed = new LinkedHashMap<LootAcquisitionPath.Identity, LootAcquisitionPath>();
                for (var path : paths) {
                    var shown = descriptor != null && path.sourceChildTable() != null && !visible.contains(path.sourceChildTable())
                            ? path.atParent() : path;
                    indexed.putIfAbsent(shown.identity(), shown);
                }
                if (measured != null) appendNewSources(indexed, discoveredPaths(measured));
                paths = List.copyOf(indexed.values());
            }
            var hint = measured == null ? item.tooltipHint() : measured.tooltipHint(item.tooltipHint());
            items.add(new ItemDefinition(item.id(), item.displayName(), hint,
                    measured == null ? PENDING : measured.probability(), item.signature(), paths, item.origins(),
                    measured == null ? List.of() : measured.hints(),
                    delta == null ? null : delta.removals().get(item.signature().toStoredKey())));
        }
        if (!remaining.isEmpty()) {
            var published = new LinkedHashMap<LootResultSignature, ItemDefinition>();
            catalog.items().forEach(item -> published.put(item.signature(), item));
            remaining.keySet().stream().sorted(Comparator.comparing(LootResultSignature::toStoredKey)).forEach(signature -> {
                var measured = remaining.get(signature);
                var known = published.get(signature);
                var discovery = measured.discovery();
                var id = signature.itemId();
                items.add(new ItemDefinition(id,
                        discovery == null ? known.displayName() : CatalogIndexData.displayName(id, discovery.customName()),
                        measured.tooltipHint(discovery == null ? known.tooltipHint() : discovery.tooltipHint()), measured.probability(),
                        signature, discoveredPaths(measured), Set.of(LootOriginKind.UNKNOWN_RUNTIME), measured.hints(), null));
            });
        }
        var childIds = descriptor == null ? scope.childTables() : descriptor.children().stream().map(ChildGroup::tableId).toList();
        List<ChildTableProbability> children = new ArrayList<>();
        for (var id : childIds) {
            var conditions = descriptor == null ? scope.childTableProbabilities().stream().filter(child -> child.tableId().equals(id))
                    .findFirst().orElseThrow().conditions() : descriptor.childConditions().get(id);
            var measured = delta == null ? null : delta.children().get(id);
            children.add(new ChildTableProbability(id, measured == null ? PENDING : measured.probability(), conditions,
                    measured == null ? List.of() : measured.hints()));
        }
        return new TableDefinition(scope.id(), scope.displayName(), scope.type(), items,
                delta == null ? EvaluationStatus.PENDING : delta.evaluationStatus(), childIds, children,
                scope.projectionCoverage(), delta == null ? scope.possibleUnlisted() : delta.possibleUnlisted(),
                delta == null ? scope.sourceGroups() : delta.sourceGroups(), scope.modifierNotices());
    }

    private static Probability display(@Nullable Probability.Evidence evidence, List<PathHint> hints) {
        if (evidence != null) return evidence;
        return hints.isEmpty() ? Probability.uncovered() : Probability.needsCondition(hints);
    }

    /** 保留停用来源的目录位置，向当前网格投影独占来源的排除状态与显式停用归属。 */
    private static TableDefinition excludeSources(TableDefinition table, List<ScenarioBranch> branches,
                                                  Collection<String> disabledMods) {
        if (disabledMods.isEmpty()) return table;
        boolean candidatesComplete = table.projectionCoverage().candidatesComplete();
        List<ItemDefinition> items = table.items().stream().map(item -> {
            String similarOwner = item.signature().similarInjectionSource();
            boolean similarDisabled = similarOwner != null && disabledMods.contains(similarOwner);
            var paths = item.acquisitionPaths();
            var active = paths.stream().filter(path -> path.active(disabledMods)).toList();
            var owners = disabledOwners(item, disabledMods);
            if (similarDisabled) {
                return new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(),
                        new Probability.Excluded(owners), item.signature(), List.of(), item.origins(),
                        List.of(), null);
            }
            if (!paths.isEmpty() && active.isEmpty()) {
                boolean exclude = candidatesComplete
                        || item.probability().primaryReading() instanceof Probability.Excluded
                        || item.probability() instanceof Probability.Exact(double chance) && chance == 0;
                return new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(),
                        exclude ? new Probability.Excluded(owners) : item.probability(), item.signature(), active,
                        item.origins(), exclude ? List.of() : item.adjustmentHints(),
                        exclude ? null : item.removal());
            }
            if (active.size() != paths.size()) {
                return new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(),
                        item.probability(), item.signature(), active, item.origins(),
                        item.adjustmentHints(), item.removal());
            }
            return item;
        }).toList();
        Map<String, Boolean> activeChildren = new LinkedHashMap<>();
        Map<String, Set<String>> disabledChildOwners = new LinkedHashMap<>();
        for (ScenarioBranch branch : branches) {
            if (branch.kind().equals("table")) {
                boolean disabled = disabledMods.contains(branch.sourceKey());
                activeChildren.merge(branch.target(), !disabled, Boolean::logicalOr);
                if (disabled) {
                    disabledChildOwners.computeIfAbsent(branch.target(), ignored -> new LinkedHashSet<>())
                            .add(branch.sourceKey());
                }
            }
        }
        List<ChildTableProbability> children = table.childTableProbabilities().stream().map(child -> {
            String key = child.tableId().toString();
            boolean allDisabled = Boolean.FALSE.equals(activeChildren.get(key));
            boolean exclude = allDisabled && (candidatesComplete
                    || child.probability().primaryReading() instanceof Probability.Excluded
                    || child.probability() instanceof Probability.Exact(double chance) && chance == 0);
            if (!exclude) return child;
            var owners = new LinkedHashSet<>(disabledChildOwners.getOrDefault(key, Set.of()));
            if (child.probability().primaryReading() instanceof Probability.Excluded(var existing)) {
                owners.addAll(existing);
            }
            return new ChildTableProbability(child.tableId(), new Probability.Excluded(List.copyOf(owners)),
                    child.conditions(), List.of());
        }).toList();
        Map<String, Probability> groups = new LinkedHashMap<>(table.sourceGroups());
        groups.replaceAll((source, probability) -> disabledMods.contains(source)
                ? new Probability.Excluded(List.of(source)) : probability);
        return new TableDefinition(table.id(), table.displayName(), table.type(), items, table.evaluationStatus(),
                table.childTables(), children, table.projectionCoverage(), table.possibleUnlisted(), groups, table.modifierNotices());
    }

    private static boolean isInactiveEvidence(@Nullable Probability.Evidence evidence, boolean candidatesComplete) {
        if (evidence == null) return true;
        if (evidence instanceof Probability.Exact(double chance) && chance == 0) return true;
        return candidatesComplete && evidence instanceof Probability.Unknown(var reason)
                && reason == UnknownReason.NOT_SIMULATED;
    }

    private static List<String> disabledOwners(ItemDefinition item, Collection<String> disabledMods) {
        var owners = new LinkedHashSet<String>();
        if (item.probability().primaryReading() instanceof Probability.Excluded(var existing)) {
            owners.addAll(existing);
        }
        String similar = item.signature().similarInjectionSource();
        if (similar != null && disabledMods.contains(similar)) {
            owners.add(similar);
        }
        for (var path : item.acquisitionPaths()) {
            if (!path.active(disabledMods) && path.modifierSource() != null) {
                owners.add(path.modifierSource());
            }
        }
        return List.copyOf(owners);
    }

    private static List<LootAcquisitionPath> discoveredPaths(ItemReading reading) {
        List<LootAcquisitionPath> paths = new ArrayList<>();
        if (reading.direct()) paths.add(discoveredPath(null, null));
        for (var child : reading.childSources()) paths.add(discoveredPath(child, null));
        for (var source : reading.inlineSources()) paths.add(discoveredPath(null, source));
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
}
