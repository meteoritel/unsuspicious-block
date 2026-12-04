package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.OptionalDouble;
import java.util.function.IntPredicate;

/**
 * 从逐路径的权重与奖励抽取规则计算最小幸运门槛。
 * <ul>
 *   <li>权重竞争：{@code max(floor(weight + quality × luck), 0)}——只有 ≥ 1 时该条目才进入抽取；</li>
 *   <li>奖励抽取：{@code rolls + floor(bonus_rolls × luck)}——额外抽取只在 {@code floor(bonus_rolls × luck) ≥ 1}
 *       时出现。</li>
 * </ul>
 * <p>
 * 对单调递增的规则在 {@link LuckGrid} 上二分搜索，用原版浮点公式找到首个满足的步位。
 * 负 quality 造成的上限标记为 {@link LuckGate#rangeLimited()}，动态 {@code bonus_rolls} 保留为未知。
 */
public final class LuckGateAnalysis {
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
            OptionalDouble required = ancestorGate.minLuck();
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
                OptionalDouble required = ancestorGate.minLuck();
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
            if (gate.rangeLimited()) {
                anyRangeLimited = true;
                continue;
            }
            OptionalDouble required = gate.minLuck();
            if (required.isEmpty()) {
                return gate;
            }
            if (required.getAsDouble() < bestThreshold) {
                bestThreshold = required.getAsDouble();
                bestFinite = gate;
            }
        }
        if (anyRangeLimited) return RANGE_LIMITED;
        return bestFinite != null ? bestFinite : unreachable();
    }

    /** 判定单条路径的幸运门槛与影响趋势；{@code spec} 为空或与幸运无关时返回 {@link LuckGate#NONE}。 */
    public static LuckGate analyze(@Nullable LuckSpec spec) {
        if (spec == null || spec.luckNeutral()) {
            return LuckGate.NONE;
        }
        LuckGate.Trend trend = trendOf(spec);
        boolean atZero = weightPositive(spec, 0.0F);
        boolean atMin = weightPositive(spec, LuckGrid.atStep(LuckGrid.MIN_STEP));
        boolean atMax = weightPositive(spec, LuckGrid.atStep(LuckGrid.MAX_STEP));

        if (spec.quality() >= 0) {
            // 权重随幸运单调不减：满足集合在范围内是"从某点往上全满足"
            if (!atMax) {
                return unreachable();
            }
            if (atZero) {
                return withThresholds(spec, OptionalDouble.empty(), trend);
            }
            OptionalDouble gate = firstSatisfyingLuck(spec);
            return gate.isPresent()
                    ? withThresholds(spec, gate, trend)
                    : RANGE_LIMITED.withTrend(trend);
        }

        // 负 quality：权重随幸运单调不增，满足集合有上限，因此不能写成"需要幸运 ≥ x"
        if (!atMin) {
            return unreachable();
        }
        if (atZero && atMax) {
            return withThresholds(spec, OptionalDouble.empty(), trend);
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

    /** 基础抽取为零时，路径须等到首次奖励抽取才能启用。 */
    private static LuckGate withThresholds(LuckSpec spec, OptionalDouble minimum, LuckGate.Trend trend) {
        OptionalDouble bonus = bonusRollsGate(spec);
        if (bonus.isPresent() && spec.rolls() != null && Mth.floor(spec.rolls().floatValue()) == 0
                && (minimum.isEmpty() || bonus.getAsDouble() > minimum.getAsDouble())) {
            minimum = bonus;
        }
        if (minimum.isEmpty() && bonus.isEmpty() && trend == LuckGate.Trend.NONE) {
            return LuckGate.NONE;
        }
        return new LuckGate(false, minimum, false, bonus, trend);
    }

    /**
     * 使 {@code floor(weight + quality × luck) ≥ 1} 成立的最小 0.01 网格点。
     * 在正幸运的界面网格上按原版浮点公式搜索最小值。
     */
    private static OptionalDouble firstSatisfyingLuck(LuckSpec spec) {
        return firstSatisfyingStep(step -> weightPositive(spec, LuckGrid.atStep(step)));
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
        return firstSatisfyingStep(step -> bonusRollTriggered(bonusRolls, LuckGrid.atStep(step)));
    }

    private static OptionalDouble firstSatisfyingStep(IntPredicate satisfied) {
        if (!satisfied.test(LuckGrid.MAX_STEP)) return OptionalDouble.empty();
        int first = 1;
        int last = LuckGrid.MAX_STEP;
        while (first < last) {
            int mid = (first + last) >>> 1;
            if (satisfied.test(mid)) last = mid;
            else first = mid + 1;
        }
        return OptionalDouble.of(LuckGrid.thresholdAtStep(first));
    }

    /** 原版权重公式：{@code max(floor(weight + quality × luck), 0)}。 */
    static int effectiveWeight(LuckSpec spec, float luck) {
        return LootLuck.weight(spec.weight(), spec.quality(), luck);
    }

    /** 该幸运下条目是否仍有正权重（即还能参与抽取）。 */
    static boolean weightPositive(LuckSpec spec, float luck) {
        return effectiveWeight(spec, luck) >= 1;
    }

    /** 原版奖励抽取公式：额外抽取只在 {@code floor(bonus_rolls × luck) ≥ 1} 时出现。 */
    static boolean bonusRollTriggered(double bonusRolls, float luck) {
        return LootLuck.bonusRolls((float) bonusRolls, luck) >= 1;
    }

    private static LuckGate unreachable() {
        return new LuckGate(true, OptionalDouble.empty(), false, OptionalDouble.empty());
    }
}
