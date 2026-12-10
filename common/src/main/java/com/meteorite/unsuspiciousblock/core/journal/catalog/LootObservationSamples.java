package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 聚合同一生效场景下的终表事件。 */
final class LootObservationSamples {
    private static final int MIN_DRAWS = 16;
    private static final int MAX_DRAWS = 4096;
    private static final int MAX_TARGETS = 512;

    private final Map<LootResultSignature, Integer> injections = new LinkedHashMap<>();
    private final Map<LootResultSignature, Integer> overlap = new LinkedHashMap<>();
    private final Map<String, Integer> groups = new LinkedHashMap<>();
    private final Map<String, Integer> groupOverlap = new LinkedHashMap<>();
    private final Map<ResourceLocation, Integer> ambiguousItems = new LinkedHashMap<>();
    private final Map<ResourceLocation, Integer> identities = new LinkedHashMap<>();
    private int ambiguousDraws;
    private int draws;

    boolean record(Set<LootResultSignature> hits, Set<ResourceLocation> ambiguous) {
        if (draws == MAX_DRAWS) {
            return false;
        }
        draws++;

        var sources = new LinkedHashSet<String>();
        var items = new LinkedHashSet<>(ambiguous);
        boolean newCandidate = false;
        for (var signature : hits) {
            items.add(signature.itemId());
            String source = signature.similarInjectionSource();
            if (source != null) {
                newCandidate |= increment(injections, signature);
                if (ambiguous.contains(signature.itemId())) {
                    increment(overlap, signature);
                }
                sources.add(source);
            }
        }
        sources.forEach(source -> increment(groups, source));
        items.forEach(item -> increment(identities, item));
        ambiguous.forEach(item -> increment(ambiguousItems, item));
        if (!ambiguous.isEmpty()) {
            ambiguousDraws++;
            sources.forEach(source -> increment(groupOverlap, source));
        }
        return newCandidate || draws == MIN_DRAWS || draws % MIN_DRAWS == 0;
    }

    private static <T> boolean increment(Map<T, Integer> counts, T target) {
        Integer count = counts.get(target);
        if (count != null) {
            counts.put(target, count + 1);
            return false;
        }
        if (counts.size() == MAX_TARGETS) {
            return false;
        }
        counts.put(target, 1);
        return true;
    }

    SimulationMeasurement apply(SimulationMeasurement base, TableDefinition table) {
        if (injections.isEmpty() && draws < MIN_DRAWS) {
            return base;
        }
        var items = new LinkedHashMap<>(base.itemProbabilities());
        var signatures = new LinkedHashMap<>(base.discoveredSignatures());
        var groupProbabilities = new LinkedHashMap<>(base.groupProbabilities());
        var identityProbabilities = new LinkedHashMap<>(base.identityProbabilities());
        injections.forEach((signature, hits) -> {
            String key = signature.toStoredKey();
            signatures.put(key, signature);
            if (draws >= MIN_DRAWS) {
                int possible = ambiguousItems.getOrDefault(signature.itemId(), 0) - overlap.getOrDefault(signature, 0);
                if (!(items.get(key) instanceof Probability.Exact)) {
                    items.put(key, evidence(hits, possible));
                }
            }
        });
        if (draws >= MIN_DRAWS) {
            var mixedSources = new LinkedHashSet<String>();
            for (var item : table.items()) {
                var signature = item.signature();
                if (signature.similarInjectionSource() != null) {
                    String key = signature.toStoredKey();
                    if (items.get(key) instanceof Probability.Unknown && !injections.containsKey(signature)) {
                        items.put(key, evidence(0, ambiguousItems.getOrDefault(item.id(), 0)));
                    }
                    continue;
                }
                for (var path : item.acquisitionPaths()) {
                    if (path.inlineSource() != null) {
                        mixedSources.add(path.inlineSource());
                    }
                }
            }
            groups.forEach((owner, hits) -> {
                if (mixedSources.contains(owner)) {
                    groupProbabilities.remove(owner);
                } else {
                    groupProbabilities.put(owner, evidence(hits, ambiguousDraws - groupOverlap.getOrDefault(owner, 0)));
                }
            });
            identities.forEach((item, hits) -> {
                Evidence current = identityProbabilities.get(item);
                if (!(current instanceof Probability.Exact)) {
                    identityProbabilities.put(item, evidence(hits, 0));
                }
            });
        }
        return new SimulationMeasurement(items, base.childProbabilities(), groupProbabilities, signatures,
                base.discoveredDirectly(), base.discoveredChildSources(), base.discoveredInlineSources(),
                base.possibleUnlisted(), identityProbabilities, base.callProbabilities(), base.causes(),
                base.excludedEntries());
    }

    private Evidence evidence(int confirmed, int ambiguous) {
        double lower = (double) confirmed / draws;
        double upper = (double) Math.min(draws, confirmed + Math.max(0, ambiguous)) / draws;
        return lower == upper ? new Probability.Estimated(lower, upper)
                : new Probability.Interval(lower, upper, UnknownReason.UNMODELED_MODIFIER);
    }
}
