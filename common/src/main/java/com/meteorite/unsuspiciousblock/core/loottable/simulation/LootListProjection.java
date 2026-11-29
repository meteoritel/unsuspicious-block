package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.InputTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramEvaluator.Bounds;
import net.minecraft.world.item.Item;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntFunction;

/** 通过集合并集求出列表观测的联合概率，复用子表和加权池的边际求值。 */
final class LootListProjection {
    private static final int MAX_QUERIES = 4096;
    private static final int MAX_TRANSFERS = 65536;
    private final List<LootProgram.Modifier> modifiers;
    private final List<Set<Query>> needed;
    private final Set<Query> observations = new LinkedHashSet<>();

    LootListProjection(List<LootProgram.Modifier> modifiers, Set<String> signatures) {
        this.modifiers = modifiers;
        this.needed = new ArrayList<>(Collections.nCopies(modifiers.size() + 1, Set.of()));
        Set<Query> suffix = new LinkedHashSet<>();
        for (String signature : signatures) suffix.add(Query.signature(signature));
        int transfers = 0;
        for (int index = modifiers.size() - 1; index >= 0; index--) {
            var step = modifiers.get(index);
            var before = new LinkedHashSet<Query>();
            if (!overwrites(step)) before.addAll(suffix);
            if (step.removedItem() != null) {
                for (Query query : suffix) before.add(query.without(step.removedItem()));
            }
            if (step.inputTest() != null) {
                before.add(Query.NONE.with(step.inputTest()));
                for (Query query : suffix) before.add(query.with(step.inputTest()));
                if (step.removedItem() != null) {
                    for (Query query : suffix) before.add(query.without(step.removedItem()).with(step.inputTest()));
                }
            }
            this.needed.set(index + 1, suffix);
            this.observations.addAll(before);
            this.observations.addAll(suffix);
            transfers += suffix.size() + before.size();
            if (observations.size() > MAX_QUERIES || transfers > MAX_TRANSFERS) throw new LimitExceeded();
            suffix = before;
        }
        this.needed.set(0, suffix);
    }

    Set<Query> observations() {
        return this.observations;
    }

    Map<String, Double> evaluate(Function<Query, Bounds> root, IntFunction<Function<Query, Bounds>> additions) {
        Map<Query, Double> before = new HashMap<>();
        for (Query query : needed.getFirst()) before.put(query, exact(root.apply(query)));
        for (int index = 0; index < modifiers.size(); index++) {
            var step = modifiers.get(index);
            var extra = additions.apply(index);
            var next = new HashMap<Query, Double>();
            var test = step.inputTest();
            double observed = test == null ? 0 : before.get(Query.NONE.with(test));
            double passes = test == null || !test.present() ? 1 - observed : observed;
            for (Query query : needed.get(index + 1)) {
                double result;
                if (overwrites(step)) result = exact(extra.apply(query));
                else {
                    double old = before.get(query);
                    double passingAndPresent = passingHits(before, query, test, observed);
                    result = step.removedItem() == null
                            ? transfer(step, query, extra, old, passes, passingAndPresent)
                            : remove(step, old, passes, passingAndPresent,
                                    passingHits(before, query.without(step.removedItem()), test, observed));
                }
                next.put(query, result);
            }
            before = next;
        }
        Map<String, Double> exact = new HashMap<>();
        before.forEach((query, probability) -> {
            if (Double.isFinite(probability)) exact.put(query.signature(), probability);
        });
        return exact;
    }

    private static double passingHits(Map<Query, Double> before, Query query, @Nullable InputTest test, double observed) {
        double hit = before.get(query);
        if (test == null) return hit;
        double withoutTest = Math.max(0, Math.min(hit, before.get(query.with(test)) - observed));
        return test.present() ? hit - withoutTest : withoutTest;
    }

    private static double remove(LootProgram.Modifier step, double old, double passes, double before, double after) {
        if (passes == 0) return old;
        if (!step.gate().known()) return Double.NaN;
        return LootProbabilityMath.clamp(old + step.gate().chance() * (after - before));
    }

    private static double transfer(LootProgram.Modifier step, Query query, Function<Query, Bounds> extra,
                                   double old, double passes, double passingAndPresent) {
        if (passes == 0) return old;
        if (!step.gate().known()) return Double.NaN;
        double added = exact(extra.apply(query));
        return switch (step.operation()) {
            case REPLACE -> LootProbabilityMath.clamp(
                    old + step.gate().chance() * (passes * added - passingAndPresent));
            case REPLACE_NONEMPTY_RAW_TABLE -> {
                double changed = exact(extra.apply(Query.RAW));
                double change = added * passes - changed * passingAndPresent;
                yield LootProbabilityMath.clamp(old + step.gate().chance() * change);
            }
            case APPEND, APPEND_INDEPENDENT_ITEMS, APPEND_RAW_TABLE, APPEND_FRESH_RAW_TABLE, APPEND_SPLIT_TABLE ->
                    added == 0 ? old : LootProbabilityMath.clamp(
                            old + step.gate().chance() * added * (passes - passingAndPresent));
            case CONDITIONAL_APPEND, CONDITIONAL_REPLACE, UNKNOWN_APPEND, OPAQUE_APPEND, UNKNOWN, REMOVE_ITEM -> Double.NaN;
        };
    }

    private static boolean overwrites(LootProgram.Modifier step) {
        return step.inputTest() == null && step.operation() == LootModifierRule.Operation.REPLACE
                && step.gate().equals(LootProgram.Gate.ALWAYS);
    }

    private static double exact(Bounds bounds) {
        return bounds.lower() == bounds.upper() ? LootProbabilityMath.clamp(bounds.lower()) : Double.NaN;
    }

    record Query(@Nullable String signature, Set<Item> items, boolean raw, Set<Item> excluded) {
        static final Query NONE = new Query(null, Set.of(), false, Set.of());
        static final Query RAW = new Query(null, Set.of(), true, Set.of());

        static Query signature(String signature) {
            return new Query(signature, Set.of(), false, Set.of());
        }

        Query with(InputTest test) {
            if (test.item() == null) return RAW;
            if (items.contains(test.item()) || raw && !excluded.contains(test.item())) return this;
            var union = new LinkedHashSet<>(items);
            union.add(test.item());
            return new Query(signature, Set.copyOf(union), raw, excluded);
        }

        Query without(Item item) {
            Set<Item> retained = items;
            if (items.contains(item)) {
                var filtered = new LinkedHashSet<>(items);
                filtered.remove(item);
                retained = Set.copyOf(filtered);
            }
            if ((!raw && signature == null) || excluded.contains(item)) {
                return new Query(signature, retained, raw, excluded);
            }
            var rejected = new LinkedHashSet<>(excluded);
            rejected.add(item);
            return new Query(signature, retained, raw, Set.copyOf(rejected));
        }

        boolean synthetic() {
            return !items.isEmpty() || !excluded.isEmpty();
        }

        boolean matches(Item item, @Nullable String key) {
            return items.contains(item) || !excluded.contains(item) && (raw || signature != null && signature.equals(key));
        }
    }

    static final class LimitExceeded extends RuntimeException {}
}
