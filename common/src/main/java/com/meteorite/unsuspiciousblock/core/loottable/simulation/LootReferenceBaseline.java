package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Call;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Effect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Modifier;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance.Tier;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 为完整链无法量化的目标补充省略不透明修改器后的参考概率。 */
final class LootReferenceBaseline {
    private LootReferenceBaseline() {}

    static LootProgram project(LootProgram program, Set<ResourceLocation> excluded) {
        var modifiers = projectModifiers(program.modifiers(), excluded);
        return modifiers == program.modifiers() ? program : new LootProgram(program.root(), modifiers, program.splitRoot());
    }

    private static List<Modifier> projectModifiers(List<Modifier> modifiers, Set<ResourceLocation> excluded) {
        var retained = new ArrayList<Modifier>();
        boolean changed = false;
        for (var modifier : modifiers) {
            if (modifier.provenance().tier() == Tier.OPAQUE_FALLBACK) {
                excluded.add(modifier.id());
                changed = true;
                continue;
            }
            var paths = new ArrayList<Effect>();
            boolean changedPaths = false;
            for (var effect : modifier.paths()) {
                var calls = new ArrayList<Call>();
                boolean changedCalls = false;
                for (var call : effect.draws()) {
                    var childModifiers = projectModifiers(call.modifiers(), excluded);
                    boolean changedChild = childModifiers != call.modifiers();
                    calls.add(changedChild ? new Call(call.site(), call.table(), childModifiers) : call);
                    changedCalls |= changedChild;
                }
                paths.add(changedCalls ? effect.withDraws(List.copyOf(calls)) : effect);
                changedPaths |= changedCalls;
            }
            retained.add(changedPaths ? modifier.withPaths(List.copyOf(paths)) : modifier);
            changed |= changedPaths;
        }
        return changed ? List.copyOf(retained) : modifiers;
    }

    static boolean needsReference(@Nullable Probability probability) {
        return switch (probability) {
            case Probability.Unknown(var reason) -> reason == UnknownReason.UNMODELED_MODIFIER;
            case Probability.Interval interval -> interval.reason() == UnknownReason.UNMODELED_MODIFIER;
            case null, default -> false;
        };
    }

    static boolean needsReference(SimulationMeasurement measurement) {
        return measurement.itemProbabilities().values().stream().anyMatch(LootReferenceBaseline::needsReference)
                || measurement.identityProbabilities().values().stream().anyMatch(LootReferenceBaseline::needsReference)
                || measurement.childProbabilities().values().stream().anyMatch(LootReferenceBaseline::needsReference)
                || measurement.groupProbabilities().values().stream().anyMatch(LootReferenceBaseline::needsReference)
                || measurement.callProbabilities().values().stream().anyMatch(calls ->
                        calls.values().stream().anyMatch(LootReferenceBaseline::needsReference));
    }

    static SimulationMeasurement merge(SimulationMeasurement full, SimulationMeasurement reference,
                                       List<ResourceLocation> excluded) {
        var calls = new LinkedHashMap<ResourceLocation, Map<LootInvocationAddress, Probability>>();
        full.callProbabilities().forEach((id, readings) -> {
            var referenceCalls = reference.callProbabilities().getOrDefault(id, Map.of());
            var merged = new LinkedHashMap<LootInvocationAddress, Probability>();
            readings.forEach((address, probability) -> merged.put(address,
                    probability instanceof Evidence evidence ? withReference(evidence, referenceCalls.get(address), excluded)
                            : probability));
            calls.put(id, Map.copyOf(merged));
        });
        return new SimulationMeasurement(
                mergeEvidence(full.itemProbabilities(), reference.itemProbabilities(), excluded),
                mergeEvidence(full.childProbabilities(), reference.childProbabilities(), excluded),
                mergeEvidence(full.groupProbabilities(), reference.groupProbabilities(), excluded),
                full.discoveredSignatures(), full.discoveredDirectly(), full.discoveredChildSources(),
                full.discoveredInlineSources(), full.possibleUnlisted(),
                mergeEvidence(full.identityProbabilities(), reference.identityProbabilities(), excluded),
                calls, full.causes(), Map.of(), true);
    }

    private static <K> Map<K, Evidence> mergeEvidence(Map<K, Evidence> full, Map<K, Evidence> reference,
                                                       List<ResourceLocation> excluded) {
        var merged = new LinkedHashMap<K, Evidence>();
        full.forEach((key, evidence) -> merged.put(key, withReference(evidence, reference.get(key), excluded)));
        return merged;
    }

    private static Evidence withReference(Evidence full, @Nullable Probability reference, List<ResourceLocation> excluded) {
        if (!needsReference(full) || reference == null) {
            return full;
        }
        double lower = reference.lowerBound();
        double upper = reference.upperBound();
        if (lower < 0 || lower == 0 && upper == 1) {
            return full;
        }
        boolean estimated = reference instanceof Probability.Estimated || reference instanceof Probability.Sampled;
        // 缺少已知产出路径的候选由试抽或实机观测覆盖，经验开关的零值仍是有效参考。
        if (upper == 0 && !estimated) {
            return full;
        }
        var reason = reference instanceof Probability.Interval interval ? interval.reason() : null;
        var range = full instanceof Probability.Interval interval ? interval : null;
        return new Probability.Baseline(lower, upper, UnknownReason.UNMODELED_MODIFIER, reason, excluded, range, estimated);
    }
}
