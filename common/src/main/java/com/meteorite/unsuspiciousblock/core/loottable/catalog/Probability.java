package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/** 一次完整抽取至少产出一次的概率，以及目录中的条件提示。 */
public sealed interface Probability {
    /** 证据强度与玩家的预览开关、调整建议正交。 */
    enum Level { IMPOSSIBLE, EXACT, BOUNDED, ESTIMATE, UNKNOWN }

    /** 对应一次事件的求值或观测证据，实机观测只在展示时叠加。 */
    sealed interface Evidence extends Probability permits Exact, Interval, Baseline, Sampled, Observed, Estimated, Joint, Unknown {
        /** 只有完整终态的严格零值可以标作不可能。 */
        default Level level() {
            return switch (this) {
                case Exact exact -> exact.fraction() == 0 ? Level.IMPOSSIBLE : Level.EXACT;
                case Interval ignored -> Level.BOUNDED;
                case Baseline baseline -> {
                    if (baseline.estimated()) yield Level.ESTIMATE;
                    yield baseline.lower() == baseline.upper() ? Level.EXACT : Level.BOUNDED;
                }
                case Joint joint -> joint.primary().level();
                case Sampled ignored -> Level.ESTIMATE;
                case Observed ignored -> Level.ESTIMATE;
                case Estimated ignored -> Level.ESTIMATE;
                case Unknown ignored -> Level.UNKNOWN;
            };
        }
    }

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
                    @Nullable Interval actualRange, boolean estimated) implements Evidence {
        public Baseline {
            requireFraction(lower);
            requireFraction(upper);
            if (lower > upper || lower == 0 && upper == 1) {
                throw new IllegalArgumentException("Invalid baseline probability");
            }
            Objects.requireNonNull(reason);
            excludedRules = List.copyOf(excludedRules);
        }
    }

    /** 预登记批次最后一次完整检查点的同时置信界。 */
    record Confidence(double lower, double upper) {
        public Confidence {
            requireFraction(lower);
            requireFraction(upper);
            if (lower > upper) throw new IllegalArgumentException("Inverted confidence interval");
        }

        /** 以较大一侧误差判定是否达到半个百分点。 */
        public boolean precise(double estimate) {
            return Math.max(estimate - lower, upper - estimate) <= 0.005;
        }
    }

    /** 探索样本和未完成首个检查点的读数只报告频率。 */
    record Sampled(int hits, int draws, @Nullable Confidence confidence) implements Evidence {
        public Sampled {
            if (draws <= 0 || hits < 0 || hits > draws) {
                throw new IllegalArgumentException("Invalid sample counts: " + hits + "/" + draws);
            }
        }

        public double fraction() {
            return (double) hits / draws;
        }
    }

    /** 一个代表环境中的独立确认批。prefix 为同一批内前缀已有目标的抽数。 */
    record Layer(ResourceLocation biome, int region, int confirmed, int possible, int draws, long quantity,
                 int prefix, int retained, double prefixMass, @Nullable Confidence confidence) {
        public Layer {
            Objects.requireNonNull(biome);
            if (region < 0 || draws <= 0 || possible < confirmed || possible > draws
                    || quantity < 0 || prefix > draws || retained < 0 || retained > prefix
                    || retained > confirmed || confirmed - retained > draws - prefix) {
                throw new IllegalArgumentException("Invalid joint sample");
            }
            if (prefixMass != -1) requireFraction(prefixMass);
        }

        /** 只有两层都有读数且来源确定时，才按已知质量重加权。 */
        public boolean stratified() {
            return prefixMass >= 0 && prefix > 0 && prefix < draws && confirmed == possible;
        }

        /** 已经执行完整后缀，门控和重获事件都包含在条件响应内。 */
        public double lower() {
            if (!stratified()) return (double) confirmed / draws;
            return prefixMass * retained / prefix
                    + (1 - prefixMass) * (confirmed - retained) / (draws - prefix);
        }

        /** 同抽可能命中包含已确认命中。 */
        public double upper() {
            return stratified() ? lower() : (double) possible / draws;
        }
    }

    /** 原有解析结论、隔离实验与实机分母各自保留。 */
    record Joint(Evidence model, List<Layer> layers, @Nullable Observed observation) implements Evidence {
        public Joint {
            Objects.requireNonNull(model);
            layers = List.copyOf(layers);
            if (model instanceof Joint || model instanceof Observed || layers.isEmpty()) {
                throw new IllegalArgumentException("Invalid joint evidence");
            }
        }

        /** 未知层权重时取包络，保留模型已有的卡片数值和基线星号。 */
        public Evidence primary() {
            if (!(model instanceof Unknown)) return model;
            if (layers.stream().allMatch(layer -> layer.possible() == 0)) {
                return new Sampled(0, layers.stream().mapToInt(Layer::draws).sum(), null);
            }
            double lower = 1;
            double upper = 0;
            for (var layer : layers) {
                lower = Math.min(lower, layer.lower());
                upper = Math.max(upper, layer.upper());
            }
            return new Estimated(lower, upper);
        }
    }

    /** 可比实机观测中确认和可能归属于目标的终点抽数，包含来源歧义。 */
    record Observed(int confirmed, int possible, int draws) implements Evidence {
        public Observed {
            if (draws <= 0 || confirmed < 0 || confirmed > possible || possible > draws) {
                throw new IllegalArgumentException("Invalid observation counts");
            }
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

    /** 仅供展示分类取主证据，联合证据本身保留给详情。 */
    default Probability primaryReading() {
        return this instanceof Joint joint ? joint.primary().primaryReading() : this;
    }

    /** 给出数值证据的下界。 */
    default double lowerBound() {
        return switch (this) {
            case Exact exact -> exact.fraction();
            case Joint joint -> joint.primary().lowerBound();
            case Sampled sampled -> sampled.fraction();
            case Observed observed -> (double) observed.confirmed() / observed.draws();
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
            case Joint joint -> joint.primary().upperBound();
            case Observed observed -> (double) observed.possible() / observed.draws();
            case Estimated estimated -> estimated.upper();
            default -> lowerBound();
        };
    }

    /** 当前结果是否来自抽样且未命中。 */
    default boolean isZeroHit() {
        return this instanceof Joint joint && joint.primary().isZeroHit()
                || this instanceof Sampled sampled && sampled.hits() == 0
                || this instanceof Observed observed && observed.possible() == 0
                || this instanceof Estimated estimated && estimated.upper() == 0;
    }

    private static void requireFraction(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException("Probability must be within [0, 1]: " + value);
        }
    }
}
