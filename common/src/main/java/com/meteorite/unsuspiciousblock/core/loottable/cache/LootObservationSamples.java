package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** 一个规则结构与常规参数桶下的终表事件计数。 */
public final class LootObservationSamples {
    static final int MAX_DRAWS = 4096;
    private static final int MAX_TARGETS = 512;

    private final Map<LootResultSignature, Integer> injections = new LinkedHashMap<>();
    private final Map<LootResultSignature, Integer> overlap = new LinkedHashMap<>();
    private final Map<String, Integer> groups = new LinkedHashMap<>();
    private final Map<String, Integer> groupOverlap = new LinkedHashMap<>();
    private final Map<ResourceLocation, Integer> ambiguousItems = new LinkedHashMap<>();
    private int ambiguousDraws;
    private int draws;
    private boolean maxDrawsNoticed;

    boolean record(Set<LootResultSignature> hits, Set<String> sources, Set<ResourceLocation> ambiguous) {
        if (draws == MAX_DRAWS) return false;
        draws++;
        for (var signature : hits) {
            if (signature.similarInjectionSource() == null) continue;
            increment(injections, signature);
            if (ambiguous.contains(signature.itemId())) increment(overlap, signature);
        }
        sources.forEach(source -> increment(groups, source));
        ambiguous.forEach(item -> increment(ambiguousItems, item));
        if (!ambiguous.isEmpty()) {
            ambiguousDraws++;
            sources.forEach(source -> increment(groupOverlap, source));
        }
        return true;
    }

    /** 在同一世界会话内仅报告一次抽样上限饱和，避免后续抽取重复告警。 */
    boolean markMaxDrawsNotice() {
        if (maxDrawsNoticed) return false;
        maxDrawsNoticed = true;
        return true;
    }

    private static <T> void increment(Map<T, Integer> counts, T target) {
        if (canCount(counts, target)) {
            counts.merge(target, 1, Integer::sum);
        }
    }

    /** 用实际样本补充未知的类似物品和来源组，既有数值维持其原口径。 */
    public SimulationMeasurement apply(SimulationMeasurement base, TableDefinition table) {
        var items = new LinkedHashMap<>(base.itemProbabilities());
        var signatures = new LinkedHashMap<>(base.discoveredSignatures());
        var inline = new LinkedHashMap<>(base.discoveredInlineSources());
        var groupProbabilities = new LinkedHashMap<>(base.groupProbabilities());
        var sources = new LinkedHashSet<String>();
        var candidates = new LinkedHashSet<>(injections.keySet());
        for (var item : table.items()) {
            if (item.signature().similarInjectionSource() != null) {
                candidates.add(item.signature());
            }
        }
        for (var signature : signatures.values()) {
            if (signature.similarInjectionSource() != null) {
                candidates.add(signature);
            }
        }

        for (var signature : candidates) {
            String owner = Objects.requireNonNull(signature.similarInjectionSource());
            sources.add(owner);
            String key = signature.toStoredKey();
            if (injections.containsKey(signature)) {
                signatures.putIfAbsent(key, signature);
                inline.putIfAbsent(key, List.of(owner));
            }
            // 目标表饱和后，未记录的物品可能已命中，不能推得零次。
            if (canCount(injections, signature) && canCount(ambiguousItems, signature.itemId())) {
                int hits = injections.getOrDefault(signature, 0);
                int ambiguous = ambiguousItems.getOrDefault(signature.itemId(), 0) - overlap.getOrDefault(signature, 0);
                items.merge(key, evidence(hits, ambiguous), LootObservationSamples::fillUnknown);
            }
        }
        for (var owner : sources) {
            if (canCount(groups, owner)) {
                int hits = groups.getOrDefault(owner, 0);
                int ambiguous = ambiguousDraws - groupOverlap.getOrDefault(owner, 0);
                groupProbabilities.merge(owner, evidence(hits, ambiguous), LootObservationSamples::fillUnknown);
            }
        }
        return new SimulationMeasurement(items, base.childProbabilities(), groupProbabilities, signatures,
                base.discoveredDirectly(), base.discoveredChildSources(), inline, base.possibleUnlisted(),
                base.identityProbabilities(), base.callProbabilities(), base.causes(), Map.of(), base.excludedEntries());
    }

    private static <T> boolean canCount(Map<T, Integer> counts, T target) {
        return counts.size() < MAX_TARGETS || counts.containsKey(target);
    }

    private static Probability.Evidence fillUnknown(Probability.Evidence current, Probability.Evidence reading) {
        if (current instanceof Probability.Joint joint && reading instanceof Probability.Observed observed) {
            return new Probability.Joint(joint.model(), joint.layers(), observed);
        }
        return current instanceof Probability.Unknown ? reading : current;
    }

    private Probability.Evidence evidence(int confirmed, int ambiguous) {
        int possible = Math.min(draws, confirmed + Math.max(0, ambiguous));
        return new Probability.Observed(confirmed, possible, draws);
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        tag.putInt("draws", draws);
        tag.putInt("ambiguous_draws", ambiguousDraws);
        write(tag, "injections", injections, LootResultSignature::toStoredKey);
        write(tag, "overlap", overlap, LootResultSignature::toStoredKey);
        write(tag, "groups", groups, Function.identity());
        write(tag, "group_overlap", groupOverlap, Function.identity());
        write(tag, "ambiguous_items", ambiguousItems, ResourceLocation::toString);
        return tag;
    }

    static @Nullable LootObservationSamples load(CompoundTag tag) {
        var sample = new LootObservationSamples();
        sample.draws = tag.getInt("draws");
        sample.ambiguousDraws = tag.getInt("ambiguous_draws");
        if (sample.draws <= 0 || sample.draws > MAX_DRAWS
                || sample.ambiguousDraws < 0 || sample.ambiguousDraws > sample.draws) return null;
        sample.read(tag.getCompound("injections"), sample.injections, LootObservationSamples::signature);
        sample.read(tag.getCompound("overlap"), sample.overlap, LootObservationSamples::signature);
        sample.read(tag.getCompound("groups"), sample.groups, LootObservationSamples::source);
        sample.read(tag.getCompound("group_overlap"), sample.groupOverlap, LootObservationSamples::source);
        sample.read(tag.getCompound("ambiguous_items"), sample.ambiguousItems, ResourceLocation::tryParse);
        return sample;
    }

    private static @Nullable LootResultSignature signature(String key) {
        var value = LootResultSignature.fromStoredKey(key);
        return value != null && value.similarInjectionSource() != null
                && BuiltInRegistries.ITEM.containsKey(value.itemId()) ? value : null;
    }

    private static @Nullable String source(String key) {
        return !key.isEmpty() && ResourceLocation.isValidNamespace(key) ? key : null;
    }

    private static <K> void write(CompoundTag tag, String key, Map<K, Integer> values, Function<K, String> encode) {
        var counts = new CompoundTag();
        values.forEach((id, value) -> counts.putInt(encode.apply(id), value));
        tag.put(key, counts);
    }

    private <K> void read(CompoundTag tag, Map<K, Integer> values, Function<String, K> decode) {
        for (String key : tag.getAllKeys()) {
            if (values.size() == MAX_TARGETS) return;
            if (!tag.contains(key, Tag.TAG_INT)) continue;
            int count = tag.getInt(key);
            K id = decode.apply(key);
            if (id != null && count > 0 && count <= draws) values.put(id, count);
        }
    }
}
