package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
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
        Shape root = split(table(program.root()));
        long work = root.work();
        long stacks = root.stacks();
        for (var modifier : program.modifiers()) {
            if (!modifier.disjoint()) throw new LootProgramSampler.Unavailable();
            requireKnown(modifier.outer());
            work = bounded(work + 1);
            long appliedWork = 0;
            long resultStacks = stacks;
            for (var path : modifier.paths()) {
                requireKnown(path.gate());
                if (path.operation().opaque()) throw new LootProgramSampler.Unavailable();
                work = bounded(work + 1 + cappedProduct(path.tests().size(), stacks));
                Shape extra = EMPTY;
                for (var child : path.draws()) {
                    Shape drawn = table(child.table());
                    extra = plus(extra, child.split() ? split(drawn) : drawn);
                }
                long produced = bounded(path.items().size() + path.identityItems().size() + path.indexedDraws().size() + extra.stacks());
                long effectWork = extra.work() + produced;
                for (var draw : path.weightedDraws()) {
                    if (!draw.fixed()) throw new LootProgramSampler.Unavailable();
                    int largest = draw.choices().stream().mapToInt(choice ->
                            choice.items().size() + choice.identityItems().size()).max().orElse(0);
                    produced = bounded(produced + largest);
                    effectWork = bounded(effectWork + largest + draw.choices().size());
                }
                if (path.removedItem() != null || path.operation() == Operation.REPLACE
                        || path.operation() == Operation.REPLACE_NONEMPTY_RAW_TABLE) {
                    effectWork += stacks;
                }
                appliedWork = Math.max(appliedWork, bounded(effectWork));
                long kept = path.operation() == Operation.REPLACE ? 0 : stacks;
                resultStacks = Math.max(resultStacks, bounded(kept + produced));
            }
            work = bounded(work + appliedWork);
            stacks = resultStacks;
        }
        return (int) Math.min(requested, this.limit / bounded(work + stacks));
    }

    private Shape table(LootProgram.Table table) {
        Shape cached = this.tables.get(table);
        if (cached != null) return cached;
        Shape result = new Shape(1, 0, 0);
        for (var pool : table.pools()) {
            requireKnown(pool.gate());
            if (pool.gate().chance() == 0) {
                result = plus(result, new Shape(1, 0, 0));
                continue;
            }
            if (pool.opaque()) throw new LootProgramSampler.Unavailable();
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
        requireKnown(entry.gate());
        expansion.work = bounded(expansion.work + 1);
        if (entry.gate().chance() == 0) return;
        if (entry.mode() == LootExpansion.OPAQUE) throw new LootProgramSampler.Unavailable();
        for (var ticket : entry.tickets()) {
            expansion.work = bounded(expansion.work + 3);
            Shape own = new Shape(ticket.items().size(), ticket.items().size(), maxCount(ticket.items()));
            Shape output = ticket.child() == null ? own : plus(own, table(ticket.child().table()));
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
            requireKnown(function.gate());
            if (function.uncertainty() != null) throw new LootProgramSampler.Unavailable();
            int next = function.gate().chance() == 1 && function.stackOutcomes() == null ? 0 : count;
            for (var outcome : function.outcomes()) next = Math.max(next, outcome.count().upperBound(count));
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

    private static void requireKnown(LootProgram.Gate gate) {
        if (!gate.known()) throw new LootProgramSampler.Unavailable();
    }

    private record Shape(long work, long stacks, int count) {}

    private static final class Expansion {
        private long work;
        private Shape selected = EMPTY;
    }
}
