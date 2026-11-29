package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import java.util.function.DoublePredicate;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.OptionalDouble;

/**
 * 逐路径的最小幸运门槛判定——只做"最小门槛"，不做完整区间代数（决策 20）。
 * <p>
 * 判定读的是原版的两条真实公式（1.21.1，源码核实见规划 §3.1）：
 * <ul>
 *   <li>权重竞争：{@code max(floor(weight + quality × luck), 0)}——只有 ≥ 1 时该条目才进入抽取；</li>
 *   <li>奖励抽取：{@code rolls + floor(bonus_rolls × luck)}——额外抽取只在 {@code floor(bonus_rolls × luck) ≥ 1}
 *       时出现。</li>
 * </ul>
 * <b>没有任何原版战利品条件直接读幸运</b>，因此这两条就是"幸运能不能改变这条路径"的全部入口。
 * <p>
 * 算法刻意分两步（决策 34/28）：先由代数解出候选门槛，**向上对齐到 0.01 网格**，再用上面两条真实公式
 * **回验**；回验不通过就按 0.01 步进直到通过或触及预算。这样给出的数值是"照着填就能生效"的值，
 * 而不是"约 1/3"这种填不进去的人话（1/3 的上对齐结果是 0.34，且 0.34 确实使 floor(3×0.34) = 1）。
 * <p>
 * 降级原则：满足集合不是"从某个数往上全满足"时（负 quality 造成的上限、代数解落在可表示范围之外、
 * 或步进预算耗尽），一律**不给数值**并标记 {@link LuckGate#rangeLimited()}——给一个数就等于承诺
 * "高过它就能拿到"。同理，无法静态求值的 {@code bonus_rolls} 记为"未知"而不是零。
 */
public final class LuckGateAnalysis {
    /** 幸运的合法范围下界（决策 27：-5.00 ~ 10.00，精度 0.01）。 */
    public static final double MIN_LUCK = -5.0;
    /** 幸运的合法范围上界。 */
    public static final double MAX_LUCK = 10.0;
    /** 门槛对齐网格；与玩家输入精度一致，因此门槛值可以直接填进输入框（决策 7/27/34）。 */
    public static final double GRID = 0.01;
    private static final int MAX_GRID_STEP = (int) Math.round(MAX_LUCK / GRID);
    /** 满足集合有上限或多段不连续、因此**不给数值**的那一档结论（负 quality 造成）。 */
    private static final LuckGate RANGE_LIMITED =
            new LuckGate(false, OptionalDouble.empty(), true, OptionalDouble.empty());

    private LuckGateAnalysis() {
    }

    /**
     * 沿整条获取链逐层合并幸运门槛。
     * 祖先池与父级引用只要无法进入或依赖 {@code rolls == 0} 奖励抽取才能激活，其门槛均会限制整条路径；
     * 叶子条目的奖励抽取门槛仍单独保留在 {@link LuckGate#bonusRollsGate()}。
     */
    public static LuckGate analyzePath(List<LuckSpec> specs) {
        if (specs == null || specs.isEmpty()) {
            return LuckGate.NONE;
        }
        return analyzeChain(specs.subList(0, specs.size() - 1), specs.getLast());
    }

    /** 合并完整链列表与已知叶子 {@code LuckSpec}（不依赖列表中叶子所处下标）。 */
    public static LuckGate analyzeMergedPath(@Nullable LuckSpec leafSpec, List<LuckSpec> allSpecs) {
        if (allSpecs == null || allSpecs.isEmpty()) {
            return analyze(leafSpec);
        }
        LuckSpec leaf = leafSpec != null ? leafSpec : LuckSpec.DEFAULT;
        LuckGate leafGate = analyze(leaf);
        if (leafGate.impossible()) {
            return unreachable();
        }
        boolean rangeLimited = leafGate.rangeLimited();
        boolean hasMinLuck = leafGate.minLuck().isPresent();
        double maxMinLuck = hasMinLuck ? leafGate.minLuck().getAsDouble() : Double.NEGATIVE_INFINITY;
        LuckGate.Trend trend = leafGate.trend();
        boolean skippedLeaf = leafSpec == null;
        for (LuckSpec spec : allSpecs) {
            if (!skippedLeaf && spec.equals(leafSpec)) {
                skippedLeaf = true;
                continue;
            }
            LuckGate ancestorGate = analyze(spec);
            trend = trend.combine(ancestorGate.trend());
            if (ancestorGate.impossible()) {
                return unreachable();
            }
            if (ancestorGate.rangeLimited()) {
                rangeLimited = true;
                continue;
            }
            OptionalDouble required = ancestorRequiredLuck(ancestorGate);
            if (required.isPresent()) {
                double value = required.getAsDouble();
                maxMinLuck = hasMinLuck ? Math.max(maxMinLuck, value) : value;
                hasMinLuck = true;
            }
        }
        if (rangeLimited) {
            return RANGE_LIMITED.withTrend(trend);
        }
        OptionalDouble minLuck = hasMinLuck ? OptionalDouble.of(maxMinLuck) : OptionalDouble.empty();
        if (minLuck.isEmpty() && leafGate.bonusRollsGate().isEmpty() && trend == LuckGate.Trend.NONE) {
            return LuckGate.NONE;
        }
        return new LuckGate(false, minLuck, false, leafGate.bonusRollsGate(), trend);
    }

    /** 合并外层祖先序列与当前叶子/引用位置各自的 {@link LuckSpec}。 */
    public static LuckGate analyzeChain(List<LuckSpec> ancestorSpecs, @Nullable LuckSpec leafSpec) {
        LuckGate leafGate = analyze(leafSpec);
        if (leafGate.impossible()) {
            return unreachable();
        }
        boolean rangeLimited = leafGate.rangeLimited();
        boolean hasMinLuck = leafGate.minLuck().isPresent();
        double maxMinLuck = hasMinLuck ? leafGate.minLuck().getAsDouble() : Double.NEGATIVE_INFINITY;
        LuckGate.Trend trend = leafGate.trend();
        if (ancestorSpecs != null) {
            for (LuckSpec ancestor : ancestorSpecs) {
                LuckGate ancestorGate = analyze(ancestor);
                trend = trend.combine(ancestorGate.trend());
                if (ancestorGate.impossible()) {
                    return unreachable();
                }
                if (ancestorGate.rangeLimited()) {
                    rangeLimited = true;
                    continue;
                }
                OptionalDouble required = ancestorRequiredLuck(ancestorGate);
                if (required.isPresent()) {
                    double value = required.getAsDouble();
                    maxMinLuck = hasMinLuck ? Math.max(maxMinLuck, value) : value;
                    hasMinLuck = true;
                }
            }
        }
        if (rangeLimited) {
            return RANGE_LIMITED.withTrend(trend);
        }
        OptionalDouble minLuck = hasMinLuck ? OptionalDouble.of(maxMinLuck) : OptionalDouble.empty();
        if (minLuck.isEmpty() && leafGate.bonusRollsGate().isEmpty() && trend == LuckGate.Trend.NONE) {
            return LuckGate.NONE;
        }
        return new LuckGate(false, minLuck, false, leafGate.bonusRollsGate(), trend);
    }

    /** 合并指向同一子表的多个引用入口门槛：任一入口无门槛则整张子表无入口门槛，否则取最宽松入口。 */
    public static LuckGate combineEntryGates(List<LuckGate> siteGates) {
        if (siteGates == null || siteGates.isEmpty()) {
            return LuckGate.NONE;
        }
        boolean anyReachable = false;
        boolean anyRangeLimited = false;
        LuckGate bestFinite = null;
        double bestThreshold = Double.POSITIVE_INFINITY;
        for (LuckGate gate : siteGates) {
            if (gate == null || gate.isTrivial()) {
                return LuckGate.NONE;
            }
            if (gate.impossible()) {
                continue;
            }
            anyReachable = true;
            if (gate.rangeLimited()) {
                anyRangeLimited = true;
                continue;
            }
            OptionalDouble required = ancestorRequiredLuck(gate);
            if (required.isPresent() && required.getAsDouble() < bestThreshold) {
                bestThreshold = required.getAsDouble();
                bestFinite = gate;
            }
        }
        if (!anyReachable) {
            return unreachable();
        }
        if (bestFinite != null) {
            return bestFinite;
        }
        return anyRangeLimited ? RANGE_LIMITED : LuckGate.NONE;
    }

    private static OptionalDouble ancestorRequiredLuck(LuckGate gate) {
        if (gate.minLuck().isPresent() && gate.bonusRollsGate().isPresent()) {
            return OptionalDouble.of(Math.max(gate.minLuck().getAsDouble(), gate.bonusRollsGate().getAsDouble()));
        }
        return gate.minLuck().isPresent() ? gate.minLuck() : gate.bonusRollsGate();
    }

    /** 判定单条路径的幸运门槛与影响趋势；{@code spec} 为空或与幸运无关时返回 {@link LuckGate#NONE}。 */
    public static LuckGate analyze(@Nullable LuckSpec spec) {
        if (spec == null || spec.luckNeutral()) {
            return LuckGate.NONE;
        }
        LuckGate.Trend trend = trendOf(spec);
        boolean atZero = weightPositive(spec, 0.0);
        boolean atMin = weightPositive(spec, MIN_LUCK);
        boolean atMax = weightPositive(spec, MAX_LUCK);

        if (spec.quality() >= 0) {
            // 权重随幸运单调不减：满足集合在范围内是"从某点往上全满足"
            if (!atMax) {
                return unreachable();
            }
            if (atZero) {
                return weightFree(spec, trend);
            }
            OptionalDouble gate = firstSatisfyingLuck(spec);
            return gate.isPresent()
                    ? new LuckGate(false, gate, false, bonusRollsGate(spec), trend)
                    : RANGE_LIMITED.withTrend(trend);
        }

        // 负 quality：权重随幸运单调不增，满足集合有上限，因此不能写成"需要幸运 ≥ x"
        if (!atMin) {
            return unreachable();
        }
        if (atZero && atMax) {
            return weightFree(spec, trend);
        }
        return RANGE_LIMITED.withTrend(trend);
    }

    /** 根据单条路径的 {@code quality} 与 {@code bonus_rolls} 推导幸运变化趋势。 */
    public static LuckGate.Trend trendOf(LuckSpec spec) {
        boolean hasIncrease = spec.quality() > 0;
        boolean hasDecrease = spec.quality() < 0;
        Double bonus = spec.bonusRolls();
        if (bonus == null) {
            return hasIncrease || hasDecrease ? LuckGate.Trend.MIXED : LuckGate.Trend.NONE;
        }
        if (bonus > 0.0) {
            hasIncrease = true;
        } else if (bonus < 0.0) {
            hasDecrease = true;
        }
        if (hasIncrease && hasDecrease) {
            return LuckGate.Trend.MIXED;
        }
        if (hasIncrease) {
            return LuckGate.Trend.INCREASES;
        }
        return hasDecrease ? LuckGate.Trend.DECREASES : LuckGate.Trend.NONE;
    }

    /** 幸运 0 就能通过权重竞争：门槛只剩奖励抽取一侧，但仍保留方向趋势。 */
    private static LuckGate weightFree(LuckSpec spec, LuckGate.Trend trend) {
        OptionalDouble bonus = bonusRollsGate(spec);
        if (bonus.isEmpty() && trend == LuckGate.Trend.NONE) {
            return LuckGate.NONE;
        }
        return new LuckGate(false, OptionalDouble.empty(), false, bonus, trend);
    }

    /**
     * 使 {@code floor(weight + quality × luck) ≥ 1} 成立的最小 0.01 网格点。
     * 在正幸运的界面网格上按原版浮点公式搜索最小值。
     */
    private static OptionalDouble firstSatisfyingLuck(LuckSpec spec) {
        return firstSatisfyingStep(luck -> weightPositive(spec, luck));
    }

    /**
     * 使 {@code floor(bonus_rolls × luck) ≥ 1} 成立的最小 0.01 网格点。
     * {@code bonus_rolls} 无法静态求值（含非正数）时返回空——"未知"不等于"没有奖励抽取"。
     */
    private static OptionalDouble bonusRollsGate(LuckSpec spec) {
        Double bonusRolls = spec.bonusRolls();
        if (bonusRolls == null || bonusRolls <= 0.0) {
            return OptionalDouble.empty();
        }
        return firstSatisfyingStep(luck -> bonusRollTriggered(bonusRolls, luck));
    }

    private static OptionalDouble firstSatisfyingStep(DoublePredicate satisfied) {
        if (!satisfied.test(gridLuck(MAX_GRID_STEP))) return OptionalDouble.empty();
        int first = 1;
        int last = MAX_GRID_STEP;
        while (first < last) {
            int mid = (first + last) >>> 1;
            if (satisfied.test(gridLuck(mid))) last = mid;
            else first = mid + 1;
        }
        return OptionalDouble.of(gridLuck(first));
    }

    // 网格点回写：34 → 0.34（而不是 34 × 0.01 的浮点残差），使门槛值可直接写进缓存键与输入框
    private static double gridLuck(int step) {
        return step / 100.0;
    }

    /** 原版权重公式：{@code max(floor(weight + quality × luck), 0)}。 */
    static int effectiveWeight(LuckSpec spec, double luck) {
        return LootLuck.weight(spec.weight(), spec.quality(), (float) luck);
    }

    /** 该幸运下条目是否仍有正权重（即还能参与抽取）。 */
    static boolean weightPositive(LuckSpec spec, double luck) {
        return effectiveWeight(spec, luck) >= 1;
    }

    /** 原版奖励抽取公式：额外抽取只在 {@code floor(bonus_rolls × luck) ≥ 1} 时出现。 */
    static boolean bonusRollTriggered(double bonusRolls, double luck) {
        return LootLuck.bonusRolls((float) bonusRolls, (float) luck) >= 1;
    }

    private static LuckGate unreachable() {
        return new LuckGate(true, OptionalDouble.empty(), false, OptionalDouble.empty());
    }
}
