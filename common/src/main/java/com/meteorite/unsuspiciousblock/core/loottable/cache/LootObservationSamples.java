package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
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
        if (counts.size() < MAX_TARGETS || counts.containsKey(target)) counts.merge(target, 1, Integer::sum);
    }

    /** 用实际样本补充未知的类似物品和来源组，既有数值维持其原口径。 */
    public SimulationMeasurement apply(SimulationMeasurement base, TableDefinition table, List<String> disabled) {
        var items = new LinkedHashMap<>(base.itemProbabilities());
        var signatures = new LinkedHashMap<>(base.discoveredSignatures());
        var inline = new LinkedHashMap<>(base.discoveredInlineSources());
        var groupProbabilities = new LinkedHashMap<>(base.groupProbabilities());
        var sources = new LinkedHashSet<String>();
        for (var item : table.items()) {
            var signature = item.signature();
            if (signature.similarInjectionSource() != null && !disabled.contains(signature.similarInjectionSource())) {
                String key = signature.toStoredKey();
                if (items.get(key) instanceof Probability.Unknown && !injections.containsKey(signature)
                        && ambiguousItems.containsKey(item.id())) {
                    items.put(key, evidence(0, ambiguousItems.get(item.id())));
                }
                sources.add(signature.similarInjectionSource());
            }
        }
        injections.forEach((signature, hits) -> {
            String owner = Objects.requireNonNull(signature.similarInjectionSource());
            if (disabled.contains(owner)) return;
            String key = signature.toStoredKey();
            signatures.putIfAbsent(key, signature);
            inline.putIfAbsent(key, List.of(owner));
            sources.add(owner);
            int possible = ambiguousItems.getOrDefault(signature.itemId(), 0) - overlap.getOrDefault(signature, 0);
            items.merge(key, evidence(hits, possible), LootObservationSamples::fillUnknown);
        });
        for (var owner : sources) {
            int hits = groups.getOrDefault(owner, 0);
            int possible = ambiguousDraws - groupOverlap.getOrDefault(owner, 0);
            if (hits > 0 || possible > 0) {
                groupProbabilities.merge(owner, evidence(hits, possible), LootObservationSamples::fillUnknown);
            }
        }
        return new SimulationMeasurement(items, base.childProbabilities(), groupProbabilities, signatures,
                base.discoveredDirectly(), base.discoveredChildSources(), inline, base.possibleUnlisted(),
                base.identityProbabilities(), base.callProbabilities(), base.causes(), base.excludedEntries());
    }

    private static Probability.Evidence fillUnknown(Probability.Evidence current, Probability.Evidence reading) {
        return current instanceof Probability.Unknown ? reading : current;
    }

    private Probability.Evidence evidence(int confirmed, int ambiguous) {
        int possible = Math.min(draws, confirmed + Math.max(0, ambiguous));
        return confirmed == possible ? new Probability.Sampled(confirmed, draws)
                : new Probability.Interval((double) confirmed / draws, (double) possible / draws,
                UnknownReason.UNMODELED_MODIFIER);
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
