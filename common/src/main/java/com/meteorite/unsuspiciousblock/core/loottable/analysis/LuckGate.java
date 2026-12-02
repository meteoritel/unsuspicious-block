package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import java.util.Objects;
import java.util.OptionalDouble;

/**
 * 单条获取路径的**幸运门槛与趋势**结论——由 {@link LuckGateAnalysis} 从 {@link LuckSpec} 推出。
 * <p>
 * 存在的理由（决策 20/28/34）：玩家要能直接照着填的数，而不是"约 1/3"这种填不进去的人话。
 * 因此门阈值必须**向上对齐到 0.01 网格**并用真实公式回验过，且**按路径分别保留**——
 * 首版把多路径的并集取最小值，合并后的数字无法指回是哪一条路径需要它。
 * <p>
 * 三种形态互斥，且都不是用文本表达的（展示文案在 UI 边界生成）：
 * <ul>
 *   <li>{@code impossible}：在任何可表示的幸运下有效权重都恒为 0。这**不是**"抽样没命中"，
 *       而是静态证明——只有它才允许展示 {@code 0%}；</li>
 *   <li>{@code minLuck} 非空：满足集合在 {@code [0, +∞)} 上是上闭的，因此可以写
 *       "需要幸运 ≥ x"。{@code x = 0} 的情形不会产生本对象（见 {@link #NONE}）；</li>
 *   <li>{@code rangeLimited}：满足集合有上限或多段不连续，**不给具体数值**——
 *       给一个数就等于承诺"高过它就能拿到"，而那正是负 quality 条目会打破的承诺。</li>
 * </ul>
 * {@code bonusRollsGate} 是第二条独立信息：使 {@code bonus_rolls} 开始产生额外抽取所需的最小幸运。
 * {@code trend} 表达提高幸运对该路径产出概率的整体方向（增率/降率/混合），独立于是否存在门槛。
 *
 * @param impossible     是否静态证明在任何可表示的幸运下都拿不到
 * @param minLuck        使权重恢复为正所需的最小幸运（已对齐网格并回验）；空表示该门槛不适用
 * @param rangeLimited   是否存在上限或多段不连续区间（因此不给具体数值）
 * @param bonusRollsGate 使奖励抽取开始生效所需的最小幸运；空表示该池没有可静态求值的额外抽取
 * @param trend          提高幸运对该路径产出的整体影响方向
 */
public record LuckGate(boolean impossible, OptionalDouble minLuck, boolean rangeLimited,
                       OptionalDouble bonusRollsGate, Trend trend) {

    /** 提高幸运值时，该路径的权重或额外抽取的整体变化趋势。 */
    public enum Trend {
        /** 自身无显式正负方向（可能不受影响，或仅受同池其他条目间接竞争影响）。 */
        NONE,
        /** 幸运越高越容易产出（正 quality 或正 bonus_rolls）。 */
        INCREASES,
        /** 幸运越高越不容易产出（负 quality 或负 bonus_rolls，如钓鱼垃圾）。 */
        DECREASES,
        /** 同时包含正向与负向或动态 bonus_rolls，变化方向不单一。 */
        MIXED;

        /** 沿父子链合并两个方向趋势。 */
        public Trend combine(Trend other) {
            if (this == NONE) return other;
            if (other == NONE || this == other) return this;
            return MIXED;
        }
    }

    /** 与幸运无关的路径——门阈为空且无趋势，调用方无需再判断。 */
    public static final LuckGate NONE =
            new LuckGate(false, OptionalDouble.empty(), false, OptionalDouble.empty(), Trend.NONE);

    public LuckGate {
        if (impossible && (minLuck.isPresent() || bonusRollsGate.isPresent())) {
            throw new IllegalArgumentException("An unreachable path cannot specify a Luck threshold");
        }
        Objects.requireNonNull(trend, "trend");
    }

    /** 兼容四参构造（仅门槛、无显式趋势）。 */
    public LuckGate(boolean impossible, OptionalDouble minLuck, boolean rangeLimited,
                    OptionalDouble bonusRollsGate) {
        this(impossible, minLuck, rangeLimited, bonusRollsGate, Trend.NONE);
    }

    /** 返回带有指定趋势的新实例。 */
    public LuckGate withTrend(Trend newTrend) {
        return newTrend == this.trend ? this
                : new LuckGate(this.impossible, this.minLuck, this.rangeLimited, this.bonusRollsGate, newTrend);
    }

    /** 该门阈是否不含任何门槛限制（不考虑方向趋势，供门槛判定与条件分支沿用）。 */
    public boolean isTrivial() {
        return !this.impossible && this.minLuck.isEmpty() && !this.rangeLimited
                && this.bonusRollsGate.isEmpty();
    }

    /** 该对象是否既无门槛也无方向趋势（用于投影与编解码省略空对象）。 */
    public boolean isEmpty() {
        return isTrivial() && this.trend == Trend.NONE;
    }
}
