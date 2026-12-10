package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Operation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 按一次抽取的最坏工作量预先决定可完整执行的批次。 */
final class LootSampleBudget {
    private static final Shape EMPTY = new Shape(0, 0, 0);
    private final Map<LootProgram.Table, Shape> tables = new IdentityHashMap<>();
    private final int limit;

    LootSampleBudget(int limit) {
        this.limit = limit;
    }

    int batchSize(LootProgram program, int requested) {
        if (requested <= 0 || this.limit <= 0) return 0;
        Shape total = program(program);
        return (int) Math.min(requested, this.limit / bounded(total.work() + total.stacks()));
    }

    private Shape program(LootProgram program) {
        Shape raw = table(program.root());
        Shape root = program.splitRoot() ? split(raw) : raw;
        long work = root.work();
        long stacks = root.stacks();
        int count = root.count();
        for (var modifier : program.modifiers()) {
            LootProgramSampler.requireKnown(modifier.outer());
            if (modifier.outer().chance() == 0) continue;
            if (!modifier.disjoint() && !modifier.sequential()) throw new LootProgramSampler.Unavailable("overlapping_modifier_paths");
            work = bounded(work + 1);
            long appliedWork = 0;
            long resultStacks = stacks;
            for (var path : modifier.paths()) {
                LootProgramSampler.requireKnown(path.gate());
                if (path.gate().chance() == 0) continue;
                if (path.operation().opaque() || !path.possibleItems().isEmpty())
                    throw new LootProgramSampler.Unavailable("opaque_modifier_effect");
                work = bounded(work + 1 + cappedProduct(path.tests().size(), stacks));
                Shape extra = EMPTY;
                for (var child : path.draws()) {
                    Shape drawn = child.full() ? program(new LootProgram(child.table(), child.modifiers(), true))
                            : table(child.table());
                    extra = plus(extra, child.split() && !child.full() ? split(drawn) : drawn);
                }
                long produced = bounded(path.items().size() + extra.stacks());
                long effectWork = extra.work() + produced;
                count = Math.max(count, Math.max(extra.count(), maxCount(path.items())));
                for (var draw : path.weightedDraws()) {
                    int largest = 0;
                    for (var choice : draw.choices()) {
                        LootProgramSampler.requireKnown(choice.gate());
                        largest = Math.max(largest, choice.items().size());
                        count = Math.max(count, maxCount(choice.items()));
                    }
                    produced = bounded(produced + largest);
                    effectWork = bounded(effectWork + largest + 3L * draw.choices().size());
                }
                if (path.removedItem() != null || path.operation() == Operation.REPLACE
                        || path.operation() == Operation.REPLACE_IF_NONEMPTY) {
                    effectWork += stacks;
                }
                long kept = path.operation() == Operation.REPLACE ? 0 : stacks;
                resultStacks = Math.max(resultStacks, bounded(kept + produced));
                if (modifier.sequential()) {
                    work = bounded(work + effectWork);
                    stacks = resultStacks;
                } else {
                    appliedWork = Math.max(appliedWork, bounded(effectWork));
                }
            }
            work = bounded(work + appliedWork);
            stacks = resultStacks;
        }
        return new Shape(work, stacks, count);
    }

    private Shape table(LootProgram.Table table) {
        Shape cached = this.tables.get(table);
        if (cached != null) return cached;
        Shape result = new Shape(1, 0, 0);
        for (var pool : table.pools()) {
            LootProgramSampler.requireKnown(pool.gate());
            if (pool.gate().chance() == 0) {
                result = plus(result, new Shape(1, 0, 0));
                continue;
            }
            if (pool.opaque()) throw new LootProgramSampler.Unavailable("opaque_pool");
            var expansion = new Expansion();
            for (var entry : pool.entries()) expand(entry, expansion);
            Shape selected = functions(functions(expansion.selected, pool.functions()), table.functions());
            int rolls = 0;
            for (int count : pool.rolls().keySet()) rolls = Math.max(rolls, count);
            long perRoll = bounded(1 + expansion.work + selected.work());
            long work = 1 + 2L * pool.rolls().size() + cappedProduct(rolls, perRoll);
            result = plus(result, new Shape(bounded(work), cappedProduct(rolls, selected.stacks()),
                    selected.count()));
        }
        this.tables.put(table, result);
        return result;
    }

    private void expand(LootProgram.Entry entry, Expansion expansion) {
        LootProgramSampler.requireKnown(entry.gate());
        expansion.work = bounded(expansion.work + 1);
        if (entry.gate().chance() == 0) return;
        if (entry.mode() == LootExpansion.OPAQUE) throw new LootProgramSampler.Unavailable("opaque_entry");
        for (var ticket : entry.tickets()) {
            expansion.work = bounded(expansion.work + 3);
            Shape own = new Shape(ticket.items().size(), ticket.items().size(), maxCount(ticket.items()));
            if (ticket.opaqueOutput() != null) throw new LootProgramSampler.Unavailable("opaque_entry_output");
            var call = ticket.child();
            Shape output = own;
            if (call != null) {
                Shape called = call.full() ? program(new LootProgram(call.table(), call.modifiers(), true)) : table(call.table());
                output = plus(own, called);
            }
            Shape candidate = functions(output, ticket.functions());
            Shape previous = expansion.selected;
            expansion.selected = new Shape(Math.max(previous.work(), candidate.work()),
                    Math.max(previous.stacks(), candidate.stacks()), Math.max(previous.count(), candidate.count()));
        }
        for (var child : entry.children()) expand(child, expansion);
    }

    private Shape functions(Shape input, List<LootProgram.Function> functions) {
        if (input.stacks() == 0) return input;
        long perStack = 0;
        int count = input.count();
        for (var function : functions) {
            LootProgramSampler.requireKnown(function.gate());
            if (function.gate().chance() == 0) continue;
            var replacement = function.replacement();
            if (replacement != null) {
                var drawn = table(replacement.target());
                count = Math.max(count, drawn.count());
                perStack = bounded(perStack + drawn.work() + drawn.stacks() + 1);
                continue;
            }
            var group = function.group();
            if (group != null) {
                var nested = functions(new Shape(0, 1, count), group.steps());
                count = Math.max(count, nested.count());
                perStack = bounded(perStack + nested.work() + 1);
                continue;
            }
            if (function.uncertainty() != null) throw new LootProgramSampler.Unavailable("opaque_function");
            int next = function.gate().chance() == 1 && function.stackOutcomes() == null ? 0 : count;
            for (var outcome : function.outcomes()) next = Math.max(next, outcome.count().upperBound(count));
            if (function.input() instanceof CompoundTag tag) {
                switch (tag.getString("kind")) {
                    case LootNativeFunctions.SMELTING -> next = Math.clamp(
                            (long) count * tag.getInt(LootNativeFunctions.SMELTING_YIELD), 0, Integer.MAX_VALUE);
                    case LootNativeFunctions.EXPLOSION_COUNT -> {
                        if (count >= LootNumberDistribution.MAX_VALUES && tag.getDouble("chance") > 0
                                && tag.getDouble("chance") < 1) {
                            throw new LootProgramSampler.Unavailable("count_distribution_limit");
                        }
                    }
                    default -> {}
                }
            }
            count = next;
            perStack = bounded(perStack + 3L * function.maximumOutcomes() + 1);
        }
        return new Shape(bounded(input.work() + cappedProduct(input.stacks(), perStack)), input.stacks(), count);
    }

    private Shape split(Shape raw) {
        // 组件可改变堆叠上限，每个非空栈最多拆为原物品数量那么多栈。
        long splitStacks = cappedProduct(raw.stacks(), Math.max(1, raw.count()));
        return new Shape(bounded(raw.work() + splitStacks), splitStacks, raw.count());
    }

    private Shape plus(Shape left, Shape right) {
        return new Shape(bounded(left.work() + right.work()), bounded(left.stacks() + right.stacks()),
                Math.max(left.count(), right.count()));
    }

    private long cappedProduct(long left, long right) {
        return bounded(left * right);
    }

    private long bounded(long value) {
        return Math.min(this.limit + 1L, value);
    }

    private static int maxCount(List<ItemStack> items) {
        int count = 0;
        for (var item : items) count = Math.max(count, item.getCount());
        return count;
    }

    private record Shape(long work, long stacks, int count) {}

    private static final class Expansion {
        private long work;
        private Shape selected = EMPTY;
    }
}
