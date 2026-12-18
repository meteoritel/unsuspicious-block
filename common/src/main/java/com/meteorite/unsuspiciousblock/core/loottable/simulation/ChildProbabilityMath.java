package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Confidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxConfirmation.Stratum;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootProbe.Region;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 单一环境内按联合调用向量积分。只有向量内各次子表抽取使用独立并集。 */
public final class ChildProbabilityMath {
    /** 槽位区分来源，相同子调用仍共享概率分布。 */
    public record Call(ResourceLocation modifier, ChildCallKey child) {}

    /** 真实确认样本。空向量也占分母，探索期未见向量共享余量界。 */
    public record Trigger(ResourceLocation biome, int region, Map<Call, Integer> counts,
                          int hits, int draws, boolean predeclared, Confidence confidence) {
        public Trigger {
            counts = Map.copyOf(counts);
            if (draws <= 0 || hits < 0 || hits > draws || region < 0) {
                throw new IllegalArgumentException("Invalid child trigger sample");
            }
        }
    }

    /** 展示估值和统计误差分别存储。 */
    public record Reading(Evidence estimate, Confidence confidence) {}

    /** 同一场景的全部触发分布和对客户端证据的投影。 */
    public record Composition(List<Trigger> triggers, Map<String, Reading> readings) {
        static final Composition EMPTY = new Composition(List.of(), Map.of());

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
                                   LootCallSite site, String owner, boolean survives) {
            var factors = new HashMap<String, Range>();
            for (var distribution : distributions) {
                var region = distribution.region();
                if (!region.matches(ExclusiveScenarioGroup.Axis.DIMENSION, dimension)
                        || !region.matches(ExclusiveScenarioGroup.Axis.BIOME, biome)
                        || !parent.overlaps(region.environment())) continue;
                var excluded = distribution.excluded();
                var entry = Range.of(distribution.nonEmpty(), excluded);
                factors.merge(callKey(site), entry, Range::envelope);
                factors.merge("child:" + site.target(), entry, Range::envelope);
                if (!survives) continue;
                factors.merge("group:" + owner, entry, Range::envelope);
                for (var item : distribution.items().entrySet()) {
                    var chance = Range.of(item.getValue(), excluded);
                    var signature = LootResultSignature.similarInjection(item.getKey(), owner);
                    factors.merge("item:" + signature.toStoredKey(), chance, Range::envelope);
                    factors.merge("identity:" + item.getKey(), chance, Range::envelope);
                }
            }
            return Map.copyOf(factors);
        }
    }

    static String callKey(LootCallSite site) {
        return "call:" + site.position() + "|" + site.kind() + "|" + site.target();
    }

    record Range(double low, double high, Set<ResourceLocation> excluded) {
        private static final Range ZERO = new Range(0, 0, Set.of());

        static Range of(Evidence probability, Set<ResourceLocation> excluded) {
            if (probability instanceof Probability.Sampled sample && sample.confidence() != null) {
                return new Range(sample.confidence().lower(), sample.confidence().upper(), excluded);
            }
            if (probability.lowerBound() < 0) return new Range(0, 1, excluded);
            return new Range(probability.lowerBound(), probability.upperBound(), excluded);
        }

        private Range repeat(int count) {
            if (count == 1) return this;
            // 对极小的 p 直接计算 1 - pow(1 - p, k) 会消去有效位。
            return new Range(-Math.expm1(count * Math.log1p(-low)), -Math.expm1(count * Math.log1p(-high)), excluded);
        }

        private Range union(Range other) {
            return new Range(low + (1 - low) * other.low, high + (1 - high) * other.high, exclusions(other));
        }

        private Range envelope(Range other) {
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
    private final Set<ResourceLocation> surviving = new HashSet<>();
    private final Frequency unseen = new Frequency();
    private SequentialEstimate residualPlan;
    private int draws;

    ChildProbabilityMath(Map<Call, Map<String, Range>> factors) {
        this.factors = factors;
        factors.forEach((call, events) -> {
            targets.addAll(events.keySet());
            if (events.keySet().stream().anyMatch(key -> key.startsWith("group:"))) surviving.add(call.modifier());
        });
    }

    boolean survives(ResourceLocation modifier) {
        return surviving.contains(modifier);
    }

    Set<String> targets() {
        return targets;
    }

    /** 另一环境层没有某条调用时，该层仍须计算同名的剩余产物。 */
    void includeTargets(Set<String> shared) {
        targets.addAll(shared);
    }

    void explore(Map<Call, Integer> vector) {
        if (!targets.isEmpty() && !cells.containsKey(vector)) cells.put(Map.copyOf(vector), new Cell(true));
    }

    long responses() {
        if (targets.isEmpty()) return 0;
        // 向量与剩余事件各分得半份错误率，只有向量参与停时。
        return 2L * (1L + cells.size());
    }

    void observe(Map<Call, Integer> vector, Set<String> confirmed, Set<String> ambiguous,
                 Set<ResourceLocation> nativeChildren) {
        if (targets.isEmpty()) return;
        var cell = cells.get(vector);
        if (cell == null) {
            cell = new Cell(false);
            cells.put(Map.copyOf(vector), cell);
        }
        draws++;
        cell.mass.hits++;
        if (!cell.frozen) unseen.hits++;
        for (var target : confirmed) {
            if (targets.contains(target)) cell.residual.merge(target, 1, Integer::sum);
        }
        for (var target : ambiguous) {
            if (targets.contains(target) && !confirmed.contains(target)) cell.uncertain.merge(target, 1, Integer::sum);
        }
        for (var id : nativeChildren) {
            String target = "child:" + id;
            if (targets.contains(target)) cell.residual.merge(target, 1, Integer::sum);
        }
    }

    void assess(SequentialEstimate checkpoint, long responses) {
        if (targets.isEmpty()) return;
        residualPlan = new SequentialEstimate(draws, responses * 2L * targets.size());
        unseen.assess(checkpoint, draws);
        for (var cell : cells.values()) {
            if (cell.frozen) cell.mass.assess(checkpoint, draws);
        }
    }

    /** 向量内先合并同名事件，再以抽数加权。剩余产物与触发的交集直接取自同一抽。 */
    private Map<String, Total> integrate(Stratum stratum, List<Trigger> triggers) {
        var totals = new HashMap<String, Total>();
        if (draws == 0) return totals;
        int frozen = 0;
        double zeroUpper = residualPlan.bounds(0, draws).upper();
        for (var entry : cells.entrySet()) {
            var cell = entry.getValue();
            if (cell.frozen) frozen++;
            var mass = cell.frozen ? cell.mass.bounds : new Confidence(0, unseen.bounds.upper());
            triggers.add(new Trigger(stratum.biome(), stratum.region(), entry.getKey(), cell.mass.hits, draws, cell.frozen, mass));
            var conditional = new HashMap<String, Range>();
            entry.getKey().forEach((call, count) -> factors.get(call).forEach((key, chance) ->
                    conditional.merge(key, chance.repeat(count), Range::union)));
            cell.residual.keySet().forEach(key -> conditional.putIfAbsent(key, Range.ZERO));
            cell.uncertain.keySet().forEach(key -> conditional.putIfAbsent(key, Range.ZERO));
            conditional.forEach((key, chance) -> {
                var total = totals.computeIfAbsent(key, ignored -> new Total());
                int hits = cell.residual.getOrDefault(key, 0);
                int possible = hits + cell.uncertain.getOrDefault(key, 0);
                total.low += (hits + (cell.mass.hits - hits) * chance.low) / draws;
                total.high += (possible + (cell.mass.hits - possible) * chance.high) / draws;
                total.excluded.addAll(chance.excluded);
                if (cell.frozen) {
                    total.covered++;
                    double lower = residualPlan.bounds(hits, draws).lower();
                    double upper = residualPlan.bounds(possible, draws).upper();
                    total.lower += lower + (mass.lower() - lower) * chance.low;
                    total.upper += upper + (mass.upper() - upper) * chance.high;
                }
            });
        }
        for (var target : targets) {
            var total = totals.computeIfAbsent(target, ignored -> new Total());
            // 稀疏遍历略过的零交集和探索期未见向量也保留上界。
            total.upper += unseen.bounds.upper() + (frozen - total.covered) * zeroUpper;
        }
        return totals;
    }

    static Composition combine(Map<Stratum, ChildProbabilityMath> layers) {
        var triggers = new ArrayList<Trigger>();
        var envelope = new LinkedHashMap<String, Total>();
        layers.forEach((stratum, layer) -> layer.integrate(stratum, triggers)
                .forEach((key, total) -> envelope.merge(key, total, Total::across)));
        var readings = new LinkedHashMap<String, Reading>();
        envelope.forEach((key, total) -> readings.put(key, total.reading()));
        return new Composition(triggers, readings);
    }

    private static final class Cell {
        private final boolean frozen;
        private final Frequency mass = new Frequency();
        private final Map<String, Integer> residual = new HashMap<>();
        private final Map<String, Integer> uncertain = new HashMap<>();

        private Cell(boolean frozen) {
            this.frozen = frozen;
        }
    }

    private static final class Frequency {
        private int hits;
        private double previous = Double.NaN;
        private Confidence bounds;

        private void assess(SequentialEstimate plan, int draws) {
            bounds = plan.bounds(hits, draws);
            double estimate = (double) hits / draws;
            plan.assess(draws, estimate, previous, Math.max(estimate - bounds.lower(), bounds.upper() - estimate));
            previous = estimate;
        }
    }

    private static final class Total {
        private final Set<ResourceLocation> excluded = new HashSet<>();
        private int covered;
        private double low;
        private double high;
        private double lower;
        private double upper;

        private Total across(Total other) {
            low = Math.min(low, other.low);
            high = Math.max(high, other.high);
            lower = Math.min(lower, other.lower);
            upper = Math.max(upper, other.upper);
            excluded.addAll(other.excluded);
            return this;
        }

        private Reading reading() {
            double min = Math.clamp(low, 0, 1);
            double max = Math.clamp(high, min, 1);
            Evidence estimate;
            if (min == 0 && max == 1) {
                estimate = Probability.unknown(UnknownReason.UNSUPPORTED_EXECUTION);
            } else if (excluded.isEmpty()) {
                estimate = new Probability.Estimated(min, max);
            } else {
                estimate = new Probability.Baseline(min, max, UnknownReason.UNMODELED_MODIFIER, null,
                        excluded.stream().sorted().toList(), null, true);
            }
            return new Reading(estimate, new Confidence(Math.clamp(lower, 0, min), Math.clamp(upper, max, 1)));
        }
    }
}
