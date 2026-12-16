package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Confidence;

/** 预先分配所有二倍检查点的错误率。方差预测只跳过检查点，不能移动检查点。 */
final class SequentialEstimate {
    static final int FIRST = 256;
    private static final double ALPHA = 0.05;
    private static final double ABSOLUTE = 0.0125;
    private static final double RELATIVE = 0.30;
    private static final double RESOLUTION = 0.0015;
    private static final int SPARSE_HITS = 64;

    private final SamplingPlan exact;
    private final double log;
    private double forecast;
    private boolean stable = true;

    SequentialEstimate(int draws, long responses) {
        int look = Integer.numberOfTrailingZeros(draws / FIRST) + 1;
        // 1/(k(k+1)) 的无穷和为一。每个响应按样本稀疏度选界，两个界也各付一份错误率。
        double tail = ALPHA / (4.0 * responses * look * (look + 1));
        exact = new SamplingPlan(tail);
        log = Math.log(2 / tail);
    }

    Confidence bounds(int hits, int draws) {
        if (Math.min(hits, draws - hits) <= SPARSE_HITS) {
            return exact.interval(hits, draws);
        }
        double rate = (double) hits / draws;
        double variance = rate * (1 - rate) * draws / (draws - 1);
        double radius = Math.sqrt(2 * variance * log / draws) + 7 * log / (3 * (draws - 1));
        return new Confidence(Math.max(0, rate - radius), Math.min(1, rate + radius));
    }

    void assess(int draws, double estimate, double previous, double error) {
        double precision = Math.clamp(RELATIVE * estimate, RESOLUTION, ABSOLUTE);
        stable &= error <= precision && Math.abs(estimate - previous) <= precision;
        double variance = estimate * (1 - estimate);
        double predicted = 2 * log * variance / (precision * precision);
        // 零命中时宽度按 1/n 缩小，常规响应受 1/√n 主导。
        double ratio = error / precision;
        forecast = Math.max(forecast, Math.max(predicted, draws * ratio));
    }

    int next(int draws) {
        if (stable) {
            return 0;
        }
        int next = Math.multiplyExact(draws, 2);
        while (next < forecast) {
            next = Math.multiplyExact(next, 2);
        }
        return next;
    }
}
