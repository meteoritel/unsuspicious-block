package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/** 精确递推超预算时，在同一份规则上执行有界抽样。 */
final class LootProgramSampler {
    private static final int MAX_OPERATIONS = 2_000_000;

    private final LootProgram program;
    private final Predicate<ItemStack> enabled;
    private final CatalogTopology.View catalogView;
    private final Random random;
    private final Set<ResourceLocation> children = new HashSet<>();
    private final Set<List<LootCallSite>> calls = new HashSet<>();
    private int operations = MAX_OPERATIONS;
    private @Nullable String unavailableReason;

    LootProgramSampler(LootProgram program, Predicate<ItemStack> enabled, CatalogTopology.View catalogView, long seed) {
        this.program = program;
        this.enabled = enabled;
        this.catalogView = catalogView;
        this.random = new Random(seed);
    }

    int batchSize(int requested) {
        try {
            int size = new LootSampleBudget(MAX_OPERATIONS).batchSize(this.program, requested);
            if (size == 0) this.unavailableReason = "operation_budget_exhausted";
            return size;
        } catch (Unavailable unavailable) {
            this.unavailableReason = unavailable.getMessage();
            return 0;
        }
    }

    @Nullable String unavailableReason() {
        return this.unavailableReason;
    }

    Roll roll() {
        this.children.clear();
        this.calls.clear();
        var items = execute(this.program, Route.ROOT, List.of());
        return new Roll(List.copyOf(items), Set.copyOf(this.children), Set.copyOf(this.calls));
    }

    private List<Drop> execute(LootProgram program, Route<LootCallSite> route, List<LootCallSite> invocation) {
        List<Drop> items = new ArrayList<>();
        table(program.root(), drop -> append(items, drop, program.splitRoot()), route, invocation);
        for (var modifier : program.modifiers()) {
            charge();
            if (fails(modifier.outer())) continue;
            if (modifier.sequential()) {
                for (var path : modifier.paths()) {
                    charge();
                    if (selected(path, items) && !fails(path.gate())) apply(path, items, route, invocation);
                }
                continue;
            }
            if (!modifier.disjoint()) throw new Unavailable("overlapping_modifier_paths");
            double draw = modifier.provenance() != null && modifier.unchangedMass() > 0
                    ? random.nextDouble() - modifier.unchangedMass() : -1;
            if (modifier.provenance() != null && modifier.unchangedMass() > 0 && draw < 0) continue;
            for (var path : modifier.paths()) {
                charge();
                if (!selected(path, items)) continue;
                requireKnown(path.gate());
                if (path.gate().chance() == 0) continue;
                if (path.gate().chance() == 1) {
                    apply(path, items, route, invocation);
                    break;
                }
                if (draw < 0) draw = random.nextDouble();
                if (draw < path.gate().chance()) {
                    apply(path, items, route, invocation);
                    break;
                }
                draw -= path.gate().chance();
            }
        }
        return items;
    }

    private boolean selected(LootProgram.Effect path, List<Drop> items) {
        for (var test : path.tests()) {
            charge(items.size());
            if (items.stream().anyMatch(drop -> test.item() == null || test.item() == drop.item()) != test.present()) {
                return false;
            }
        }
        return true;
    }

    private void apply(LootProgram.Effect path, List<Drop> items, Route<LootCallSite> incoming, List<LootCallSite> invocation) {
        if (path.opaqueMutation() != null || path.operation().opaque() || !path.possibleItems().isEmpty())
            throw new Unavailable("opaque_modifier_effect");
        if (path.removedItem() != null) {
            charge(items.size());
            items.removeIf(drop -> drop.item() == path.removedItem());
        }
        Route<LootCallSite> route = incoming.open() && incoming.inlineSource() == null
                ? Route.begin(path.inlineSource()) : incoming;
        if (path.operation() == Operation.REPLACE_NONEMPTY_RAW_TABLE) {
            List<Drop> added = new ArrayList<>();
            var child = path.draws().getFirst();
            call(child, drop -> append(added, drop, child.split() && !child.full()), route, invocation);
            if (!added.isEmpty()) {
                items.clear();
                items.addAll(added);
            }
            return;
        }
        if (path.operation() == Operation.REPLACE) items.clear();
        for (ItemStack item : path.items()) {
            if (path.itemChance() == 1 || random.nextDouble() < path.itemChance()) {
                append(items, new Drop(item.copy(), route), false);
            }
        }
        if (!path.indexedDraws().isEmpty()) {
            var indices = new HashMap<Integer, Integer>();
            for (var draw : path.indexedDraws()) {
                charge();
                int index = indices.computeIfAbsent(draw.randomIndex(), ignored -> random.nextInt(draw.choices().size()));
                items.add(new Drop(draw.choices().get(index).copy(), route));
            }
        }
        for (var selection : path.weightedDraws()) {
            if (!selection.fixed()) throw new Unavailable("unbound_weighted_draw");
            double rank = selection.rankCount() > 0 ? random.nextLong(selection.rankCount())
                    : random.nextDouble() * selection.weight();
            var winner = selection.choices().getLast();
            for (var choice : selection.choices()) {
                charge();
                if (rank < choice.weight()) {
                    winner = choice;
                    break;
                }
                rank -= choice.weight();
            }
            for (ItemStack stack : winner.items()) append(items, new Drop(stack.copy(), route), false);
        }
        for (var child : path.draws()) {
            call(child, drop -> append(items, drop, child.split() && !child.full()), route, invocation);
        }
    }

    private void table(LootProgram.Table table, Consumer<Drop> output, Route<LootCallSite> route, List<LootCallSite> path) {
        charge();
        for (var pool : table.pools()) {
            if (fails(pool.gate())) continue;
            if (pool.opaque()) throw new Unavailable("opaque_pool");
            int rolls = choose(new ArrayList<>(pool.rolls().keySet()), value -> pool.rolls().get(value));
            Consumer<Drop> consumer = drop -> output.accept(new Drop(
                    apply(apply(drop.stack(), pool.functions()), table.functions()), drop.route()));
            for (int roll = 0; roll < rolls; roll++) {
                charge();
                List<LootProgram.Ticket> candidates = new ArrayList<>();
                pool.entries().forEach(entry -> expand(entry, candidates));
                if (candidates.isEmpty()) continue;
                var selected = choose(candidates, LootProgram.Ticket::weight);
                if (selected.opaqueOutput() != null) throw new Unavailable("opaque_entry_output");
                for (ItemStack stack : selected.items()) {
                    consumer.accept(new Drop(apply(LootProgram.copyForFunction(stack), selected.functions()), route));
                }
                if (selected.child() != null) {
                    call(selected.child(), drop -> consumer.accept(new Drop(
                            apply(drop.stack(), selected.functions()), drop.route())), route, path);
                }
            }
        }
    }

    private void call(LootProgram.Call call, Consumer<Drop> output, Route<LootCallSite> incoming,
                      List<LootCallSite> parent) {
        var site = call.site();
        var route = this.catalogView.follow(incoming, site);
        var path = parent;
        if (site != null) {
            var invoked = new ArrayList<>(parent);
            invoked.add(site);
            path = List.copyOf(invoked);
        }
        var invocation = path;
        Consumer<Drop> observed = drop -> {
            ItemStack stack = drop.stack();
            if (site != null && !stack.isEmpty() && (!call.split() || call.full() || this.enabled.test(stack))) {
                this.calls.add(invocation);
                if (incoming.open() && route.child() != null) this.children.add(route.child().target());
            }
            output.accept(drop);
        };
        if (call.full()) {
            execute(new LootProgram(call.table(), call.modifiers(), true), route, invocation).forEach(observed);
        } else {
            table(call.table(), observed, route, invocation);
        }
    }

    private boolean expand(LootProgram.Entry entry, List<LootProgram.Ticket> output) {
        charge();
        if (fails(entry.gate())) return false;
        return switch (entry.mode()) {
            case OPAQUE -> throw new Unavailable("opaque_entry");
            case LEAF -> {
                output.addAll(entry.tickets());
                yield true;
            }
            case ALTERNATIVES -> entry.children().stream().anyMatch(child -> expand(child, output));
            case SEQUENCE -> entry.children().stream().allMatch(child -> expand(child, output));
            case GROUP -> {
                entry.children().forEach(child -> expand(child, output));
                yield true;
            }
        };
    }

    private ItemStack apply(ItemStack stack, List<LootProgram.Function> functions) {
        for (var function : functions) {
            charge();
            if (fails(function.gate())) continue;
            var group = function.group();
            if (group != null) {
                if (group.predicate() == null || group.predicate().test(stack)) stack = apply(stack, group.steps());
                continue;
            }
            if (function.uncertainty() != null) throw new Unavailable("opaque_function");
            List<LootProgram.Outcome> outcomes;
            try {
                outcomes = function.outcomes(stack);
            } catch (LootProgramCompiler.UnsupportedRule unsupported) {
                throw new Unavailable("unsupported_function", unsupported);
            }
            if (outcomes.isEmpty()) throw new Unavailable("opaque_function");
            charge(outcomes.size());
            stack = choose(outcomes, LootProgram.Outcome::chance).transform().apply(stack);
        }
        return stack;
    }

    private <T> T choose(List<T> choices, ToDoubleFunction<T> weight) {
        if (choices.size() == 1) return choices.getFirst();
        double total = 0;
        for (T choice : choices) total += weight.applyAsDouble(choice);
        double remaining = this.random.nextDouble() * total;
        for (T choice : choices) {
            remaining -= weight.applyAsDouble(choice);
            if (remaining < 0) return choice;
        }
        return choices.getLast();
    }

    private boolean fails(Gate gate) {
        requireKnown(gate);
        return gate.chance() != 1 && (gate.chance() == 0 || this.random.nextDouble() >= gate.chance());
    }

    static void requireKnown(Gate gate) {
        if (!gate.known()) throw new Unavailable("unbound_gate");
    }

    private void append(List<Drop> items, Drop drop, boolean split) {
        ItemStack stack = drop.stack();
        if (split && !this.enabled.test(stack)) return;
        if (!split || stack.getCount() <= stack.getMaxStackSize()) {
            items.add(drop);
            return;
        }
        int remaining = stack.getCount();
        while (remaining > 0) {
            charge();
            int size = Math.min(remaining, stack.getMaxStackSize());
            items.add(new Drop(stack.copyWithCount(size), drop.route()));
            remaining -= size;
        }
    }

    private void charge() {
        charge(1);
    }

    private void charge(int amount) {
        this.operations -= amount;
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (this.operations < 0) throw new Unavailable("operation_budget_exhausted");
    }

    record Drop(ItemStack stack, Route<LootCallSite> route) {
        Item item() { return stack.getItem(); }
        @Nullable String source() { return route.inlineSource(); }
        @Nullable ResourceLocation child() { return route.child() == null ? null : route.child().target(); }
    }

    record Roll(List<Drop> items, Set<ResourceLocation> children, Set<List<LootCallSite>> calls) {}

    static final class Unavailable extends RuntimeException {
        Unavailable(String reason) {
            super(reason);
        }

        Unavailable(String reason, Throwable cause) {
            super(reason, cause);
        }
    }
}
