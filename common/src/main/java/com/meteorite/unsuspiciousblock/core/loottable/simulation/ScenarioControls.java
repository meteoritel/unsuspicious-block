package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.network.chat.Component;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 本表签发的场景控件及其有效输入投影。 */
public record ScenarioControls(List<ConditionOption> conditions, Map<String, Component> mods,
                               List<ExclusiveScenarioGroup> groups) {
    public static final int MAX_MODS = 256;
    public static final int MAX_GROUPS = 16;
    public static final int MAX_GROUP_OPTIONS = 32;
    public static final int MAX_SELECTIONS = SimulationScenarioPlanner.MAX_CONDITIONS + MAX_GROUPS;

    ScenarioControls(List<ConditionOption> conditions, Map<String, Component> mods) {
        this(conditions, mods, List.of());
    }

    public ScenarioControls {
        conditions = List.copyOf(conditions);
        groups = List.copyOf(groups);
        mods = Collections.unmodifiableMap(new LinkedHashMap<>(mods));
    }

    /** 返回该环境口径下的默认输入。 */
    public SimulationInput defaultInput(ScenarioParams params, boolean natural, ScenarioWorldConstraints world) {
        var environment = natural ? SimulationInput.Environment.NATURAL : SimulationInput.Environment.CONCRETE;
        var defaults = world.completeGroupSelections(this, List.of(), List.of(), environment);
        return new SimulationInput(defaults, List.of(), params, environment);
    }

    /** 规范化已签发选项供分支展示使用，具体环境的世界事实由调用方绑定。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params) {
        return effectiveSelections(enabled, disabledMods, false)
                .map(effective -> new SimulationInput(List.copyOf(effective), disabledMods, params, SimulationInput.Environment.ALL));
    }

    /** 校验签发选项，补齐可达的默认分区，并拒绝显式冲突。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params,
                                             SimulationInput.Environment environment, ScenarioWorldConstraints world) {
        var selections = effectiveSelections(enabled, disabledMods, true);
        if (selections.isEmpty()) return Optional.empty();
        var effective = selections.get();
        var activeGroups = world.completeGroupSelections(this, effective, disabledMods, environment);
        effective.addAll(activeGroups);
        if (world.conflicts(this, effective, disabledMods, environment)) return Optional.empty();
        return Optional.of(new SimulationInput(List.copyOf(effective), disabledMods, params, environment));
    }

    private Optional<Set<String>> effectiveSelections(List<String> enabled, List<String> disabledMods, boolean strictGroups) {
        Set<String> disabled = new LinkedHashSet<>(disabledMods);
        if (disabled.size() != disabledMods.size() || !mods.keySet().containsAll(disabled)
                || enabled.size() > conditions.size() + groups.size()) return Optional.empty();

        Set<String> requested = new LinkedHashSet<>();
        for (String id : enabled) {
            if (!requested.add(id) || requested.contains(ConditionOption.oppositeId(id))) return Optional.empty();
        }
        var effective = new LinkedHashSet<String>();
        for (var group : groups) {
            var selected = group.options().stream().map(ExclusiveScenarioGroup.Option::id)
                    .filter(requested::remove).toList();
            if (selected.isEmpty()) continue;
            if (selected.size() > 1) return Optional.empty();
            if (group.active(disabled, requested)) {
                effective.add(selected.getFirst());
            } else if (strictGroups) {
                return Optional.empty();
            }
        }
        var options = conditions.stream().filter(option -> requested.contains(option.id())).toList();
        if (options.size() != requested.size()) return Optional.empty();
        for (var option : options) {
            if (!option.active(disabled)) continue;
            var controlled = (ConditionSemantics.Controlled) option.condition().semantics();
            if (option.inverted() || !Boolean.TRUE.equals(controlled.outcome(false, false))) {
                effective.add(option.id());
            }
        }
        return Optional.of(effective);
    }
}
