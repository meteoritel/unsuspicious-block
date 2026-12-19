package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Option;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** 浮层、顶栏与场景文档共用的来源分组、稳定排序、图标状态、模组影响聚合与操作提示。 */
public final class ScenarioControlsView {
    private static final UiTextScheme TEXT_COLORS = UnsuspiciousUiTheme.PARCHMENT.textScheme();
    private static final String CONDITION_PREFIX = "screen.unsuspiciousblock.archaeology_journal.condition.";
    private static final String DIMENSION_KEY = CONDITION_PREFIX + "location_check_dimension";
    private static final String BIOMES_KEY = CONDITION_PREFIX + "location_check_biomes";
    private static final int MAX_TOOLTIP_PARTITION_MEMBERS = 16;
    private static final int PARTITION_TOOLTIP_PREVIEW_LIMIT = 6;

    private ScenarioControlsView() {
    }

    /** 同一输入下的行真值与交互能力，供图标、文字和操作提示共用。 */
    public record ConditionState(@Nullable Boolean outcome, boolean threeState, boolean showOutcome,
                                 boolean active, boolean conflict, boolean canReset) {}

    /** 同一场景输入下的单选状态，供行样式、提示和交互共用。 */
    public record GroupChoiceState(boolean selected, boolean disabled) {
        /** 返回当前状态对应的图标；未选中且硬约束不可选时使用锁定图标。 */
        public UiIcon icon() {
            if (selected) return UiAtlas.RADIO_SELECTED;
            return disabled ? UiAtlas.icon(UiAtlas.Icon.DISABLED) : UiAtlas.RADIO_UNSELECTED;
        }

        /** 选中项使用界面的选中色，硬约束不可选项使用淡化禁用色。 */
        public int nameColor(int selectedColor) {
            if (selected) return selectedColor;
            return disabled ? JournalTextColors.DISABLED : TEXT_COLORS.body();
        }
    }

    /**
     * 按来源模组聚合后的影响摘要，供顶栏与场景页「模组联动」共享消费。
     *
     * @param modId           模组命名空间
     * @param displayName     玩家可读的模组展示名
     * @param impacts         该模组对当前表可能产生的改动类型集合
     * @param worldDependent  是否包含依赖实时世界状态或进度的规则
     * @param excludedRuleIds 参考基线未计入的规则 ID（供 F3+H 高级提示展示）
     * @param modeledRuleIds  已纳入计算的规则 ID（供 F3+H 高级提示展示）
     * @param declarations    数据包声明来源和数值
     */
    public record ModSummary(String modId, Component displayName, Set<ModifierNotice.Impact> impacts,
                             boolean worldDependent, List<ResourceLocation> excludedRuleIds,
                             List<ResourceLocation> modeledRuleIds, List<Component> declarations) {
        public ModSummary {
            impacts = Set.copyOf(impacts);
            excludedRuleIds = List.copyOf(excludedRuleIds);
            modeledRuleIds = List.copyOf(modeledRuleIds);
            declarations = List.copyOf(declarations);
        }

        /** 是否存在未计入参考基线的动态/特殊规则。 */
        public boolean hasExcludedBaseline() {
            return !excludedRuleIds.isEmpty();
        }

        /** 合并后的单句玩家可读影响描述（如「可能增减掉落」）。 */
        public Component impactText() {
            if (impacts.size() == 1) {
                return ScenarioSession.text(impactShortKey(impacts.iterator().next()));
            }
            if (impacts.contains(ModifierNotice.Impact.ADD) && impacts.contains(ModifierNotice.Impact.REMOVE)
                    && !impacts.contains(ModifierNotice.Impact.REPLACE)) {
                return ScenarioSession.text("modifiers.impact_short.add_remove");
            }
            return ScenarioSession.text("modifiers.impact_short.may_change");
        }
    }

    /**
     * 单条场景控制行：无条件时表示原表标题或一个模组分组头/开关，有条件时表示归属该分组的原子条件。
     *
     * @param source      来源键（{@link ConditionOption#TABLE} 或模组命名空间）
     * @param title       分组或条件主名称
     * @param condition   关联的原子条件；分组标题与模组开关行为 {@code null}
     */
    public record Row(String source, Component title, @Nullable ConditionOption condition) {
        /** 判断本行是否属于原表。 */
        public boolean base() {
            return source.equals(ConditionOption.TABLE);
        }

        /** 判断当前模组范围是否计入本行。 */
        public boolean active(Collection<String> disabled) {
            return condition == null ? !disabled.contains(source) : condition.active(disabled);
        }

        /** 统一计算行的显示状态与可用动作。 */
        public ConditionState state(SimulationOptions options, SimulationInput input, Selection world) {
            boolean active = active(input.disabledMods());
            if (condition == null) return new ConditionState(active, false, false, active, false, false);
            boolean threeState = threeState(options, input, world);
            boolean conflict = active && options.cycleConditionChange(condition,
                    input.enabledConditions(), input.disabledMods(), input.environment(), world) == null;
            boolean canReset = canReset(input);
            return new ConditionState(outcome(input, world), threeState,
                    threeState || options.worldConstraints().constrains(condition), active, conflict, canReset);
        }

        /** 返回分组的启用状态或条件真值，未指定的条件保留 {@code null}。 */
        public @Nullable Boolean outcome(SimulationInput input, Selection world) {
            if (condition == null) {
                return active(input.disabledMods());
            }
            return condition.outcome(input.enabledConditions(), input.environment(), world);
        }

        /** 返回该行的常态交互图标；原表标题行无图标返回 {@code null}。 */
        public @Nullable UiIcon icon(ConditionState current) {
            if (condition == null) {
                return base() ? null : current.active() ? UiAtlas.TOGGLE_ON : UiAtlas.TOGGLE_OFF;
            }
            Boolean value = current.outcome();
            if (!current.threeState()) {
                return UiAtlas.icon(Boolean.TRUE.equals(value)
                        ? UiAtlas.Icon.CHECKBOX_CHECKED : UiAtlas.Icon.CHECKBOX_UNCHECKED);
            }
            if (value == null) {
                return UiAtlas.TRISTATE_UNSET;
            }
            return value ? UiAtlas.icon(UiAtlas.Icon.CHECKBOX_CHECKED) : UiAtlas.TRISTATE_FALSE;
        }

        /** 为世界约束和三态前提显示紧凑状态。 */
        public @Nullable Component statusBadge(ConditionState current) {
            if (condition == null) {
                return base() ? null : ScenarioSession.text(current.active()
                        ? "scope.state_included" : "scope.state_excluded");
            }
            return current.showOutcome() ? ScenarioControlsView.state(current.outcome()) : null;
        }

        /** 羊皮纸浅底下的主名称文字色。 */
        public int nameColor(ConditionState current) {
            if (!current.active() || current.conflict() && !current.showOutcome()) return TEXT_COLORS.hint();
            if (condition == null) return TEXT_COLORS.title();
            Boolean value = current.outcome();
            if (Boolean.TRUE.equals(value)) return JournalTextColors.COMPLETED;
            if (current.showOutcome() && Boolean.FALSE.equals(value)) return JournalTextColors.SEVERE;
            return TEXT_COLORS.body();
        }

        /** 羊皮纸浅底下的右侧状态短词语义色。 */
        public int statusColor(ConditionState current) {
            if (!current.active()) return TEXT_COLORS.hint();
            if (condition == null) return JournalTextColors.COMPLETED;
            Boolean value = current.outcome();
            if (value == null) return TEXT_COLORS.label();
            return value ? JournalTextColors.COMPLETED : JournalTextColors.SEVERE;
        }

        /**
         * 场景文档行使用的分段着色标签：默认「不限」、已满足条件与已启用模组仅使用图标和颜色，
         * 依靠行首统一图标与颜色表达，减少狭窄书页上的不必要折行。
         */
        public Component styledLabel(ConditionState current) {
            int nameColor = nameColor(current);
            MutableComponent result = title.copy().withStyle(style -> style.withColor(nameColor));
            if (current.threeState() && Boolean.FALSE.equals(current.outcome())) {
                result.append(Component.literal(" · ").withStyle(style -> style.withColor(TEXT_COLORS.hint())))
                        .append(ScenarioControlsView.state(false).copy().withStyle(style -> style.withColor(statusColor(current))));
            }
            return result;
        }

        /** 只有撤销本项后仍可能未知的条件具有第三态。 */
        public boolean threeState(SimulationOptions options, SimulationInput input, Selection world) {
            return condition != null && options.conditionCanBeUnset(condition, input, world);
        }

        /** 当前行有参与计算的显式选择时才提供单项复位。 */
        public boolean canReset(SimulationInput input) {
            return condition != null && active(input.disabledMods()) && condition.hasOverride(input.enabledConditions());
        }

        /** 独立前提的提示，复位说明仅用于支持右键复位的入口。 */
        public List<Component> tooltip(ConditionState current, boolean supportsReset) {
            if (condition == null) return List.of();
            List<Component> lines = new ArrayList<>(
                    ScenarioLabel.conditionTooltipLines(condition, current.outcome(), current.showOutcome()));
            if (current.conflict()) {
                lines.add(ScenarioSession.text("scope.location_conflict_state")
                        .copy().withStyle(TooltipBuilder.LABEL));
            }
            if (condition.condition().semantics() instanceof Controlled(var mode) && mode == Controlled.Control.PLAYER_CONTEXT) {
                var hint = Component.translatable(CONDITION_PREFIX + "mod_requires_player_hint")
                        .withStyle(TooltipBuilder.HINT);
                lines.addAll(ClientTooltipBridge.splitLines(hint, TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
            }
            if (supportsReset && current.canReset()) lines.add(ScenarioLabel.rightClickResetHint());
            return List.copyOf(lines);
        }
    }

    /** 按当前输入筛选参与展示的单选组，并沿用统一的物理轴顺序。 */
    public static List<ExclusiveScenarioGroup> activeGroups(SimulationOptions options, SimulationInput input) {
        return options.activeGroups(input).stream().sorted(Comparator.comparing(ExclusiveScenarioGroup::axis)).toList();
    }

    /** 供滚动列表、书页和侧栏共用的单选顺序。 */
    public static List<Option> groupChoices(ExclusiveScenarioGroup group) {
        return group.options().stream().sorted(Comparator.comparing(option -> !option.id().equals(group.defaultOptionId())))
                .toList();
    }

    /** 自然生成地的维度与群系由只读摘要呈现。 */
    public static Optional<String> selectedGroupOptionId(ExclusiveScenarioGroup group, SimulationInput input) {
        boolean location = group.axis() == Axis.DIMENSION || group.axis() == Axis.BIOME;
        return location && input.environment() == Environment.NATURAL
                ? Optional.empty() : group.selectedOptionId(input);
    }

    /** 判断选项是否为当前组的生效成员。 */
    public static boolean selected(ExclusiveScenarioGroup group, Option option, SimulationInput input) {
        return selectedGroupOptionId(group, input).filter(option.id()::equals).isPresent();
    }

    /** 基于当前输入确定选中状态与自选场景的群系硬约束状态。 */
    public static GroupChoiceState groupChoiceState(SimulationOptions options, ExclusiveScenarioGroup group,
                                                    Option option, SimulationInput input) {
        boolean disabled = group.axis() == Axis.BIOME && !options.isBiomePartitionReachable(input, option.id());
        return new GroupChoiceState(selected(group, option, input), disabled);
    }

    /** 选项的暗底富提示：依次展示标题、带语义图标的分区成员，并以分隔线隔离锁定原因。 */
    public static UiRichTooltipSpec groupTooltipSpec(SimulationOptions options, ExclusiveScenarioGroup group,
                                                     Option option, GroupChoiceState state) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        var title = ScenarioLabel.groupOptionLabel(options, group, option).copy().withStyle(TooltipBuilder.TITLE);
        spec.line(title);

        Component members = groupMemberDetails(options, group, option);
        if (members != null) {
            UiIcon axisIcon = group.axis() == Axis.BIOME ? UiAtlas.TT_BIOME
                    : group.axis() == Axis.DIMENSION ? UiAtlas.TT_DIMENSION : null;
            int textIndent = axisIcon != null ? UiAtlas.ICON_SIZE + 3 : 0;
            Component header = ScenarioSession.text("groups.members_header").copy().withStyle(TooltipBuilder.LABEL);
            if (axisIcon != null) {
                spec.iconLine(axisIcon, header, 0, false);
            } else {
                spec.line(header);
            }
            spec.line(members.copy().withStyle(TooltipBuilder.BODY), textIndent, false);
        }

        if (state.disabled()) {
            spec.divider();
            var reason = ScenarioSession.text("groups.unusual_dimension_biome_hint").copy()
                    .withStyle(TooltipBuilder.NEGATIVE);
            spec.iconLine(UiAtlas.STATUS_BLOCKED, reason, 0, false);
        }
        return spec.build();
    }

    /** 选项的暗底纯文本提示：供只接受文本列表的文档行使用，与富提示共享同一层级和语义色。 */
    public static List<Component> groupTooltip(SimulationOptions options, ExclusiveScenarioGroup group, Option option,
                                               GroupChoiceState state) {
        List<Component> lines = new ArrayList<>();
        var title = ScenarioLabel.groupOptionLabel(options, group, option).copy().withStyle(TooltipBuilder.TITLE);
        lines.addAll(ClientTooltipBridge.splitLines(title, TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
        lines.addAll(groupTooltipDetails(options, group, option));
        if (state.disabled()) {
            lines.add(CommonComponents.EMPTY);
            var reason = Component.literal("⚠ ").withStyle(TooltipBuilder.NEGATIVE)
                    .append(ScenarioSession.text("groups.unusual_dimension_biome_hint").copy()
                            .withStyle(TooltipBuilder.NEGATIVE));
            lines.addAll(ClientTooltipBridge.splitLines(reason, TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
        }
        return List.copyOf(lines);
    }

    static List<Component> groupTooltipDetails(SimulationOptions options, ExclusiveScenarioGroup group, Option option) {
        Component details = groupMemberDetails(options, group, option);
        if (details == null) return List.of();
        List<Component> lines = new ArrayList<>();
        lines.add(ScenarioSession.text("groups.members_header").copy().withStyle(TooltipBuilder.LABEL));
        lines.addAll(ClientTooltipBridge.splitLines(details.copy().withStyle(TooltipBuilder.BODY),
                TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
        return List.copyOf(lines);
    }

    private static @Nullable Component groupMemberDetails(SimulationOptions options, ExclusiveScenarioGroup group,
                                                          Option option) {
        if (group.axis() != Axis.DIMENSION && group.axis() != Axis.BIOME) return null;
        List<Component> members = ScenarioLabel.partitionMemberLabels(options, group, option);
        if (members.size() <= 1) return null;

        if (members.size() > MAX_TOOLTIP_PARTITION_MEMBERS) {
            Component representatives = ScenarioLabel.joinPartitionMemberLabels(
                    members.subList(0, PARTITION_TOOLTIP_PREVIEW_LIMIT));
            return ScenarioSession.text("groups.members_summary", members.size(), representatives);
        }
        return ScenarioLabel.joinPartitionMemberLabels(members);
    }

    /**
     * 构建模组开关的统一暗底 Tooltip（含模组名、计入状态、聚合影响摘要与可选 F3+H 规则 ID）。
     */
    public static List<Component> modToggleTooltip(Component modName, boolean included, boolean conflict,
                                                   @Nullable ModSummary summary, boolean advanced) {
        List<Component> lines = new ArrayList<>();
        lines.add(modName.copy().withStyle(TooltipBuilder.TITLE));
        if (conflict) {
            lines.add(ScenarioSession.text("scope.mod_conflict").copy().withStyle(TooltipBuilder.NEGATIVE));
        } else {
            lines.add(ScenarioSession.text(included ? "scope.state_included" : "scope.state_excluded")
                    .copy().withStyle(included ? TooltipBuilder.POSITIVE : TooltipBuilder.LABEL));
        }
        if (summary != null) {
            lines.add(summary.impactText().copy().withStyle(TooltipBuilder.LABEL));
            if (summary.hasExcludedBaseline()) {
                lines.add(ScenarioSession.text("modifiers.dynamic_mod_hint").copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC));
            }
            appendRuleDetails(lines, summary, advanced);
        }
        if (!conflict) {
            lines.add(ScenarioSession.text(included ? "scope.mod_tooltip_included" : "scope.mod_tooltip_excluded")
                    .copy().withStyle(TooltipBuilder.HINT));
        }
        return List.copyOf(lines);
    }

    /**
     * 构建只读外部模组规则（无独立开关）的统一暗底 Tooltip。
     */
    public static List<Component> modNoticeTooltip(ModSummary summary, boolean advanced) {
        List<Component> lines = new ArrayList<>();
        lines.add(summary.displayName().copy().withStyle(TooltipBuilder.TITLE));
        lines.add(summary.impactText().copy().withStyle(TooltipBuilder.LABEL));
        if (summary.hasExcludedBaseline()) {
            lines.add(ScenarioSession.text("modifiers.dynamic_mod_hint").copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC));
        } else if (summary.worldDependent()) {
            lines.add(ScenarioSession.text("modifiers.world_fact_hint").copy().withStyle(TooltipBuilder.LABEL));
        }
        appendRuleDetails(lines, summary, advanced);
        return List.copyOf(lines);
    }

    private static void appendRuleDetails(List<Component> lines, ModSummary summary, boolean advanced) {
        if (!advanced) return;
        summary.declarations().forEach(detail -> lines.add(detail.copy().withStyle(TooltipBuilder.LABEL)));

        if (!summary.excludedRuleIds().isEmpty()) {
            lines.add(ScenarioSession.text("modifiers.excluded_assumptions_header").copy().withStyle(TooltipBuilder.HINT));
            for (ResourceLocation ruleId : summary.excludedRuleIds()) {
                lines.add(Component.literal("  • " + ruleId).withStyle(TooltipBuilder.HINT));
            }
        }
        if (!summary.modeledRuleIds().isEmpty()) {
            lines.add(ScenarioSession.text("modifiers.modeled_header").copy().withStyle(TooltipBuilder.HINT));
            for (ResourceLocation ruleId : summary.modeledRuleIds()) {
                lines.add(Component.literal("  • " + ruleId).withStyle(TooltipBuilder.HINT));
            }
        }
    }

    /** 计算失败展示实际原因；查询失败仍可直接发起计算。 */
    public static List<Component> calculationTooltip(ScenarioSession.CalculationState state) {
        var status = state.status();
        if (state instanceof ScenarioSession.Failed(var reason)) {
            return List.of(ScenarioSession.text("failure." + reason).copy().withStyle(TooltipBuilder.NEGATIVE),
                    ScenarioSession.text(status.actionKey()).copy().withStyle(TooltipBuilder.HINT));
        }
        var message = ScenarioSession.text(status == ScenarioSession.Status.CACHED ? "cached_hint" : status.key())
                .copy().withStyle(TooltipBuilder.LABEL);
        return status.canCalculate() ? List.of(message,
                ScenarioSession.text(status.actionKey()).copy().withStyle(TooltipBuilder.HINT)) : List.of(message);
    }

    /** 来源键由调用归属决定，与本地化名称无关。 */
    public record ModifierRowKey(String ownerId) {}

    /** 书页与宽屏按同一权限决定开关、冲突标记和来源入口。 */
    public enum ModifierAccess { TOGGLE, CONFLICT, READ_ONLY }

    /** 同一来源只占一行。只读来源和冲突开关均可查阅归因。 */
    public record ModifierRow(ModifierRowKey key, Component label, UiIcon icon, int color,
                              ModifierAccess access, List<Component> tooltip, List<String> removed, List<Row> conditions) {
        /** 只有当前选择允许更改的模拟来源才提供开关。 */
        public boolean canToggle() {
            return access == ModifierAccess.TOGGLE;
        }
    }

    /** 模组行和分支卡片共用同一套控制权限。 */
    public static boolean canToggleMod(ScenarioTableSnapshot snapshot, SimulationOptions options, String owner) {
        var choice = snapshot.choice();
        return options.controls().mods().containsKey(owner)
                && !options.modConflict(owner, choice.conditions(), choice.disabledMods(), choice.environment());
    }

    /** 按开关顺序展示可控来源，再补齐仅有通知或已发现移除证据的来源。 */
    public static List<ModifierRow> modifierRows(ScenarioTableSnapshot snapshot, SimulationOptions options,
                                                 List<Row> rows, boolean advanced) {
        var sources = Modifiers.current(snapshot);
        var controls = options.controls().mods();
        var conditions = new LinkedHashMap<String, List<Row>>();
        for (Row row : rows) {
            if (!row.base() && row.condition() != null) {
                conditions.computeIfAbsent(row.source(), ignored -> new ArrayList<>()).add(row);
            }
        }
        var result = new ArrayList<ModifierRow>();
        for (var entry : controls.entrySet()) {
            String owner = entry.getKey();
            boolean active = !snapshot.choice().disabledMods().contains(owner);
            boolean allowed = canToggleMod(snapshot, options, owner);
            var summary = sources.summaries().get(owner);
            var icon = !allowed ? UiAtlas.icon(UiAtlas.Icon.DISABLED) : active ? UiAtlas.TOGGLE_ON : UiAtlas.TOGGLE_OFF;
            int color = active && allowed ? TEXT_COLORS.title() : TEXT_COLORS.hint();
            var label = entry.getValue().copy();
            if (!allowed || !active) {
                appendSuffix(label, ScenarioSession.text(!allowed ? "scope.mod_conflict_short" : "scope.state_excluded"),
                        TEXT_COLORS.hint());
            } else if (summary != null && summary.hasExcludedBaseline()) {
                appendSuffix(label, ScenarioSession.text("modifiers.dynamic_tag"), JournalTextColors.PROB_PROBABILISTIC);
            } else if (summary != null) {
                appendSuffix(label, summary.impactText(), TEXT_COLORS.label());
            }
            result.add(new ModifierRow(new ModifierRowKey(owner), label, icon, color,
                    allowed ? ModifierAccess.TOGGLE : ModifierAccess.CONFLICT,
                    modToggleTooltip(entry.getValue(), active, !allowed, summary, advanced),
                    sources.removedItems().getOrDefault(owner, List.of()),
                    active ? List.copyOf(conditions.getOrDefault(owner, List.of())) : List.of()));
        }
        for (var summary : sources.summaries().values()) {
            String owner = summary.modId();
            if (controls.containsKey(owner)) continue;
            var label = summary.displayName().copy();
            appendSuffix(label, summary.impactText(), TEXT_COLORS.label());
            if (summary.hasExcludedBaseline()) {
                appendSuffix(label, ScenarioSession.text("modifiers.dynamic_tag"), JournalTextColors.PROB_PROBABILISTIC);
            }
            result.add(new ModifierRow(new ModifierRowKey(owner), label, UiAtlas.icon(UiAtlas.Icon.CHILD_BADGE),
                    TEXT_COLORS.body(), ModifierAccess.READ_ONLY, modNoticeTooltip(summary, advanced),
                    sources.removedItems().getOrDefault(owner, List.of()), List.of()));
        }
        return List.copyOf(result);
    }

    private static void appendSuffix(MutableComponent label, Component text, int color) {
        label.append(Component.literal(" · ").withStyle(style -> style.withColor(TEXT_COLORS.hint())))
                .append(text.copy().withStyle(style -> style.withColor(color)));
    }

    /** 同一调用、同一输入下的可见模组信息，只有已提交的场景可以提供动态证据。 */
    public record Modifiers(Map<String, ModSummary> summaries, Map<String, List<String>> removedItems,
                            boolean hasBaseline, Set<ResourceLocation> excludedRules) {
        /** 普通页和工作台共用当前测量与已发现移除清单。 */
        public static Modifiers current(ScenarioTableSnapshot snapshot) {
            return project(snapshot, snapshot.measurement(), snapshot.removedItemsByOwner());
        }

        /** 返回已知且包含未计入参考基线规则的来源展示名，跳过无法归因的占位项。 */
        public List<Component> excludedBaselineSources() {
            List<Component> names = new ArrayList<>();
            for (ModSummary summary : summaries.values()) {
                if (summary.hasExcludedBaseline() && !UNKNOWN_OWNER.equals(summary.modId())) {
                    names.add(summary.displayName());
                }
            }
            return List.copyOf(names);
        }

        /** 正在编辑的新输入仅显示静态规则。 */
        public static Modifiers draft(ScenarioTableSnapshot snapshot, String draftKey) {
            if (snapshot.inputKey().equals(draftKey)) {
                return current(snapshot);
            }
            return project(snapshot, null, Map.of());
        }

        private static Modifiers project(ScenarioTableSnapshot snapshot, @Nullable ScenarioMeasurementDelta reading,
                                         Map<String, List<String>> removedItems) {
            var rules = new LinkedHashSet<ResourceLocation>();
            boolean hasBaseline = false;
            if (reading != null && snapshot.descriptor().ref().address().mode().runsModifiers()) {
                for (Probability chance : reading.displayProbabilities()) {
                    if (chance instanceof Probability.Baseline baseline) {
                        hasBaseline = true;
                        rules.addAll(baseline.excludedRules());
                    }
                }
            }
            var controls = Objects.requireNonNull(snapshot.descriptor().options()).controls().mods();
            var summaries = summarizeModifiers(snapshot.modifierNotices(), rules, controls, removedItems.keySet());
            return new Modifiers(summaries, removedItems, hasBaseline, Set.copyOf(rules));
        }
    }

    private static final String UNKNOWN_OWNER = "?";

    private static Map<String, ModSummary> summarizeModifiers(ModifierNotice.Summary modifiers,
                                                              Set<ResourceLocation> excludedBaselineRules,
                                                              Map<String, Component> controlMods,
                                                              Set<String> removalOwners) {
        record Accumulator(Component name, EnumSet<ModifierNotice.Impact> impacts, boolean[] worldDependent,
                           Set<ResourceLocation> excludedIds, Set<ResourceLocation> modeledIds,
                           Set<Component> declarations) {
            Accumulator(Component name) {
                this(name, EnumSet.noneOf(ModifierNotice.Impact.class), new boolean[1], new LinkedHashSet<>(),
                        new LinkedHashSet<>(), new LinkedHashSet<>());
            }
        }
        Map<String, Accumulator> grouped = new LinkedHashMap<>();
        Set<ResourceLocation> attributed = new LinkedHashSet<>();
        for (ModifierNotice notice : modifiers.notices()) {
            if (!attributed.add(notice.id())) {
                continue;
            }
            String modId = notice.owner();
            Component name = resolveModDisplayName(modId, notice.source(), controlMods);
            Accumulator acc = grouped.computeIfAbsent(modId, ignored -> new Accumulator(name));
            for (var condition : notice.conditions()) {
                if (condition.metadata().containsKey(ModifierNotice.DECLARATION_METADATA)) {
                    acc.declarations().add(condition.description());
                }
            }
            acc.impacts().add(notice.impact());
            acc.worldDependent()[0] |= notice.worldDependent();
            if (excludedBaselineRules.contains(notice.id())) {
                acc.excludedIds().add(notice.id());
            } else if (!notice.incomplete()) {
                acc.modeledIds().add(notice.id());
            }
        }
        for (ResourceLocation ruleId : excludedBaselineRules) {
            if (!attributed.contains(ruleId)) {
                Accumulator unknown = grouped.computeIfAbsent(UNKNOWN_OWNER,
                        ignored -> new Accumulator(ScenarioSession.text("modifiers.unknown_owner")));
                unknown.excludedIds().add(ruleId);
            }
        }
        for (String owner : removalOwners) {
            var source = grouped.computeIfAbsent(owner,
                    id -> new Accumulator(resolveModDisplayName(id, null, controlMods)));
            source.impacts().add(ModifierNotice.Impact.REMOVE);
        }
        Map<String, ModSummary> result = new LinkedHashMap<>();
        grouped.forEach((modId, acc) -> result.put(modId, new ModSummary(
                modId, acc.name(), acc.impacts(), acc.worldDependent()[0],
                List.copyOf(acc.excludedIds()), List.copyOf(acc.modeledIds()),
                List.copyOf(acc.declarations()))));
        return Collections.unmodifiableMap(result);
    }

    /** 解析外部来源对应的玩家可读模组名。 */
    public static Component resolveModDisplayName(String modId, @Nullable Component noticeSource,
                                                  Map<String, Component> controlMods) {
        Component controlled = controlMods.get(modId);
        if (controlled != null && !controlled.getString().isBlank()) {
            return controlled;
        }
        if (noticeSource != null && !noticeSource.getString().isBlank()) {
            return noticeSource;
        }
        if ("minecraft".equals(modId) || Services.PLATFORM.isModLoaded(modId)) {
            String name = Services.PLATFORM.getModDisplayName(modId);
            if (!name.isBlank()) {
                return Component.literal(name);
            }
        }
        String humanized = LootReadableFormat.humanizePath(modId);
        return Component.literal(humanized.isBlank() ? modId : humanized);
    }

    private static String impactShortKey(ModifierNotice.Impact impact) {
        return switch (impact) {
            case ADD -> "modifiers.impact_short.add";
            case REMOVE -> "modifiers.impact_short.remove";
            case REPLACE -> "modifiers.impact_short.replace";
            case MAY_CHANGE -> "modifiers.impact_short.may_change";
        };
    }

    /** 格式化三态前提的简短状态。 */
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

    /** 判断是否偏离默认环境、单选项、独立条件或模组范围。 */
    public static boolean hasCustomSelection(SimulationOptions options, SimulationInput input) {
        var defaults = options.defaultInput(input.params());
        return input.environment() != defaults.environment()
                || !input.disabledMods().isEmpty()
                || !input.enabledConditions().equals(defaults.enabledConditions());
    }

    /** 仅标记改变条件自身默认值的显式选择，代表地点与自然生成地的推导值属于基线。 */
    public static boolean isModified(ConditionOption option, SimulationInput input) {
        if (option.inverted() || !option.active(input.disabledMods())) return false;
        return !Objects.equals(option.outcome(input.enabledConditions()), option.outcome(List.of()));
    }

    /** 仅在有自然生成预设时提供切换入口。 */
    public static boolean hasEnvironmentSelector(SimulationOptions options) {
        return options.naturalEnvironment();
    }

    /** 自然生成地优先展示，便于定位表的默认预设。 */
    public static List<Environment> environmentOrder() {
        return List.of(Environment.NATURAL, Environment.CONCRETE);
    }

    /** 返回环境模式的玩家短名。 */
    public static MutableComponent environmentLabel(Environment environment) {
        return ScenarioSession.text(switch (environment) {
            case NATURAL -> "environment.natural";
            case CONCRETE -> "environment.concrete";
            case ALL -> "environment.all";
        }).copy();
    }

    /** 自然生成模式在界面上用只读地点摘要展示。 */
    public static @Nullable Component environmentCaption(SimulationOptions options, Environment environment) {
        return environment == Environment.NATURAL ? ScenarioLabel.naturalLocationLabel(options, true) : null;
    }

    /** 暗底提示保留自然生成地的完整维度与群系名称。 */
    public static List<Component> environmentTooltip(SimulationOptions options, Environment environment) {
        List<Component> places = environment == Environment.NATURAL
                ? ScenarioLabel.naturalLocationLines(options, false) : List.of();
        List<Component> lines = new ArrayList<>();
        if (places.isEmpty()) {
            lines.add(environmentLabel(environment).withStyle(TooltipBuilder.TITLE));
        } else {
            for (Component place : places) {
                lines.addAll(ClientTooltipBridge.splitLines(place.copy().withStyle(TooltipBuilder.BODY),
                        TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
            }
        }
        if (environment == Environment.NATURAL) {
            var hint = ScenarioSession.text("environment.natural_hint").copy().withStyle(TooltipBuilder.HINT);
            lines.addAll(ClientTooltipBridge.splitLines(hint, TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
        }
        return List.copyOf(lines);
    }

    /** 按来源分组返回完整行模型（含模组开关行与组内稳定排序的条件行），供场景详情页使用。 */
    public static List<Row> rows(SimulationOptions options) {
        Map<String, List<ConditionOption>> groups = groupOptions(options);
        var mods = options.controls().mods();
        List<Row> rows = new ArrayList<>();
        groups.forEach((source, choices) -> {
            if (source.equals(ConditionOption.TABLE) && choices.isEmpty()) return;
            Component title = source.equals(ConditionOption.TABLE) ? ScenarioSession.text("scope.table") : mods.get(source);
            rows.add(new Row(source, title, null));
            appendSortedConditions(rows, source, choices);
        });
        return List.copyOf(rows);
    }

    /**
     * 供条件浮层展示当前参与计算的原表和模组条件，切换地点口径时保留同一组可编辑条件。
     */
    public static List<Row> activeConditionRows(SimulationOptions options, Collection<String> disabledMods) {
        Map<String, List<ConditionOption>> groups = groupOptions(options);
        var mods = options.controls().mods();
        Map<String, List<ConditionOption>> visibleGroups = new LinkedHashMap<>();
        groups.forEach((source, choices) -> {
            if (!source.equals(ConditionOption.TABLE) && disabledMods.contains(source)) return;
            if (choices.isEmpty()) return;
            visibleGroups.put(source, choices);
        });
        boolean showHeaders = !options.groups().isEmpty() || !mods.isEmpty();
        List<Row> rows = new ArrayList<>();
        visibleGroups.forEach((source, choices) -> {
            if (showHeaders) {
                Component title = source.equals(ConditionOption.TABLE)
                        ? ScenarioSession.text("scope.table") : mods.get(source);
                rows.add(new Row(source, title, null));
            }
            appendSortedConditions(rows, source, choices);
        });
        return List.copyOf(rows);
    }

    private static Map<String, List<ConditionOption>> groupOptions(SimulationOptions options) {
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
        return groups;
    }

    private static void appendSortedConditions(List<Row> target, String source, List<ConditionOption> choices) {
        List<ConditionOption> sorted = new ArrayList<>(choices);
        sorted.sort(Comparator.comparingInt(ScenarioControlsView::conditionSortBucket));
        for (ConditionOption option : sorted) {
            target.add(new Row(source, ScenarioLabel.optionLabel(option), option));
        }
    }

    /** 稳定语义排序：非地点前提 → 维度 → 群系 → 其他地点/结构，点击状态切换不改变行序。 */
    private static int conditionSortBucket(ConditionOption option) {
        if (!option.location()) {
            return 0;
        }
        String key = primaryTranslationKey(option.condition());
        if (DIMENSION_KEY.equals(key)) {
            return 1;
        }
        if (BIOMES_KEY.equals(key)) {
            return 2;
        }
        return 3;
    }

    private static String primaryTranslationKey(ConditionPresentation condition) {
        ConditionPresentation target = condition.displayChildren().size() == 1
                ? condition.displayChildren().getFirst() : condition;
        if (target.description().getContents() instanceof TranslatableContents contents) {
            return contents.getKey();
        }
        return "";
    }
}
