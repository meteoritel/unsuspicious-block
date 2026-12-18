package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Composition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 一次场景试抽中观察到的当步新增候选。后续修改器仍可能移除或替换产物。 */
public record BlackboxLootEvidence(Set<LootResultSignature> discoveries, Set<ResourceLocation> modifiers,
                                   Map<String, List<Probability.Layer>> experiments, Batch batch,
                                   Dependencies dependencies, boolean mixedBiomes, Set<ResourceLocation> pruned,
                                   Composition children) {
    /** 活跃槽位的上下文读集。即使早筛剪枝也保留实际读取的轴。 */
    public record Dependencies(boolean tool, boolean luck, boolean biome, boolean origin) {}
    /** 后到目标只在下一次独立确认中登记，缺层读数只供服务端诊断。 */
    public record Batch(int index, String status, Set<LootResultSignature> late) {
        public Batch {
            late = Set.copyOf(late);
        }

        public boolean complete() {
            return status.equals("COMPLETE");
        }

        public boolean reusable() {
            return complete() && late.isEmpty();
        }
    }

    private static final Probability.Unknown STEP_ONLY = Probability.unknown(UnknownReason.STEP_ONLY);

    public BlackboxLootEvidence {
        pruned = Set.copyOf(pruned);
        discoveries = Set.copyOf(discoveries);
        modifiers = Set.copyOf(modifiers);
        var layers = new LinkedHashMap<String, List<Probability.Layer>>();
        experiments.forEach((key, readings) -> layers.put(key, List.copyOf(readings)));
        experiments = Map.copyOf(layers);
    }

    /** 将候选投影到本次查阅，保留已建模的终点读数和参考基线。 */
    public SimulationMeasurement apply(SimulationMeasurement base) {
        if (discoveries.isEmpty() && experiments.isEmpty() && children.readings().isEmpty()) {
            return base;
        }

        var items = new LinkedHashMap<>(base.itemProbabilities());
        var groups = new LinkedHashMap<>(base.groupProbabilities());
        var signatures = new LinkedHashMap<>(base.discoveredSignatures());
        var sources = new LinkedHashMap<>(base.discoveredInlineSources());
        for (var signature : discoveries) {
            String owner = Objects.requireNonNull(signature.similarInjectionSource());
            String key = signature.toStoredKey();
            signatures.putIfAbsent(key, signature);
            sources.putIfAbsent(key, List.of(owner));
            items.merge(key, STEP_ONLY, BlackboxLootEvidence::keepReading);
            groups.merge(owner, STEP_ONLY, BlackboxLootEvidence::keepReading);
        }
        var identities = new LinkedHashMap<>(base.identityProbabilities());
        for (var signature : discoveries) {
            if (batch.complete() && experiments.containsKey("identity:" + signature.itemId())) {
                identities.putIfAbsent(signature.itemId(), STEP_ONLY);
            }
        }
        items.replaceAll((key, model) -> combine("item:" + key, model));
        groups.replaceAll((key, model) -> combine("group:" + key, model));
        identities.replaceAll((id, model) -> combine("identity:" + id, model));
        var entries = new LinkedHashMap<>(base.childProbabilities());
        entries.replaceAll((id, model) -> combine("child:" + id, model));
        var calls = new LinkedHashMap<ResourceLocation, Map<LootInvocationAddress, Probability>>();
        base.callProbabilities().forEach((id, probabilities) -> {
            var updated = new LinkedHashMap<>(probabilities);
            updated.replaceAll((address, model) -> {
                var site = address.path().getLast();
                var reading = site.discovered() ? children.readings().get(ChildProbabilityMath.callKey(site)) : null;
                return reading == null ? model : reading.estimate();
            });
            calls.put(id, Map.copyOf(updated));
        });
        return new SimulationMeasurement(items, entries, groups, signatures,
                base.discoveredDirectly(), base.discoveredChildSources(), sources, base.possibleUnlisted(),
                identities, calls, base.causes(), base.removals(), base.excludedEntries());
    }

    private Probability.Evidence combine(String key, Probability.Evidence model) {
        var composite = children.readings().get(key);
        if (composite != null) return composite.estimate();
        var layers = experiments.get(key);
        return !batch.complete() || layers == null ? model : new Probability.Joint(model, layers, mixedBiomes);
    }

    private static Probability.Evidence keepReading(Probability.Evidence current, Probability.Evidence candidate) {
        return current instanceof Probability.Unknown ? candidate : current;
    }
}
