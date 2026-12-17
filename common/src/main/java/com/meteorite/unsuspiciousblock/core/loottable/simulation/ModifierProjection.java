package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler.UncertaintyLevel;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootPathQuantity;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet.EffectiveBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.ListChange;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** 同一生效分支生成引用边和物品来源，物品签名延迟到目录确定保留表后计算。 */
public final class ModifierProjection {
    private final List<Source> sources;
    private final List<InjectionEdge> edges;

    private record Source(EffectiveBranch branch, List<LootConditionInfo> conditions, boolean unreadable) {}

    /** 产出方式与分支自身的触发独立。 */
    public sealed interface Output permits Direct, Weighted, Open {}

    /** 命中分支即产生的物品。 */
    public record Direct() implements Output {}

    /** 保留原始票位及权重，由求值器在当前可用票中归一化。 */
    public record Weighted(int index, double weight) implements Output {}

    /** 未知列表操作提供的开放候选。 */
    public record Open() implements Output {}

    /** 目录物品带有独立触发、产出方式和列表合并语义。 */
    public record Candidate(LootResultSignature signature, String source, ListChange mode, TriggerSpec trigger,
                            Output output, List<LootConditionInfo> conditions, boolean countsForCompletion,
                            @Nullable LootPathQuantity quantity) {
        public Candidate {
            conditions = List.copyOf(conditions);
        }

        /** 转换到获取路径现有的运行期不确定性标记。 */
        public UncertaintyLevel uncertainty() {
            return output instanceof Direct && trigger instanceof TriggerSpec.ExactChance
                    ? UncertaintyLevel.NONE : UncertaintyLevel.RUNTIME;
        }
    }

    ModifierProjection(LootRuleSet rules, ResourceLocation table) {
        var items = new ArrayList<Source>();
        var calls = new ArrayList<InjectionEdge>();
        for (var rule : rules.forTable(table)) {
            for (var indexed : rules.effectiveBranches(rule, table)) {
                var branch = indexed.branch();
                var effect = branch.effect();
                if (effect.removedItem() != null) {
                    continue;
                }
                var conditions = new ArrayList<>(rules.describeBranch(table, rule, indexed, null));
                if (branch.trigger() instanceof TriggerSpec.ExactChance(double chance) && chance < 1) {
                    conditions.add(LootConditionHandlers.declaredChance(chance));
                }
                boolean hidden = rules.hasUnreadableConditions(indexed.conditions());
                var call = effect.invocation();
                if (call != null) {
                    calls.add(new InjectionEdge(indexed.call(table, call), rule.id(), rule.owner(), call.mergeMode(),
                            List.of(branch.trigger()), branch.notes().countsForCompletion(), conditions,
                            hidden ? rule.owner() : null));
                } else {
                    items.add(new Source(indexed, List.copyOf(conditions), hidden));
                }
            }
        }
        sources = List.copyOf(items);
        edges = List.copyOf(calls);
    }

    List<InjectionEdge> edges() {
        return edges;
    }

    List<Candidate> items(LootRuleSet rules, LootSignaturePolicy signatures, DynamicOps<JsonElement> ops) {
        var candidates = new ArrayList<Candidate>();
        for (var source : sources) {
            var indexed = source.branch();
            var branch = indexed.branch();
            var effect = branch.effect();
            var opaque = effect.opaque();
            if (opaque != null) {
                String owner = indexed.rule().owner();
                for (var item : opaque.openCandidates()) {
                    var signature = LootResultSignature.similarInjection(item, owner);
                    candidates.add(new Candidate(signature, owner, opaque.mutation(), branch.trigger(), new Open(),
                            source.conditions(), branch.notes().countsForCompletion() && !source.unreadable(), null));
                }
                continue;
            }
            for (var stack : effect.items()) {
                if (!stack.isEmpty()) {
                    candidates.add(candidate(indexed, new Direct(), stack, source.conditions(), source.unreadable(), signatures, ops));
                }
            }
            for (var ticket : indexed.choices()) {
                var choice = ticket.choice();
                var conditions = new ArrayList<>(source.conditions());
                conditions.addAll(rules.describeConditions(choice.conditions(), indexed.position() + "/choices/" + ticket.index()));
                boolean hidden = source.unreadable() || rules.hasUnreadableConditions(choice.conditions());
                var output = new Weighted(ticket.index(), choice.weight());
                for (var stack : choice.items()) {
                    if (!stack.isEmpty()) {
                        candidates.add(candidate(indexed, output, stack, conditions, hidden, signatures, ops));
                    }
                }
            }
        }
        return candidates.stream().distinct().toList();
    }

    private static Candidate candidate(EffectiveBranch indexed, Output output, ItemStack stack,
                                       List<LootConditionInfo> conditions, boolean hidden,
                                       LootSignaturePolicy signatures, DynamicOps<JsonElement> ops) {
        var owner = indexed.rule().owner();
        var branch = indexed.branch();
        var signature = hidden ? LootResultSignature.similarInjection(BuiltInRegistries.ITEM.getKey(stack.getItem()), owner)
                : signatures.identify(stack, ops);
        return new Candidate(signature, owner, branch.effect().change(), branch.trigger(), output, conditions,
                branch.notes().countsForCompletion() && !hidden, LootPathQuantity.exact(stack.getCount()));
    }
}
