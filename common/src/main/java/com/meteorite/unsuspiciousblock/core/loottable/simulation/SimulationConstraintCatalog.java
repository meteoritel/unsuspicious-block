package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ParameterKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection.ChildEntrance;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 由表内容派生的模拟约束目录：签发可勾选环境条件清单、工具基座、
 * 被引用附魔上限与抽样次数档位，并在按需请求时校验并即时构造执行场景。
 */
public record SimulationConstraintCatalog(
        ScenarioControls controls,
        boolean scenarioBudgetExhausted,
        List<ToolOption> tools,
        boolean toolSelectionAllowed,
        Map<ResourceLocation, Integer> enchantmentMaxLevels,
        List<ChildEntrance> entrances,
        Map<ResourceLocation, LuckGate> childEntryLuckGates,
        Set<ResourceLocation> luckAffectedChildren,
        SimulationProfile baseProfile,
        @Nullable LootTableContextPrior contextPrior,
        ScenarioWorldConstraints worldConstraints) {

    public SimulationConstraintCatalog {
        entrances = List.copyOf(entrances);
        childEntryLuckGates = childEntryLuckGates == null ? Map.of() : Map.copyOf(childEntryLuckGates);
        luckAffectedChildren = luckAffectedChildren == null ? Set.of() : Set.copyOf(luckAffectedChildren);
        tools = List.copyOf(tools);
        enchantmentMaxLevels = Map.copyOf(enchantmentMaxLevels);
        if (tools.isEmpty()) {
            throw new IllegalArgumentException("The base tool list must include the default tool");
        }
    }

    /** 供场景签发和测量身份共用的附魔依赖，包括实际注入条件引用的附魔。 */
    public static Set<ResourceLocation> referencedEnchantments(@Nullable CompiledLootTable compiled,
                                                               List<InjectionEdge> injections) {
        Set<ResourceLocation> enchantments = new LinkedHashSet<>();
        if (compiled != null) enchantments.addAll(compiled.referencedEnchantments());
        for (InjectionEdge edge : injections) {
            for (var condition : edge.conditions()) {
                ConditionTree.walkLogic(condition, leaf -> {
                    if (leaf.semantics() instanceof ConditionSemantics.EnchantedChance chance) {
                        enchantments.add(chance.enchantment());
                    }
                });
            }
        }
        return enchantments;
    }

    /** 根据编译分析与展开结果构建完整的模拟约束目录，包含子表入口幸运门槛与幸运敏感集合。 */
    public static SimulationConstraintCatalog build(LootHost host, SimulationScenarioPlanner.ConditionPlan plan,
                                                    SimulationProfile baseProfile,
                                                    Map<ResourceLocation, String> subtreeTools,
                                                    boolean toolSelectionAllowed,
                                                    Map<ResourceLocation, Integer> enchantmentMaxLevels,
                                                    @Nullable LootTableContextPrior contextPrior,
                                                    LootTableSourceSnapshot sources,
                                                    List<ChildEntrance> entrances,
                                                    Map<ResourceLocation, LuckGate> childEntryLuckGates,
                                                    Set<ResourceLocation> luckAffectedChildren) {
        List<ToolOption> tools = new ArrayList<>(subtreeTools.size() + 1);
        ResourceLocation defaultToolId = baseProfile.toolItemId();
        ToolOption defaultOption = defaultTool(baseProfile);
        tools.add(defaultOption);
        for (Map.Entry<ResourceLocation, String> entry : subtreeTools.entrySet()) {
            String predicate = entry.getValue();
            Component predicateText = predicate == null ? null : Component.literal(predicate);
            if (entry.getKey().equals(defaultToolId)) {
                ToolOption updated = new ToolOption(entry.getKey(), defaultOption.displayName(),
                        predicateText);
                tools.set(0, updated);
                continue;
            }
            ToolOption option = new ToolOption(entry.getKey(),
                    new ItemStack(BuiltInRegistries.ITEM.get(entry.getKey())).getHoverName().copy(),
                    predicateText);
            tools.add(option);
        }
        var captured = ScenarioWorldConstraints.capture(plan.controls(), contextPrior, sources, host);
        return new SimulationConstraintCatalog(captured.controls(), plan.budgetExhausted(),
                tools, toolSelectionAllowed, enchantmentMaxLevels, entrances,
                childEntryLuckGates, luckAffectedChildren, baseProfile, contextPrior, captured.world());
    }

    /**
     * 默认工具基座——与基准输入共用同一份 profile。
     */
    public static ToolOption defaultTool(SimulationProfile baseProfile) {
        ItemStack tool = baseProfile.tool();
        Component name = tool.isEmpty() ? Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.simulation.params.empty_hand") : tool.getHoverName().copy();
        return new ToolOption(baseProfile.toolItemId(), name, null);
    }

    /**
     * 基准参数：默认工具 + 幸运 0 + 基准档位 + 无附魔。
     */
    public ScenarioParams baselineParams() {
        return ScenarioParams.baseline(this.tools.getFirst().id());
    }

    /**
     * 服务端共享基准与客户端首开使用相同的签发默认场景。
     */
    public SimulationInput baselineInput() {
        return controls.defaultInput(baselineParams(), contextPrior != null, worldConstraints);
    }

    /**
     * 构建基准执行场景。
     */
    public SimulationScenario baselineScenario(TableDefinition planningTable) {
        return buildExecutionScenario(baselineInput(), planningTable);
    }

    /**
     * 根据校验后的勾选条件列表即时构建模拟执行场景。
     */
    public SimulationScenario buildExecutionScenario(SimulationInput input, TableDefinition planningTable) {
        return buildExecutionScenario(input, planningTable, baseProfile, worldSelection(input));
    }

    /** 将执行参数与已绑定的世界选择合并到当前调用场景。 */
    public SimulationScenario buildExecutionScenario(SimulationInput input, TableDefinition planningTable,
                                                     SimulationProfile profile, ScenarioWorldConstraints.Selection world) {
        return SimulationScenarioPlanner.buildScenario(input, conditions(), planningTable, entrances,
                profile, world, input.equals(baselineInput()));
    }

    /** 绑定已校验场景的世界读取约束，供目录派生与推荐复用。 */
    public ScenarioWorldConstraints.Selection worldSelection(SimulationInput input) {
        return worldConstraints.selection(controls, input.enabledConditions(), input.disabledMods(), input.environment());
    }

    /**
     * 按 id 取已签发的工具基座；未签发时返回 {@code null}。
     */
    @Nullable
    public ToolOption tool(ResourceLocation toolId) {
        for (ToolOption option : this.tools) {
            if (option.id().equals(toolId)) {
                return option;
            }
        }
        return null;
    }

    /**
     * 客户端可用的旋钮种类。
     */
    public List<ParameterKind> parameterKinds() {
        List<ParameterKind> kinds = new ArrayList<>(4);
        kinds.add(ParameterKind.LUCK);
        if (toolSelectionAllowed) {
            kinds.add(ParameterKind.TOOL);
        }
        if (!this.enchantmentMaxLevels.isEmpty()) {
            kinds.add(ParameterKind.ENCHANT_LEVEL);
        }
        return List.copyOf(kinds);
    }

    /**
     * 校验一份请求是否落在本目录签发的取值范围内。
     * 任一项越权或包含未签发条件 ID 时整体拒绝，不做静默修正。
     */
    public Optional<SimulationInput> resolve(List<String> enabledConditions, ScenarioParams params) {
        return resolve(enabledConditions, List.of(), params);
    }

    /** 校验签发的所有输入维度并返回有效选择。 */
    public Optional<SimulationInput> resolve(List<String> enabledConditions, List<String> disabledMods, ScenarioParams params) {
        return resolve(enabledConditions, disabledMods, params, SimulationInput.Environment.ALL);
    }

    /** 校验场景口径和世界事实与当前表签发的预设。 */
    public Optional<SimulationInput> resolve(List<String> enabledConditions, List<String> disabledMods, ScenarioParams params,
                                             SimulationInput.Environment environment) {
        if (environment == SimulationInput.Environment.NATURAL && contextPrior == null) return Optional.empty();
        if (tool(params.toolId()) == null) {
            return Optional.empty();
        }
        for (Map.Entry<ResourceLocation, Integer> entry : params.toolEnchantments().entrySet()) {
            Integer maxLevel = this.enchantmentMaxLevels.get(entry.getKey());
            if (maxLevel == null || entry.getValue() > maxLevel) {
                return Optional.empty();
            }
        }
        return controls.resolve(enabledConditions, disabledMods, params, environment, worldConstraints);
    }

    /** 返回本表签发的条件。 */
    public List<ConditionOption> conditions() {
        return controls.conditions();
    }

    /**
     * 状态标记用的紧凑描述。
     */
    public String describe() {
        Map<String, Integer> levels = new LinkedHashMap<>();
        this.enchantmentMaxLevels.forEach((id, level) -> levels.put(id.toString(), level));
        return "conditions=" + conditions().size()
                + ",tools=" + this.tools.size() + ",ench=" + levels;
    }
}
