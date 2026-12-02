package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioControls;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ToolOption;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 每表一次下发的模拟约束：可勾选原子条件清单、工具基座、附魔上限与抽样档位。
 */
public record SimulationOptions(long generation,
                                ScenarioControls controls,
                                List<ToolOption> tools,
                                Map<ResourceLocation, Integer> enchantments,
                                boolean budgetExhausted,
                                boolean toolSelectionAllowed,
                                boolean naturalEnvironment) {
    public SimulationOptions {
        tools = List.copyOf(tools);
        enchantments = Map.copyOf(enchantments);
    }

    /** 由服务端约束目录构造网络同步用的只读选项。 */
    public static SimulationOptions from(long generation, SimulationConstraintCatalog catalog) {
        return new SimulationOptions(
                generation,
                catalog.controls(),
                catalog.tools(),
                catalog.enchantmentMaxLevels(),
                catalog.scenarioBudgetExhausted(),
                catalog.toolSelectionAllowed(), catalog.contextPrior() != null);
    }

    /** 返回此表签发的条件。 */
    public List<ConditionOption> conditions() {
        return controls.conditions();
    }

    /** 校验本地选择并裁剪停用条件，生成用于传输的有效输入。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params) {
        return resolve(enabled, disabledMods, params, enabled.isEmpty()
                ? SimulationInput.Environment.ALL : SimulationInput.Environment.SPECIFIC);
    }

    /** 保留本次选择的明示环境口径。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params,
                                             SimulationInput.Environment environment) {
        if (environment == SimulationInput.Environment.NATURAL && !naturalEnvironment) return Optional.empty();
        if (tools.stream().noneMatch(tool -> tool.id().equals(params.toolId()))
                || params.toolEnchantments().entrySet().stream()
                .anyMatch(entry -> entry.getValue() > enchantments.getOrDefault(entry.getKey(), -1))) return Optional.empty();
        return controls.resolve(enabled, disabledMods, params)
                .map(input -> new SimulationInput(input.enabledConditions(), input.disabledMods(), params, environment));
    }
}
