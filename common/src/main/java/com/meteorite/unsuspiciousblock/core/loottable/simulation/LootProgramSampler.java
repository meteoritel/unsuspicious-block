package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import java.util.Objects;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
    private final RandomSource random;
    private final Set<ResourceLocation> children = new HashSet<>();
    private final Set<List<LootCallSite>> calls = new HashSet<>();
    private final @Nullable ReplayBudget budget;
    private final boolean probe;
    private @Nullable String unavailableReason;

    LootProgramSampler(LootProgram program, Predicate<ItemStack> enabled, CatalogTopology.View catalogView, long seed,
                       @Nullable ReplayBudget budget) {
        this(program, enabled, catalogView, seed, budget, false);
    }

    /** 黑箱试抽专用入口，允许执行具备可运行分布的近似等级附魔函数。 */
    static LootProgramSampler forProbe(LootProgram program, Predicate<ItemStack> enabled,
                                       CatalogTopology.View catalogView, long seed) {
        return new LootProgramSampler(program, enabled, catalogView, seed, null, true);
    }

    private LootProgramSampler(LootProgram program, Predicate<ItemStack> enabled, CatalogTopology.View catalogView,
                               long seed, @Nullable ReplayBudget budget, boolean probe) {
        this.program = program;
        this.enabled = enabled;
        this.catalogView = catalogView;
        this.random = RandomSource.create(seed);
        this.budget = budget;
        this.probe = probe;
    }

    int batchSize(int requested) {
        try {
            int size = new LootSampleBudget(Objects.requireNonNull(budget).remaining).batchSize(this.program, requested);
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
            applyModifier(modifier, items, route, invocation);
        }
        return items;
    }

    List<Drop> startProbeDraw(long seed) {
        random.setSeed(seed);
        calls.clear();
        children.clear();
        var items = new ArrayList<Drop>();
        table(program.root(), drop -> append(items, drop, program.splitRoot()), Route.ROOT, List.of());
        return items;
    }

    Set<ResourceLocation> enteredChildren() {
        return children;
    }

    RandomSource drawRandom() {
        return random;
    }

    void applyProbeModifier(LootProgram.Modifier modifier, List<Drop> items, @Nullable List<Drop> reference,
                            LootProgramSampler baseline) {
        if (reference == null) {
            applyModifier(modifier, items, Route.ROOT, List.of());
            return;
        }
        // 对照链只执行已建模规则。顺序分支各自取种，避免一次输入条件分歧错开后续随机选择。
        if (modifier.sequential()) {
            if (fails(modifier.outer())) return;
            for (var path : modifier.paths()) {
                long seed = random.nextLong();
                if (selected(path, items)) {
                    random.setSeed(seed);
                    applyModifier(modifier.id(), path, items, Route.ROOT, List.of());
                }
                if (baseline.selected(path, reference)) {
                    baseline.random.setSeed(seed);
                    baseline.applyModifier(modifier.id(), path, reference, Route.ROOT, List.of());
                }
            }
            return;
        }
        long seed = random.nextLong();
        random.setSeed(seed);
        baseline.random.setSeed(seed);
        applyModifier(modifier, items, Route.ROOT, List.of());
        baseline.applyModifier(modifier, reference, Route.ROOT, List.of());
    }

    private void applyModifier(LootProgram.Modifier modifier, List<Drop> items,
                               Route<LootCallSite> route, List<LootCallSite> invocation) {
        charge();
        if (modifier.provenance().tier() == RuleProvenance.Tier.OPAQUE_FALLBACK) {
            throw new Unavailable("unbound_nested_modifier:" + modifier.id());
        }
        if (!modifier.outer().known()) {
            throw new Unavailable("unbound_gate:" + modifier.id());
        }
        if (fails(modifier.outer())) return;
        if (modifier.sequential()) {
            for (var path : modifier.paths()) {
                charge();
                if (selected(path, items)) {
                    applyModifier(modifier.id(), path, items, route, invocation);
                }
            }
            return;
        }
        if (!modifier.disjoint()) throw new Unavailable("overlapping_modifier_paths:" + modifier.id());
        double draw = modifier.noOpMass() > 0 ? random.nextDouble() - modifier.noOpMass() : -1;
        if (modifier.noOpMass() > 0 && draw < 0) return;
        for (var path : modifier.paths()) {
            charge();
            if (!selected(path, items)) continue;
            if (!path.gate().known()) throw new Unavailable("unbound_gate:" + modifier.id());
            if (path.gate().chance() == 0) continue;
            if (path.gate().chance() == 1) {
                apply(path, items, route, invocation);
                return;
            }
            if (draw < 0) draw = random.nextDouble();
            if (draw < path.gate().chance()) {
                apply(path, items, route, invocation);
                return;
            }
            draw -= path.gate().chance();
        }
    }

    private void applyModifier(ResourceLocation modifier, LootProgram.Effect path, List<Drop> items,
                               Route<LootCallSite> route, List<LootCallSite> invocation) {
        try {
            if (!fails(path.gate())) {
                apply(path, items, route, invocation);
            }
        } catch (Unavailable unavailable) {
            throw new Unavailable(unavailable.getMessage() + ":" + modifier);
        }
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
        if (path.operation().opaque() || !path.possibleItems().isEmpty())
            throw new Unavailable("opaque_modifier_effect");
        if (path.removedItem() != null) {
            charge(items.size());
            items.removeIf(drop -> drop.item() == path.removedItem());
        }
        var route = path.route(incoming);
        if (path.operation() == Operation.REPLACE_IF_NONEMPTY) {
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
                append(items, new Drop(item.copy(), route, false), false);
            }
        }
        for (var selection : path.weightedDraws()) {
            var eligible = new ArrayList<LootProgram.WeightedChoice>();
            for (var choice : selection.choices()) {
                charge();
                if (!fails(choice.gate())) eligible.add(choice);
            }
            if (eligible.isEmpty()) continue;
            var winner = choose(eligible, LootProgram.WeightedChoice::weight);
            var choiceRoute = route.withUnreadableCondition(winner.gate().unreadableCondition());
            for (ItemStack stack : winner.items()) append(items, new Drop(stack.copy(), choiceRoute, false), false);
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
            var poolRoute = route.withUnreadableCondition(pool.gate().unreadableCondition());
            Consumer<Drop> consumer = drop -> output.accept(
                    apply(apply(drop, pool.functions(), poolRoute, path), table.functions(), route, path));
            for (int roll = 0; roll < rolls; roll++) {
                charge();
                List<Candidate> candidates = new ArrayList<>();
                pool.entries().forEach(entry -> expand(entry, poolRoute, candidates));
                if (candidates.isEmpty()) continue;
                var candidate = choose(candidates, value -> value.ticket().weight());
                var selected = candidate.ticket();
                if (selected.opaqueOutput() != null) throw new Unavailable("opaque_entry_output");
                for (ItemStack stack : selected.items()) {
                    var drop = new Drop(LootProgram.copyForFunction(stack), candidate.route(), false);
                    consumer.accept(apply(drop, selected.functions(), candidate.route(), path));
                }
                if (selected.child() != null) {
                    call(selected.child(), drop -> consumer.accept(
                            apply(drop, selected.functions(), candidate.route(), path)), candidate.route(), path);
                }
            }
        }
    }

    private void call(LootProgram.Call call, Consumer<Drop> output, Route<LootCallSite> incoming,
                      List<LootCallSite> parent) {
        var site = call.site();
        var route = this.catalogView.follow(incoming, site);
        var invocation = invocationPath(parent, site);
        Consumer<Drop> observed = drop -> {
            ItemStack stack = drop.stack();
            if (site != null && !stack.isEmpty() && (!call.split() || call.full() || this.enabled.test(stack))) {
                observeCall(incoming, route, invocation);
            }
            output.accept(drop);
        };
        if (call.full()) {
            execute(new LootProgram(call.table(), call.modifiers(), true), route, invocation).forEach(observed);
        } else {
            table(call.table(), observed, route, invocation);
        }
    }

    private static List<LootCallSite> invocationPath(List<LootCallSite> parent, @Nullable LootCallSite site) {
        if (site == null) {
            return parent;
        }
        var invoked = new ArrayList<>(parent);
        invoked.add(site);
        return List.copyOf(invoked);
    }

    private void observeCall(Route<LootCallSite> incoming, Route<LootCallSite> route, List<LootCallSite> path) {
        this.calls.add(path);
        if (incoming.open() && route.child() != null) {
            this.children.add(route.child().target());
        }
    }

    private Drop replaceStack(LootProgram.StackReplacement replacement, Drop input,
                              Route<LootCallSite> incoming, List<LootCallSite> parent) {
        var invocation = invocationPath(parent, replacement.site());
        var route = catalogView.follow(incoming, replacement.site());
        var first = new FirstDrop();
        // 后续回调仍消耗抽取，只有首栈进入替换和本调用点的来源观测。
        table(replacement.target(), first, route, invocation);
        if (first.drop == null) {
            return input;
        }
        if (!first.drop.stack().isEmpty()) {
            observeCall(incoming, route, invocation);
        }
        return first.drop;
    }

    private static final class FirstDrop implements Consumer<Drop> {
        private @Nullable Drop drop;

        @Override
        public void accept(Drop produced) {
            if (drop == null) {
                drop = produced;
            }
        }
    }

    private boolean expand(LootProgram.Entry entry, Route<LootCallSite> parent, List<Candidate> output) {
        charge();
        if (fails(entry.gate())) return false;
        var route = parent.withUnreadableCondition(entry.gate().unreadableCondition());
        return switch (entry.mode()) {
            case OPAQUE -> throw new Unavailable("opaque_entry");
            case LEAF -> {
                for (var ticket : entry.tickets()) {
                    output.add(new Candidate(ticket, route));
                }
                yield true;
            }
            case GROUP -> {
                entry.children().forEach(child -> expand(child, route, output));
                yield true;
            }
            case ALTERNATIVES, SEQUENCE -> {
                boolean sequence = entry.mode() == LootExpansion.SEQUENCE;
                var childRoute = route;
                boolean covered = sequence;
                for (var child : entry.children()) {
                    boolean passed = expand(child, childRoute, output);
                    if (passed != sequence) {
                        covered = passed;
                        break;
                    }
                    childRoute = childRoute.withUnreadableCondition(child.unreadableExpansion());
                }
                yield covered;
            }
        };
    }

    private record Candidate(LootProgram.Ticket ticket, Route<LootCallSite> route) {}

    private Drop apply(Drop drop, List<LootProgram.Function> functions,
                       Route<LootCallSite> invocationRoute, List<LootCallSite> path) {
        ItemStack stack = drop.stack();
        var route = drop.route();
        boolean approximateEnchant = drop.approximateEnchant();
        for (var function : functions) {
            charge();
            if (fails(function.gate())) continue;
            var replacement = function.replacement();
            if (replacement != null) {
                if (!stack.isEmpty()) {
                    var incoming = invocationRoute.withUnreadableCondition(
                            route.unreadableCondition() || function.gate().unreadableCondition());
                    var selected = replaceStack(replacement, new Drop(stack, route, approximateEnchant), incoming, path);
                    stack = selected.stack();
                    route = selected.route();
                    approximateEnchant = selected.approximateEnchant();
                }
                continue;
            }
            var group = function.group();
            if (group != null) {
                if (group.predicate() == null || group.predicate().test(stack)) {
                    var transformed = apply(new Drop(stack, route, approximateEnchant), group.steps(), invocationRoute, path);
                    stack = transformed.stack();
                    route = transformed.route();
                    approximateEnchant = transformed.approximateEnchant();
                }
                continue;
            }
            boolean runnableApproximate = this.probe
                    && function.uncertainty() == UnknownReason.ENCHANTMENT_LEVELS
                    && function.stackOutcomes() != null;
            if (function.uncertainty() != null && !runnableApproximate) {
                throw new Unavailable("opaque_function");
            }
            List<LootProgram.Outcome> outcomes;
            try {
                outcomes = function.outcomes(stack);
            } catch (LootProgramCompiler.UnsupportedRule unsupported) {
                throw new Unavailable("unsupported_function", unsupported);
            }
            if (outcomes.isEmpty()) throw new Unavailable("opaque_function");
            charge(outcomes.size());
            var selected = choose(outcomes, LootProgram.Outcome::chance);
            approximateEnchant |= runnableApproximate && selected.approximate();
            stack = selected.transform().apply(stack);
        }
        return new Drop(stack, route, approximateEnchant);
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
            items.add(new Drop(stack.copyWithCount(size), drop.route(), drop.approximateEnchant()));
            remaining -= size;
        }
    }

    private void charge() {
        charge(1);
    }

    private void charge(int amount) {
        if (budget == null) {
            return;
        }
        this.budget.remaining -= amount;
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (this.budget.remaining < 0) throw new Unavailable("operation_budget_exhausted");
    }

    record Drop(ItemStack stack, Route<LootCallSite> route, boolean approximateEnchant) {
        Item item() { return stack.getItem(); }
        @Nullable String source() { return route.inlineSource(); }
        @Nullable ResourceLocation child() { return route.child() == null ? null : route.child().target(); }
    }

    record Roll(List<Drop> items, Set<ResourceLocation> children, Set<List<LootCallSite>> calls) {}

    /** 所有目标切片共用同一任务工作预算。 */
    static final class ReplayBudget {
        private int remaining = MAX_OPERATIONS;
    }

    static final class Unavailable extends RuntimeException {
        Unavailable(String reason) {
            super(reason);
        }

        Unavailable(String reason, Throwable cause) {
            super(reason, cause);
        }
    }
}
