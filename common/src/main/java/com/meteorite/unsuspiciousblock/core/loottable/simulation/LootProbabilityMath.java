package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

/** 一轮抽取的权重竞争与独立重复抽取的边际概率。 */
final class LootProbabilityMath {
    private static final int MAX_WEIGHT_STATES = 256;
    private static final int FLOAT_RANDOM_STEPS = 1 << 24;

    private LootProbabilityMath() {}

    record Choice(long weight, double weightedHit, double chance) {}

    private record Mass(double chance, double weightedHit) {
        Mass plus(Mass other) {
            return new Mass(chance + other.chance, weightedHit + other.weightedHit);
        }
    }

    // 同一组内的分支互斥。不同的组独立展开，合并相同总权重的状态。
    static OptionalDouble weightedHit(List<List<Choice>> groups) {
        Map<Long, Mass> totals = Map.of(0L, new Mass(1, 0));
        for (List<Choice> group : groups) {
            Map<Long, Mass> next = new HashMap<>();
            for (Choice choice : group) {
                if (choice.chance == 0) continue;
                for (var state : totals.entrySet()) {
                    Mass before = state.getValue();
                    next.merge(state.getKey() + choice.weight,
                            new Mass(before.chance * choice.chance,
                                    choice.chance * (before.weightedHit + before.chance * choice.weightedHit)),
                            Mass::plus);
                }
                if (next.size() > MAX_WEIGHT_STATES) return OptionalDouble.empty();
            }
            totals = next;
        }
        double result = 0;
        for (var state : totals.entrySet()) {
            if (state.getKey() > 0) result += state.getValue().weightedHit / state.getKey();
        }
        return OptionalDouble.of(clamp(result));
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
