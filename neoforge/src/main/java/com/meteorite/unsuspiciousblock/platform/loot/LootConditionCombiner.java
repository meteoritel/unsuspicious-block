package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ParseContext;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.TimeCheck;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 战利品条件组合与 {@code first_matching} 排他路由辅助类。
 * <p>
 * 封装原版组合条件构造器，并为确定性分支优先级计算排他否定守卫与死分支消除。
 */
final class LootConditionCombiner {
    private LootConditionCombiner() {}

    /** 已生效前序分支的确定性选择签名（表作用域 + 确定性环境/表条件）。 */
    record BranchSelector(TableScope scope, List<LootItemCondition> conditions) {
        BranchSelector {
            conditions = List.copyOf(conditions);
        }
    }

    /** 构造合取条件，单项直接返回自身。 */
    static LootItemCondition allOf(List<LootItemCondition> terms) {
        if (terms.isEmpty()) {
            throw new IllegalArgumentException("allOf requires at least one condition");
        }
        if (terms.size() == 1) {
            return terms.getFirst();
        }
        return AllOfCondition.allOf(toBuilders(terms)).build();
    }

    /** 构造析取条件，单项直接返回自身。 */
    static LootItemCondition anyOf(List<LootItemCondition> terms) {
        if (terms.isEmpty()) {
            throw new IllegalArgumentException("anyOf requires at least one condition");
        }
        if (terms.size() == 1) {
            return terms.getFirst();
        }
        return AnyOfCondition.anyOf(toBuilders(terms)).build();
    }

    /** 对单条条件取反。 */
    static LootItemCondition not(LootItemCondition term) {
        return InvertedLootItemCondition.invert(() -> term).build();
    }

    /** 判断条件是否仅依赖确定性表 ID 或世界环境事实，可用于 {@code first_matching} 排他求补。 */
    static boolean isDeterministicSelector(LootItemCondition condition) {
        return switch (condition) {
            case LootTableIdCondition ignored -> true;
            case LocationCheck ignored -> true;
            case LootWorldCondition ignored -> true;
            case WeatherCheck ignored -> true;
            case TimeCheck ignored -> true;
            case AllOfCondition all -> all.terms.stream().allMatch(LootConditionCombiner::isDeterministicSelector);
            case AnyOfCondition any -> any.terms.stream().allMatch(LootConditionCombiner::isDeterministicSelector);
            case InvertedLootItemCondition inverted -> isDeterministicSelector(inverted.term());
            default -> false;
        };
    }

    /**
     * 为 {@code first_matching} 后续分支附加前序分支的排他守卫。
     * <p>
     * 语义说明：{@code first_matching} 对应确定性 {@code if / else if} 分派，
     * 仅依据前序分支的 {@code (TableScope, 确定性条件)} 排他；前序分支内部的 {@code trigger}
     * 属于命中分支后的门控，失败不回落到后续分支。若某个前序分支在目标表域上无条件覆盖当前分支，
     * 返回 {@code null} 以直接剔除不可达死分支。
     */
    static @Nullable RuleBranch excludePriorSelectors(RuleBranch candidateBranch,
                                                      List<BranchSelector> priorSelectors,
                                                      Set<ResourceLocation> registeredTables,
                                                      ParseContext context) {
        if (!candidateBranch.inputTests().isEmpty()) {
            throw context.fail("first_matching does not support list inputTests on branches");
        }

        List<LootItemCondition> guardedConditions = new ArrayList<>(candidateBranch.conditions());
        for (BranchSelector prior : priorSelectors) {
            TableScope overlapScope = candidateBranch.scope().intersect(prior.scope());
            if (overlapScope.isEmpty()) {
                continue;
            }
            if (!prior.conditions().stream().allMatch(LootConditionCombiner::isDeterministicSelector)) {
                throw context.fail("first_matching requires deterministic conditions on overlapping prior branches");
            }

            List<LootItemCondition> exclusionTerms = new ArrayList<>(prior.conditions());
            if (!overlapScope.equals(candidateBranch.scope())) {
                List<LootItemCondition> overlappingTableMatchers = matchingTableConditions(overlapScope, registeredTables);
                if (overlappingTableMatchers.isEmpty()) {
                    continue;
                }
                exclusionTerms.add(anyOf(overlappingTableMatchers));
            }

            // 前序分支在相同表域上没有任何附加条件，说明当前分支已被完全覆盖，直接剪除死分支。
            if (exclusionTerms.isEmpty()) {
                return null;
            }
            guardedConditions.add(not(allOf(exclusionTerms)));
        }

        return new RuleBranch(candidateBranch.scope(), candidateBranch.inputTests(), candidateBranch.requirements(),
                guardedConditions, candidateBranch.trigger(), candidateBranch.effect(), candidateBranch.notes());
    }

    private static List<LootItemCondition> matchingTableConditions(TableScope overlapScope,
                                                                   Set<ResourceLocation> registeredTables) {
        List<ResourceLocation> sortedTables = registeredTables.stream()
                .filter(overlapScope::includes)
                .sorted()
                .toList();

        List<LootItemCondition> tableMatchers = new ArrayList<>(sortedTables.size());
        for (ResourceLocation tableId : sortedTables) {
            tableMatchers.add(LootTableIdCondition.builder(tableId).build());
        }
        return tableMatchers;
    }

    private static LootItemCondition.Builder[] toBuilders(List<LootItemCondition> terms) {
        LootItemCondition.Builder[] builders = new LootItemCondition.Builder[terms.size()];
        for (int index = 0; index < terms.size(); index++) {
            LootItemCondition condition = terms.get(index);
            builders[index] = () -> condition;
        }
        return builders;
    }
}
