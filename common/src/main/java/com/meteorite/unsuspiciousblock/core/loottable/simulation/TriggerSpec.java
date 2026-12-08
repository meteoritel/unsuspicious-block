package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import org.jetbrains.annotations.Nullable;

/** 分支的已知触发概率，或由未解析状态约束的上界。 */
public sealed interface TriggerSpec {
    /** 触发事件的保守上界，无显式上界的世界事实按一处理。 */
    double maximum();

    /** 独立随机门控，概率已解析。 */
    record ExactChance(double probability) implements TriggerSpec {
        public ExactChance { validateProbability(probability); }
        /** 与运行期 nextFloat 门槛比较的可达秩保持一致。 */
        public static ExactChance fromFloat(float threshold) {
            return new ExactChance(LootProbabilityMath.floatChance(threshold));
        }

        public double maximum() { return probability; }
    }

    /** 仅能证明触发概率上界。 */
    record BoundedChance(double upperBound) implements TriggerSpec {
        public BoundedChance { validateProbability(upperBound); }
        public double maximum() { return upperBound; }
    }

    /** 触发依赖世界事实，可能有可证明的上界。 */
    record WorldFact(@Nullable Double upperBound) implements TriggerSpec {
        public WorldFact { if (upperBound != null) validateProbability(upperBound); }
        public double maximum() { return upperBound == null ? 1 : upperBound; }
    }

    static void validateProbability(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException("Probability must be finite and within [0, 1]");
        }
    }
}
