package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 单个同代试抽场景的新增产物、来源并集概率和实际执行的修改器。 */
public record BlackboxLootEvidence(Map<LootResultSignature, Probability.Sampled> items,
                                  Map<String, Probability.Sampled> groups, Set<ResourceLocation> modifiers) {
    public BlackboxLootEvidence {
        items = Map.copyOf(items);
        groups = Map.copyOf(groups);
        modifiers = Set.copyOf(modifiers);
    }

    /** 将试抽发现加入测量，保留已建模概率及其参考基线。 */
    public SimulationMeasurement apply(SimulationMeasurement base, TableDefinition table) {
        if (items.isEmpty()) return base;
        var probabilities = new LinkedHashMap<>(base.itemProbabilities());
        var discoveries = new LinkedHashMap<>(base.discoveredSignatures());
        var sources = new LinkedHashMap<>(base.discoveredInlineSources());
        items.forEach((signature, probability) -> {
            String key = signature.toStoredKey();
            probabilities.merge(key, probability, BlackboxLootEvidence::fillUnknown);
            discoveries.putIfAbsent(key, signature);
            sources.putIfAbsent(key, List.of(Objects.requireNonNull(signature.similarInjectionSource())));
        });
        var groupProbabilities = new LinkedHashMap<>(base.groupProbabilities());
        groups.forEach((source, probability) -> {
            boolean modeledMembers = table.items().stream().anyMatch(item -> item.signature().similarInjectionSource() == null
                    && item.acquisitionPaths().stream().anyMatch(path -> source.equals(path.inlineSource())));
            if (!modeledMembers) {
                groupProbabilities.merge(source, probability, BlackboxLootEvidence::fillUnknown);
            }
        });
        return new SimulationMeasurement(probabilities, base.childProbabilities(), groupProbabilities, discoveries,
                base.discoveredDirectly(), base.discoveredChildSources(), sources, base.possibleUnlisted(),
                base.identityProbabilities(), base.callProbabilities(), base.causes(), base.excludedEntries());
    }

    private static Probability.Evidence fillUnknown(Probability.Evidence current, Probability.Evidence sample) {
        return current instanceof Probability.Unknown ? sample : current;
    }
}
