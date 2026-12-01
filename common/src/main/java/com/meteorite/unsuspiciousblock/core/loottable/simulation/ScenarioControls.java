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
public record ScenarioControls(List<ConditionOption> conditions, Map<String, Component> mods) {
    public static final int MAX_MODS = 256;

    public ScenarioControls {
        conditions = List.copyOf(conditions);
        mods = Collections.unmodifiableMap(new LinkedHashMap<>(mods));
    }

    /** 校验原始选项后生成有效选择，停用来源独占的条件不进入输入。 */
    public Optional<SimulationInput> resolve(List<String> enabled, List<String> disabledMods, ScenarioParams params) {
        Set<String> disabled = new LinkedHashSet<>(disabledMods);
        if (disabled.size() != disabledMods.size() || !mods.keySet().containsAll(disabled)
                || enabled.size() > conditions.size()) return Optional.empty();

        Set<String> requested = new LinkedHashSet<>();
        for (String id : enabled) {
            if (!requested.add(id) || requested.contains(ConditionOption.oppositeId(id))) return Optional.empty();
        }
        var options = conditions.stream().filter(option -> requested.contains(option.id())).toList();
        if (options.size() != requested.size()) return Optional.empty();
        var effective = options.stream().filter(option -> option.active(disabled))
                .filter(option -> option.inverted() || !(option.condition().semantics() instanceof ConditionSemantics.Controlled controlled)
                        || !Boolean.TRUE.equals(controlled.outcome(false, false)))
                .map(ConditionOption::id).toList();
        return Optional.of(new SimulationInput(effective, disabledMods, params));
    }
}
