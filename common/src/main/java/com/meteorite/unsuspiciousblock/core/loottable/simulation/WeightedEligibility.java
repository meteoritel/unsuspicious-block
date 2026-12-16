package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnvironment.Read;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.WeightedChoice;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.WeightedDraw;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 纯表域与地点资格的单选池。每一位对应原始票位，同物品的不同票位可独立命中。 */
final class WeightedEligibility {
    private final List<RuleEffect.Choice> tickets = new ArrayList<>();
    private final Map<Read, AxisMask> axes = new LinkedHashMap<>();
    private final Map<BitSet, List<WeightedDraw>> kernels = new ConcurrentHashMap<>();
    private final BitSet unreadable = new BitSet();

    static @Nullable WeightedEligibility compile(LootRuleSet rules, ResourceLocation table,
                                                  RuleEffect.WeightedSelect pool) {
        var compiled = new WeightedEligibility();
        for (var choice : pool.choices()) {
            if (!rules.eligible(choice, table)) {
                continue;
            }
            Map<Read, Set<ResourceLocation>> matches = new HashMap<>();
            for (var condition : choice.conditions()) {
                if (rules.certain(condition, table)) {
                    continue;
                }
                var tests = LootEnvironment.facts(condition);
                if (tests.isEmpty()) {
                    return null;
                }
                for (var test : tests) {
                    matches.computeIfAbsent(test.read(), ignored -> new LinkedHashSet<>(test.matches()))
                            .retainAll(test.matches());
                }
            }
            int ticket = compiled.tickets.size();
            compiled.tickets.add(choice);
            compiled.unreadable.set(ticket, rules.hasUnreadableConditions(choice.conditions()));
            matches.forEach((read, ids) ->
                    compiled.axes.computeIfAbsent(read, ignored -> new AxisMask()).index(ticket, ids));
        }
        return compiled;
    }

    /** 只在每一轴已被环境分区完全绑定时使用位图，未绑定事实仍由门控求解。 */
    @Nullable List<WeightedDraw> select(LootEnvironment environment, LootHost host) {
        var eligible = new BitSet(tickets.size());
        eligible.set(0, tickets.size());
        for (var entry : axes.entrySet()) {
            var read = entry.getKey();
            var domain = environment.domains().get(read);
            if (domain == null || !LootEnvironment.available(read, host)) {
                return null;
            }
            if (!entry.getValue().restrict(eligible, domain)) {
                return null;
            }
        }
        return kernels.computeIfAbsent(eligible, this::normalize);
    }

    private List<WeightedDraw> normalize(BitSet eligible) {
        if (eligible.isEmpty()) {
            return List.of();
        }
        double total = 0;
        for (int i = eligible.nextSetBit(0); i >= 0; i = eligible.nextSetBit(i + 1)) {
            total += tickets.get(i).weight();
        }
        var choices = new ArrayList<WeightedChoice>();
        for (int i = eligible.nextSetBit(0); i >= 0; i = eligible.nextSetBit(i + 1)) {
            var ticket = tickets.get(i);
            var gate = Gate.ALWAYS.withUnreadableCondition(unreadable.get(i));
            choices.add(new WeightedChoice(gate, ticket.weight() / total, ticket.items()));
        }
        return List.of(new WeightedDraw(List.copyOf(choices)));
    }

    private static final class AxisMask {
        private final BitSet restricted = new BitSet();
        private final Map<ResourceLocation, BitSet> included = new HashMap<>();
        private final BitSet empty = new BitSet();

        private void index(int ticket, Set<ResourceLocation> ids) {
            restricted.set(ticket);
            for (var id : ids) {
                included.computeIfAbsent(id, ignored -> new BitSet()).set(ticket);
            }
        }

        private boolean restrict(BitSet eligible, Set<ResourceLocation> domain) {
            var mask = included.getOrDefault(domain.iterator().next(), empty);
            for (var id : domain) {
                var other = included.getOrDefault(id, empty);
                if (!mask.equals(other)) {
                    var differences = (BitSet) mask.clone();
                    differences.xor(other);
                    if (differences.intersects(eligible)) {
                        return false;
                    }
                }
            }
            var excluded = (BitSet) restricted.clone();
            excluded.andNot(mask);
            eligible.andNot(excluded);
            return true;
        }
    }
}
