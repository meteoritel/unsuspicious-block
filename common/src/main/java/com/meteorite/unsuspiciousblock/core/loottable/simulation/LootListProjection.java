package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.InputTest;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramEvaluator.Bounds;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** 通过集合并集求出列表观测的联合概率，复用子表和加权池的边际求值。 */
final class LootListProjection {
    private static final int MAX_QUERIES = 4096;
    private static final int MAX_TRANSFERS = 65536;
    private final List<LootProgram.Modifier> modifiers;
    private final List<List<Selection>> selections;
    private final List<Set<Query>> needed;
    private final Set<Query> observations = new LinkedHashSet<>();

    LootListProjection(List<LootProgram.Modifier> modifiers, Set<Query> goals) {
        this.modifiers = modifiers;
        this.selections = modifiers.stream().map(modifier -> modifier.paths().stream()
                .map(path -> Selection.of(path.tests())).toList()).toList();
        this.needed = new ArrayList<>(Collections.nCopies(modifiers.size() + 1, Set.of()));
        Set<Query> suffix = goals;
        long transfers = 0;
        for (int index = modifiers.size() - 1; index >= 0; index--) {
            var step = modifiers.get(index);
            var before = new LinkedHashSet<Query>();
            if (overwrites(step)) {
                for (Query query : suffix) before.add(query.persistent());
            } else {
                before.addAll(suffix);
                for (int arm = 0; arm < step.paths().size(); arm++) {
                    var effect = step.paths().get(arm);
                    var selection = selections.get(index).get(arm);
                    selection.require(null, before);
                    for (Query query : suffix) {
                        selection.require(query, before);
                        if (effect.removedItem() != null) selection.require(query.without(effect.removedItem()), before);
                        if (replaces(effect)) selection.require(query.persistent(), before);
                    }
                    transfers += (long) (suffix.size() + 1) * selection.terms().size();
                    if (transfers > MAX_TRANSFERS || before.size() > MAX_QUERIES) throw new LimitExceeded();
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

    /** 排除不会改变目标或后续列表观测的不透明追加。 */
    static Sampling sampling(LootProgram program) {
        List<LootProgram.Modifier> retained = new ArrayList<>();
        Set<Item> affectedItems = new LinkedHashSet<>();
        Set<String> affectedGroups = new LinkedHashSet<>();
        boolean openItems = false;
        var observedItems = new LinkedHashSet<Item>();
        boolean observesAny = false;
        for (var modifier : program.modifiers().reversed()) {
            if (!skippableAppend(modifier) || observesAny || touches(modifier, observedItems)) {
                retained.add(modifier);
                if (overwrites(modifier)) {
                    observedItems.clear();
                    observesAny = false;
                }
                for (var path : modifier.paths()) {
                    for (var test : path.tests()) {
                        if (test.item() == null) observesAny = true;
                        else observedItems.add(test.item());
                    }
                }
                continue;
            }
            for (var path : modifier.paths()) {
                openItems |= path.operation() == LootModifierRule.Operation.UNKNOWN_APPEND;
                if (path.inlineSource() != null) affectedGroups.add(path.inlineSource());
                affectedItems.addAll(path.possibleItems());
                affectedItems.addAll(path.identityItems());
                path.indexedDraws().forEach(draw -> affectedItems.addAll(draw.choices()));
                for (var draw : path.weightedDraws()) {
                    for (var choice : draw.choices()) {
                        affectedItems.addAll(choice.identityItems());
                        choice.items().forEach(stack -> affectedItems.add(stack.getItem()));
                    }
                }
                for (ItemStack item : path.items()) {
                    if (!item.isEmpty()) affectedItems.add(item.getItem());
                }
            }
        }
        if (retained.size() == program.modifiers().size())
            return new Sampling(program, true, false, Set.of(), Set.of());
        return new Sampling(new LootProgram(program.root(), List.copyOf(retained.reversed())), false, openItems,
                Set.copyOf(affectedItems), Set.copyOf(affectedGroups));
    }

    private static boolean touches(LootProgram.Modifier modifier, Set<Item> observed) {
        if (observed.isEmpty()) return false;
        for (var path : modifier.paths()) {
            if (path.operation().openOutputs()) return true;
            if (!Collections.disjoint(observed, path.possibleItems())
                    || !Collections.disjoint(observed, path.identityItems())) return true;
            for (var stack : path.items()) {
                if (observed.contains(stack.getItem())) return true;
            }
            for (var draw : path.indexedDraws()) {
                if (!Collections.disjoint(observed, draw.choices())) return true;
            }
            for (var draw : path.weightedDraws()) {
                for (var choice : draw.choices()) {
                    if (!Collections.disjoint(observed, choice.identityItems())
                            || choice.items().stream().anyMatch(stack -> observed.contains(stack.getItem()))) return true;
                }
            }
        }
        return false;
    }

    private static boolean skippableAppend(LootProgram.Modifier modifier) {
        boolean unsupported = !modifier.outer().known();
        for (var path : modifier.paths()) {
            if (!path.draws().isEmpty()) return false;
            switch (path.operation()) {
                case APPEND, APPEND_INDEPENDENT_ITEMS, APPEND_CANDIDATES, UNKNOWN_APPEND -> {}
                default -> { return false; }
            }
            unsupported |= !path.gate().known() || path.operation().opaque();
        }
        return unsupported;
    }

    record Sampling(LootProgram program, boolean complete, boolean openItems, Set<Item> affectedItems,
                    Set<String> affectedGroups) {
        boolean item(Probability.Evidence evidence, Item item) {
            return needsSample(evidence) && !openItems && !affectedItems.contains(item);
        }

        boolean group(Probability.Evidence evidence, String source) {
            return needsSample(evidence) && !affectedGroups.contains(source);
        }

        private static boolean needsSample(Probability.Evidence evidence) {
            return evidence instanceof Probability.Unknown
                    || evidence instanceof Probability.Interval interval && interval.reason() == UnknownReason.BUDGET_EXHAUSTED;
        }
    }

    Map<Query, Double> evaluate(Function<Query, Bounds> root,
                                 Function<LootProgram.Effect, Function<Query, Bounds>> additions) {
        Map<Query, Double> before = new HashMap<>();
        for (Query query : needed.getFirst()) before.put(query, exact(root.apply(query)));
        for (int index = 0; index < modifiers.size(); index++) {
            var step = modifiers.get(index);
            var choices = selections.get(index);
            var extras = step.paths().stream().map(additions).toList();
            var next = new HashMap<Query, Double>();
            for (Query query : needed.get(index + 1)) {
                double result;
                if (overwrites(step)) {
                    double persistent = before.get(query.persistent());
                    result = persistent + (1 - persistent) * exact(extras.getFirst().apply(query));
                }
                else {
                    result = before.get(query);
                    for (int arm = 0; arm < choices.size(); arm++) {
                        var effect = step.paths().get(arm);
                        var extra = extras.get(arm);
                        Query surviving = effect.removedItem() == null ? query : query.without(effect.removedItem());
                        if (effect.removedItem() != null && Double.isFinite(before.get(query))
                                && before.get(query).equals(before.get(surviving)) && exact(extra.apply(query)) == 0) continue;
                        var selection = choices.get(arm);
                        double selected = selection.mass(before, null);
                        if (selected == 0) continue;
                        double selectedAndPresent = selection.mass(before, query);
                        double change;
                        if (effect.removedItem() == null) {
                            change = transfer(effect, query, extra, selected, selectedAndPresent,
                                    replaces(effect) ? selection.mass(before, query.persistent()) : 0);
                        } else {
                            double retained = selection.mass(before, surviving);
                            double added = exact(extra.apply(query));
                            change = retained - selectedAndPresent + (selected - retained) * added;
                        }
                        if (change == 0) continue;
                        result += step.disjoint() && effect.gate().known() && step.outer().known()
                                ? step.outer().chance() * effect.gate().chance() * change : Double.NaN;
                    }
                }
                next.put(query, LootProbabilityMath.clamp(result));
            }
            before = next;
        }
        before.values().removeIf(probability -> !Double.isFinite(probability));
        return before;
    }

    private static double transfer(LootProgram.Effect step, Query query, Function<Query, Bounds> extra,
                                   double passes, double passingAndPresent, double passingAndPersistent) {
        if (query.equals(Query.NONE)) return 0;
        if (query.entrance() != null && !query.synthetic() && step.operation().opaque()) return 0;
        if (passes == passingAndPresent && step.operation() == LootModifierRule.Operation.UNKNOWN_APPEND) return 0;
        double added = exact(extra.apply(query));
        return switch (step.operation()) {
            case REPLACE, REPLACE_CANDIDATES -> (passes - passingAndPersistent) * added - (passingAndPresent - passingAndPersistent);
            case REPLACE_NONEMPTY_RAW_TABLE -> {
                double changed = exact(extra.apply(Query.RAW));
                yield (passes - passingAndPersistent) * added - changed * (passingAndPresent - passingAndPersistent);
            }
            case APPEND, APPEND_INDEPENDENT_ITEMS, APPEND_RAW_TABLE, APPEND_FRESH_RAW_TABLE, APPEND_SPLIT_TABLE, APPEND_CANDIDATES, UNKNOWN_APPEND ->
                    added == 0 ? 0 : added * (passes - passingAndPresent);
            case UNKNOWN, UNKNOWN_REPLACE, REMOVE_ITEM -> Double.NaN;
        };
    }

    private static boolean replaces(LootProgram.Effect effect) {
        return effect.operation() == LootModifierRule.Operation.REPLACE
                || effect.operation() == LootModifierRule.Operation.REPLACE_CANDIDATES
                || effect.operation() == LootModifierRule.Operation.REPLACE_NONEMPTY_RAW_TABLE;
    }

    private static boolean overwrites(LootProgram.Modifier step) {
        if (step.paths().size() != 1 || step.readsList() || !step.outer().equals(LootProgram.Gate.ALWAYS)) return false;
        var path = step.paths().getFirst();
        return path.operation() == LootModifierRule.Operation.REPLACE && path.gate().equals(LootProgram.Gate.ALWAYS);
    }

    /** 用容斥把列表路径上的合取归约为同一加权池已支持的并集观测。 */
    private record Selection(Map<Query, Integer> terms) {
        static Selection of(List<InputTest> tests) {
            var absence = Query.NONE;
            for (var test : tests) if (!test.present()) absence = absence.with(test);
            Map<Query, Integer> terms = new LinkedHashMap<>();
            terms.put(absence, 1);
            for (var test : tests) {
                if (!test.present()) continue;
                Map<Query, Integer> next = new LinkedHashMap<>(terms);
                terms.forEach((query, sign) -> next.merge(query.with(test), -sign, Integer::sum));
                next.values().removeIf(sign -> sign == 0);
                if (next.size() > MAX_QUERIES) throw new LimitExceeded();
                terms = next;
            }
            return new Selection(terms);
        }

        void require(@Nullable Query query, Set<Query> needed) {
            for (Query forbidden : terms.keySet()) {
                if (!forbidden.equals(Query.NONE)) needed.add(forbidden);
                if (query != null) needed.add(query.withTests(forbidden));
            }
        }

        double mass(Map<Query, Double> probabilities, @Nullable Query observed) {
            double mass = 0;
            for (var term : terms.entrySet()) {
                Query forbidden = term.getKey();
                double probability = observed == null ? 1 : probabilities.get(observed);
                if (!forbidden.equals(Query.NONE)) {
                    double forbiddenProbability = probabilities.get(forbidden);
                    probability = observed == null ? 1 - forbiddenProbability
                            : probabilities.get(observed.withTests(forbidden)) - forbiddenProbability;
                }
                mass += term.getValue() * probability;
            }
            return LootProbabilityMath.clamp(mass);
        }
    }

    private static double exact(Bounds bounds) {
        return bounds.lower() == bounds.upper() ? LootProbabilityMath.clamp(bounds.lower()) : Double.NaN;
    }

    record Origin(@Nullable LootCallSite site, @Nullable String inlineSource) {}

    record Entrance(ResourceLocation target, @Nullable LootCallSite site) {}

    record Query(@Nullable String signature, @Nullable Origin origin, @Nullable Entrance entrance,
                 Set<Item> items, boolean raw, Set<Item> excluded, @Nullable String group) {
        static final Query NONE = new Query(null, null, null, Set.of(), false, Set.of(), null);
        static final Query RAW = new Query(null, null, null, Set.of(), true, Set.of(), null);

        static Query signature(String signature) {
            return signature(signature, null);
        }

        static Query signature(String signature, @Nullable Origin origin) {
            return new Query(signature, origin, null, Set.of(), false, Set.of(), null);
        }

        static Query entrance(ResourceLocation target, @Nullable LootCallSite site) {
            return new Query(null, null, new Entrance(target, site), Set.of(), false, Set.of(), null);
        }

        static Query group(String source) {
            return new Query(null, null, null, Set.of(), false, Set.of(), source);
        }

        Query with(InputTest test) {
            if (test.item() == null) return RAW;
            if (items.contains(test.item()) || raw && !excluded.contains(test.item())) return this;
            var union = new LinkedHashSet<>(items);
            union.add(test.item());
            return new Query(signature, origin, entrance, Set.copyOf(union), raw, excluded, group);
        }

        Query withTests(Query testUnion) {
            if (testUnion.raw()) return entrance == null ? RAW
                    : new Query(null, null, entrance, Set.of(), true, Set.of(), null);
            if (testUnion.items().isEmpty() || raw && Collections.disjoint(testUnion.items(), excluded)) return this;
            var union = new LinkedHashSet<>(items);
            union.addAll(testUnion.items());
            return items.equals(union) ? this : new Query(signature, origin, entrance, Set.copyOf(union), raw, excluded, group);
        }

        Query without(Item item) {
            Set<Item> retained = items;
            if (items.contains(item)) {
                var filtered = new LinkedHashSet<>(items);
                filtered.remove(item);
                retained = Set.copyOf(filtered);
            }
            if ((!raw && signature == null && group == null) || excluded.contains(item)) {
                return new Query(signature, origin, entrance, retained, raw, excluded, group);
            }
            var rejected = new LinkedHashSet<>(excluded);
            rejected.add(item);
            return new Query(signature, origin, entrance, retained, raw, Set.copyOf(rejected), group);
        }

        Query persistent() {
            return entrance == null ? NONE : entrance(entrance.target(), entrance.site());
        }

        boolean synthetic() {
            return !items.isEmpty() || !excluded.isEmpty() || entrance != null && raw;
        }

        boolean matches(Item item, @Nullable String key, @Nullable LootCallSite site, @Nullable String sourceGroup) {
            return items.contains(item) || !excluded.contains(item) && (raw || signature != null && signature.equals(key)
                    && (origin == null || Objects.equals(origin.site(), site)
                    && Objects.equals(origin.inlineSource(), sourceGroup))
                    || group != null && group.equals(sourceGroup));
        }
    }

    static final class LimitExceeded extends RuntimeException {}
}
