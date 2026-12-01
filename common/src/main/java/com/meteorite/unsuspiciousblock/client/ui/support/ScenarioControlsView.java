package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;

/** 浮层和场景文档共用的来源分组、状态和操作提示。 */
public final class ScenarioControlsView {
    private ScenarioControlsView() {}

    /** 行没有条件时表示原表标题或一个模组开关。 */
    public record Row(String source, Component title, @Nullable ConditionOption condition) {
        public boolean base() {
            return source.equals(ConditionOption.TABLE);
        }

        public boolean active(Collection<String> disabled) {
            return condition == null ? !disabled.contains(source) : condition.active(disabled);
        }

        public Boolean outcome(Collection<String> enabled, Collection<String> disabled) {
            return condition == null ? active(disabled) : condition.outcome(enabled);
        }

        public Component label(Collection<String> enabled, Collection<String> disabled) {
            if (condition == null) return base() ? title : ScenarioSession.text(
                    active(disabled) ? "scope.included" : "scope.excluded", title);
            var control = (Controlled) condition.condition().semantics();
            if (!control.explicit()) return title;
            return ScenarioSession.text("scope.condition_state", title, state(outcome(enabled, disabled)));
        }

        public List<Component> tooltip(Collection<String> enabled, Collection<String> disabled) {
            if (condition == null) return base() ? List.of() : List.of(
                    title.copy().withStyle(TooltipBuilder.TITLE),
                    ScenarioSession.text("scope.computation_only").copy().withStyle(TooltipBuilder.LABEL));
            List<Component> lines = new ArrayList<>(ScenarioLabel.conditionTooltipLines(condition,
                    Boolean.TRUE.equals(outcome(enabled, disabled))));
            if (!active(disabled)) lines.add(ScenarioSession.text("scope.retained").copy().withStyle(TooltipBuilder.HINT));
            else if (((Controlled) condition.condition().semantics()).explicit())
                lines.add(ScenarioSession.text("scope.cycle").copy().withStyle(TooltipBuilder.HINT));
            return List.copyOf(lines);
        }
    }

    public static Component state(@Nullable Boolean value) {
        return ScenarioSession.text(value == null ? "scope.unspecified" : value ? "scope.true" : "scope.false");
    }

    public static List<Row> rows(SimulationOptions options) {
        var mods = options.controls().mods();
        var groups = new LinkedHashMap<String, List<Row>>();
        groups.put(ConditionOption.TABLE, new ArrayList<>());
        mods.keySet().forEach(source -> groups.put(source, new ArrayList<>()));
        for (ConditionOption option : options.conditions()) {
            if (option.inverted()) continue;
            String source = option.owners().size() == 1 ? option.owners().iterator().next() : ConditionOption.TABLE;
            if (!groups.containsKey(source)) source = ConditionOption.TABLE;
            groups.get(source).add(new Row(source, ScenarioLabel.optionLabel(option), option));
        }
        List<Row> rows = new ArrayList<>();
        groups.forEach((source, choices) -> {
            if (source.equals(ConditionOption.TABLE) && choices.isEmpty()) return;
            Component title = source.equals(ConditionOption.TABLE) ? ScenarioSession.text("scope.table") : mods.get(source);
            rows.add(new Row(source, title, null));
            rows.addAll(choices);
        });
        return List.copyOf(rows);
    }
}
