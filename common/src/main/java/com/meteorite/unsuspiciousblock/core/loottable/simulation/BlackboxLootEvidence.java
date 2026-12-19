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
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 完整抽次的终表频率、透传子表解和实际访问的场景轴。 */
public record BlackboxLootEvidence(Set<LootResultSignature> discoveries, Set<LootResultSignature> enchanted,
                                   Set<ResourceLocation> modifiers,
                                   Map<String, List<Probability.Layer>> experiments, Set<String> affected, Batch batch,
                                   Dependencies dependencies, Map<String, List<ResourceLocation>> childSources,
                                   Composition children) {
    static final String ITEM = "item:";
    static final String GROUP = "group:";
    static final String IDENTITY = "identity:";
    static final String CHILD = "child:";
    static final String CALL = "call:";

    static String itemKey(ResourceLocation item, @Nullable LootResultSignature injection) {
        return injection == null ? ITEM + item : ITEM + injection.toStoredKey();
    }

    static String itemKey(LootResultSignature signature) {
        return itemKey(signature.itemId(), signature.similarInjectionSource() == null ? null : signature);
    }

    static String callKey(LootCallSite site) {
        return CALL + site.position() + "|" + site.kind() + "|" + site.target();
    }

    /** 整条回放链的上下文读集。 */
    public record Dependencies(boolean tool, boolean luck, boolean biome, boolean nativeFull) {
        private static final int TOOL = 1;
        private static final int LUCK = 2;
        private static final int BIOME = 4;
        private static final int NATIVE_FULL = 8;

        /** 索引只保存实际读取的轴，查盘时直接按这些轴构造键。 */
        public int mask() {
            return (tool ? TOOL : 0) | (luck ? LUCK : 0) | (biome ? BIOME : 0) | (nativeFull ? NATIVE_FULL : 0);
        }

        /** 从黑箱分片的索引恢复读集。 */
        public static Dependencies fromMask(int mask) {
            if ((mask & ~(TOOL | LUCK | BIOME | NATIVE_FULL)) != 0) {
                throw new IllegalArgumentException("Invalid blackbox input mask: " + mask);
            }
            return new Dependencies((mask & TOOL) != 0, (mask & LUCK) != 0, (mask & BIOME) != 0, (mask & NATIVE_FULL) != 0);
        }
    }

    /** 提前发现拓扑只对本代有效，中断时仍可展示已完成抽次。 */
    public enum Status { PREVIEW, DRAW_LIMIT, TICK_LIMIT, UNCHANGED, NEW_EDGE, INTERRUPTED }

    /** 完整抽次提供统计分母，环境覆盖度仅用于诊断。 */
    public record Batch(Status status, int draws, boolean fullCoverage) {
        /** 正常结束且已有完整样本时可供同代再次查阅。 */
        public boolean reusable() {
            return draws > 0 && status != Status.PREVIEW && status != Status.INTERRUPTED;
        }

        /** 新发现的调用在目录重新发布后按新表关系求值。 */
        public boolean persistable() {
            return reusable() && status != Status.NEW_EDGE;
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
        enchanted = Set.copyOf(enchanted);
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
        applyItems(items);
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

    private void applyItems(Map<String, Evidence> items) {
        var ordinary = new LinkedHashMap<ResourceLocation, List<String>>();
        for (var entry : items.entrySet()) {
            var key = entry.getKey();
            if (LootResultSignature.isSimilarInjectionKey(key)) {
                entry.setValue(combine(ITEM + key, entry.getValue()));
                continue;
            }
            var signature = Objects.requireNonNull(LootResultSignature.fromStoredKey(key));
            ordinary.computeIfAbsent(signature.itemId(), ignored -> new ArrayList<>()).add(key);
        }

        // 同一注册名下有多个基础表条目时，联合频率只交给物品级读数。
        ordinary.forEach((id, keys) -> {
            if (keys.size() == 1) {
                items.computeIfPresent(keys.getFirst(), (key, model) -> combine(ITEM + id, model));
            }
        });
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
