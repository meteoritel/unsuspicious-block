package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ExplorationMapAssumption;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTypeDescriptor;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection.ChildEntrance;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从战利品表静态路径中提取可勾选的原子环境条件（{@link ConditionOption}），
 * 并按已校验勾选集合即时构建模拟执行场景；推荐搜索由 {@link RecommendationSolver} 负责。
 */
public final class SimulationScenarioPlanner {
    /**
     * 单表签发的可勾选环境条件上限（同时作为网络编解码边界）。
     */
    public static final int MAX_CONDITIONS = 256;
    /**
     * 基准场景的稳定键（未勾选任何条件时的默认输入）。
     */
    public static final String BASELINE_SCENARIO_KEY = "baseline";
    /**
     * 单张表的条件与函数节点访问预算，防止病态嵌套 JSON 拖垮构建。
     */
    private static final int EXPANSION_NODE_BUDGET = 4096;
    private static final Set<ResourceLocation> WARNED_UNSTABLE_TYPES = new LinkedHashSet<>();
    private static final Set<ResourceLocation> WARNED_BUDGET_TABLES = new LinkedHashSet<>();

    private SimulationScenarioPlanner() {
    }

    /**
     * 判断条件类型是否属于需要由场景勾选控制的类型；其余类型在模拟中按真实逻辑求值。
     */
    public static boolean isScenarioControlled(ResourceLocation conditionType) {
        return LootConditionHandlers.supports(conditionType, ConditionTypeDescriptor.Capability.SCENARIO);
    }

    /**
     * 条件提取结果。
     *
     * @param controls        该表子树中可控制的条件与模组
     * @param budgetExhausted 语义分析不完整或超出节点/数量预算；服务端应停用该表数值模拟
     */
    public record ConditionPlan(ScenarioControls controls, boolean budgetExhausted) {}

    /**
     * 线性扫描整张表的获取路径、函数条件与子表入口条件，提取所有可勾选原子环境条件。
     */
    public static ConditionPlan planConditions(ResourceLocation tableId, ExpandedTable table, LootRuleSet rules) {
        return planConditions(table.planning(), table.entrances(), rules, null);
    }

    /** 提取当前调用表体和适用修改器实际可读取的场景条件。 */
    public static ConditionPlan planConditions(TableDefinition table, List<ChildEntrance> entrances,
                                                @Nullable LootRuleSet rules, @Nullable LootHost host) {
        ResourceLocation tableId = table.id();
        Map<String, OwnedCondition> collected = new LinkedHashMap<>();
        Map<String, Component> mods = new LinkedHashMap<>();
        NodeBudget budget = new NodeBudget();

        for (ItemDefinition item : table.items()) {
            for (LootAcquisitionPath path : item.acquisitionPaths()) {
                String owner = owner(path.modifierSource());
                collectConditions(path.allConditions(), owner, collected, budget);
                collectFunctions(path.functions(), owner, collected, budget);
                if (budget.exhausted) {
                    break;
                }
            }
            if (budget.exhausted) {
                break;
            }
        }
        if (!budget.exhausted) {
            for (var child : entrances) {
                collectConditions(child.conditions(), owner(child.modifierSource()), collected, budget);
                if (budget.exhausted) {
                    break;
                }
            }
        }
        for (var entry : (rules == null ? Map.<String, List<LootConditionInfo>>of()
                : rules.scenarioConditions(tableId, host)).entrySet()) {
            if (!entry.getKey().equals(ConditionOption.TABLE))
                mods.put(entry.getKey(), rules.scenarioSourceName(entry.getKey()));
            collectConditions(entry.getValue(), entry.getKey(), collected, budget);
        }
        if (host != null && host.fact(LootContextParams.THIS_ENTITY) != LootHost.Fact.UNBOUND) {
            collected.values().removeIf(condition -> condition.condition().identity().equals(LootHost.PLAYER_CONTEXT));
        }
        if (collected.size() > MAX_CONDITIONS || mods.size() > ScenarioControls.MAX_MODS) {
            budget.exhausted = true;
        }
        if (budget.exhausted && WARNED_BUDGET_TABLES.add(tableId)) {
            Constants.LOG.warn(Constants.LOG_TAG + "Loot scenario options are incomplete: table={} max_nodes={} max_conditions={} max_mods={}",
                    tableId, EXPANSION_NODE_BUDGET, MAX_CONDITIONS, ScenarioControls.MAX_MODS);
        }
        List<ConditionOption> result = collected.entrySet().stream().limit(MAX_CONDITIONS)
                .map(entry -> new ConditionOption(entry.getKey(), entry.getValue().condition(), entry.getValue().owners()))
                .toList();
        return new ConditionPlan(new ScenarioControls(result, mods.size() <= ScenarioControls.MAX_MODS ? mods : Map.of()),
                budget.exhausted);
    }

    private static String owner(@Nullable String source) {
        return source == null ? ConditionOption.TABLE : source;
    }

    private record OwnedCondition(LootConditionInfo condition, Set<String> owners) {}

    /**
     * 根据已校验的条件勾选集合，即时构建供模拟器使用的 {@link SimulationScenario}。
     */
    public static SimulationScenario buildScenario(SimulationInput input,
                                                   List<ConditionOption> issuedConditions,
                                                   TableDefinition table,
                                                    SimulationProfile baseProfile,
                                                    ScenarioWorldConstraints.Selection world) {
        Set<String> enabledSet = Set.copyOf(input.enabledConditions());
        Map<ConditionIdentity, Boolean> outcomes = new LinkedHashMap<>(issuedConditions.size());
        List<LootConditionInfo> assumptions = new ArrayList<>();
        for (ConditionOption option : issuedConditions) {
            if (!option.active(input.disabledMods())) continue;
            boolean enabled = enabledSet.contains(option.id());
            if (!option.inverted()) {
                var controlled = (ConditionSemantics.Controlled) option.condition().semantics();
                Boolean outcome = controlled.outcome(enabled, enabledSet.contains(ConditionOption.negativeId(option.id())));
                if (outcome != null) outcomes.put(option.condition().identity(), outcome);
            }
            if (enabled) {
                assumptions.add(option.condition());
            }
        }

        Set<String> applicableSignatures = new LinkedHashSet<>();
        Set<ResourceLocation> applicableChildren = new LinkedHashSet<>();
        Set<ResourceLocation> childrenWithStaticPath = new LinkedHashSet<>();

        for (ItemDefinition item : table.items()) {
            String storedKey = item.signature().toStoredKey();
            if (item.acquisitionPaths().isEmpty()) {
                applicableSignatures.add(storedKey);
                continue;
            }
            for (LootAcquisitionPath path : item.acquisitionPaths()) {
                if (path.sourceChildTable() != null) {
                    childrenWithStaticPath.add(path.sourceChildTable());
                }
                if (!path.active(input.disabledMods())) continue;
                if (ScenarioConditionEvaluator.areScenarioConditionsSatisfied(path.allConditions(), enabledSet, world)) {
                    applicableSignatures.add(storedKey);
                    if (path.sourceChildTable() != null) {
                        applicableChildren.add(path.sourceChildTable());
                    }
                }
            }
        }
        for (ResourceLocation childTable : table.childTables()) {
            if (!childrenWithStaticPath.contains(childTable)) {
                applicableChildren.add(childTable);
            }
        }
        return new SimulationScenario(
                input.scenarioKey(),
                baseProfile.withConditionOutcomes(outcomes, Map.of()),
                assumptions,
                applicableSignatures,
                applicableChildren,
                input.isBaseline());
    }

    private static void collectConditions(List<LootConditionInfo> conditions, String owner,
                                          Map<String, OwnedCondition> collected,
                                          NodeBudget budget) {
        for (LootConditionInfo condition : conditions) {
            if (budget.exhausted) {
                return;
            }
            ConditionTree.walkLogic(condition, node -> {
                if (budget.exhausted || budget.exceedsNodeBudget()) {
                    return;
                }
                if (ConditionTree.kind(node) != ConditionTree.Kind.LEAF) {
                    return;
                }
                if (!(node.semantics() instanceof ConditionSemantics.Controlled controlled)) {
                    return;
                }
                if (!ConditionIdentity.isStable(node)) {
                    warnUnstableFingerprint(node.conditionType());
                    return;
                }
                String key = ConditionIdentity.of(node).key();
                collected.computeIfAbsent(key, ignored -> new OwnedCondition(node, new LinkedHashSet<>())).owners().add(owner);
                if (controlled.explicit()) {
                    String outside = ConditionOption.negativeId(key);
                    collected.computeIfAbsent(outside, ignored -> new OwnedCondition(node, new LinkedHashSet<>())).owners().add(owner);
                }
            });
        }
    }

    private static void collectFunctions(List<LootFunctionInfo> functions, String owner,
                                         Map<String, OwnedCondition> collected,
                                         NodeBudget budget) {
        for (LootFunctionInfo function : functions) {
            if (budget.exhausted || budget.exceedsNodeBudget()) {
                return;
            }
            if (function.metadata().containsKey(LootFunctionInfo.METADATA_ANALYSIS_INCOMPLETE)) {
                budget.exhausted = true;
                return;
            }
            collectConditions(function.conditions(), owner, collected, budget);
            var premise = ExplorationMapAssumption.condition(function);
            if (premise != null) collectConditions(List.of(premise), owner, collected, budget);
            collectFunctions(function.children(), owner, collected, budget);
        }
    }

    private static void warnUnstableFingerprint(ResourceLocation conditionType) {
        if (WARNED_UNSTABLE_TYPES.add(conditionType)) {
            Constants.LOG.warn(Constants.LOG_TAG + "Loot condition {} has no stable encoding for a scenario override", conditionType);
        }
    }

    private static final class NodeBudget {
        private int nodes;
        private boolean exhausted;

        boolean exceedsNodeBudget() {
            if (++this.nodes > EXPANSION_NODE_BUDGET) {
                this.exhausted = true;
                return true;
            }
            return false;
        }
    }
}
