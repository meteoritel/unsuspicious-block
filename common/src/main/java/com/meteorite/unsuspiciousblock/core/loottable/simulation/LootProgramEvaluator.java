package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.function.Predicate;
import java.util.function.Consumer;

/** 对隔离规则计算最终产物和直接子表的出现概率。 */
final class LootProgramEvaluator {
    private static final int MAX_EXPANSIONS = 256;
    private static final int MAX_STEPS = 65_536;
    private final LootProgram program;
    private int steps;
    private UnknownReason uncertainty;

    LootProgramEvaluator(LootProgram program) {
        this.program = program;
    }

    Bounds item(Predicate<ItemStack> matches, Item target, Predicate<ItemStack> enabled) {
        return evaluate(new Query(matches, target, null, enabled));
    }

    Bounds child(ResourceLocation child, Predicate<ItemStack> enabled) {
        return evaluate(new Query(stack -> true, null, child, enabled));
    }

    void discover(Consumer<ItemStack> accept, Predicate<ItemStack> enabled) {
        item(stack -> {
            accept.accept(stack);
            return false;
        }, null, enabled);
    }

    private Bounds evaluate(Query query) {
        this.steps = MAX_STEPS;
        this.uncertainty = UnknownReason.WORLD_FACT;
        try {
            Bounds result = table(this.program.root(), List.of(), query, true, true);
            for (LootProgram.Modifier modifier : this.program.modifiers()) {
                if (modifier.gate() == 0) continue;
                if (Double.isNaN(modifier.gate())) return unresolved();
                Bounds added = emitted(modifier.items(), List.of(), query, false);
                if (modifier.child() != null) {
                    added = added.union(call(modifier.child(), List.of(), query, true, false));
                }
                if (modifier.replace() && query.child == null) {
                    result = result.mix(added, modifier.gate());
                } else {
                    result = result.union(added.scale(modifier.gate()));
                }
            }
            return result;
        } catch (BudgetExceeded exceeded) {
            this.uncertainty = UnknownReason.BUDGET_EXHAUSTED;
            return Bounds.UNKNOWN;
        } catch (UnresolvedGate unresolved) {
            return unresolved();
        }
    }

    UnknownReason uncertainty() {
        return this.uncertainty;
    }

    private Bounds unresolved() {
        this.uncertainty = UnknownReason.UNSUPPORTED_EXECUTION;
        return Bounds.UNKNOWN;
    }

    private Bounds table(LootProgram.Table table, List<LootProgram.Function> outer,
                         Query query, boolean direct, boolean split) {
        Bounds result = Bounds.ZERO;
        List<LootProgram.Function> functions = join(table.functions(), outer);
        for (LootProgram.Pool pool : table.pools()) {
            charge();
            if (pool.gate() == 0) continue;
            if (Double.isNaN(pool.gate())) return unresolved();
            List<LootProgram.Function> transforms = join(pool.functions(), functions);
            List<List<LootProbabilityMath.Choice>> lowers = new ArrayList<>();
            List<List<LootProbabilityMath.Choice>> uppers = new ArrayList<>();
            for (LootProgram.Entry entry : pool.entries()) {
                List<Expanded> expanded = expand(entry, transforms, query, direct, split);
                lowers.add(expanded.stream().map(branch ->
                        new LootProbabilityMath.Choice(branch.weight, branch.lowerMass, branch.chance)).toList());
                uppers.add(expanded.stream().map(branch ->
                        new LootProbabilityMath.Choice(branch.weight, branch.upperMass, branch.chance)).toList());
            }
            OptionalDouble lower = LootProbabilityMath.weightedHit(lowers);
            OptionalDouble upper = LootProbabilityMath.weightedHit(uppers);
            if (lower.isEmpty() || upper.isEmpty()) throw new BudgetExceeded();
            double low = 0;
            double high = 0;
            for (var rolls : pool.rolls().entrySet()) {
                low += rolls.getValue() * LootProbabilityMath.repeat(lower.getAsDouble(), rolls.getKey());
                high += rolls.getValue() * LootProbabilityMath.repeat(upper.getAsDouble(), rolls.getKey());
            }
            result = result.union(new Bounds(low, high).scale(pool.gate()));
        }
        return result;
    }

    private List<Expanded> expand(LootProgram.Entry entry, List<LootProgram.Function> transforms,
                                  Query query, boolean direct, boolean split) {
        charge();
        double gate = entry.gate();
        if (Double.isNaN(gate)) throw new UnresolvedGate();
        if (gate == 0) return List.of(Expanded.FAILED);
        if (entry.mode() == LootProgram.Expansion.LEAF) {
            long weight = 0;
            double lower = 0;
            double upper = 0;
            for (LootProgram.Ticket ticket : entry.tickets()) {
                charge();
                List<LootProgram.Function> functions = join(ticket.functions(), transforms);
                Bounds hit = ticket.child() == null ? emitted(ticket.items(), functions, query, split)
                        : call(ticket.child(), functions, query, direct, split);
                weight += ticket.weight();
                lower += ticket.weight() * hit.lower;
                upper += ticket.weight() * hit.upper;
            }
            var passed = new Expanded(weight, lower, upper, gate, true);
            return gate == 1 ? List.of(passed) : List.of(Expanded.FAILED.scale(1 - gate), passed);
        }
        List<Expanded> branches = List.of(entry.mode() == LootProgram.Expansion.ALTERNATIVES
                ? Expanded.FAILED : Expanded.PASSED);
        for (LootProgram.Entry child : entry.children()) {
            List<Expanded> next = new ArrayList<>();
            List<Expanded> childBranches = null;
            for (Expanded branch : branches) {
                if (entry.mode() == LootProgram.Expansion.ALTERNATIVES && branch.success
                        || entry.mode() == LootProgram.Expansion.SEQUENCE && !branch.success) {
                    next.add(branch);
                    continue;
                }
                if (childBranches == null) childBranches = expand(child, transforms, query, direct, split);
                for (Expanded outcome : childBranches) {
                    charge();
                    next.add(branch.plus(outcome));
                    if (next.size() > MAX_EXPANSIONS) throw new BudgetExceeded();
                }
            }
            branches = next;
        }
        boolean groupAlwaysSucceeds = entry.mode() == LootProgram.Expansion.GROUP && entry.children().size() != 1;
        List<Expanded> result = new ArrayList<>();
        if (gate < 1) result.add(Expanded.FAILED.scale(1 - gate));
        for (Expanded branch : branches) {
            result.add(new Expanded(branch.weight, branch.lowerMass, branch.upperMass,
                    gate * branch.chance, groupAlwaysSucceeds || branch.success));
        }
        return result;
    }

    private Bounds call(LootProgram.Call call, List<LootProgram.Function> transforms,
                        Query query, boolean direct, boolean split) {
        charge();
        LootProgram.Table table = call.inline() == null ? this.program.tables().get(call.id()) : call.inline();
        if (query.child != null) {
            if (direct && query.child.equals(call.id())) {
                return table(table, List.of(), new Query(stack -> true, null, null, query.enabled),
                        false, call.split());
            }
            if (call.id() != null) return Bounds.ZERO;
        }
        return table(table, transforms, query, direct && call.id() == null, split || call.split());
    }

    private Bounds emitted(List<ItemStack> items, List<LootProgram.Function> functions, Query query, boolean split) {
        if (query.child != null) return Bounds.ZERO;
        Bounds result = Bounds.ZERO;
        for (ItemStack item : items) {
            result = result.union(stack(item, functions, 0, query, split));
        }
        return result;
    }

    private Bounds stack(ItemStack stack, List<LootProgram.Function> functions, int index, Query query, boolean split) {
        charge();
        if (index == functions.size()) {
            return !stack.isEmpty() && (!split || query.enabled.test(stack)) && query.matches.test(stack)
                    ? Bounds.ONE : Bounds.ZERO;
        }
        LootProgram.Function function = functions.get(index);
        if (Double.isNaN(function.gate())) return unresolved();
        Bounds missedGate = function.gate() == 1 && !function.worldDependent()
                ? Bounds.ZERO : stack(stack, functions, index + 1, query, split);
        Bounds hitGate;
        if (function.outcomes().isEmpty()) {
            hitGate = uncertainStack(stack, functions, index, query);
        } else {
            double lower = 0;
            double upper = 0;
            for (LootProgram.Outcome outcome : function.outcomes()) {
                var next = outcome.transform().apply(LootProgram.copyForFunction(stack));
                Bounds transformed = stack(next, functions, index + 1, query, split);
                lower += transformed.lower * outcome.chance();
                upper += transformed.upper * outcome.chance();
            }
            hitGate = new Bounds(lower, upper);
        }
        if (function.worldDependent()) {
            hitGate = new Bounds(Math.min(missedGate.lower, hitGate.lower), Math.max(missedGate.upper, hitGate.upper));
        }
        return missedGate.mix(hitGate, function.gate());
    }

    private Bounds uncertainStack(ItemStack stack, List<LootProgram.Function> functions, int index, Query query) {
        Item replacement = functions.get(index).uncertainReplacement();
        if (replacement == null || query.item == null) return unresolved();
        boolean relevant = stack.is(query.item) || stack.is(Items.BOOK) && replacement == query.item;
        for (LootProgram.Function later : functions.subList(index + 1, functions.size())) {
            if (later.outcomes().isEmpty() && later.uncertainReplacement() == null) return unresolved();
            relevant |= later.worldDependent() && stack.is(Items.MAP) && query.item == Items.FILLED_MAP;
            relevant |= later.uncertainReplacement() == Items.ENCHANTED_BOOK
                    && stack.is(Items.BOOK) && query.item == Items.ENCHANTED_BOOK;
        }
        return relevant ? unresolved() : Bounds.ZERO;
    }

    private void charge() {
        if (--this.steps < 0 || Thread.currentThread().isInterrupted()) throw new BudgetExceeded();
    }

    private static <T> List<T> join(List<T> first, List<T> second) {
        if (first.isEmpty()) return second;
        if (second.isEmpty()) return first;
        List<T> result = new ArrayList<>(first.size() + second.size());
        result.addAll(first);
        result.addAll(second);
        return result;
    }

    record Bounds(double lower, double upper) {
        static final Bounds ZERO = new Bounds(0, 0);
        static final Bounds ONE = new Bounds(1, 1);
        static final Bounds UNKNOWN = new Bounds(0, 1);

        Bounds union(Bounds other) {
            return new Bounds(LootProbabilityMath.union(lower, other.lower), LootProbabilityMath.union(upper, other.upper));
        }

        Bounds scale(double chance) {
            return new Bounds(lower * chance, upper * chance);
        }

        Bounds mix(Bounds alternative, double chance) {
            return new Bounds(lower * (1 - chance) + alternative.lower * chance,
                    upper * (1 - chance) + alternative.upper * chance);
        }
    }

    private record Query(Predicate<ItemStack> matches, Item item, ResourceLocation child, Predicate<ItemStack> enabled) {}

    private record Expanded(long weight, double lowerMass, double upperMass, double chance, boolean success) {
        static final Expanded PASSED = new Expanded(0, 0, 0, 1, true);
        static final Expanded FAILED = new Expanded(0, 0, 0, 1, false);

        Expanded plus(Expanded other) {
            return new Expanded(weight + other.weight, lowerMass + other.lowerMass, upperMass + other.upperMass,
                    chance * other.chance, other.success);
        }

        Expanded scale(double factor) {
            return new Expanded(weight, lowerMass, upperMass, chance * factor, success);
        }
    }

    private static final class BudgetExceeded extends RuntimeException {}
    private static final class UnresolvedGate extends RuntimeException {}
}
