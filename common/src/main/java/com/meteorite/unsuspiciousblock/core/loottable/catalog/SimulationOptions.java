package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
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

    /** 可执行的条件修改及其将取消的其他地点项，保留签发选项的正反向。 */
    public record ConditionChange(Set<String> enabled, List<ConditionOption> replacedLocations) {
        /** 固化当前编辑结果，保留签发与选择顺序供界面使用。 */
        public ConditionChange {
            enabled = Collections.unmodifiableSet(new LinkedHashSet<>(enabled));
            replacedLocations = List.copyOf(replacedLocations);
        }
    }

    /** 返回点击后的勾选，无法切换时返回 {@code null}。 */
    public @Nullable Set<String> cycleCondition(ConditionOption option, Collection<String> enabled,
                                                Collection<String> disabled, Environment environment) {
        var change = cycleConditionChange(option, enabled, disabled, environment);
        return change == null ? null : new LinkedHashSet<>(change.enabled());
    }

    /** 预览下一次点击及地点替换，无法切换时返回 {@code null}。 */
    public @Nullable ConditionChange cycleConditionChange(ConditionOption option, Collection<String> enabled,
                                                          Collection<String> disabled, Environment environment) {
        if (option.inverted() || !option.active(disabled)) return null;
        Set<String> next = new LinkedHashSet<>(enabled);
        option.cycle(next);
        var change = resolveConditionChange(option, enabled, disabled, environment, next);
        if (change != null) return change;
        if (!enabled.contains(option.id()) && !enabled.contains(ConditionOption.negativeId(option.id()))) return null;
        return setCondition(option, enabled, disabled, environment, null);
    }

    /**
     * 定向设置签发的正向条件；{@code value} 为空时撤销显式勾选，
     * 目标状态不可达时返回 {@code null}。
     */
    public @Nullable ConditionChange setCondition(ConditionOption option, Collection<String> enabled,
                                                  Collection<String> disabled, Environment environment,
                                                  @Nullable Boolean value) {
        if (option.inverted() || !option.active(disabled)) return null;
        var controlled = (Controlled) option.condition().semantics();
        Set<String> next = new LinkedHashSet<>(enabled);
        next.remove(option.id());
        next.remove(ConditionOption.negativeId(option.id()));
        if (value != null && !value.equals(controlled.outcome(false, false))) {
            String id = value ? option.id() : ConditionOption.negativeId(option.id());
            if (!value && !controlled.explicit()) return null;
            next.add(id);
        }
        return resolveConditionChange(option, enabled, disabled, environment, next);
    }

    private @Nullable ConditionChange resolveConditionChange(ConditionOption target, Collection<String> enabled,
                                                             Collection<String> disabled, Environment environment,
                                                             Set<String> next) {
        Environment scope = target.location() ? Environment.SPECIFIC : environment;
        if (enabled.containsAll(next) || !worldConflict(next, disabled, scope)) {
            return new ConditionChange(next, List.of());
        }
        if (!target.location()) return null;

        List<ConditionOption> otherLocations = new ArrayList<>();
        String opposite = ConditionOption.negativeId(target.id());
        for (ConditionOption option : conditions()) {
            if (option.location() && option.active(disabled)
                    && !option.id().equals(target.id()) && !option.id().equals(opposite)
                    && next.remove(option.id())) {
                otherLocations.add(option);
            }
        }
        if (worldConflict(next, disabled, scope)) return null;

        // 按签发顺序恢复与新地点相容的勾选，组合冲突也使用同一份世界约束判定。
        List<ConditionOption> replaced = new ArrayList<>();
        for (ConditionOption option : otherLocations) {
            next.add(option.id());
            if (worldConflict(next, disabled, scope)) {
                next.remove(option.id());
                replaced.add(option);
            }
        }
        return new ConditionChange(next, replaced);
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
