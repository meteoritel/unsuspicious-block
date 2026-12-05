package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioControls;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ToolOption;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 每表一次下发的模拟约束：可勾选原子条件清单、工具基座、附魔上限与抽样档位。
 */
public record SimulationOptions(long generation,
                                ScenarioControls controls,
                                List<ToolOption> tools,
                                Map<ResourceLocation, Integer> enchantments,
                                boolean budgetExhausted,
                                boolean toolSelectionAllowed,
                                ScenarioWorldConstraints worldConstraints) {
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
                catalog.toolSelectionAllowed(), catalog.worldConstraints());
    }

    /** 返回该表是否签发了自然生成环境。 */
    public boolean naturalEnvironment() {
        return worldConstraints.naturalEnvironment();
    }

    /** 检查当前参与计算的世界事实是否互斥。 */
    public boolean worldConflict(Collection<String> enabled, Collection<String> disabled, Environment environment) {
        return worldConstraints.conflicts(controls, enabled, disabled, environment);
    }

    /** 绑定有效输入，用同一世界读取约束解释场景分支。 */
    public ScenarioWorldConstraints.Selection worldSelection(SimulationInput input) {
        return worldConstraints.selection(controls, input.enabledConditions(), input.disabledMods(), input.environment());
    }

    /**
     * 返回下一组勾选。未选条件发生冲突时返回 {@code null}，
     * 已选条件的下一状态冲突时可直接撤销该条件。
     */
    public @Nullable Set<String> cycleCondition(ConditionOption option, Collection<String> enabled,
                                                 Collection<String> disabled, Environment environment) {
        Set<String> next = new LinkedHashSet<>(enabled);
        option.cycle(next);
        if (enabled.containsAll(next) || !worldConflict(next, disabled,
                option.location() ? Environment.SPECIFIC : environment)) return next;

        String negative = ConditionOption.negativeId(option.id());
        if (!enabled.contains(option.id()) && !enabled.contains(negative)) return null;
        next.remove(option.id());
        next.remove(negative);
        return next;
    }

    /** 判断重新计入模组后，保留的勾选是否会造成世界事实冲突。 */
    public boolean modConflict(String mod, Collection<String> enabled, Collection<String> disabled,
                               Environment environment) {
        if (!disabled.contains(mod)) return false;
        var included = new LinkedHashSet<>(disabled);
        included.remove(mod);
        return worldConflict(enabled, included, environment);
    }

    /** 返回此表签发的条件。 */
    public List<ConditionOption> conditions() {
        return controls.conditions();
    }

    /** 校验本地选择并裁剪停用条件，生成用于传输的有效输入。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params) {
        return resolve(enabled, disabledMods, params, enabled.isEmpty()
                ? Environment.ALL : Environment.SPECIFIC);
    }

    /** 保留本次选择的明示环境口径。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params,
                                             Environment environment) {
        if (environment == Environment.NATURAL && !naturalEnvironment()) return Optional.empty();
        if (tools.stream().noneMatch(tool -> tool.id().equals(params.toolId()))
                || params.toolEnchantments().entrySet().stream()
                .anyMatch(entry -> entry.getValue() > enchantments.getOrDefault(entry.getKey(), -1))) return Optional.empty();
        return controls.resolve(enabled, disabledMods, params)
                .filter(input -> !worldConflict(input.enabledConditions(), input.disabledMods(), environment))
                .map(input -> new SimulationInput(input.enabledConditions(), input.disabledMods(), params, environment));
    }

    /** 恢复的原始选择保留停用条件，执行输入只包含当代生效的选项。 */
    public record RestoredSelection(SimulationInput selection, SimulationInput input) {}

    /** 按当代签发域恢复偏好。失效的选择先修复，仍无法执行时回到默认场景。 */
    public @Nullable RestoredSelection restore(@Nullable SimulationInput preferred) {
        if (tools.isEmpty()) return null;
        if (preferred != null) {
            var input = resolve(preferred.enabledConditions(), preferred.disabledMods(), preferred.params(), preferred.environment());
            if (input.isPresent()) return new RestoredSelection(preferred, input.get());

            var repaired = repair(preferred);
            input = resolve(repaired.enabledConditions(), repaired.disabledMods(), repaired.params(), repaired.environment());
            if (input.isPresent()) return new RestoredSelection(repaired, input.get());
        }
        var fallback = new SimulationInput(List.of(), List.of(), ScenarioParams.baseline(tools.getFirst().id()),
                naturalEnvironment() ? Environment.NATURAL : Environment.ALL);
        return resolve(fallback.enabledConditions(), fallback.disabledMods(), fallback.params(), fallback.environment())
                .map(input -> new RestoredSelection(fallback, input)).orElse(null);
    }

    private SimulationInput repair(SimulationInput preferred) {
        var mods = preferred.disabledMods().stream().filter(controls.mods()::containsKey).toList();
        var environment = preferred.environment() == Environment.NATURAL && !naturalEnvironment()
                ? Environment.ALL : preferred.environment();
        var conditions = new LinkedHashSet<String>();
        for (ConditionOption option : conditions()) {
            if (!preferred.enabledConditions().contains(option.id())
                    || conditions.contains(ConditionOption.oppositeId(option.id()))) continue;
            conditions.add(option.id());
            if (worldConflict(conditions, mods, environment)) conditions.remove(option.id());
        }
        var params = preferred.params();
        if (tools.stream().noneMatch(tool -> tool.id().equals(preferred.params().toolId()))) {
            params = new ScenarioParams(params.luck(), tools.getFirst().id(), Map.of());
        } else {
            var levels = new LinkedHashMap<>(params.toolEnchantments());
            levels.entrySet().removeIf(entry -> entry.getValue() > enchantments.getOrDefault(entry.getKey(), -1));
            params = new ScenarioParams(params.luck(), params.toolId(), levels);
        }
        return new SimulationInput(List.copyOf(conditions), mods, params, environment);
    }
}
