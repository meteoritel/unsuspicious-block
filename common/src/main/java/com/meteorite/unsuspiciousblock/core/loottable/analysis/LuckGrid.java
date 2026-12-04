package com.meteorite.unsuspiciousblock.core.loottable.analysis;

/** 场景幸运值的取值网格，供输入量化、门槛分析与推荐共用。 */
public final class LuckGrid {
    private static final int STEPS_PER_UNIT = 100;
    /** 一个网格间隔。 */
    public static final double SPACING = 1.0 / STEPS_PER_UNIT;
    /** 场景允许的最小与最大步位。 */
    public static final int MIN_STEP = -5 * STEPS_PER_UNIT;
    public static final int MAX_STEP = 10 * STEPS_PER_UNIT;
    /** 场景允许的最小与最大幸运值。 */
    public static final double MIN_LUCK = MIN_STEP / (double) STEPS_PER_UNIT;
    public static final double MAX_LUCK = MAX_STEP / (double) STEPS_PER_UNIT;

    private LuckGrid() {
    }

    /** 按场景输入的浮点舍入规则对齐合法范围内的幸运值。 */
    public static float quantize(float luck) {
        return atStep(stepOf(luck));
    }

    /** 返回给原版权重与抽取公式使用的浮点幸运值。 */
    public static float atStep(int step) {
        return step / (float) STEPS_PER_UNIT;
    }

    /** 比较已量化的场景幸运与已签发的门槛在网格上的步位。 */
    public static boolean reaches(float luck, double threshold) {
        return stepOf(luck) >= Math.round(threshold * STEPS_PER_UNIT);
    }

    /** 以双精度签发门槛，以便编解码与展示使用相同的十进制值。 */
    static double thresholdAtStep(int step) {
        return step / (double) STEPS_PER_UNIT;
    }

    private static int stepOf(float luck) {
        return Math.round(luck * STEPS_PER_UNIT);
    }
}
