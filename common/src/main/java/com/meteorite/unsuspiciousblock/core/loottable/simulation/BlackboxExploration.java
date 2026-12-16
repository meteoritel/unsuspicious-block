package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** 在每层独立统计新增候选。一次掉落即使包含多个新物品，也只占一次发现事件。 */
final class BlackboxExploration {
    private static final double UNSEEN_MASS = 0.01;
    private static final double ERROR = 0.05;
    private static final int BATCH = 128;
    private final Map<LootResultSignature, Integer> sightings = new HashMap<>();
    private final double error;
    private int draws;
    private int singletons;
    private int quiet;

    BlackboxExploration(int strata) {
        error = ERROR / strata;
    }

    boolean observe(Set<LootResultSignature> candidates) {
        quiet++;
        for (var candidate : candidates) {
            int count = sightings.merge(candidate, 1, Integer::sum);
            if (count == 1) {
                singletons++;
                quiet = 0;
            } else if (count == 2) {
                singletons--;
            }
        }
        if (++draws % BATCH != 0 || quiet == 0) {
            return false;
        }
        // 对每个预定检查点分配一次固定长度的无新增验证窗。即使连续窗口重叠，联合界仍成立。
        int look = draws / BATCH;
        double tail = error / (look * (look + 1.0));
        double upper = -Math.expm1(Math.log(tail) / quiet);
        // 多产物的 Good–Turing 单现率估计未见物品数，作为额外停时约束，不将其当作置信界。
        double missing = (double) singletons / draws;
        return upper <= UNSEEN_MASS && missing <= UNSEEN_MASS;
    }
}
