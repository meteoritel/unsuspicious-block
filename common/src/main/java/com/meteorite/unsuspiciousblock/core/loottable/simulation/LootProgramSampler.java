package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import java.util.concurrent.CancellationException;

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
    private int operations = MAX_OPERATIONS;

    LootProgramSampler(LootProgram program, Predicate<ItemStack> enabled, CatalogTopology.View catalogView, long seed) {
        this.program = program;
        this.enabled = enabled;
        this.catalogView = catalogView;
        this.random = new Random(seed);
    }

    int batchSize(int requested) {
        try {
            return new LootSampleBudget(MAX_OPERATIONS).batchSize(this.program, requested);
        } catch (Unavailable unavailable) {
            return 0;
        }
    }

    Roll roll() {
        this.children.clear();
        List<Drop> items = new ArrayList<>();
        table(this.program.root(), drop -> append(items, drop, true), Route.ROOT);
        for (var modifier : this.program.modifiers()) {
            charge();
            if (fails(modifier.outer())) continue;
            double draw = -1;
            for (var path : modifier.paths()) {
                charge();
                boolean selected = true;
                for (var test : path.tests()) {
                    charge(items.size());
                    if (items.stream().anyMatch(drop -> test.item() == null || test.item() == drop.item()) != test.present()) {
                        selected = false;
                        break;
                    }
                }
                if (!selected) continue;
                if (path.gate().chance() == 1) {
                    apply(path, items);
                    break;
                }
                if (draw < 0) draw = random.nextDouble();
                if (draw < path.gate().chance()) {
                    apply(path, items);
                    break;
                }
                draw -= path.gate().chance();
            }
        }
        return new Roll(items, Set.copyOf(this.children));
    }

    private void apply(LootProgram.Effect path, List<Drop> items) {
        if (path.removedItem() != null) {
            charge(items.size());
            items.removeIf(drop -> drop.item() == path.removedItem());
        }
        Route<LootCallSite> route = Route.begin(path.inlineSource());
        if (path.operation() == Operation.REPLACE_NONEMPTY_RAW_TABLE) {
            List<Drop> added = new ArrayList<>();
            call(path.draws().getFirst(), added::add, route);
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
        for (Item item : path.identityItems()) {
            charge();
            items.add(new Drop(ItemStack.EMPTY, item, route));
        }
        if (!path.indexedDraws().isEmpty()) {
            var indices = new HashMap<Integer, Integer>();
            for (var draw : path.indexedDraws()) {
                charge();
                int index = indices.computeIfAbsent(draw.randomIndex(), ignored -> random.nextInt(draw.choices().size()));
                items.add(new Drop(ItemStack.EMPTY, draw.choices().get(index), route));
            }
        }
        for (var selection : path.weightedDraws()) {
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
            for (Item item : winner.identityItems()) {
                charge();
                items.add(new Drop(ItemStack.EMPTY, item, route));
            }
        }
        for (var child : path.draws()) call(child, drop -> append(items, drop, child.split()), route);
    }

    private void table(LootProgram.Table table, Consumer<Drop> output, Route<LootCallSite> route) {
        charge();
        for (var pool : table.pools()) {
            if (fails(pool.gate())) continue;
            int rolls = choose(new ArrayList<>(pool.rolls().keySet()), value -> pool.rolls().get(value));
            Consumer<Drop> consumer = drop -> output.accept(new Drop(
                    apply(apply(drop.stack(), pool.functions()), table.functions()), drop.route()));
            for (int roll = 0; roll < rolls; roll++) {
                charge();
                List<LootProgram.Ticket> candidates = new ArrayList<>();
                pool.entries().forEach(entry -> expand(entry, candidates));
                if (candidates.isEmpty()) continue;
                var selected = choose(candidates, LootProgram.Ticket::weight);
                for (ItemStack stack : selected.items()) {
                    consumer.accept(new Drop(apply(LootProgram.copyForFunction(stack), selected.functions()), route));
                }
                if (selected.child() != null) {
                    call(selected.child(), drop -> consumer.accept(new Drop(
                            apply(drop.stack(), selected.functions()), drop.route())), route);
                }
            }
        }
    }

    private void call(LootProgram.Call call, Consumer<Drop> output, Route<LootCallSite> incoming) {
        var route = this.catalogView.follow(incoming, call.site());
        boolean observed = incoming.open() && route.child() != null;
        table(call.table(), drop -> {
            ItemStack stack = drop.stack();
            if (observed && !stack.isEmpty() && (!call.split() || this.enabled.test(stack))) {
                this.children.add(route.child().target());
            }
            output.accept(drop);
        }, route);
    }

    private boolean expand(LootProgram.Entry entry, List<LootProgram.Ticket> output) {
        charge();
        if (fails(entry.gate())) return false;
        return switch (entry.mode()) {
            case OPAQUE -> throw new Unavailable();
            case LEAF -> {
                output.addAll(entry.tickets());
                yield true;
            }
            case ALTERNATIVES -> entry.children().stream().anyMatch(child -> expand(child, output));
            case SEQUENCE -> entry.children().stream().allMatch(child -> expand(child, output));
            case GROUP -> {
                if (entry.children().size() == 1) yield expand(entry.children().getFirst(), output);
                entry.children().forEach(child -> expand(child, output));
                yield true;
            }
        };
    }

    private ItemStack apply(ItemStack stack, List<LootProgram.Function> functions) {
        for (var function : functions) {
            charge();
            if (fails(function.gate())) continue;
            if (function.uncertainty() != null) throw new Unavailable();
            var outcomes = function.outcomes(stack);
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
        if (!gate.known()) throw new Unavailable();
        return gate.chance() != 1 && (gate.chance() == 0 || this.random.nextDouble() >= gate.chance());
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
        if (this.operations < 0) throw new Unavailable();
    }

    record Drop(ItemStack stack, @Nullable Item identity, Route<LootCallSite> route) {
        Drop(ItemStack stack, Route<LootCallSite> route) { this(stack, null, route); }
        Item item() { return identity == null ? stack.getItem() : identity; }
        @Nullable String source() { return route.inlineSource(); }
        @Nullable ResourceLocation child() { return route.child() == null ? null : route.child().target(); }
    }

    record Roll(List<Drop> items, Set<ResourceLocation> children) {}

    static final class Unavailable extends RuntimeException {}
}
