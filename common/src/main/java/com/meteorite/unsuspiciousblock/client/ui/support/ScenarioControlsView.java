package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 浮层、顶栏与场景文档共用的来源分组、稳定排序、图标状态、模组影响聚合与操作提示。 */
public final class ScenarioControlsView {
    private static final String CONDITION_PREFIX = "screen.unsuspiciousblock.archaeology_journal.condition.";
    private static final String DIMENSION_KEY = CONDITION_PREFIX + "location_check_dimension";
    private static final String BIOMES_KEY = CONDITION_PREFIX + "location_check_biomes";

    private ScenarioControlsView() {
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
     * @param diagnostics     当前表的规则分析缺口（供 F3+H 高级提示展示）
     */
    public record ModSummary(String modId, Component displayName, Set<ModifierNotice.Impact> impacts,
                             boolean worldDependent, List<ResourceLocation> excludedRuleIds,
                             List<ResourceLocation> modeledRuleIds, List<Component> declarations,
                             List<Component> diagnostics) {
        public ModSummary {
            impacts = Set.copyOf(impacts);
            excludedRuleIds = List.copyOf(excludedRuleIds);
            modeledRuleIds = List.copyOf(modeledRuleIds);
            declarations = List.copyOf(declarations);
            diagnostics = List.copyOf(diagnostics);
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

        /** 带模组名的单行影响摘要（如「Relics：可能增减掉落」）。 */
        public Component namedImpact() {
            return ScenarioSession.text("modifiers.named_impact", displayName, impactText());
        }
    }

    /**
     * 单条场景控制行：无条件时表示原表标题或一个模组分组头/开关，有条件时表示归属该分组的原子条件。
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

        /** 判断这行的下一步操作是否无法通过替换已选地点执行。 */
        public boolean conflicts(SimulationOptions options, Collection<String> enabled, Collection<String> disabled,
                                 Environment environment) {
            if (condition == null) return options.modConflict(source, enabled, disabled, environment);
            return active(disabled) && options.cycleConditionChange(condition, enabled, disabled, environment) == null;
        }

        /** 返回分组的启用状态或条件真值，未指定的条件保留 {@code null}。 */
        public @Nullable Boolean outcome(Collection<String> enabled, Collection<String> disabled) {
            if (condition == null) {
                return active(disabled);
            }
            return condition.outcome(enabled);
        }

        /** 返回该行的状态图标（互斥冲突时统一回落为闭合锁）；原表标题行无图标返回 {@code null}。 */
        public @Nullable UiIcon displayIcon(Collection<String> enabled, Collection<String> disabled, boolean conflict) {
            if (conflict) {
                return UiAtlas.icon(UiAtlas.Icon.DISABLED);
            }
            return icon(enabled, disabled);
        }

        /** 返回该行的常态交互图标；原表标题行无图标返回 {@code null}。 */
        public @Nullable UiIcon icon(Collection<String> enabled, Collection<String> disabled) {
            if (condition == null) {
                return base() ? null : active(disabled) ? UiAtlas.TOGGLE_ON : UiAtlas.TOGGLE_OFF;
            }
            Boolean value = outcome(enabled, disabled);
            if (!explicit()) {
                return UiAtlas.icon(Boolean.TRUE.equals(value)
                        ? UiAtlas.Icon.CHECKBOX_CHECKED : UiAtlas.Icon.CHECKBOX_UNCHECKED);
            }
            if (value == null) {
                return UiAtlas.TRISTATE_UNSET;
            }
            return value ? UiAtlas.icon(UiAtlas.Icon.CHECKBOX_CHECKED) : UiAtlas.TRISTATE_FALSE;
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
            Boolean value = outcome(enabled, disabled);
            if (Boolean.TRUE.equals(value)) return JournalTextColors.COMPLETED;
            if (explicit() && Boolean.FALSE.equals(value)) return JournalTextColors.SEVERE;
            return UiTextScheme.PARCHMENT.body();
        }

        /** 羊皮纸浅底下的右侧状态短词语义色。 */
        public int statusColor(Collection<String> enabled, Collection<String> disabled) {
            if (!active(disabled)) return UiTextScheme.PARCHMENT.hint();
            if (condition == null) return JournalTextColors.COMPLETED;
            Boolean value = outcome(enabled, disabled);
            if (value == null) return UiTextScheme.PARCHMENT.label();
            return value ? JournalTextColors.COMPLETED : JournalTextColors.SEVERE;
        }

        /**
         * 场景文档行使用的分段着色标签：默认「不限」、已满足条件与已启用模组仅使用图标和颜色，
         * 依靠行首统一图标与颜色表达，减少狭窄书页上的不必要折行。
         */
        public Component styledLabel(Collection<String> enabled, Collection<String> disabled, boolean conflict) {
            int nameColor = conflict ? UiTextScheme.PARCHMENT.hint() : nameColor(enabled, disabled);
            MutableComponent result = title.copy().withStyle(style -> style.withColor(nameColor));
            Component badge = compactDocumentBadge(enabled, disabled, conflict);
            if (badge != null) {
                int statusColor = conflict ? UiTextScheme.PARCHMENT.hint() : statusColor(enabled, disabled);
                result.append(Component.literal(" · ").withStyle(style -> style.withColor(UiTextScheme.PARCHMENT.hint())))
                        .append(badge.copy().withStyle(style -> style.withColor(statusColor)));
            }
            return result;
        }

        private @Nullable Component compactDocumentBadge(Collection<String> enabled, Collection<String> disabled,
                                                         boolean conflict) {
            if (conflict) {
                return ScenarioSession.text("scope.location_conflict_short");
            }
            if (condition == null) {
                return base() || active(disabled) ? null : ScenarioSession.text("scope.state_excluded");
            }
            if (!explicit()) {
                return null;
            }
            return Boolean.FALSE.equals(outcome(enabled, disabled)) ? state(Boolean.FALSE) : null;
        }

        /** 返回行提示，包含下一次点击将替换的地点短名。 */
        public List<Component> tooltip(SimulationOptions options, Collection<String> enabled,
                                       Collection<String> disabled, Environment environment, boolean conflict) {
            if (condition == null) {
                if (base()) return List.of();
                return modToggleTooltip(title, active(disabled), conflict, null, false);
            }
            boolean isActive = active(disabled);
            Boolean value = outcome(enabled, disabled);
            List<Component> lines = new ArrayList<>(ScenarioLabel.conditionTooltipLines(condition, value, explicit(), conflict));
            if (conflict) {
                lines.add(ScenarioSession.text("scope.location_conflict").copy().withStyle(TooltipBuilder.HINT));
            } else if (!isActive) {
                lines.add(ScenarioSession.text("scope.retained").copy().withStyle(TooltipBuilder.HINT));
            } else if (explicit()) {
                lines.add(ScenarioSession.text("scope.cycle").copy().withStyle(TooltipBuilder.HINT));
            }
            if (isActive && !conflict && condition.location()) {
                var change = options.cycleConditionChange(condition, enabled, disabled, environment);
                if (change != null && !change.replacedLocations().isEmpty()) {
                    MutableComponent names = Component.empty();
                    for (ConditionOption replaced : change.replacedLocations()) {
                        if (!names.getSiblings().isEmpty()) names.append(" · ");
                        names.append(ScenarioLabel.shortOptionLabel(replaced));
                    }
                    lines.addAll(ClientTooltipBridge.splitLines(
                            ScenarioSession.text("scope.replace_conflict", names).copy().withStyle(TooltipBuilder.HINT),
                            TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
                }
            }
            return List.copyOf(lines);
        }
    }

    /**
     * 构建模组开关的统一暗底 Tooltip（含模组名、计入状态、聚合影响摘要与可选 F3+H 规则 ID）。
     */
    public static List<Component> modToggleTooltip(Component modName, boolean included, boolean conflict,
                                                   @Nullable ModSummary summary, boolean advanced) {
        List<Component> lines = new ArrayList<>();
        lines.add(modName.copy().withStyle(TooltipBuilder.TITLE));
        lines.add(ScenarioSession.text(included ? "scope.mod_tooltip_included" : "scope.mod_tooltip_excluded")
                .copy().withStyle(included ? TooltipBuilder.POSITIVE : TooltipBuilder.LABEL));
        if (conflict) lines.add(ScenarioSession.text("scope.location_conflict").copy().withStyle(TooltipBuilder.NEGATIVE));
        if (summary != null) {
            lines.add(summary.impactText().copy().withStyle(TooltipBuilder.LABEL));
            if (summary.hasExcludedBaseline()) {
                lines.add(ScenarioSession.text("modifiers.dynamic_mod_hint").copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC));
            }
            appendRuleDetails(lines, summary, advanced);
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
        summary.declarations().forEach(detail -> lines.add(detail.copy().withStyle(TooltipBuilder.LABEL)));
        if (!advanced) return;
        summary.diagnostics().forEach(detail -> lines.add(detail.copy().withStyle(TooltipBuilder.HINT)));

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

    /** 检查当前测值中是否存在带星标的参考基线概率。 */
    public static boolean hasBaselineProbability(@Nullable CatalogTableDto result) {
        if (result == null) return false;
        return result.items().stream().anyMatch(item -> item.probability() instanceof Probability.Baseline)
                || result.childProbabilities().stream().anyMatch(child -> child.probability() instanceof Probability.Baseline)
                || result.sourceGroups().values().stream().anyMatch(Probability.Baseline.class::isInstance);
    }

    /** 汇总当前测值中被参考基线略过的全部外部规则 ID。 */
    public static Set<ResourceLocation> collectBaselineExcludedRules(@Nullable CatalogTableDto result) {
        if (result == null) return Set.of();
        Set<ResourceLocation> rules = new LinkedHashSet<>();
        for (var item : result.items()) {
            if (item.probability() instanceof Probability.Baseline baseline) {
                rules.addAll(baseline.excludedRules());
            }
        }
        for (var child : result.childProbabilities()) {
            if (child.probability() instanceof Probability.Baseline baseline) {
                rules.addAll(baseline.excludedRules());
            }
        }
        for (var probability : result.sourceGroups().values()) {
            if (probability instanceof Probability.Baseline baseline) {
                rules.addAll(baseline.excludedRules());
            }
        }
        return Set.copyOf(rules);
    }

    /**
     * 按模组命名空间聚合所有外部战利品规则与基线略过规则，确保每个模组只产出一条清晰摘要且必含模组展示名。
     */
    public static Map<String, ModSummary> summarizeModifiers(ModifierNotice.Summary modifiers,
                                                             Set<ResourceLocation> excludedBaselineRules,
                                                             Map<String, Component> controlMods) {
        record Accumulator(Component name, EnumSet<ModifierNotice.Impact> impacts, boolean[] worldDependent,
                           Set<ResourceLocation> excludedIds, Set<ResourceLocation> modeledIds,
                           Set<Component> declarations, Set<Component> diagnostics) {
            Accumulator(Component name) {
                this(name, EnumSet.noneOf(ModifierNotice.Impact.class), new boolean[1], new LinkedHashSet<>(),
                        new LinkedHashSet<>(), new LinkedHashSet<>(), new LinkedHashSet<>());
            }
        }
        Map<String, Accumulator> grouped = new LinkedHashMap<>();
        for (ModifierNotice notice : modifiers.notices()) {
            String modId = notice.id().getNamespace();
            Component name = resolveModDisplayName(modId, notice.source(), controlMods);
            Accumulator acc = grouped.computeIfAbsent(modId, ignored -> new Accumulator(name));
            for (var condition : notice.conditions()) {
                if (condition.metadata().containsKey(ModifierNotice.DECLARATION_METADATA)) {
                    acc.declarations().add(condition.description());
                }
            }
            if (notice.incomplete()) {
                acc.diagnostics().add(ScenarioSession.text("modifiers.analysis_detail",
                        notice.id().toString(), notice.diagnostic()));
            }
            acc.impacts().add(notice.impact());
            acc.worldDependent()[0] |= notice.worldDependent();
            if (excludedBaselineRules.contains(notice.id())) {
                acc.excludedIds().add(notice.id());
            } else {
                acc.modeledIds().add(notice.id());
            }
        }
        for (ResourceLocation ruleId : excludedBaselineRules) {
            String modId = ruleId.getNamespace();
            Component name = resolveModDisplayName(modId, null, controlMods);
            Accumulator acc = grouped.computeIfAbsent(modId, ignored -> new Accumulator(name));
            if (acc.impacts().isEmpty()) {
                acc.impacts().add(ModifierNotice.Impact.MAY_CHANGE);
            }
            acc.excludedIds().add(ruleId);
        }
        Map<String, ModSummary> result = new LinkedHashMap<>();
        grouped.forEach((modId, acc) -> result.put(modId, new ModSummary(
                modId, acc.name(), acc.impacts(), acc.worldDependent()[0],
                List.copyOf(acc.excludedIds()), List.copyOf(acc.modeledIds()),
                List.copyOf(acc.declarations()), List.copyOf(acc.diagnostics()))));
        return Map.copyOf(result);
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

    /** 判断当前是否偏离表默认环境范围、条件勾选或模组范围。 */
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

    /** 返回该表是否需要展示计算地点选择器（具有自然生成预设或任何地点条件）。 */
    public static boolean hasEnvironmentSelector(SimulationOptions options) {
        return options.naturalEnvironment()
                || options.conditions().stream().anyMatch(ConditionOption::location);
    }

    /** 返回统一的计算地点展示顺序（自然生成地优先，其次全部地点与自选地点）。 */
    public static List<Environment> environmentOrder(SimulationOptions options) {
        return options.naturalEnvironment()
                ? List.of(Environment.NATURAL, Environment.ALL, Environment.SPECIFIC)
                : List.of(Environment.ALL, Environment.SPECIFIC);
    }

    /** 判断当前是否已手动选定任意一条活跃的地点条件（维度、群系或结构）。 */
    public static boolean hasSelectedLocationCondition(SimulationOptions options, Collection<String> enabled,
                                                       Collection<String> disabled) {
        for (ConditionOption option : options.conditions()) {
            if (!option.inverted() && option.location() && option.active(disabled) && option.outcome(enabled) != null) {
                return true;
            }
        }
        return false;
    }

    /** 判断在当前地点模式下，是否存在因非自选地点而收起的活跃地点条件。 */
    public static boolean hasHiddenLocationConditions(SimulationOptions options, Collection<String> disabled,
                                                      Environment environment) {
        if (environment == Environment.SPECIFIC) {
            return false;
        }
        for (ConditionOption option : options.conditions()) {
            if (!option.inverted() && option.location() && option.active(disabled)) {
                return true;
            }
        }
        return false;
    }

    /** 判断单条条件在当前地点模式下是否应展开显示（非自选地点时收起未选中的维度/群系等地点条件）。 */
    public static boolean isConditionVisible(ConditionOption option, Collection<String> enabled,
                                             Environment environment) {
        return !option.location() || environment == Environment.SPECIFIC || option.outcome(enabled) != null;
    }

    /** 返回计算地点的实时说明；已选具体地点时返回 {@code null}，用勾选项呈现范围。 */
    public static @Nullable Component environmentCaption(SimulationOptions options, Collection<String> enabled,
                                               Collection<String> disabled, Environment environment,
                                               boolean includeNaturalPlace) {
        return switch (environment) {
            case NATURAL -> {
                Component place = includeNaturalPlace ? ScenarioLabel.naturalLocationLabel(options, true) : null;
                yield place != null
                        ? ScenarioSession.text("environment.natural_active_detail", place)
                        : ScenarioSession.text(includeNaturalPlace ? "environment.natural_hint" : "environment.natural_active");
            }
            case ALL -> ScenarioSession.text("environment.all_active");
            case SPECIFIC -> hasSelectedLocationCondition(options, enabled, disabled)
                    ? null : ScenarioSession.text("environment.specific_empty");
        };
    }

    /** 返回计算地点选项的统一暗底 Tooltip（自然生成地附带完整折行维度/群系清单）。 */
    public static List<Component> environmentTooltip(SimulationOptions options, Environment environment) {
        Component title = ScenarioSession.text(switch (environment) {
            case NATURAL -> "environment.natural";
            case ALL -> "environment.all";
            case SPECIFIC -> "environment.specific";
        });
        Component hint = ScenarioSession.text(switch (environment) {
            case NATURAL -> "environment.natural_hint";
            case ALL -> "environment.all_hint";
            case SPECIFIC -> "environment.specific_hint";
        });
        List<Component> lines = new ArrayList<>();
        lines.add(title.copy().withStyle(TooltipBuilder.TITLE));
        if (environment == Environment.NATURAL) {
            Component place = ScenarioLabel.naturalLocationLabel(options, false);
            if (place != null) {
                Component presetLine = ScenarioSession.text("environment.natural_preset",
                        place.copy().withStyle(TooltipBuilder.POSITIVE)).copy().withStyle(TooltipBuilder.LABEL);
                lines.addAll(ClientTooltipBridge.splitLines(presetLine, TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
            }
        }
        lines.addAll(ClientTooltipBridge.splitLines(hint.copy().withStyle(TooltipBuilder.LABEL),
                TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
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
            rows.add(new Row(source, title, null, choices.isEmpty()));
            appendSortedConditions(rows, source, choices);
        });
        return List.copyOf(rows);
    }

    /**
     * 供分层条件浮层使用的纯条件行列表：仅展示原表条件与当前已计入模组的可调条件，
     * 模组被排除时自动收起其独占条件，非「自选地点」模式下自动收起未选中的地点条件。
     */
    public static List<Row> activeConditionRows(SimulationOptions options, Collection<String> enabled,
                                                Collection<String> disabledMods, Environment environment) {
        Map<String, List<ConditionOption>> groups = groupOptions(options);
        var mods = options.controls().mods();
        Map<String, List<ConditionOption>> visibleGroups = new LinkedHashMap<>();
        groups.forEach((source, choices) -> {
            if (!source.equals(ConditionOption.TABLE) && disabledMods.contains(source)) return;
            List<ConditionOption> visible = choices.stream()
                    .filter(option -> isConditionVisible(option, enabled, environment))
                    .toList();
            if (visible.isEmpty()) return;
            visibleGroups.put(source, visible);
        });
        boolean showHeaders = visibleGroups.size() > 1 || !mods.isEmpty();
        List<Row> rows = new ArrayList<>();
        visibleGroups.forEach((source, choices) -> {
            if (showHeaders) {
                Component title = source.equals(ConditionOption.TABLE)
                        ? ScenarioSession.text("scope.table") : mods.get(source);
                rows.add(new Row(source, title, null, false));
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
        for (int index = 0; index < sorted.size(); index++) {
            ConditionOption option = sorted.get(index);
            target.add(new Row(source, ScenarioLabel.optionLabel(option), option, index == sorted.size() - 1));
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
