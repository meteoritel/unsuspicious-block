package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ConfirmedRemoval;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Exact;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.mojang.serialization.DynamicOps;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

/**
 * 一次完整输入的物品、子表概率证据及新增产物来源。
 *
 * @param excludedEntries 是否省略了无法确定权重、资格或产出的规则，其余数值使用省略后的规则
 */
public record SimulationMeasurement(Map<String, Evidence> itemProbabilities,
                                    Map<ResourceLocation, Evidence> childProbabilities,
                                    Map<String, Evidence> groupProbabilities,
                                    Map<String, LootResultSignature> discoveredSignatures,
                                    Set<String> discoveredDirectly,
                                    Map<String, List<ResourceLocation>> discoveredChildSources,
                                    Map<String, List<String>> discoveredInlineSources,
                                    boolean possibleUnlisted,
                                    Map<ResourceLocation, Evidence> identityProbabilities,
                                    Map<ResourceLocation, Map<LootInvocationAddress, Probability>> callProbabilities,
                                    Map<String, List<ObservationCause>> causes,
                                    Map<String, ConfirmedRemoval> removals, boolean excludedEntries) {
    public SimulationMeasurement {
        removals = orderedMap(removals);
        itemProbabilities = orderedMap(itemProbabilities);
        childProbabilities = orderedMap(childProbabilities);
        groupProbabilities = orderedMap(groupProbabilities);
        discoveredSignatures = orderedMap(discoveredSignatures);
        discoveredDirectly = Collections.unmodifiableSet(new TreeSet<>(discoveredDirectly));
        discoveredChildSources = orderedMap(discoveredChildSources);
        discoveredInlineSources = orderedMap(discoveredInlineSources);
        identityProbabilities = orderedMap(identityProbabilities);

        var orderedCalls = new TreeMap<ResourceLocation, Map<LootInvocationAddress, Probability>>();
        callProbabilities.forEach((table, calls) -> {
            var addresses = new TreeMap<LootInvocationAddress, Probability>(MeasurementInputs.ADDRESS_ORDER);
            addresses.putAll(calls);
            orderedCalls.put(table, Collections.unmodifiableMap(addresses));
        });
        callProbabilities = Collections.unmodifiableMap(orderedCalls);

        var orderedCauses = new TreeMap<String, List<ObservationCause>>();
        causes.forEach((target, reasons) -> orderedCauses.put(target, List.copyOf(reasons)));
        causes = Collections.unmodifiableMap(orderedCauses);
    }

    private static <K extends Comparable<? super K>, V> Map<K, V> orderedMap(Map<K, V> values) {
        return Collections.unmodifiableMap(new TreeMap<>(values));
    }

    /** 空输入的已完成证据。 */
    public static SimulationMeasurement empty() {
        return new SimulationMeasurement(Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), Map.of(), false,
                Map.of(), Map.of(), Map.of(), Map.of(), false);
    }

    /** 恢复时核对签名仍符合本代的注册物品和身份组件策略。 */
    public boolean matchesSignatures(LootSignaturePolicy policy, DynamicOps<JsonElement> ops) {
        for (var key : itemProbabilities.keySet()) {
            var signature = LootResultSignature.fromStoredKey(key);
            if (signature == null || !matchesSignature(signature, policy, ops)) return false;
        }
        return true;
    }

    private static boolean matchesSignature(LootResultSignature signature, LootSignaturePolicy policy,
                                            DynamicOps<JsonElement> ops) {
        if (!BuiltInRegistries.ITEM.containsKey(signature.itemId())) return false;
        if (signature.type() != LootResultSignature.SignatureType.COMPONENT_EXACT) return true;
        var patch = LootResultSignature.decodeComponentPatch(signature.data(), ops);
        return patch != null && !patch.isEmpty() && policy.identityPatch(signature.itemId(), patch).equals(patch);
    }

    /** 候选覆盖闭合且每项概率观测均已有精确值。 */
    public boolean isExact() {
        return !this.excludedEntries && !this.possibleUnlisted
                && this.itemProbabilities.values().stream().allMatch(Exact.class::isInstance)
                && this.childProbabilities.values().stream().allMatch(Exact.class::isInstance)
                && this.groupProbabilities.values().stream().allMatch(Exact.class::isInstance);
    }
}
