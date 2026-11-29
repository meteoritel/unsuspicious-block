package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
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
    private int operations = MAX_OPERATIONS;

    LootProgramSampler(LootProgram program, Predicate<ItemStack> enabled) {
        this.program = program;
        this.enabled = enabled;
    }

    boolean supportsProgram() {
        return supports(this.program.root()) && this.program.tables().values().stream().allMatch(this::supports)
                && this.program.modifiers().stream().allMatch(modifier ->
                !Double.isNaN(modifier.gate()) && supports(modifier.child()));
    }

    private boolean supports(LootProgram.Call call) {
        return call == null || call.inline() == null || supports(call.inline());
    }

    private boolean supports(LootProgram.Table table) {
        return supports(table.functions()) && table.pools().stream().allMatch(pool -> !Double.isNaN(pool.gate())
                && supports(pool.functions()) && pool.entries().stream().allMatch(this::supports));
    }

    private boolean supports(LootProgram.Entry entry) {
        return !Double.isNaN(entry.gate()) && entry.children().stream().allMatch(this::supports)
                && entry.tickets().stream().allMatch(ticket -> supports(ticket.functions()) && supports(ticket.child()));
    }

    private boolean supports(List<LootProgram.Function> functions) {
        return functions.stream().allMatch(function -> !Double.isNaN(function.gate())
                && !function.worldDependent() && !function.outcomes().isEmpty());
    }

    Roll roll() {
        this.children.clear();
        List<ItemStack> items = new ArrayList<>();
        table(this.program.root(), stack -> append(items, stack, true), true);
        for (var modifier : this.program.modifiers()) {
            charge();
            if (!passes(modifier.gate())) continue;
            if (modifier.replace()) items.clear();
            modifier.items().forEach(item -> append(items, item.copy(), false));
            var child = modifier.child();
            if (child != null) call(child, stack -> append(items, stack, child.split()), true);
        }
        return new Roll(items, Set.copyOf(this.children));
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
        var table = call.inline() == null ? this.program.tables().get(call.id()) : call.inline();
        table(table, stack -> {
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

    private boolean passes(double gate) {
        if (Double.isNaN(gate)) throw new Unavailable();
        return gate == 1 || gate > 0 && this.random.nextDouble() < gate;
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
        if (--this.operations < 0 || Thread.currentThread().isInterrupted()) throw new Unavailable();
    }

    record Roll(List<ItemStack> items, Set<ResourceLocation> children) {}

    static final class Unavailable extends RuntimeException {}
}
