package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Exact;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;
import java.util.Set;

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
                                    boolean excludedEntries) {
    public SimulationMeasurement {
        itemProbabilities = Map.copyOf(itemProbabilities);
        childProbabilities = Map.copyOf(childProbabilities);
        groupProbabilities = Map.copyOf(groupProbabilities);
        discoveredSignatures = Map.copyOf(discoveredSignatures);
        discoveredDirectly = Set.copyOf(discoveredDirectly);
        discoveredChildSources = Map.copyOf(discoveredChildSources);
        discoveredInlineSources = Map.copyOf(discoveredInlineSources);
        identityProbabilities = Map.copyOf(identityProbabilities);
        callProbabilities = Map.copyOf(callProbabilities);
        causes = Map.copyOf(causes);
    }

    /** 空输入的已完成证据。 */
    public static SimulationMeasurement empty() {
        return new SimulationMeasurement(Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), Map.of(), false,
                Map.of(), Map.of(), Map.of(), false);
    }

    /** 候选覆盖闭合且每项概率观测均已有精确值。 */
    public boolean isExact() {
        return !this.excludedEntries && !this.possibleUnlisted
                && this.itemProbabilities.values().stream().allMatch(Exact.class::isInstance)
                && this.childProbabilities.values().stream().allMatch(Exact.class::isInstance)
                && this.groupProbabilities.values().stream().allMatch(Exact.class::isInstance);
    }
}
