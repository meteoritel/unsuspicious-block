package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxConfirmation.Stratum;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootProbe.Region;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.*;

/** 单一环境内按联合调用次数积分。仅同一向量内各次透传的子抽取使用独立并集。 */
public final class ChildProbabilityMath {
    /** 槽位区分来源，相同子调用仍共享概率分布。 */
    public record Call(ResourceLocation modifier, ChildCallKey child) {}

    /** 某个联合调用向量的频率，空向量同样占分母。 */
    public record Trigger(ResourceLocation biome, int region, Map<Call, Integer> counts, int hits, int draws) {
        public Trigger {
            counts = Map.copyOf(counts);
            if (draws <= 0 || hits < 0 || hits > draws || region < 0) {
                throw new IllegalArgumentException("Invalid child trigger sample");
            }
        }
    }

    /** 同一场景的触发分布和可合成的终表估值。 */
    public record Composition(List<Trigger> triggers, Map<String, Evidence> readings) {
        public Composition {
            triggers = List.copyOf(triggers);
            readings = Map.copyOf(readings);
        }
    }

    record Distribution(Region region, Evidence nonEmpty, Map<ResourceLocation, Evidence> items,
                        Set<ResourceLocation> excluded) {}

    record Solution(List<Distribution> distributions) {
        /** 跨表区域编号彼此独立，按事实交集配对。子表更细的分区取包络。 */
        Map<String, Range> factors(LootEnvironment parent, ResourceLocation dimension, ResourceLocation biome,
                                   String owner, Set<ResourceLocation> filtered, Set<LootResultSignature> candidates,
                                   BlackboxLootTrial.Access reads) {
            var factors = new HashMap<String, Range>();
            boolean groupFiltered = false;
            for (var distribution : distributions) {
                var region = distribution.region();
                if (!region.matches(ExclusiveScenarioGroup.Axis.DIMENSION, dimension)
                        || !region.matches(ExclusiveScenarioGroup.Axis.BIOME, biome)
                        || !parent.overlaps(region.environment())) continue;
                reads.include(region.dependencies());
                var excluded = distribution.excluded();
                factors.merge(GROUP + owner, Range.of(distribution.nonEmpty(), excluded), Range::envelope);
                for (var item : distribution.items().entrySet()) {
                    var chance = Range.of(item.getValue(), excluded);
                    if (filtered.contains(item.getKey())) {
                        groupFiltered |= chance.high != 0;
                        continue;
                    }
                    var signature = LootResultSignature.similarInjection(item.getKey(), owner);
                    if (chance.high > 0) candidates.add(signature);
                    factors.merge(ITEM + signature.toStoredKey(), chance, Range::envelope);
                    factors.merge(IDENTITY + item.getKey(), chance, Range::envelope);
                }
            }
            // 过滤后子表入口仍可非空，来源组要按终表存活栈计数。
            if (groupFiltered) factors.remove(GROUP + owner);
            return Map.copyOf(factors);
        }
    }

    record Range(double low, double high, Set<ResourceLocation> excluded) {
        private static final Range UNKNOWN = new Range(-1, -1, Set.of());
        private static final Range ZERO = new Range(0, 0, Set.of());

        static Range of(Evidence probability, Set<ResourceLocation> excluded) {
            if (probability.lowerBound() < 0) return UNKNOWN;
            return new Range(probability.lowerBound(), probability.upperBound(), excluded);
        }

        private Range repeat(int count) {
            if (count == 1 || this == UNKNOWN) return this;
            // 对极小的 p 直接计算 1 - pow(1 - p, k) 会消去有效位。
            return new Range(-Math.expm1(count * Math.log1p(-low)), -Math.expm1(count * Math.log1p(-high)), excluded);
        }

        private Range union(Range other) {
            if (this == UNKNOWN || other == UNKNOWN) return UNKNOWN;
            return new Range(low + (1 - low) * other.low, high + (1 - high) * other.high, exclusions(other));
        }

        private Range envelope(Range other) {
            if (this == UNKNOWN || other == UNKNOWN) return UNKNOWN;
            return new Range(Math.min(low, other.low), Math.max(high, other.high), exclusions(other));
        }

        private Set<ResourceLocation> exclusions(Range other) {
            if (excluded.isEmpty()) return other.excluded;
            if (other.excluded.isEmpty()) return excluded;
            var merged = new HashSet<>(excluded);
            merged.addAll(other.excluded);
            return merged;
        }
    }

    private final Map<Call, Map<String, Range>> factors;
    private final Map<Map<Call, Integer>, Cell> cells = new LinkedHashMap<>();
    private final Set<String> targets = new HashSet<>();
    private final Set<String> revoked = new HashSet<>();

    ChildProbabilityMath(Map<Call, Map<String, Range>> factors) {
        this.factors = factors;
        for (var events : factors.values()) targets.addAll(events.keySet());
    }

    /** 已累计的剩余事件无法再代表被撤销的分解，仅相交目标回到完整终表。 */
    void revoke(ResourceLocation modifier) {
        factors.forEach((call, events) -> {
            if (call.modifier().equals(modifier)) revoked.addAll(events.keySet());
        });
    }

    boolean residual(@Nullable Call call, String target) {
        return call == null || !factors.getOrDefault(call, Map.of()).containsKey(target);
    }

    void observe(Map<Call, Integer> vector, Set<String> confirmed, Set<String> ambiguous) {
        if (targets.isEmpty()) return;
        var cell = cells.get(vector);
        if (cell == null) {
            cell = new Cell();
            cells.put(Map.copyOf(vector), cell);
        }
        cell.hits++;
        for (var key : confirmed) {
            if (targets.contains(key)) cell.residual.merge(key, 1, Integer::sum);
        }
        for (var key : ambiguous) {
            if (targets.contains(key) && !confirmed.contains(key)) cell.uncertain.merge(key, 1, Integer::sum);
        }
    }

    /** 剩余产物已命中的抽次贡献 1，仅在其余抽次上合并子表。 */
    private Map<String, Range> integrate(Stratum stratum, int draws, List<Trigger> triggers) {
        var totals = new HashMap<String, Total>();
        for (var entry : cells.entrySet()) {
            var cell = entry.getValue();
            triggers.add(new Trigger(stratum.biome(), stratum.region(), entry.getKey(), cell.hits, draws));
            var conditional = new HashMap<String, Range>();
            entry.getKey().forEach((call, count) -> factors.getOrDefault(call, Map.of()).forEach((key, chance) ->
                    conditional.merge(key, chance.repeat(count), Range::union)));
            cell.residual.keySet().forEach(key -> conditional.putIfAbsent(key, Range.ZERO));
            cell.uncertain.keySet().forEach(key -> conditional.putIfAbsent(key, Range.ZERO));
            conditional.forEach((key, chance) -> {
                if (chance == Range.UNKNOWN) {
                    revoked.add(key);
                    return;
                }
                var total = totals.computeIfAbsent(key, ignored -> new Total());
                int hits = cell.residual.getOrDefault(key, 0);
                int possible = hits + cell.uncertain.getOrDefault(key, 0);
                total.low += hits + (cell.hits - hits) * chance.low;
                total.high += possible + (cell.hits - possible) * chance.high;
                total.excluded.addAll(chance.excluded);
            });
        }
        var estimates = new HashMap<String, Range>();
        totals.forEach((key, total) -> {
            if (!revoked.contains(key)) {
                estimates.put(key, new Range(total.low / draws, total.high / draws, total.excluded));
            }
        });
        return estimates;
    }

    static Composition combine(Map<Stratum, ChildProbabilityMath> layers, Map<String, List<Probability.Layer>> samples) {
        var triggers = new ArrayList<Trigger>();
        var estimates = new HashMap<Stratum, Map<String, Range>>();
        var targets = new HashSet<String>();
        layers.forEach((stratum, layer) -> {
            int draws = layer.cells.values().stream().mapToInt(cell -> cell.hits).sum();
            if (draws == 0) return;
            var integrated = layer.integrate(stratum, draws, triggers);
            estimates.put(stratum, integrated);
            targets.addAll(integrated.keySet());
        });
        var readings = new HashMap<String, Evidence>();
        for (var target : targets) {
            Range envelope = null;
            boolean composed = false;
            for (var layer : samples.getOrDefault(target, List.of())) {
                var stratum = new Stratum(layer.biome(), layer.region());
                var chance = estimates.getOrDefault(stratum, Map.of()).get(target);
                if (chance == null || layer.confirmed() > 0 && (chance.high == 0 || !chance.excluded.isEmpty())) {
                    chance = new Range(layer.lower(), layer.upper(), Set.of());
                } else {
                    composed = true;
                }
                envelope = envelope == null ? chance : envelope.envelope(chance);
            }
            if (!composed || envelope == null) continue;
            double min = Math.clamp(envelope.low, 0, 1);
            double max = Math.clamp(envelope.high, min, 1);
            if (max == 0) continue;
            if (envelope.excluded.isEmpty()) {
                readings.put(target, new Probability.Estimated(min, max));
            } else if (min > 0 || max < 1) {
                readings.put(target, new Probability.Baseline(min, max, UnknownReason.UNMODELED_MODIFIER, null,
                        envelope.excluded.stream().sorted().toList(), true));
            }
        }
        return new Composition(triggers, readings);
    }

    private static final class Cell {
        private int hits;
        private final Map<String, Integer> residual = new HashMap<>();
        private final Map<String, Integer> uncertain = new HashMap<>();
    }

    private static final class Total {
        private final Set<ResourceLocation> excluded = new HashSet<>();
        private double low;
        private double high;
    }
}
