package com.meteorite.unsuspiciousblock.core.loottable.simulation;

/** 一轮抽取的权重竞争与独立重复抽取的边际概率。 */
final class LootProbabilityMath {
    static final int FLOAT_RANDOM_STEPS = 1 << 24;
    /** 权重归一化和总概率质量核对使用的浮点容差。 */
    static final double EPSILON = 1e-12;

    private LootProbabilityMath() {}

    static boolean nearlyEqual(double first, double second) {
        return Math.abs(first - second) <= EPSILON;
    }

    static double repeat(double hit, int rolls) {
        return rolls <= 0 ? 0 : -Math.expm1(rolls * Math.log1p(-hit));
    }

    static double union(double first, double second) {
        return clamp(first + (1 - first) * second);
    }

    static double floatChance(float threshold) {
        return clamp(Math.ceil((double) threshold * FLOAT_RANDOM_STEPS) / FLOAT_RANDOM_STEPS);
    }

    static double clamp(double probability) {
        return Math.clamp(probability, 0, 1);
    }
}
