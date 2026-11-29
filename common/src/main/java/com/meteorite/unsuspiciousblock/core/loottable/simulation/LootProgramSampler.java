package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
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
    private final Random random = new Random();
    private final Set<ResourceLocation> children = new HashSet<>();
    private final Map<LootProgram.Table, Boolean> supported = new IdentityHashMap<>();
    private int operations = MAX_OPERATIONS;

    LootProgramSampler(LootProgram program, Predicate<ItemStack> enabled) {
        this.program = program;
        this.enabled = enabled;
    }

    boolean supportsProgram() {
        return supports(this.program.root()) && this.program.modifiers().stream().allMatch(modifier ->
                modifier.paths().stream().allMatch(path -> path.gate().known() && supports(path.child())));
    }

    private boolean supports(LootProgram.Call call) {
        return call == null || supports(call.table());
    }

    private boolean supports(LootProgram.Table table) {
        Boolean cached = supported.get(table);
        if (cached != null) return cached;
        boolean result = supports(table.functions()) && table.pools().stream().allMatch(pool -> pool.gate().known()
                && !pool.opaque() && supports(pool.functions()) && pool.entries().stream().allMatch(this::supports));
        supported.put(table, result);
        return result;
    }

    private boolean supports(LootProgram.Entry entry) {
        return entry.gate().known() && entry.mode() != LootProgram.Expansion.OPAQUE && entry.children().stream().allMatch(this::supports)
                && entry.tickets().stream().allMatch(ticket -> supports(ticket.functions()) && supports(ticket.child()));
    }

    private boolean supports(List<LootProgram.Function> functions) {
        return functions.stream().allMatch(function -> function.gate().known()
                && !function.worldDependent() && !function.outcomes().isEmpty());
    }

    Roll roll() {
        this.children.clear();
        List<ItemStack> items = new ArrayList<>();
        table(this.program.root(), stack -> append(items, stack, true), true);
        for (var modifier : this.program.modifiers()) {
            for (var path : modifier.paths()) {
                charge();
                boolean selected = true;
                for (var test : path.tests()) {
                    charge(items.size());
                    if (!test.passes(items)) {
                        selected = false;
                        break;
                    }
                }
                if (!selected) continue;
                if (passes(path.gate())) apply(path, items);
                break;
            }
        }
        return new Roll(items, Set.copyOf(this.children));
    }

    private void apply(LootProgram.Effect path, List<ItemStack> items) {
        if (path.removedItem() != null) {
            charge(items.size());
            items.removeIf(stack -> stack.is(path.removedItem()));
            return;
        }
        var child = path.child();
        if (path.operation() == Operation.REPLACE_NONEMPTY_RAW_TABLE) {
            List<ItemStack> added = new ArrayList<>();
            call(child, added::add, true);
            if (!added.isEmpty()) {
                items.clear();
                items.addAll(added);
            }
            return;
        }
        if (path.operation() == Operation.REPLACE) items.clear();
        for (ItemStack item : path.items()) {
            if (path.itemChance() == 1 || random.nextDouble() < path.itemChance()) append(items, item.copy(), false);
        }
        if (child != null) call(child, stack -> append(items, stack, child.split()), true);
    }

    private void table(LootProgram.Table table, Consumer<ItemStack> output, boolean direct) {
        charge();
        for (var pool : table.pools()) {
            if (!passes(pool.gate())) continue;
            int rolls = choose(new ArrayList<>(pool.rolls().keySet()), value -> pool.rolls().get(value));
            Consumer<ItemStack> consumer = stack -> output.accept(apply(apply(stack, pool.functions()), table.functions()));
            for (int roll = 0; roll < rolls; roll++) {
                charge();
                List<LootProgram.Ticket> candidates = new ArrayList<>();
                pool.entries().forEach(entry -> expand(entry, candidates));
                if (candidates.isEmpty()) continue;
                var selected = choose(candidates, LootProgram.Ticket::weight);
                for (ItemStack stack : selected.items()) {
                    consumer.accept(apply(LootProgram.copyForFunction(stack), selected.functions()));
                }
                if (selected.child() != null) {
                    call(selected.child(), stack -> consumer.accept(apply(stack, selected.functions())), direct);
                }
            }
        }
    }

    private void call(LootProgram.Call call, Consumer<ItemStack> output, boolean direct) {
        table(call.table(), stack -> {
            if (direct && call.id() != null && !stack.isEmpty() && (!call.split() || this.enabled.test(stack))) {
                this.children.add(call.id());
            }
            output.accept(stack);
        }, direct && call.id() == null);
    }

    private boolean expand(LootProgram.Entry entry, List<LootProgram.Ticket> output) {
        charge();
        if (!passes(entry.gate())) return false;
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
            if (!passes(function.gate())) continue;
            if (function.worldDependent() || function.outcomes().isEmpty()) throw new Unavailable();
            stack = choose(function.outcomes(), LootProgram.Outcome::chance).transform().apply(stack);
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

    private boolean passes(Gate gate) {
        if (!gate.known()) throw new Unavailable();
        return gate.chance() == 1 || gate.chance() > 0 && this.random.nextDouble() < gate.chance();
    }

    private void append(List<ItemStack> items, ItemStack stack, boolean split) {
        if (split && !this.enabled.test(stack)) return;
        if (!split || stack.getCount() <= stack.getMaxStackSize()) {
            items.add(stack);
            return;
        }
        int remaining = stack.getCount();
        while (remaining > 0) {
            charge();
            int size = Math.min(remaining, stack.getMaxStackSize());
            items.add(stack.copyWithCount(size));
            remaining -= size;
        }
    }

    private void charge() {
        charge(1);
    }

    private void charge(int amount) {
        this.operations -= amount;
        if (this.operations < 0 || Thread.currentThread().isInterrupted()) throw new Unavailable();
    }

    record Roll(List<ItemStack> items, Set<ResourceLocation> children) {}

    static final class Unavailable extends RuntimeException {}
}
