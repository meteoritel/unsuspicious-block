package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTypeDescriptor;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGrid;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import net.minecraft.core.HolderLookup;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.ArrayList;
import java.util.Set;

/**
 * 场景与分支条件的共用三值求值器——前后端共用同一套逻辑树判定口径，避免服务端与 UI 漂移。
 */
public final class ScenarioConditionEvaluator {
    /**
     * 条件元数据键：要求具备的工具附魔注册名。
     */
    public static final String METADATA_ENCHANTMENT = "required_enchantment";
    /**
     * 条件元数据键：要求具备的最低附魔等级。
     */
    public static final String METADATA_MIN_LEVEL = "required_min_level";


    private ScenarioConditionEvaluator() {
    }

    /**
     * 分支资格与规则保留项；机会不等同于每次抽取必然成功。
     */
    public record BranchStatus(ConditionTree.Truth truth, boolean hasRandomCondition,
                               boolean hasUnresolvedCondition) {
        public boolean allDeterministicSatisfied() {
            return truth != ConditionTree.Truth.FALSE;
        }
    }

    /** 优先使用签发的世界读取约束，再解释其余场景前提与工具参数。 */
    public static ConditionTree.Truth evaluate(LootConditionInfo condition, SimulationInput input,
                                               Selection world, @Nullable HolderLookup.Provider registries) {
        Set<String> enabled = Set.copyOf(input.enabledConditions());
        return ConditionTree.fold(condition, false, (leaf, negated) -> {
            if (leaf.semantics() instanceof ConditionSemantics.Controlled) {
                return scenarioTruth(leaf, enabled, negated, world);
            }
            return ConditionSemantics.evaluate(leaf.semantics(), input.params(), negated,
                    world.hasTool(), world.mayHaveExplosionRadius(), world.mayHaveAttacker(), registries);
        });
    }

    /** 按合取解释一条路径的条件列表。 */
    public static ConditionTree.Truth evaluate(List<LootConditionInfo> conditions, SimulationInput input,
                                               Selection world, @Nullable HolderLookup.Provider registries) {
        ConditionTree.Truth result = ConditionTree.Truth.TRUE;
        for (LootConditionInfo condition : conditions) {
            ConditionTree.Truth next = evaluate(condition, input, world, registries);
            if (next == ConditionTree.Truth.FALSE) return next;
            if (next == ConditionTree.Truth.UNKNOWN) result = next;
        }
        return result == ConditionTree.Truth.UNKNOWN && world.excludes(conditions) ? ConditionTree.Truth.FALSE : result;
    }

    /**
     * 判断一组条件在给定已勾选场景条件集合下是否未被阻塞（允许三值中的 TRUE 与 UNKNOWN）。
     */
    public static boolean areScenarioConditionsSatisfied(List<LootConditionInfo> conditions,
                                                         Set<String> enabledConditionIds, Selection world) {
        for (LootConditionInfo condition : conditions) {
            ConditionTree.Truth result = ConditionTree.fold(condition, false,
                    (leaf, negated) -> scenarioTruth(leaf, enabledConditionIds, negated, world));
            if (result == ConditionTree.Truth.FALSE) {
                return false;
            }
        }
        return !world.excludes(conditions);
    }

    private static ConditionTree.Truth scenarioTruth(LootConditionInfo leaf, Set<String> enabled, boolean negated,
                                                     Selection world) {
        if (!(leaf.semantics() instanceof ConditionSemantics.Controlled controlled) || !ConditionIdentity.isStable(leaf)) {
            return ConditionTree.Truth.UNKNOWN;
        }
        String id = leaf.identity().key();
        Boolean outcome = world.outcome(leaf);
        if (outcome == null) {
            outcome = ConditionOption.scenarioOutcome(controlled, enabled.contains(id),
                    enabled.contains(ConditionOption.negativeId(id)), world.environment());
        }
        return outcome == null ? ConditionTree.Truth.UNKNOWN : ConditionTree.Truth.of(outcome != negated);
    }

    /**
     * 综合评估分支在当前已勾选条件、工具、附魔与幸运参数下的实时状态。
     */
    public static BranchStatus evaluateBranch(ScenarioBranch branch, SimulationInput input, Selection world,
                                             @Nullable HolderLookup.Provider registries) {
        List<LootConditionInfo> conditions = new ArrayList<>(branch.conditions());
        conditions.addAll(branch.requirements());
        ConditionTree.Truth truth = isLuckSatisfied(branch.luck(), input.params().luck())
                ? evaluate(conditions, input, world, registries) : ConditionTree.Truth.FALSE;
        boolean random = hasRandomCondition(conditions);
        return new BranchStatus(truth, random, truth == ConditionTree.Truth.UNKNOWN);
    }

    /**
     * 判定当前网格幸运值是否达到路径启用门槛。奖励抽取的提示由门槛单独提供。
     */
    public static boolean isLuckSatisfied(@Nullable LuckGate gate, float luck) {
        if (gate == null) {
            return true;
        }
        if (gate.impossible()) {
            return false;
        }
        return gate.minLuck().isEmpty() || LuckGrid.reaches(luck, gate.minLuck().getAsDouble());
    }

    /**
     * 判断单个条件是否需要随机触发。附魔概率档只有落在 0 和 1 之间才存在随机结果。
     */
    public static boolean isRandomCondition(LootConditionInfo condition) {
        return switch (condition.semantics()) {
            case ConditionSemantics.Chance(float threshold) -> threshold > 0F && threshold < 1F;
            case ConditionSemantics.UniformChance fact -> fact.lastThreshold() > 0F && fact.min() < 1F;
            case ConditionSemantics.EnchantedChance fact -> fact.probabilities().stream()
                    .anyMatch(probability -> probability > 0F && probability < 1F);
            case ConditionSemantics.AttackerChance ignored -> true;
            default -> LootConditionHandlers.supports(condition.conditionType(), ConditionTypeDescriptor.Capability.RANDOM);
        };
    }

    private static boolean hasRandomCondition(List<LootConditionInfo> conditions) {
        for (LootConditionInfo condition : conditions) {
            boolean[] found = {false};
            ConditionTree.walkLogic(condition, node -> {
                if (isRandomCondition(node)) {
                    found[0] = true;
                }
            });
            if (found[0]) {
                return true;
            }
        }
        return false;
    }

}
