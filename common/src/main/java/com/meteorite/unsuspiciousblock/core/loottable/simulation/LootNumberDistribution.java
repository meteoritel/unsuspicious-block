package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.UniformChance;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootLuck;
import net.minecraft.util.Mth;
import net.minecraft.world.level.storage.loot.providers.number.BinomialDistributionGenerator;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.EnchantmentLevelProvider;
import org.jetbrains.annotations.Nullable;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import java.util.function.DoubleToIntFunction;

/** 有限 NumberProvider 的概率质量及其原版取整结果。 */
final class LootNumberDistribution {
    static final int MAX_VALUES = 256;

    private LootNumberDistribution() {}

    static Map<Integer, Double> integers(NumberProvider provider) {
        return integers(provider, null);
    }

    static Map<Integer, Double> integers(NumberProvider provider, @Nullable Integer enchantmentLevel) {
        if (provider instanceof ConstantValue(var value)) return Map.of(Mth.floor(value), 1.0);
        if (provider instanceof EnchantmentLevelProvider(var amount) && enchantmentLevel != null) {
            return Map.of(Mth.floor(amount.calculate(enchantmentLevel)), 1.0);
        }
        if (provider instanceof UniformGenerator(var min, var max)) {
            int first = constantInteger(min, enchantmentLevel);
            int last = Math.max(first, constantInteger(max, enchantmentLevel));
            long size = (long) last - first + 1;
            if (size > MAX_VALUES) throw unsupported(provider);
            Map<Integer, Double> result = new LinkedHashMap<>();
            for (int i = 0; i < size; i++) result.put(first + i, 1.0 / size);
            return result;
        }
        if (provider instanceof BinomialDistributionGenerator(var trials, ConstantValue(var chance))) {
            int count = Math.max(0, constantInteger(trials, enchantmentLevel));
            return binomial(count, LootProbabilityMath.floatChance(chance), provider.getClass().getName());
        }
        throw unsupported(provider);
    }

    static int constantInteger(NumberProvider provider, @Nullable Integer enchantmentLevel) {
        var values = integers(provider, enchantmentLevel);
        if (values.size() != 1) throw unsupported(provider);
        return values.keySet().iterator().next();
    }

    static LootProgram.Gate uniformChance(UniformChance fact) {
        float min = fact.min();
        float range = fact.max() - min;
        double lower = LootProbabilityMath.floatChance(min);
        double upper = LootProbabilityMath.floatChance(fact.lastThreshold());
        if (lower == upper) return LootProgram.Gate.probability(lower);
        try {
            var thresholds = uniformFloat(min, range, value ->
                    (int) (LootProbabilityMath.floatChance((float) value) * LootProbabilityMath.FLOAT_RANDOM_STEPS),
                    MAX_VALUES, "uniform chance");
            double chance = 0;
            for (var threshold : thresholds.entrySet()) {
                chance += threshold.getKey() * threshold.getValue();
            }
            return LootProgram.Gate.probability(chance / LootProbabilityMath.FLOAT_RANDOM_STEPS);
        } catch (LootProgramCompiler.UnsupportedRule exceeded) {
            return LootProgram.Gate.randomCondition(lower, upper);
        }
    }

    static Map<Integer, Double> bonusRolls(NumberProvider provider, float luck) {
        if (provider instanceof ConstantValue(var value)) return Map.of(LootLuck.bonusRolls(value, luck), 1.0);
        if (provider instanceof UniformGenerator(ConstantValue(var min), ConstantValue(var max))) {
            return uniformBonus(min, max, luck, provider);
        }
        Map<Integer, Double> result = new LinkedHashMap<>();
        integers(provider).forEach((value, mass) ->
                result.merge(LootLuck.bonusRolls(value, luck), mass, Double::sum));
        return result;
    }

    static Map<Integer, Double> rolls(NumberProvider base, NumberProvider bonus, float luck,
                                      @Nullable Integer enchantmentLevel) {
        Map<Integer, Double> extra = bonusRolls(bonus, luck);
        Map<Integer, Double> result = new LinkedHashMap<>();
        for (var count : integers(base, enchantmentLevel).entrySet()) {
            for (var adjustment : extra.entrySet()) {
                int rolls = LootLuck.rolls(count.getKey(), adjustment.getKey());
                result.merge(rolls, count.getValue() * adjustment.getValue(), Double::sum);
            }
        }
        if (result.size() > MAX_VALUES) throw unsupported(bonus);
        return Map.copyOf(result);
    }

    static Map<Integer, Double> binomial(int trials, double chance, String source) {
        if (trials == 0 || chance == 0) return Map.of(0, 1.0);
        if (chance == 1) return Map.of(trials, 1.0);
        if (trials >= MAX_VALUES) throw new LootProgramCompiler.UnsupportedRule(source);
        double[] mass = new double[trials + 1];
        // 从众数向两端递推，避免从极小的尾部概率开始时下溢。
        int mode = (int) Math.floor((trials + 1) * chance);
        mass[mode] = 1;
        double total = 1;
        for (int hits = mode - 1; hits >= 0; hits--) {
            mass[hits] = mass[hits + 1] * ((hits + 1) * (1 - chance)) / ((trials - hits) * chance);
            total += mass[hits];
        }
        for (int hits = mode + 1; hits <= trials; hits++) {
            mass[hits] = mass[hits - 1] * ((trials - hits + 1) * chance) / (hits * (1 - chance));
            total += mass[hits];
        }
        Map<Integer, Double> result = new LinkedHashMap<>();
        for (int hits = 0; hits <= trials; hits++) {
            if (mass[hits] > 0) result.put(hits, mass[hits] / total);
        }
        return result;
    }

    private static Map<Integer, Double> uniformBonus(float min, float max, float luck, NumberProvider provider) {
        if (min >= max) return Map.of(LootLuck.bonusRolls(min, luck), 1.0);
        float range = max - min;
        if (!Float.isFinite(range) || outsideFloorRange(min * luck) || outsideFloorRange((min + range) * luck)) {
            throw unsupported(provider);
        }
        return uniformFloat(min, range, value -> LootLuck.bonusRolls((float) value, luck), MAX_VALUES, provider.getClass().getName());
    }

    static Map<Integer, Double> damage(NumberProvider provider, DoubleToIntFunction result, int maximum) {
        if (provider instanceof ConstantValue(var value)) return Map.of(result.applyAsInt(value), 1.0);
        if (provider instanceof UniformGenerator(ConstantValue(var min), ConstantValue(var max))) {
            if (min >= max) return Map.of(result.applyAsInt(min), 1.0);
            if (!Float.isFinite(max - min)) throw unsupported(provider);
            return uniformFloat(min, max - min, result, maximum, provider.getClass().getName());
        }
        Map<Integer, Double> values = new LinkedHashMap<>();
        integers(provider).forEach((value, mass) -> values.merge(result.applyAsInt(value), mass, Double::sum));
        return values;
    }

    private static Map<Integer, Double> uniformFloat(float min, float range, DoubleToIntFunction result,
                                                     int maximum, String source) {
        int steps = LootProbabilityMath.FLOAT_RANDOM_STEPS;
        IntUnaryOperator bucket = step -> result.applyAsInt((float) step / steps * range + min);
        Map<Integer, Double> masses = new LinkedHashMap<>();
        // 每个取整结果占一段连续随机步，负幸运时依然可在步数上二分段尾。
        for (int start = 0; start < steps;) {
            int value = bucket.applyAsInt(start);
            int first = start + 1;
            int end = steps;
            while (first < end) {
                int mid = (first + end) >>> 1;
                if (bucket.applyAsInt(mid) == value) first = mid + 1;
                else end = mid;
            }
            masses.put(value, (double) (end - start) / steps);
            if (masses.size() > maximum) throw new LootProgramCompiler.UnsupportedRule(source);
            start = end;
        }
        return masses;
    }

    private static boolean outsideFloorRange(float value) {
        return value < Integer.MIN_VALUE || value >= 0x1.0p31F;
    }

    private static LootProgramCompiler.UnsupportedRule unsupported(NumberProvider provider) {
        return new LootProgramCompiler.UnsupportedRule(provider.getClass().getName());
    }
}
