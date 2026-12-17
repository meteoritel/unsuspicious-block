package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Fact;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.enchantment.Enchantment;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 单次场景测量中实际可读取的工具附魔等级。 */
public record LootEnchantmentInputs(Map<Holder<Enchantment>, Integer> levels, @Nullable UUID requestId) {
    private static final int MAX_TABLE_CALLS = 256;
    private static final LootEnchantmentInputs NONE = new LootEnchantmentInputs(Map.of(), null);

    public LootEnchantmentInputs {
        levels = Map.copyOf(levels);
    }

    /** 在服务端查找具名、内联及已建模修改器子调用，再从本次场景工具取值。 */
    public static LootEnchantmentInputs capture(LootInvocationPlan plan, LootProbabilitySimulationWorker.RuleInputs rules) {
        long deadline = System.nanoTime() + LootProbabilitySimulationWorker.TICK_BUDGET_NANOS;
        var dependencies = dependencies(plan, rules);
        var tool = plan.scenario().profile().tool();
        var levels = new LinkedHashMap<Holder<Enchantment>, Integer>();
        boolean complete = dependencies.complete();
        for (var enchantment : dependencies.enchantments()) {
            if (System.nanoTime() >= deadline) {
                complete = false;
                break;
            }
            try {
                levels.put(enchantment, Services.PLATFORM.effectiveEnchantmentLevel(tool.copy(), enchantment));
            } catch (RuntimeException failure) {
                complete = false;
                Constants.LOG.debug("{}Could not bind tool enchantment {} for {}", Constants.LOG_TAG,
                        enchantment.getRegisteredName(), plan.address(), failure);
            }
        }
        if (complete && !dependencies.stackDependent()) {
            return levels.isEmpty() ? NONE : new LootEnchantmentInputs(levels, null);
        }
        return new LootEnchantmentInputs(levels, UUID.randomUUID());
    }

    /** 描述调用时判断场景是否需要重新读取平台事实。 */
    public static boolean needsRefresh(LootInvocationPlan plan, LootProbabilitySimulationWorker.RuleInputs rules) {
        var dependencies = dependencies(plan, rules);
        return !dependencies.complete() || dependencies.stackDependent() || !dependencies.enchantments().isEmpty();
    }

    private static Dependencies dependencies(LootInvocationPlan plan, LootProbabilitySimulationWorker.RuleInputs rules) {
        var pending = new ArrayDeque<Call>();
        var visited = new LinkedHashSet<Call>();
        var enchantments = new LinkedHashSet<Holder<Enchantment>>();
        var address = plan.address();
        pending.add(new Call(address.tableId(), address.mode().runsModifiers() ? plan.modifierTable() : null,
                plan.host().toolFact() == Fact.PRESENT));
        boolean complete = true;
        boolean stackDependent = false;
        var disabledMods = Set.copyOf(plan.input().disabledMods());
        while (!pending.isEmpty()) {
            var call = pending.removeFirst();
            if (!visited.add(call)) {
                continue;
            }
            if (visited.size() > MAX_TABLE_CALLS) {
                complete = false;
                break;
            }
            var tableInputs = rules.tables().enchantmentDependencies(call.table());
            stackDependent |= tableInputs.stackDependent();
            if (call.readsTool()) {
                enchantments.addAll(tableInputs.enchantments());
            }
            rules.tables().shape(call.table()).calls()
                    .forEach(site -> pending.add(new Call(site.target(), null, call.readsTool())));
            if (call.modifierQuery() != null) {
                addModifierCalls(rules.modifiers(), call, disabledMods, pending);
            }
        }

        return new Dependencies(enchantments, complete, stackDependent);
    }

    private static void addModifierCalls(LootRuleSet rules, Call parent, Set<String> disabledMods,
                                         ArrayDeque<Call> pending) {
        var query = parent.modifierQuery();
        for (var rule : rules.forTable(query)) {
            if (disabledMods.contains(rule.owner())) {
                continue;
            }
            for (var branch : rules.effectiveBranches(rule, query)) {
                var effect = branch.branch().effect().invocation();
                if (effect == null) {
                    continue;
                }
                boolean fresh = effect.freshContext() != null || effect.kind() == LootCallSite.Kind.MODIFIER_FRESH_RAW;
                var childQuery = effect.kind().runsModifiers() ? fresh ? effect.table() : query : null;
                pending.add(new Call(effect.table(), childQuery, parent.readsTool() && !fresh));
            }
        }
    }

    /** 当前场景的查询要重新向 Loader 取值。 */
    public boolean dynamic() {
        return requestScoped() || !levels.isEmpty();
    }

    /** 缺少可预先重建的事实时，场景测值属于本次请求。 */
    public boolean requestScoped() {
        return requestId != null;
    }

    private record Dependencies(Set<Holder<Enchantment>> enchantments, boolean complete, boolean stackDependent) {}

    private record Call(ResourceLocation table, @Nullable ResourceLocation modifierQuery, boolean readsTool) {}
}
