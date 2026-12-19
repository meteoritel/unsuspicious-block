package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Composition;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 完整抽次的终表频率、透传子表解和实际访问的场景轴。 */
public record BlackboxLootEvidence(Set<LootResultSignature> discoveries, Set<ResourceLocation> modifiers,
                                   Map<String, List<Probability.Layer>> experiments, Set<String> affected, Batch batch,
                                   Dependencies dependencies, Map<String, List<ResourceLocation>> childSources,
                                   Composition children) {
    static final String ITEM = "item:";
    static final String GROUP = "group:";
    static final String IDENTITY = "identity:";
    static final String CHILD = "child:";
    static final String CALL = "call:";

    static String callKey(LootCallSite site) {
        return CALL + site.position() + "|" + site.kind() + "|" + site.target();
    }

    /** 活跃槽位的上下文读集。 */
    public record Dependencies(boolean tool, boolean luck, boolean biome, boolean origin) {}

    /** 提前发现拓扑只对本代有效，中断时仍可展示已完成抽次。 */
    public enum Status { PREVIEW, DRAW_LIMIT, TICK_LIMIT, UNCHANGED, NEW_EDGE, INTERRUPTED }

    /** 展示、当代复用和磁盘覆盖分别判定。 */
    public record Batch(Status status, int draws, boolean fullCoverage) {
        /** 正常结束且已有完整样本时可供同代再次查阅。 */
        public boolean reusable() {
            return draws > 0 && status != Status.PREVIEW && status != Status.INTERRUPTED;
        }
    }

    private static final Probability.Unknown STEP_ONLY = Probability.unknown(UnknownReason.STEP_ONLY);

    /** 按同一请求键报告实抽及两级缓存命中，子表计数只取有物品输出的抽次。 */
    public void logResult(LootProbabilitySimulationWorker.SimulationRequest request, String source) {
        if (!Constants.LOOT_PROFILE_ENABLED) return;
        var hits = new LinkedHashMap<String, Integer>();
        experiments.forEach((key, layers) -> {
            if (key.startsWith(CALL) || key.startsWith(CHILD)) {
                hits.put(key, layers.stream().mapToInt(Probability.Layer::confirmed).sum());
            }
        });
        Constants.LOG.info("{}Blackbox loot result: request={} table={} generation={} input={} source={} draws={} stop_reason={} child_nonempty={}",
                Constants.LOG_TAG, request.ticket() == null ? null : request.ticket().requestId(), request.tableId(),
                request.generation(), request.input().key(), source, batch.draws(), batch.status(), hits);
    }

    public BlackboxLootEvidence {
        discoveries = Set.copyOf(discoveries);
        modifiers = Set.copyOf(modifiers);
        affected = Set.copyOf(affected);
        childSources = Map.copyOf(childSources);
        var layers = new LinkedHashMap<String, List<Probability.Layer>>();
        experiments.forEach((key, readings) -> layers.put(key, List.copyOf(readings)));
        experiments = Map.copyOf(layers);
    }

    /** 将候选投影到本次查阅，保留已建模的终点读数和参考基线。 */
    public SimulationMeasurement apply(SimulationMeasurement base) {
        if (batch.draws() == 0) return base;

        var items = new LinkedHashMap<>(base.itemProbabilities());
        var groups = new LinkedHashMap<>(base.groupProbabilities());
        var signatures = new LinkedHashMap<>(base.discoveredSignatures());
        var sources = new LinkedHashMap<>(base.discoveredInlineSources());
        var paths = new LinkedHashMap<>(base.discoveredChildSources());
        var identities = new LinkedHashMap<>(base.identityProbabilities());
        for (var signature : discoveries) {
            String owner = Objects.requireNonNull(signature.similarInjectionSource());
            String key = signature.toStoredKey();
            signatures.putIfAbsent(key, signature);
            if (childSources.containsKey(key)) {
                paths.putIfAbsent(key, childSources.get(key));
            } else if (!paths.containsKey(key)) {
                sources.putIfAbsent(key, List.of(owner));
            }
            items.putIfAbsent(key, STEP_ONLY);
            groups.putIfAbsent(owner, STEP_ONLY);
            identities.putIfAbsent(signature.itemId(), STEP_ONLY);
        }
        items.replaceAll((key, model) -> combine(ITEM + key, model));
        groups.replaceAll((key, model) -> combine(GROUP + key, model));
        identities.replaceAll((id, model) -> combine(IDENTITY + id, model));
        var entries = new LinkedHashMap<>(base.childProbabilities());
        var calls = new LinkedHashMap<ResourceLocation, Map<LootInvocationAddress, Probability>>();
        base.callProbabilities().forEach((id, probabilities) -> {
            var updated = new LinkedHashMap<>(probabilities);
            updated.replaceAll((address, model) -> {
                var site = address.path().getLast();
                if (site.discovered() && model instanceof Evidence evidence) {
                    return combine(callKey(site), evidence);
                }
                return model;
            });
            calls.put(id, Map.copyOf(updated));
        });
        entries.replaceAll((id, model) -> combine(CHILD + id, model));
        return new SimulationMeasurement(items, entries, groups, signatures,
                base.discoveredDirectly(), paths, sources, base.possibleUnlisted(),
                identities, calls, base.causes(), base.removals(), base.excludedEntries());
    }

    private Evidence combine(String key, Evidence model) {
        if (model instanceof Probability.Unknown(var reason)) {
            var composite = children.readings().get(key);
            if (composite != null) return composite;
            boolean sampledCandidate = reason == UnknownReason.STEP_ONLY
                    || reason == UnknownReason.UNMODELED_MODIFIER && isBlackboxTarget(key);
            if (!sampledCandidate && !affected.contains(key)
                    && !key.startsWith(CALL) && !key.startsWith(CHILD)) return model;
        } else {
            if (!affected.contains(key) || !(model instanceof Probability.Baseline)) return model;
        }
        var layers = experiments.get(key);
        if (layers == null || layers.isEmpty()) return model;
        if (model instanceof Probability.Unknown && layers.stream().allMatch(layer -> layer.possible() == 0)) {
            return Probability.SampleMiss.INSTANCE;
        }
        var biome = layers.getFirst().biome();
        boolean mixed = layers.stream().anyMatch(layer -> !layer.biome().equals(biome));
        return new Probability.Joint(model, layers, mixed);
    }

    private static boolean isBlackboxTarget(String key) {
        if (key.startsWith(GROUP)) return true;
        return key.startsWith(ITEM) && LootResultSignature.isSimilarInjectionKey(key.substring(ITEM.length()));
    }
}
