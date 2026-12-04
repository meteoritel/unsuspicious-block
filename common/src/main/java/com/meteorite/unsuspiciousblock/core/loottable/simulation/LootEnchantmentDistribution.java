package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.core.Holder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentInstance;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** 等级附魔对物品签名可观察的结果分布。 */
final class LootEnchantmentDistribution {
    private static final int FLOAT_STEPS = LootProbabilityMath.FLOAT_RANDOM_STEPS;
    private static final int SUM_STEPS = 2 * FLOAT_STEPS - 1;
    private static final long FLOAT_PAIRS = (long) FLOAT_STEPS * FLOAT_STEPS;
    private static final float LEVEL_SPREAD = 0.15F;
    private static final long MAX_RANGE_EVALUATIONS = 4096;

    private LootEnchantmentDistribution() {}

    static List<LootProgram.Outcome> levels(ItemStack stack, List<Holder<Enchantment>> candidates,
                                            Map<Integer, Double> levels) {
        var plain = new LootProgram.Outcome(1, LootEnchantmentDistribution::prepare);
        int enchantability = stack.getItem().getEnchantmentValue();
        if (enchantability <= 0) return List.of(plain);
        var ranges = new ArrayList<PowerRange>();
        EnchantmentInstance representative = null;
        boolean book = stack.is(Items.BOOK);
        for (var holder : candidates) {
            var enchantment = holder.value();
            if (!book && !enchantment.isPrimaryItem(stack)) continue;
            for (int level = enchantment.getMinLevel(); level <= enchantment.getMaxLevel(); level++) {
                int lower = Math.max(1, enchantment.getMinCost(level));
                int upper = enchantment.getMaxCost(level);
                if (lower > upper) continue;
                ranges.add(new PowerRange(lower, upper));
                if (representative == null) representative = new EnchantmentInstance(holder, level);
            }
        }
        if (ranges.isEmpty()) return List.of(plain);
        if (levels.isEmpty()) return List.of();
        List<PowerRange> merged = merge(ranges);
        int intSteps = enchantability / 4 + 1;
        long bonusValues = 2L * intSteps - 1;
        if (bonusValues > MAX_RANGE_EVALUATIONS / levels.size() / merged.size()) return List.of();

        double hit = 0;
        double miss = 0;
        for (var level : levels.entrySet()) {
            long minBase = (long) level.getKey() + 1;
            if (minBase + bonusValues - 1 > Integer.MAX_VALUE) return List.of();
            for (int bonus = 0; bonus < bonusValues; bonus++) {
                double baseMass = level.getValue() * (intSteps - Math.abs(intSteps - 1 - bonus))
                        / ((long) intSteps * intSteps);
                long matching = matchingPairs((int) (minBase + bonus), merged);
                hit += baseMass * matching / FLOAT_PAIRS;
                miss += baseMass * (FLOAT_PAIRS - matching) / FLOAT_PAIRS;
            }
        }
        if (hit == 0) return List.of(plain);
        var choice = representative;
        // 后续已建模函数和物品签名只观察附魔是否存在，任一可用附魔都能代表命中结果。
        var enchanted = new LootProgram.Outcome(miss == 0 ? 1 : hit, input -> {
            ItemStack result = prepare(input);
            result.enchant(choice.enchantment, choice.level);
            return result;
        }).asApproximate();
        return miss == 0 ? List.of(enchanted) : List.of(new LootProgram.Outcome(miss, plain.transform()), enchanted);
    }

    private static ItemStack prepare(ItemStack stack) {
        return stack.is(Items.BOOK) ? new ItemStack(Items.ENCHANTED_BOOK) : stack;
    }

    private static List<PowerRange> merge(List<PowerRange> ranges) {
        ranges.sort(Comparator.comparingInt(PowerRange::lower));
        List<PowerRange> merged = new ArrayList<>();
        for (var range : ranges) {
            if (merged.isEmpty() || range.lower() > (long) merged.getLast().upper() + 1) {
                merged.add(range);
            } else {
                var previous = merged.removeLast();
                merged.add(new PowerRange(previous.lower(), Math.max(previous.upper(), range.upper())));
            }
        }
        return merged;
    }

    private static long matchingPairs(int base, List<PowerRange> ranges) {
        if (base <= 0) return ranges.getFirst().lower() == 1 ? FLOAT_PAIRS : 0;
        long matching = 0;
        for (var range : ranges) {
            int first = firstSumAtPower(base, range.lower());
            int end = firstSumAtPower(base, (long) range.upper() + 1);
            matching += pairsBefore(end) - pairsBefore(first);
        }
        return matching;
    }

    private static int firstSumAtPower(int base, long target) {
        int first = 0;
        int end = SUM_STEPS;
        while (first < end) {
            int sum = (first + end) >>> 1;
            // 两次 nextFloat() 的和只依赖整数步数总和，转 float 后保留原版舍入。
            float perturbation = ((float) sum / FLOAT_STEPS - 1.0F) * LEVEL_SPREAD;
            int power = Math.max(1, Math.round(base + base * perturbation));
            if (power < target) first = sum + 1;
            else end = sum;
        }
        return first;
    }

    private static long pairsBefore(int sum) {
        if (sum <= FLOAT_STEPS) return triangular(sum);
        return FLOAT_PAIRS - triangular(SUM_STEPS - sum);
    }

    private static long triangular(long size) {
        return size * (size + 1) / 2;
    }

    private record PowerRange(int lower, int upper) {}
}
