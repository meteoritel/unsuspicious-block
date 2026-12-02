package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** 浮层和场景文档共用的来源分组、状态、语义着色与操作提示。 */
public final class ScenarioControlsView {
    private static final String CONDITION_PREFIX = "screen.unsuspiciousblock.archaeology_journal.condition.";

    private ScenarioControlsView() {}

    /**
     * 单条场景控制行：无条件时表示原表标题或一个模组开关，有条件时表示归属该分组的原子条件。
     *
     * @param source      来源键（{@link ConditionOption#TABLE} 或模组命名空间）
     * @param title       分组或条件主名称
     * @param condition   关联的原子条件；分组标题与模组开关行为 {@code null}
     * @param lastInGroup 是否为所属分组内的最后一条子条件（供浮层绘制树形连接线）
     */
    public record Row(String source, Component title, @Nullable ConditionOption condition, boolean lastInGroup) {
        public boolean base() {
            return source.equals(ConditionOption.TABLE);
        }

        public boolean active(Collection<String> disabled) {
            return condition == null ? !disabled.contains(source) : condition.active(disabled);
        }

        public boolean explicit() {
            return condition != null && ((Controlled) condition.condition().semantics()).explicit();
        }

        /** 判断这行的下一步操作是否与当前地点选择互斥。 */
        public boolean conflicts(SimulationOptions options, Collection<String> enabled, Collection<String> disabled,
                                 Environment environment) {
            if (condition == null) return options.modConflict(source, enabled, disabled, environment);
            return active(disabled) && condition.location() && options.cycleCondition(condition, enabled, disabled) == null;
        }

        /** 返回分组的启用状态或条件真值，未指定的条件保留 {@code null}。 */
        public @Nullable Boolean outcome(Collection<String> enabled, Collection<String> disabled) {
            if (condition == null) {
                return active(disabled);
            }
            return condition.outcome(enabled);
        }

        /** 返回该行的状态图标；原表标题行无图标返回 {@code null}。 */
        public @Nullable UiAtlas.Icon icon(Collection<String> enabled, Collection<String> disabled) {
            if (condition == null) {
                return base() ? null : active(disabled) ? UiAtlas.Icon.CHECKBOX_CHECKED : UiAtlas.Icon.CHECKBOX_UNCHECKED;
            }
            Boolean value = outcome(enabled, disabled);
            if (!explicit()) {
                return Boolean.TRUE.equals(value) ? UiAtlas.Icon.CHECKBOX_CHECKED : UiAtlas.Icon.CHECKBOX_UNCHECKED;
            }
            if (value == null) return UiAtlas.Icon.HELP;
            return value ? UiAtlas.Icon.CHECKBOX_CHECKED : UiAtlas.Icon.DISABLED;
        }

        /** 返回右侧/尾部的紧凑状态短词；原表标题与二态环境条件无需后缀返回 {@code null}。 */
        public @Nullable Component statusBadge(Collection<String> enabled, Collection<String> disabled) {
            if (condition == null) {
                return base() ? null : ScenarioSession.text(active(disabled) ? "scope.state_included" : "scope.state_excluded");
            }
            return explicit() ? state(outcome(enabled, disabled)) : null;
        }

        /** 羊皮纸浅底下的主名称文字色。 */
        public int nameColor(Collection<String> enabled, Collection<String> disabled) {
            if (!active(disabled)) return UiTextScheme.PARCHMENT.hint();
            if (condition == null) return UiTextScheme.PARCHMENT.title();
            if (!explicit() && Boolean.TRUE.equals(outcome(enabled, disabled))) return JournalTextColors.COMPLETED;
            return UiTextScheme.PARCHMENT.body();
        }

        /** 羊皮纸浅底下的右侧状态短词语义色。 */
        public int statusColor(Collection<String> enabled, Collection<String> disabled) {
            if (!active(disabled)) return UiTextScheme.PARCHMENT.hint();
            if (condition == null) return JournalTextColors.COMPLETED;
            Boolean value = outcome(enabled, disabled);
            if (value == null) return JournalTextColors.PROB_PROBABILISTIC;
            return value ? JournalTextColors.COMPLETED : JournalTextColors.SEVERE;
        }

        /** 场景文档行使用的分段着色标签（名称主色 + 语义状态短词）。 */
        public Component styledLabel(Collection<String> enabled, Collection<String> disabled, boolean conflict) {
            int nameColor = conflict ? UiTextScheme.PARCHMENT.hint() : nameColor(enabled, disabled);
            MutableComponent result = title.copy().withStyle(style -> style.withColor(nameColor));
            Component badge = conflict ? ScenarioSession.text("scope.location_conflict_short") : statusBadge(enabled, disabled);
            if (badge != null) {
                int statusColor = conflict ? UiTextScheme.PARCHMENT.hint() : statusColor(enabled, disabled);
                result.append(Component.literal(" · ").withStyle(style -> style.withColor(UiTextScheme.PARCHMENT.hint())))
                        .append(badge.copy().withStyle(style -> style.withColor(statusColor)));
            }
            return result;
        }

        public List<Component> tooltip(Collection<String> enabled, Collection<String> disabled, boolean conflict) {
            if (condition == null) {
                if (base()) return List.of();
                boolean included = active(disabled);
                if (conflict) {
                    return List.of(title.copy().withStyle(TooltipBuilder.TITLE),
                            ScenarioSession.text("scope.location_conflict").copy().withStyle(TooltipBuilder.HINT));
                }
                return List.of(
                        title.copy().withStyle(TooltipBuilder.TITLE),
                        ScenarioSession.text(included ? "scope.mod_tooltip_included" : "scope.mod_tooltip_excluded")
                                .copy().withStyle(included ? TooltipBuilder.POSITIVE : TooltipBuilder.LABEL),
                        ScenarioSession.text("scope.computation_only").copy().withStyle(TooltipBuilder.HINT)
                );
            }
            boolean isActive = active(disabled);
            Boolean value = outcome(enabled, disabled);
            List<Component> lines = new ArrayList<>(ScenarioLabel.conditionTooltipLines(condition, value, explicit()));
            if (conflict) {
                lines.add(ScenarioSession.text("scope.location_conflict").copy().withStyle(TooltipBuilder.HINT));
            } else if (!isActive) {
                lines.add(ScenarioSession.text("scope.retained").copy().withStyle(TooltipBuilder.HINT));
            } else if (explicit()) {
                lines.add(ScenarioSession.text("scope.cycle").copy().withStyle(TooltipBuilder.HINT));
            }
            return List.copyOf(lines);
        }
    }

    public static Component state(@Nullable Boolean value) {
        return ScenarioSession.text(value == null ? "scope.unspecified" : value ? "scope.true" : "scope.false");
    }

    /** 统计签发选项中的唯一逻辑条件数（排除内部反向占位项）。 */
    public static int uniqueConditionCount(SimulationOptions options) {
        int count = 0;
        for (ConditionOption option : options.conditions()) {
            if (!option.inverted()) count++;
        }
        return count;
    }

    /** 统计当前活跃且结果偏离默认值的唯一逻辑条件数。 */
    public static int modifiedConditionCount(SimulationOptions options, Collection<String> enabled,
                                             Collection<String> disabled) {
        int count = 0;
        for (ConditionOption option : options.conditions()) {
            if (isModified(option, enabled, disabled)) count++;
        }
        return count;
    }

    /** 判断当前是否偏离默认场景（含修改条件或排除外部模组）。 */
    public static boolean hasCustomSelection(SimulationOptions options, Collection<String> enabled,
                                             Collection<String> disabled) {
        return !disabled.isEmpty() || modifiedConditionCount(options, enabled, disabled) > 0;
    }

    /** 判断当前是否偏离表默认环境口径、条件勾选或模组范围。 */
    public static boolean hasCustomSelection(SimulationOptions options, Collection<String> enabled,
                                             Collection<String> disabled, Environment environment) {
        Environment defaultEnvironment = options.naturalEnvironment() ? Environment.NATURAL : Environment.ALL;
        return environment != defaultEnvironment || hasCustomSelection(options, enabled, disabled);
    }

    /** 判断单条正向逻辑条件是否活跃且偏离默认真值。 */
    public static boolean isModified(ConditionOption option, Collection<String> enabled, Collection<String> disabled) {
        if (option.inverted() || !option.active(disabled)) return false;
        Controlled controlled = (Controlled) option.condition().semantics();
        return !Objects.equals(option.outcome(enabled), controlled.outcome(false, false));
    }

    /** 返回唯一一条偏离默认条件的紧凑短标签；不存在或超过一条时返回 {@code null}。 */
    public static @Nullable Component singleModifiedLabel(SimulationOptions options, Collection<String> enabled,
                                                          Collection<String> disabled) {
        ConditionOption found = null;
        for (ConditionOption option : options.conditions()) {
            if (!isModified(option, enabled, disabled)) continue;
            if (found != null) return null;
            found = option;
        }
        if (found == null) return null;
        Boolean value = found.outcome(enabled);
        Component base = ScenarioLabel.plainOptionLabel(found);
        if (Boolean.FALSE.equals(value)) {
            return Component.translatable(CONDITION_PREFIX + "op.not").append(base);
        }
        if (value == null) {
            return ScenarioSession.text("scope.condition_state", base, state(null));
        }
        return base;
    }

    public static List<Row> rows(SimulationOptions options) {
        var mods = options.controls().mods();
        var groups = new LinkedHashMap<String, List<ConditionOption>>();
        groups.put(ConditionOption.TABLE, new ArrayList<>());
        mods.keySet().forEach(source -> groups.put(source, new ArrayList<>()));
        for (ConditionOption option : options.conditions()) {
            if (option.inverted()) continue;
            String source = option.owners().size() == 1 ? option.owners().iterator().next() : ConditionOption.TABLE;
            if (!groups.containsKey(source)) source = ConditionOption.TABLE;
            groups.get(source).add(option);
        }
        List<Row> rows = new ArrayList<>();
        groups.forEach((source, choices) -> {
            if (source.equals(ConditionOption.TABLE) && choices.isEmpty()) return;
            Component title = source.equals(ConditionOption.TABLE) ? ScenarioSession.text("scope.table") : mods.get(source);
            rows.add(new Row(source, title, null, choices.isEmpty()));
            for (int index = 0; index < choices.size(); index++) {
                ConditionOption option = choices.get(index);
                rows.add(new Row(source, ScenarioLabel.optionLabel(option), option, index == choices.size() - 1));
            }
        });
        return List.copyOf(rows);
    }
}
