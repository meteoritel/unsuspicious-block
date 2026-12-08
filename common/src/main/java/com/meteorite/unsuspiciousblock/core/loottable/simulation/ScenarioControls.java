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
    public SimulationInput defaultInput(ScenarioParams params, boolean natural) {
        var environment = natural ? SimulationInput.Environment.NATURAL : SimulationInput.Environment.CONCRETE;
        var defaults = natural ? List.<String>of() : groups.stream()
                .filter(group -> group.active(List.of(), List.of()))
                .map(ExclusiveScenarioGroup::defaultOptionId).toList();
        return new SimulationInput(defaults, List.of(), params, environment);
    }

    /** 校验原始选项后生成有效选择，停用来源独占的条件不进入输入。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params) {
        return resolve(enabled, disabledMods, params, SimulationInput.Environment.ALL);
    }

    /** 按环境口径补齐具体场景的组内默认值，并拒绝组内重复选择。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params,
                                             SimulationInput.Environment environment) {
        Set<String> disabled = new LinkedHashSet<>(disabledMods);
        if (disabled.size() != disabledMods.size() || !mods.keySet().containsAll(disabled)
                || enabled.size() > conditions.size() + groups.size()) return Optional.empty();

        Set<String> requested = new LinkedHashSet<>();
        for (String id : enabled) {
            if (!requested.add(id) || requested.contains(ConditionOption.oppositeId(id))) return Optional.empty();
        }
        var groupSelections = new LinkedHashSet<String>();
        for (var group : groups) {
            var selected = group.options().stream().map(ExclusiveScenarioGroup.Option::id)
                    .filter(requested::remove).toList();
            if (selected.size() > 1) return Optional.empty();
            if (!group.active(disabled, requested)) continue;
            if (!selected.isEmpty()) groupSelections.add(selected.getFirst());
            else if (environment == SimulationInput.Environment.CONCRETE) groupSelections.add(group.defaultOptionId());
        }
        var options = conditions.stream().filter(option -> requested.contains(option.id())).toList();
        if (options.size() != requested.size()) return Optional.empty();
        for (var option : options) {
            if (!option.active(disabled)) continue;
            var controlled = (ConditionSemantics.Controlled) option.condition().semantics();
            if (option.inverted() || !Boolean.TRUE.equals(controlled.outcome(false, false))) {
                groupSelections.add(option.id());
            }
        }
        return Optional.of(new SimulationInput(List.copyOf(groupSelections), disabledMods, params, environment));
    }
}
