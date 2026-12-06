package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioParamsOverlay;
import com.meteorite.unsuspiciousblock.client.ui.text.EllipsisText;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec.Chip;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * 场景与原子条件勾选的展示文案工具：提供简洁勾选文本、超长列表折叠、当前勾选摘要与规范暗底 Tooltip。
 */
public final class ScenarioLabel {
    private static final String CONDITION_PREFIX = "screen.unsuspiciousblock.archaeology_journal.condition.";
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final String LIST_SEPARATOR_KEY = KEY_PREFIX + "function.param.list_separator";
    private static final int COMPACT_LIST_PREVIEW_LIMIT = 2;

    private ScenarioLabel() {
    }

    /**
     * 按像素宽度裁剪纯文本，超宽时在末尾追加省略号，避免半字腰斩。
     */
    public static String clipWithEllipsis(Font font, String text, int maxWidth) {
        return EllipsisText.fit(font, text, maxWidth);
    }

    /**
     * 勾选框与列表行的紧凑文本：优先展示具象子描述，并对超长列表参数自动折叠为代表项与总数。
     */
    public static Component shortConditionLabel(ConditionPresentation condition) {
        if (condition.displayChildren().isEmpty()) {
            return conditionText(condition);
        }
        if (condition instanceof LootConditionInfo info && info.kind() != ConditionTree.Kind.LEAF) {
            return expression(condition);
        }
        List<? extends ConditionPresentation> children = condition.displayChildren();
        if (children.size() == 1) {
            return conditionText(children.getFirst());
        }
        MutableComponent joined = Component.empty();
        for (int index = 0; index < children.size(); index++) {
            if (index > 0) {
                joined.append(symbol(" · "));
            }
            joined.append(conditionText(children.get(index)));
        }
        return joined;
    }

    /**
     * 网格顶栏或页头的简洁状态摘要（按唯一逻辑条件与偏离默认项计数，并纳入环境范围与已排除模组数）。
     */
    public static Component selectionSummary(SimulationOptions options, List<String> enabledConditions,
                                             Collection<String> disabledMods, Environment environment) {
        int modified = ScenarioControlsView.modifiedConditionCount(options, enabledConditions, disabledMods);
        int excludedMods = disabledMods.size();
        if (modified == 0 && excludedMods == 0) {
            return switch (environment) {
                case NATURAL -> ScenarioSession.text("environment.natural_short");
                case ALL -> ScenarioControlsView.hasEnvironmentSelector(options)
                        ? ScenarioSession.text("environment.all")
                        : ScenarioSession.text("default_setup");
            };
        }
        if (modified == 0) {
            return ScenarioSession.text("scope.excluded_count", excludedMods);
        }
        Component conditionPart;
        if (modified == 1) {
            Component single = ScenarioControlsView.singleModifiedLabel(options, enabledConditions, disabledMods);
            conditionPart = single != null ? single : ScenarioSession.text("conditions.modified_count", 1);
        } else {
            conditionPart = ScenarioSession.text("conditions.modified_count", modified);
        }
        return excludedMods == 0
                ? conditionPart
                : ScenarioSession.text("scope.summary", conditionPart, excludedMods);
    }

    /**
     * 网格顶栏场景选择按钮的图标化富文本 Tooltip 规格。
     */
    public static JournalTooltipSpec selectionTooltipSpec(SimulationOptions options, List<String> enabledConditions,
                                                          Collection<String> disabledMods, ScenarioParams params,
                                                          Environment environment) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        boolean hasLocationControls = ScenarioControlsView.hasEnvironmentSelector(options);
        if (hasLocationControls) {
            Component envLabel = ScenarioSession.text(switch (environment) {
                case ALL -> ScenarioControlsView.hasSelectedLocationCondition(options, enabledConditions, disabledMods)
                        ? "environment.all_or_custom" : "environment.all";
                case NATURAL -> "environment.natural";
            });
            ChatFormatting envColor = environment == Environment.NATURAL ? TooltipBuilder.POSITIVE : TooltipBuilder.ACCENT;
            Component naturalPlace = environment == Environment.NATURAL ? naturalLocationLabel(options, true) : null;
            MutableComponent line = envLabel.copy().withStyle(envColor);
            if (naturalPlace != null) {
                line.append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                        .append(naturalPlace.copy().withStyle(TooltipBuilder.BODY));
            }
            spec.iconLine(UiAtlas.TT_LOCATION, line);
        }

        int total = ScenarioControlsView.uniqueConditionCount(options);
        int modified = ScenarioControlsView.modifiedConditionCount(options, enabledConditions, disabledMods);
        boolean hasMods = !options.controls().mods().isEmpty();
        if (total == 0 && !hasMods) {
            spec.line(ScenarioSession.text("no_assumptions"), TooltipBuilder.LABEL);
        } else if (modified == 0) {
            if (!hasLocationControls) {
                spec.line(total == 0
                        ? ScenarioSession.text("conditions.default_no_env")
                        : ScenarioSession.text("conditions.none_checked", total), TooltipBuilder.LABEL);
            }
        } else {
            spec.divider();
            spec.section(ScenarioSession.text("scene.tooltip.assumptions"));
            for (ConditionOption option : options.conditions()) {
                if (!ScenarioControlsView.isModified(option, enabledConditions, disabledMods)) {
                    continue;
                }
                Boolean outcome = option.outcome(enabledConditions);
                UiIcon icon = iconForOption(option);
                Component name = shortOptionLabel(option);
                if (Boolean.FALSE.equals(outcome)) {
                    spec.iconLine(icon, name.copy().withStyle(TooltipBuilder.BODY)
                            .append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                            .append(ScenarioControlsView.state(false).copy().withStyle(TooltipBuilder.NEGATIVE)));
                } else if (outcome == null) {
                    spec.iconLine(icon, name.copy().withStyle(TooltipBuilder.BODY)
                            .append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                            .append(ScenarioControlsView.state(null).copy().withStyle(TooltipBuilder.LABEL)));
                } else {
                    spec.iconLine(icon, name.copy().withStyle(TooltipBuilder.POSITIVE));
                }
            }
        }

        // 模组联动与模拟装备状态合并为紧凑芯片条，避免默认状态下多行铺开
        boolean showTool = options.toolSelectionAllowed() || !params.toolId().getPath().equals("air");
        boolean hasEnchants = !params.toolEnchantments().isEmpty();
        List<Chip> summaryChips = new ArrayList<>();
        if (hasMods && disabledMods.isEmpty()) {
            summaryChips.add(new Chip(UiAtlas.TT_MOD,
                    ScenarioSession.text("scope.all_included_value").copy().withStyle(TooltipBuilder.POSITIVE), true));
        }
        if (!showTool && !hasEnchants) {
            ChatFormatting luckColor = Float.compare(params.luck(), ScenarioParams.DEFAULT_LUCK) == 0
                    ? TooltipBuilder.BODY : TooltipBuilder.ACCENT;
            summaryChips.add(new Chip(UiAtlas.TT_LUCK_UP,
                    ScenarioSession.text("params.luck_short", ProbabilityFormat.formatLuck(params.luck()))
                            .copy().withStyle(luckColor), true));
        }
        if (!summaryChips.isEmpty()) {
            spec.divider();
            spec.statStrip(summaryChips);
        }

        if (hasMods && !disabledMods.isEmpty()) {
            spec.divider();
            spec.section(ScenarioSession.text("scope.heading"));
            Set<String> disabledSet = new LinkedHashSet<>(disabledMods);
            options.controls().mods().forEach((modId, modName) -> {
                boolean excluded = disabledSet.contains(modId);
                spec.iconLine(UiAtlas.TT_MOD, modName.copy().withStyle(excluded ? TooltipBuilder.HINT : TooltipBuilder.BODY)
                        .append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                        .append(ScenarioSession.text(excluded ? "scope.state_excluded" : "scope.state_included")
                                .copy().withStyle(excluded ? TooltipBuilder.HINT : TooltipBuilder.POSITIVE)));
            });
        }

        if (showTool || hasEnchants) {
            spec.divider();
            List<Chip> gearChips = new ArrayList<>();
            if (showTool) {
                gearChips.add(new Chip(UiAtlas.TT_TOOL, toolDisplayName(options, params).copy().withStyle(TooltipBuilder.BODY), true));
            }
            gearChips.add(new Chip(UiAtlas.TT_LUCK_UP,
                    ScenarioSession.text("params.luck_short", ProbabilityFormat.formatLuck(params.luck()))
                            .copy().withStyle(TooltipBuilder.ACCENT), true));
            spec.statStrip(gearChips);
            if (hasEnchants) {
                params.toolEnchantments().forEach((id, level) -> spec.iconLine(UiAtlas.TT_ENCHANT,
                        ScenarioSession.text("params.enchant_level",
                                ScenarioParamsOverlay.enchantmentName(id), level).copy().withStyle(TooltipBuilder.ACCENT)));
            }
        }

        spec.divider();
        spec.line(ScenarioSession.text(hasMods ? "scope.tooltip_open" : "conditions.tooltip_open"), TooltipBuilder.HINT);
        return spec.build();
    }

    private static UiIcon iconForOption(ConditionOption option) {
        ConditionPresentation target = option.condition().displayChildren().size() == 1
                ? option.condition().displayChildren().getFirst() : option.condition();
        return AcquisitionPathSimplifier.classifyCondition(target).icon();
    }

    /** 返回用于摘要和替换提示的条件短名，保留显式否定的含义。 */
    public static Component shortOptionLabel(ConditionOption option) {
        ConditionPresentation target = option.condition().displayChildren().size() == 1
                ? option.condition().displayChildren().getFirst() : option.condition();
        Component label = plainShortLabel(option.condition());
        if (target.description().getContents() instanceof TranslatableContents contents
                && contents.getArgs().length == 1
                && contents.getKey().startsWith(CONDITION_PREFIX)) {
            String sub = contents.getKey().substring(CONDITION_PREFIX.length());
            if ("location_check_dimension".equals(sub)
                    || "location_check_biomes".equals(sub)
                    || "location_check_structures".equals(sub)) {
                Component arg = contents.getArgs()[0] instanceof Component c
                        ? c.copy() : Component.literal(String.valueOf(contents.getArgs()[0]));
                label = compactListArgument(arg);
            }
        }
        return option.inverted() ? Component.translatable(CONDITION_PREFIX + "op.not").append(label) : label;
    }

    /** 穿透单子项的否定包装，供调用方定位可编辑的原子条件。 */
    public static LootConditionInfo unwrapNegation(LootConditionInfo condition) {
        while (condition.kind() == ConditionTree.Kind.NOT && condition.logicChildren().size() == 1) {
            condition = condition.logicChildren().getFirst();
        }
        return condition;
    }

    /**
     * 单个环境条件选项复选框的暗底 Tooltip（区分二态勾选、三态假设与地点互斥冲突，并对展开的长列表自动折行）。
     */
    public static List<Component> conditionTooltipLines(ConditionOption option, @Nullable Boolean outcome,
                                                        boolean explicit, boolean conflict) {
        return conditionTooltipLines(option.condition(), option.inverted(), outcome, explicit, conflict);
    }

    /** 返回三态条件的鼠标右键复位提示。 */
    public static Component rightClickResetHint() {
        return ScenarioSession.text("scope.right_click_reset").copy().withStyle(TooltipBuilder.HINT);
    }

    /**
     * 单个原子条件复选框的暗底 Tooltip（仅补充行内未呈现的完整描述、复合子条件与 F3+H ID，不复现图标与药丸）。
     */
    public static List<Component> conditionTooltipLines(ConditionPresentation condition, boolean checked) {
        return conditionTooltipLines(condition, false, checked, false, false);
    }

    private static List<Component> conditionTooltipLines(ConditionPresentation condition, boolean inverted,
                                                         @Nullable Boolean outcome, boolean explicit, boolean conflict) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        Component baseShort = plainShortLabel(condition);
        Component shortLabel = inverted
                ? Component.translatable(CONDITION_PREFIX + "op.not").append(baseShort)
                : baseShort;
        var titleStyle = conflict ? TooltipBuilder.LABEL
                : Boolean.TRUE.equals(outcome) ? TooltipBuilder.POSITIVE
                : explicit && Boolean.FALSE.equals(outcome) ? TooltipBuilder.NEGATIVE : TooltipBuilder.BODY;
        spec.line(shortLabel, titleStyle);
        if (conflict) {
            spec.line(ScenarioSession.text("scope.current_state",
                    ScenarioSession.text("scope.location_conflict_state").copy().withStyle(TooltipBuilder.NEGATIVE)),
                    TooltipBuilder.LABEL);
        } else if (explicit) {
            var stateStyle = outcome == null ? TooltipBuilder.LABEL
                    : outcome ? TooltipBuilder.POSITIVE : TooltipBuilder.NEGATIVE;
            spec.line(ScenarioSession.text("scope.current_state",
                    ScenarioControlsView.state(outcome).copy().withStyle(stateStyle)), TooltipBuilder.LABEL);
        }
        if (inverted) {
            spec.line(ScenarioSession.text("conditions.inverted_hint"), TooltipBuilder.LABEL);
        }

        String titleText = baseShort.getString();
        Component fullDesc = displayDescription(condition);
        if (condition.displayChildren().isEmpty() && !fullDesc.getString().equals(titleText)) {
            appendWrapped(spec, fullDesc, TooltipBuilder.LABEL);
        } else if (condition.displayChildren().size() > 1) {
            for (ConditionPresentation child : ProbabilityFormat.flattenGenericWrappers(condition.displayChildren())) {
                Component bullet = Component.literal("• ").withStyle(TooltipBuilder.HINT)
                        .append(displayDescription(child).copy().withStyle(TooltipBuilder.LABEL));
                appendWrapped(spec, bullet, null);
            }
        } else if (condition.displayChildren().size() == 1) {
            ConditionPresentation onlyChild = condition.displayChildren().getFirst();
            Component childDesc = displayDescription(onlyChild);
            if (!childDesc.getString().equals(titleText)) {
                appendWrapped(spec, childDesc, TooltipBuilder.LABEL);
            }
        }

        if (JournalTooltipSpec.showAdvancedIds()) {
            spec.line(Component.literal(condition.conditionType().toString()), TooltipBuilder.HINT);
        }

        if (!explicit && !conflict) {
            spec.line(ScenarioSession.text(Boolean.TRUE.equals(outcome) ? "conditions.click_uncheck" : "conditions.click_check"),
                    TooltipBuilder.HINT);
        }
        return spec.build().lines();
    }

    private static void appendWrapped(JournalTooltipSpec.Builder spec, Component text,
                                      @Nullable ChatFormatting style) {
        Component styled = style == null ? text : text.copy().withStyle(style);
        for (Component line : ClientTooltipBridge.splitLines(styled, TooltipBuilder.DEFAULT_MAX_LINE_WIDTH)) {
            spec.line(line);
        }
    }

    /** 地点条件的两个选项对应位于部件内和外（羊皮纸浅底用，含超长列表折叠）。 */
    public static Component optionLabel(ConditionOption option) {
        Component label = shortConditionLabel(option.condition());
        return option.inverted() ? operator("op.not").append(label) : label;
    }

    /**
     * 从暗底上下文安全提取纯文本条件选项标签（保留反向“非”前缀并剥离羊皮纸文字着色）。
     */
    public static Component plainOptionLabel(ConditionOption option) {
        Component label = plainShortLabel(option.condition());
        return option.inverted()
                ? Component.translatable(CONDITION_PREFIX + "op.not").append(label)
                : label;
    }

    public static Component symbol(String value) {
        return Component.literal(value).withStyle(style -> style.withColor(UiTextScheme.PARCHMENT.accent()));
    }

    public static Component expression(ConditionPresentation condition) {
        ConditionTree.Kind kind = condition instanceof LootConditionInfo node ? node.kind() : ConditionTree.Kind.LEAF;
        if (kind == ConditionTree.Kind.NOT && condition.displayChildren().size() == 1) {
            ConditionPresentation child = condition.displayChildren().getFirst();
            boolean childAlreadyGrouped = child instanceof LootConditionInfo info
                    && (info.kind() == ConditionTree.Kind.ANY || info.kind() == ConditionTree.Kind.ALL)
                    && child.displayChildren().size() > 1;
            boolean wrapChild = child instanceof LootConditionInfo info
                    && info.kind() != ConditionTree.Kind.LEAF
                    && !childAlreadyGrouped;
            MutableComponent result = operator("op.not");
            if (wrapChild) {
                return result.append(symbol("(")).append(expression(child)).append(symbol(")"));
            }
            return result.append(expression(child));
        }
        if (kind == ConditionTree.Kind.ANY || kind == ConditionTree.Kind.ALL) {
            MutableComponent result = Component.empty();
            boolean multi = condition.displayChildren().size() > 1;
            if (multi) {
                result.append(symbol("("));
            }
            for (int index = 0; index < condition.displayChildren().size(); index++) {
                if (index > 0) {
                    result.append(operator(kind == ConditionTree.Kind.ANY ? "op.or" : "op.and"));
                }
                result.append(expression(condition.displayChildren().get(index)));
            }
            return multi ? result.append(symbol(")")) : result;
        }
        var label = conditionText(condition).copy();
        if (!condition.displayChildren().isEmpty()) {
            label.append(symbol("("));
            for (int index = 0; index < condition.displayChildren().size(); index++) {
                if (index > 0) {
                    label.append(symbol(" · "));
                }
                label.append(expression(condition.displayChildren().get(index)));
            }
            label.append(symbol(")"));
        }
        return label;
    }

    private static MutableComponent operator(String key) {
        return Component.translatable(CONDITION_PREFIX + key)
                .withStyle(style -> style.withColor(UiTextScheme.PARCHMENT.accent()));
    }

    public static Component conditionText(ConditionPresentation condition) {
        var label = displayDescription(condition).copy().withStyle(style -> style.withColor(UiTextScheme.PARCHMENT.body()));
        if (label.getContents() instanceof TranslatableContents contents) {
            Object[] values = contents.getArgs().clone();
            for (int index = 0; index < values.length; index++) {
                Component value = values[index] instanceof Component component ? component.copy()
                        : Component.literal(String.valueOf(values[index]));
                value = compactListArgument(value);
                values[index] = value.copy().withStyle(style -> style.withColor(UiTextScheme.PARCHMENT.positive()));
            }
            String shortKey = contents.getKey().startsWith(CONDITION_PREFIX)
                    ? "screen.unsuspiciousblock.archaeology_journal.simulation.short."
                    + contents.getKey().substring(CONDITION_PREFIX.length())
                    : "";
            label = Component.translatableWithFallback(Language.getInstance().has(shortKey)
                    ? shortKey : contents.getKey(), contents.getFallback(), values).setStyle(label.getStyle());
        }
        return label;
    }

    private static Component compactListArgument(Component argument) {
        List<Component> items = extractJoinedList(argument);
        if (items.size() <= COMPACT_LIST_PREVIEW_LIMIT) {
            return argument;
        }
        Component separator = Component.translatable(LIST_SEPARATOR_KEY);
        MutableComponent preview = Component.empty().append(items.get(0).copy())
                .append(separator)
                .append(items.get(1).copy());
        return ScenarioSession.text("conditions.list_compact", preview, items.size());
    }

    /** 返回超过紧凑预览上限的群系、维度或结构列表，供卡片展开原始条目。 */
    public static List<Component> expandableLocationItems(ConditionPresentation condition) {
        if (AcquisitionPathSimplifier.classifyCondition(condition).mergeableList()
                && condition.description().getContents() instanceof TranslatableContents contents
                && contents.getArgs().length == 1 && contents.getArgs()[0] instanceof Component items) {
            return extractJoinedList(items);
        }
        return List.of();
    }

    private static List<Component> extractJoinedList(Component component) {
        List<Component> parts = new ArrayList<>();
        boolean emptyRoot = component.getContents() instanceof PlainTextContents plain && plain.text().isEmpty();
        if (!emptyRoot) {
            MutableComponent head = MutableComponent.create(component.getContents()).setStyle(component.getStyle());
            parts.add(head);
        }
        parts.addAll(component.getSiblings());
        if (parts.size() < 2 * COMPACT_LIST_PREVIEW_LIMIT + 1 || parts.size() % 2 == 0) {
            return List.of();
        }
        List<Component> items = new ArrayList<>((parts.size() + 1) / 2);
        for (int index = 0; index < parts.size(); index++) {
            Component part = parts.get(index);
            if (index % 2 == 1) {
                if (!(part.getContents() instanceof TranslatableContents sep)
                        || !LIST_SEPARATOR_KEY.equals(sep.getKey())) {
                    return List.of();
                }
            } else {
                items.add(part);
            }
        }
        return items;
    }

    public static Component displayDescription(ConditionPresentation node) {
        return node.description().copy();
    }

    /**
     * 从暗底上下文安全提取纯文本条件短名称（保留语义但剥离羊皮纸文字着色）。
     */
    public static Component plainShortLabel(ConditionPresentation condition) {
        return Component.literal(shortConditionLabel(condition).getString());
    }

    /**
     * 格式化表的自然生成地点（维度与生物群系）；未签发或无可读位置信息时返回 {@code null}。
     */
    public static @Nullable Component naturalLocationLabel(SimulationOptions options, boolean compact) {
        if (!options.naturalEnvironment()) {
            return null;
        }
        List<ResourceLocation> dimensions = options.worldConstraints().naturalDimensions();
        List<ResourceLocation> biomes = options.worldConstraints().naturalBiomes();
        List<Component> dimNames = dimensions.stream()
                .map(id -> (Component) Component.literal(JournalFormatHelper.formatDimensionName(id)))
                .toList();
        List<Component> biomeNames = biomes.stream()
                .map(id -> (Component) Component.literal(JournalFormatHelper.formatBiomeName(id)))
                .toList();
        Component dimPart = formatLocationNames(dimNames, compact);
        Component biomePart = formatLocationNames(biomeNames, compact);
        if (dimPart == null) {
            return biomePart;
        }
        if (biomePart == null) {
            return dimPart;
        }
        return Component.empty().append(dimPart).append(Component.literal(" · ")).append(biomePart);
    }

    private static @Nullable Component formatLocationNames(List<Component> names, boolean compact) {
        if (names.isEmpty()) {
            return null;
        }
        Component separator = Component.translatable(LIST_SEPARATOR_KEY);
        if (compact && names.size() > COMPACT_LIST_PREVIEW_LIMIT) {
            MutableComponent preview = Component.empty().append(names.get(0).copy())
                    .append(separator)
                    .append(names.get(1).copy());
            return ScenarioSession.text("conditions.list_compact", preview, names.size());
        }
        MutableComponent joined = Component.empty().append(names.getFirst().copy());
        for (int index = 1; index < names.size(); index++) {
            joined.append(separator).append(names.get(index).copy());
        }
        return joined;
    }

    private static Component toolDisplayName(SimulationOptions options, ScenarioParams params) {
        for (var tool : options.tools()) {
            if (tool.id().equals(params.toolId())) {
                return tool.displayName();
            }
        }
        return new ItemStack(BuiltInRegistries.ITEM.get(params.toolId())).getHoverName();
    }
}
