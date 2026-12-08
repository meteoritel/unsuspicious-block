package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioControls;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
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
import java.util.Objects;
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

    /** 本表的独立单选轴，含每轴签发的默认选项。 */
    public List<ExclusiveScenarioGroup> groups() {
        return controls.groups();
    }

    /** 返回当前来源与玩家前提均启用的地点组，供场景选择界面复用。 */
    public List<ExclusiveScenarioGroup> activeGroups(SimulationInput input) {
        return groups().stream().filter(group -> group.active(input.disabledMods(), input.enabledConditions())).toList();
    }

    /** 在自选场景中按当前生效的维度选项查询已签发群系分区的自然可达性。其他口径视为可达。 */
    public boolean isBiomePartitionReachable(SimulationInput input, String biomeOptionId) {
        if (input.environment() != Environment.CONCRETE) return true;
        for (var group : groups()) {
            if (group.axis() != Axis.DIMENSION || !group.active(input.disabledMods(), input.enabledConditions())) continue;
            String dimensionOptionId = group.selectedOptionId(input).orElseThrow();
            if (!worldConstraints.isBiomePartitionReachable(dimensionOptionId, biomeOptionId)) return false;
        }
        return true;
    }

    /** 使用当前参数构造表的默认场景。 */
    public SimulationInput defaultInput(ScenarioParams params) {
        return controls.defaultInput(params, naturalEnvironment());
    }

    /** 替换单选组的选择，自选场景切换维度时优先联动到该维度可达的群系分区。 */
    public Optional<SimulationInput> selectGroup(SimulationInput input, String groupId, String optionId) {
        var activeGroups = activeGroups(input);
        for (var group : activeGroups) {
            if (!group.id().equals(groupId) || group.options().stream().noneMatch(option -> option.id().equals(optionId))) continue;
            var ids = new LinkedHashSet<>(input.enabledConditions());
            group.options().forEach(option -> ids.remove(option.id()));
            ids.add(optionId);
            if (input.environment() == Environment.CONCRETE && group.axis() == Axis.DIMENSION
                    && !group.selectedOptionId(input).orElseThrow().equals(optionId)) {
                coupleBiomePartitions(input, activeGroups, optionId, ids);
            }
            var edited = new SimulationInput(List.copyOf(ids), input.disabledMods(), input.params(), Environment.CONCRETE);
            return resolve(edited.enabledConditions(), edited.disabledMods(), edited.params(), edited.environment())
                    .map(effective -> withGroups(edited, effective));
        }
        return Optional.empty();
    }

    private void coupleBiomePartitions(SimulationInput input, List<ExclusiveScenarioGroup> groups,
                                       String dimensionOptionId, Set<String> ids) {
        for (var group : groups) {
            if (group.axis() != Axis.BIOME) continue;
            String current = group.selectedOptionId(input).orElseThrow();
            if (worldConstraints.isBiomePartitionReachable(dimensionOptionId, current)) continue;
            worldConstraints.preferredReachableBiomePartition(dimensionOptionId, group).ifPresent(replacement -> {
                ids.remove(current);
                ids.add(replacement);
            });
        }
    }

    /** 切换环境口径，归还前一具体场景的组内约束或补齐新场景的默认成员。 */
    public SimulationInput withEnvironment(SimulationInput input, Environment environment) {
        var ids = new LinkedHashSet<>(input.enabledConditions());
        groups().forEach(group -> group.options().forEach(option -> ids.remove(option.id())));
        if (environment == Environment.CONCRETE) {
            for (var group : activeGroups(input)) {
                ids.add(group.selectedOptionId(input).orElse(group.defaultOptionId()));
            }
        } else {
            if (environment == Environment.NATURAL) {
                conditions().stream().filter(ConditionOption::location).map(ConditionOption::id).forEach(ids::remove);
            }
        }
        return new SimulationInput(List.copyOf(ids), input.disabledMods(), input.params(), environment);
    }

    /** 检查当前参与计算的世界事实是否互斥。 */
    public boolean worldConflict(Collection<String> enabled, Collection<String> disabled, Environment environment) {
        return worldConstraints.conflicts(controls, enabled, disabled, environment);
    }

    /** 绑定场景输入，供前提和分支共用世界读取约束。 */
    public Selection worldSelection(SimulationInput input) {
        return worldConstraints.selection(controls, input.enabledConditions(), input.disabledMods(), input.environment());
    }

    /** 判断撤销本项覆盖后，当前环境能否保留未知真值。 */
    public boolean conditionCanBeUnset(ConditionOption option, SimulationInput input, Selection world) {
        if (input.environment() == Environment.CONCRETE) return false;
        var enabled = input.enabledConditions();
        if (!option.hasOverride(enabled)) return option.outcome(enabled, input.environment(), world) == null;
        return conditionOutcome(option, withoutCondition(option, enabled), input.disabledMods(), input.environment()) == null;
    }

    /** 可执行的条件修改及其将取消的其他地点项，保留签发选项的正反向。 */
    public record ConditionChange(Set<String> enabled, List<ConditionOption> replacedLocations) {
        /** 固化当前编辑结果，保留签发与选择顺序供界面使用。 */
        public ConditionChange {
            enabled = Collections.unmodifiableSet(new LinkedHashSet<>(enabled));
            replacedLocations = List.copyOf(replacedLocations);
        }
    }

    /** 按当前世界真值预览下一次点击及地点替换，无法切换时返回 {@code null}。 */
    public @Nullable ConditionChange cycleConditionChange(ConditionOption option, Collection<String> enabled,
                                                          Collection<String> disabled, Environment environment) {
        return cycleConditionChange(option, enabled, disabled, environment,
                worldConstraints.selection(controls, enabled, disabled, environment));
    }

    /** 复用与当前输入绑定的世界选域，预览下一次有效切换。 */
    public @Nullable ConditionChange cycleConditionChange(ConditionOption option, Collection<String> enabled,
                                                          Collection<String> disabled, Environment environment,
                                                          Selection world) {
        if (option.inverted() || !option.active(disabled)) return null;
        Boolean current = option.outcome(enabled, environment, world);
        Boolean target = !Boolean.TRUE.equals(current);
        Environment scope = conditionEnvironment(option, environment);
        var reset = option.hasOverride(enabled) ? setCondition(option, enabled, disabled, environment, null) : null;
        Boolean resetOutcome = reset == null ? current : conditionOutcome(option, reset.enabled(), disabled, scope);
        boolean resetChangesOutcome = !Objects.equals(current, resetOutcome);
        boolean returnsToUnset = Boolean.FALSE.equals(current) && resetOutcome == null;
        // 仅在撤销会改变真值时经过默认状态，具体场景的代表地点可能仍给出同一真值。
        if (resetChangesOutcome && (target.equals(resetOutcome) || returnsToUnset)) {
            return reset;
        }

        var change = cycleTo(option, enabled, disabled, environment, scope, target);
        if (change != null) return change;
        if (resetChangesOutcome) return reset;
        return current == null ? cycleTo(option, enabled, disabled, environment, scope, Boolean.FALSE) : null;
    }

    private @Nullable ConditionChange cycleTo(ConditionOption option, Collection<String> enabled,
                                              Collection<String> disabled, Environment environment,
                                              Environment scope, Boolean target) {
        var change = setCondition(option, enabled, disabled, environment, target);
        if (change == null || change.enabled().size() == enabled.size() && change.enabled().containsAll(enabled)) return null;
        return target.equals(conditionOutcome(option, change.enabled(), disabled, scope)) ? change : null;
    }

    private @Nullable Boolean conditionOutcome(ConditionOption option, Collection<String> enabled,
                                               Collection<String> disabled, Environment environment) {
        if (!worldConstraints.constrains(option)) return option.outcome(enabled, environment);
        return option.outcome(enabled, environment, worldConstraints.selection(controls, enabled, disabled, environment));
    }

    private static Set<String> withoutCondition(ConditionOption option, Collection<String> enabled) {
        Set<String> next = new LinkedHashSet<>(enabled);
        next.remove(option.id());
        next.remove(ConditionOption.negativeId(option.id()));
        return next;
    }

    private void removeInactiveGroupSelections(Set<String> enabled, Collection<String> disabled) {
        for (var group : groups()) {
            if (group.active(disabled, enabled)) continue;
            group.options().stream().map(ExclusiveScenarioGroup.Option::id).forEach(enabled::remove);
        }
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
        Set<String> next = withoutCondition(option, enabled);
        Boolean preset = environment == Environment.CONCRETE && !worldConstraints.constrains(option)
                ? option.outcome(Set.of(), environment) : controlled.outcome(false, false);
        if (value != null && !value.equals(preset)) {
            String id = value ? option.id() : ConditionOption.negativeId(option.id());
            if (!value && !controlled.explicit()) return null;
            next.add(id);
        }
        return resolveConditionChange(option, enabled, disabled, environment, next);
    }

    private @Nullable ConditionChange resolveConditionChange(ConditionOption target, Collection<String> enabled,
                                                             Collection<String> disabled, Environment environment,
                                                             Set<String> next) {
        Environment scope = conditionEnvironment(target, environment);
        removeInactiveGroupSelections(next, disabled);
        if (enabled.containsAll(next) || !worldConflict(next, disabled, scope)) {
            return new ConditionChange(next, List.of());
        }
        if (!worldConstraints.constrains(target)) return null;

        List<ConditionOption> otherLocations = new ArrayList<>();
        String opposite = ConditionOption.negativeId(target.id());
        for (ConditionOption option : conditions()) {
            if (worldConstraints.constrains(option) && option.active(disabled)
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

    /** 编辑地点条件时从自然生成口径切入具体场景。 */
    public Environment conditionEnvironment(ConditionOption option, Environment environment) {
        return option.location() && environment == Environment.NATURAL ? Environment.CONCRETE : environment;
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
        return resolve(enabled, disabledMods, params, Environment.ALL);
    }

    /** 保留本次选择的明示环境口径。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params,
                                             Environment environment) {
        if (environment == Environment.NATURAL && !naturalEnvironment()) return Optional.empty();
        if (tools.stream().noneMatch(tool -> tool.id().equals(params.toolId()))
                || params.toolEnchantments().entrySet().stream()
                .anyMatch(entry -> entry.getValue() > enchantments.getOrDefault(entry.getKey(), -1))) return Optional.empty();
        return controls.resolve(enabled, disabledMods, params, environment)
                .filter(input -> !worldConflict(input.enabledConditions(), input.disabledMods(), environment));
    }

    /** 恢复的原始选择保留停用条件，执行输入只包含当代生效的选项。 */
    public record RestoredSelection(SimulationInput selection, SimulationInput input) {}

    /** 按当代签发域恢复偏好。失效的选择先修复，仍无法执行时回到默认场景。 */
    public @Nullable RestoredSelection restore(@Nullable SimulationInput preferred) {
        if (tools.isEmpty()) return null;
        if (preferred != null) {
            var input = resolve(preferred.enabledConditions(), preferred.disabledMods(), preferred.params(), preferred.environment());
            if (input.isPresent()) return new RestoredSelection(withGroups(preferred, input.get()), input.get());

            var repaired = repair(preferred);
            input = resolve(repaired.enabledConditions(), repaired.disabledMods(), repaired.params(), repaired.environment());
            if (input.isPresent()) return new RestoredSelection(withGroups(repaired, input.get()), input.get());
        }
        var fallback = defaultInput(ScenarioParams.baseline(tools.getFirst().id()));
        return resolve(fallback.enabledConditions(), fallback.disabledMods(), fallback.params(), fallback.environment())
                .map(input -> new RestoredSelection(fallback, input)).orElse(null);
    }

    private SimulationInput withGroups(SimulationInput selection, SimulationInput effective) {
        var ids = new LinkedHashSet<>(selection.enabledConditions());
        groups().forEach(group -> group.options().forEach(option -> ids.remove(option.id())));
        if (selection.environment() == Environment.CONCRETE) {
            for (var group : activeGroups(selection)) {
                group.options().stream().map(ExclusiveScenarioGroup.Option::id)
                        .filter(effective.enabledConditions()::contains).forEach(ids::add);
            }
        }
        return new SimulationInput(List.copyOf(ids), selection.disabledMods(), selection.params(), selection.environment());
    }

    private SimulationInput repair(SimulationInput preferred) {
        var mods = preferred.disabledMods().stream().filter(controls.mods()::containsKey).toList();
        var environment = preferred.environment() == Environment.NATURAL && !naturalEnvironment()
                ? Environment.CONCRETE : preferred.environment();
        var conditions = new LinkedHashSet<String>();
        var repairBase = new SimulationInput(preferred.enabledConditions(), mods, preferred.params(), environment);
        for (var group : activeGroups(repairBase)) {
            group.options().stream().map(ExclusiveScenarioGroup.Option::id)
                    .filter(preferred.enabledConditions()::contains).findFirst().ifPresent(conditions::add);
        }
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
