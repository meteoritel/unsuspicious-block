package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/** 一次完整抽取至少产出一次的概率，以及目录中的条件提示。 */
public sealed interface Probability {
    /** 可随已完成输入缓存的求值证据。 */
    sealed interface Evidence extends Probability permits Exact, Interval, Baseline, Sampled, Estimated, Unknown {}

    /** 当前输入下由生效规则确定的数值。 */
    record Exact(double fraction) implements Evidence {
        public Exact {
            requireFraction(fraction);
        }
    }

    /** 保守上下界及其不确定来源。 */
    record Interval(double lower, double upper, UnknownReason reason) implements Evidence {
        public Interval {
            requireFraction(lower);
            requireFraction(upper);
            if (lower >= upper) throw new IllegalArgumentException("The probability interval lower bound must be less than its upper bound");
            Objects.requireNonNull(reason);
        }
    }

    /** 略过无法量化的修改器路径后求得的参考数值，可附带实际结果的已知范围。 */
    record Baseline(double lower, double upper, UnknownReason reason,
                    @Nullable UnknownReason referenceReason, List<ResourceLocation> excludedRules,
                    @Nullable Interval actualRange) implements Evidence {
        public Baseline {
            requireFraction(lower);
            requireFraction(upper);
            if (lower > upper || upper == 0 || lower == 0 && upper == 1) {
                throw new IllegalArgumentException("Invalid baseline probability");
            }
            Objects.requireNonNull(reason);
            excludedRules = List.copyOf(excludedRules);
        }

        /** 构造仅携带数值与未知原因的参考基线。 */
        public Baseline(double lower, double upper, UnknownReason reason) {
            this(lower, upper, reason, lower == upper ? null : reason, List.of(), null);
        }
    }

    /** 有界抽样的命中次数及已完整执行的次数。 */
    record Sampled(int hits, int draws) implements Evidence {
        public Sampled {
            if (draws <= 0 || hits < 0 || hits > draws) {
                throw new IllegalArgumentException("Invalid sample counts: " + hits + "/" + draws);
            }
        }

        public double fraction() {
            return (double) hits / draws;
        }
    }

    /** 将观测所得的条件触发率代入规则后得到的最终概率。 */
    record Estimated(double lower, double upper) implements Evidence {
        public Estimated {
            requireFraction(lower);
            requireFraction(upper);
            if (lower > upper) throw new IllegalArgumentException("Invalid estimated probability range");
        }
    }

    /** 无可用数值，原因随结果传输。 */
    record Unknown(UnknownReason reason) implements Evidence {
        public Unknown {
            Objects.requireNonNull(reason);
        }
    }

    /** 已确认要调整的路径条件。 */
    record NeedsCondition(List<PathHint> hints) implements Probability {
        public NeedsCondition {
            hints = List.copyOf(hints);
        }
    }

    /** 从当前计算口径排除的已知来源，保留在目录中供对照。 */
    record Excluded() implements Probability {}

    /** 当前目标无可用数值。 */
    static Unknown unknown(UnknownReason reason) {
        return new Unknown(reason);
    }

    /** 当前输入未覆盖该目录目标。 */
    static Unknown uncovered() {
        return unknown(UnknownReason.UNCOVERED);
    }

    /** 需要调整输入条件的目录提示。 */
    static NeedsCondition needsCondition(List<PathHint> hints) {
        return new NeedsCondition(hints);
    }

    /** 给出数值证据的下界。 */
    default double lowerBound() {
        return switch (this) {
            case Exact exact -> exact.fraction();
            case Sampled sampled -> sampled.fraction();
            case Estimated estimated -> estimated.lower();
            case Interval interval -> interval.lower();
            case Unknown ignored -> -1;
            case Baseline ignored -> -1;
            case NeedsCondition ignored -> -1;
            case Excluded ignored -> -1;
        };
    }

    /** 给出数值证据的上界。 */
    default double upperBound() {
        return switch (this) {
            case Interval interval -> interval.upper();
            case Estimated estimated -> estimated.upper();
            default -> lowerBound();
        };
    }

    /** 当前结果是否来自抽样且未命中。 */
    default boolean isZeroHit() {
        return this instanceof Sampled sampled && sampled.hits() == 0
                || this instanceof Estimated estimated && estimated.upper() == 0;
    }

    private static void requireFraction(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException("Probability must be within [0, 1]: " + value);
        }
    }
}
