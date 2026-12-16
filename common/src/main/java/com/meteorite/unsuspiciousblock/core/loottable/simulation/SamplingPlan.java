package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Confidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Sampled;

import java.util.HashMap;
import java.util.Map;

/** 预先按目标和检查点分摊两侧错误率。同一批次的相同读数只需求解一次。 */
final class SamplingPlan {
    static final int FIRST = 16;
    static final int LAST = 2048;
    private static final double ERROR = 0.05;
    private static final int CHECKS = Integer.numberOfTrailingZeros(LAST / FIRST) + 1;
    private static final int ITERATIONS = 48;
    private final double tail;
    private final Map<Counts, Confidence> intervals = new HashMap<>();

    SamplingPlan(int units) {
        if (units <= 0) throw new IllegalArgumentException("Empty confirmation plan");
        tail = ERROR / (2.0 * units * CHECKS);
    }

    /** 调用方已为当前目标、检查点与两侧分别支付错误率。 */
    SamplingPlan(double tail) {
        this.tail = tail;
    }

    static int checkpoint(int available) {
        return available < FIRST ? available : Integer.highestOneBit(Math.min(LAST, available));
    }

    Sampled reading(int hits, int draws) {
        if (draws < FIRST || checkpoint(draws) != draws) {
            return new Sampled(hits, draws, null);
        }
        return new Sampled(hits, draws, interval(hits, draws));
    }

    // 在预定总抽数处条件化，子层分母由前缀决定，不对各子层单独择时停止。
    Confidence interval(int hits, int draws) {
        if (draws == 0) return new Confidence(0, 1);
        return intervals.computeIfAbsent(new Counts(hits, draws), count -> new Confidence(
                1 - upper(count.draws() - count.hits(), count.draws()), upper(count.hits(), count.draws())));
    }

    // Clopper–Pearson 上端满足 P(X ≤ hits) = tail。自命中项向零递推，避开极端概率的下溢。
    private double upper(int hits, int draws) {
        if (hits == draws) return 1;
        if (hits == 0) return -Math.expm1(Math.log(tail) / draws);
        double logChoose = 0;
        for (int i = 1; i <= Math.min(hits, draws - hits); i++) {
            logChoose += Math.log((double) (draws - i + 1) / i);
        }
        double left = (double) hits / draws;
        double right = 1;
        for (int step = 0; step < ITERATIONS; step++) {
            double p = (left + right) / 2;
            double mass = Math.exp(logChoose + hits * Math.log(p) + (draws - hits) * Math.log1p(-p));
            double cdf = mass;
            for (int k = hits; k > 0 && cdf < tail && mass > 0; k--) {
                mass *= (double) k / (draws - k + 1) * (1 - p) / p;
                cdf += mass;
            }
            if (cdf < tail) {
                right = p;
            } else {
                left = p;
            }
        }
        return right;
    }

    private record Counts(int hits, int draws) {}
}
