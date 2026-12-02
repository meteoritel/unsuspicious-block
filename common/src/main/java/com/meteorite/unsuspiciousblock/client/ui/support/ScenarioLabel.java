package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioParamsOverlay;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jetbrains.annotations.Nullable;

/**
 * 场景与原子条件勾选的展示文案工具：提供简洁勾选文本、当前勾选摘要与规范暗底 Tooltip。
 */
public final class ScenarioLabel {
    private static final String CONDITION_PREFIX = "screen.unsuspiciousblock.archaeology_journal.condition.";
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    private ScenarioLabel() {
    }

    /**
     * 勾选框与列表行的紧凑文本：优先展示具象子描述（如具体群系/天气/开阔水域），避免千篇一律的通用前缀。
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
     * 网格顶栏或页头的简洁状态摘要（按唯一逻辑条件与偏离默认项计数，并纳入环境口径与已排除模组数）。
     */
    public static Component selectionSummary(SimulationOptions options, List<String> enabledConditions,
                                             Collection<String> disabledMods, Environment environment) {
        int modified = ScenarioControlsView.modifiedConditionCount(options, enabledConditions, disabledMods);
        int excludedMods = disabledMods.size();
        if (modified == 0 && excludedMods == 0) {
            return switch (environment) {
                case NATURAL -> ScenarioSession.text("environment.natural_short");
                case ALL -> options.naturalEnvironment()
                        ? ScenarioSession.text("environment.all")
                        : ScenarioSession.text("default_setup");
                case SPECIFIC -> ScenarioSession.text("environment.specific");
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
     * 网格顶栏场景选择按钮的 Tooltip（分段列出当前环境口径、已调整条件、模组视角与当前模拟装备）。
     */
    public static List<Component> selectionTooltipLines(SimulationOptions options, List<String> enabledConditions,
                                                        Collection<String> disabledMods, ScenarioParams params,
                                                        Environment environment) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        boolean hasLocationControls = options.naturalEnvironment()
                || options.conditions().stream().anyMatch(ConditionOption::location);
        if (hasLocationControls) {
            Component envLabel = ScenarioSession.text(switch (environment) {
                case ALL -> "environment.all";
                case SPECIFIC -> "environment.specific";
                case NATURAL -> "environment.natural";
            });
            spec.line(ScenarioSession.text("environment.current",
                    envLabel.copy().withStyle(environment == Environment.NATURAL ? TooltipBuilder.POSITIVE : TooltipBuilder.ACCENT))
                    .copy().withStyle(TooltipBuilder.LABEL));
            spec.blank();
        }
        int total = ScenarioControlsView.uniqueConditionCount(options);
        int modified = ScenarioControlsView.modifiedConditionCount(options, enabledConditions, disabledMods);
        boolean hasMods = !options.controls().mods().isEmpty();
        if (total == 0 && !hasMods) {
            spec.line(ScenarioSession.text("no_assumptions"), TooltipBuilder.LABEL);
        } else if (modified == 0) {
            spec.line(total == 0
                    ? ScenarioSession.text("conditions.default_no_env")
                    : ScenarioSession.text("conditions.none_checked", total), TooltipBuilder.LABEL);
        } else {
            spec.section(ScenarioSession.text("scene.tooltip.assumptions"));
            for (ConditionOption option : options.conditions()) {
                if (!ScenarioControlsView.isModified(option, enabledConditions, disabledMods)) {
                    continue;
                }
                Boolean outcome = option.outcome(enabledConditions);
                Component name = plainOptionLabel(option);
                if (Boolean.FALSE.equals(outcome)) {
                    spec.line(Component.literal("• ").withStyle(TooltipBuilder.NEGATIVE)
                            .append(name.copy().withStyle(TooltipBuilder.BODY))
                            .append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                            .append(ScenarioControlsView.state(false).copy().withStyle(TooltipBuilder.NEGATIVE)));
                } else if (outcome == null) {
                    spec.line(Component.literal("• ").withStyle(TooltipBuilder.CONDITION_PROBABILISTIC)
                            .append(name.copy().withStyle(TooltipBuilder.BODY))
                            .append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                            .append(ScenarioControlsView.state(null).copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC)));
                } else {
                    spec.line(Component.literal("• ").withStyle(TooltipBuilder.POSITIVE)
                            .append(name.copy().withStyle(TooltipBuilder.BODY)));
                }
            }
        }

        if (hasMods) {
            spec.blank();
            spec.section(ScenarioSession.text("scope.heading"));
            if (disabledMods.isEmpty()) {
                spec.line(ScenarioSession.text("scope.all_included"), TooltipBuilder.POSITIVE);
            } else {
                Set<String> disabledSet = new LinkedHashSet<>(disabledMods);
                options.controls().mods().forEach((modId, modName) -> {
                    boolean excluded = disabledSet.contains(modId);
                    spec.line(Component.literal("• ").withStyle(excluded ? TooltipBuilder.HINT : TooltipBuilder.POSITIVE)
                            .append(modName.copy().withStyle(excluded ? TooltipBuilder.LABEL : TooltipBuilder.BODY))
                            .append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                            .append(ScenarioSession.text(excluded ? "scope.state_excluded" : "scope.state_included")
                                    .copy().withStyle(excluded ? TooltipBuilder.HINT : TooltipBuilder.POSITIVE)));
                });
            }
        }

        spec.blank();
        spec.section(ScenarioSession.text("params.title"));
        if (options.toolSelectionAllowed() || !params.toolId().getPath().equals("air")) {
            Component toolName = toolDisplayName(options, params);
            spec.line(Component.translatable(KEY_PREFIX + "simulation.tool",
                    toolName.copy().withStyle(TooltipBuilder.BODY)).withStyle(TooltipBuilder.LABEL));
        }
        spec.line(Component.translatable(KEY_PREFIX + "simulation.conditions.current_luck",
                Component.literal(ProbabilityFormat.formatLuck(params.luck())).withStyle(TooltipBuilder.ACCENT))
                .withStyle(TooltipBuilder.LABEL));
        if (!params.toolEnchantments().isEmpty()) {
            params.toolEnchantments().forEach((id, level) -> spec.line(
                    Component.literal("• ").withStyle(TooltipBuilder.HINT)
                            .append(ScenarioSession.text("params.enchant_level",
                                    ScenarioParamsOverlay.enchantmentName(id), level).copy().withStyle(TooltipBuilder.ACCENT))));
        }

        spec.blank();
        spec.line(ScenarioSession.text(hasMods ? "scope.tooltip_open" : "conditions.tooltip_open"), TooltipBuilder.HINT);
        return spec.build().lines();
    }

    /**
     * 单个环境条件选项复选框的暗底 Tooltip（区分二态勾选与三态假设状态，避免误导性提示）。
     */
    public static List<Component> conditionTooltipLines(ConditionOption option, @Nullable Boolean outcome,
                                                        boolean explicit) {
        return conditionTooltipLines(option.condition(), option.inverted(), outcome, explicit);
    }

    /**
     * 单个原子条件复选框的暗底 Tooltip（仅补充行内未呈现的完整描述、复合子条件与 F3+H ID，不复现图标与药丸）。
     */
    public static List<Component> conditionTooltipLines(ConditionPresentation condition, boolean checked) {
        return conditionTooltipLines(condition, false, checked, false);
    }

    private static List<Component> conditionTooltipLines(ConditionPresentation condition, boolean inverted,
                                                         @Nullable Boolean outcome, boolean explicit) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        Component baseShort = plainShortLabel(condition);
        Component shortLabel = inverted
                ? Component.translatable(CONDITION_PREFIX + "op.not").append(baseShort)
                : baseShort;
        var titleStyle = Boolean.TRUE.equals(outcome) ? TooltipBuilder.POSITIVE
                : explicit && Boolean.FALSE.equals(outcome) ? TooltipBuilder.NEGATIVE : TooltipBuilder.BODY;
        spec.line(shortLabel, titleStyle);
        if (explicit) {
            var stateStyle = outcome == null ? TooltipBuilder.CONDITION_PROBABILISTIC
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
            spec.line(fullDesc, TooltipBuilder.LABEL);
        } else if (condition.displayChildren().size() > 1) {
            for (ConditionPresentation child : ProbabilityFormat.flattenGenericWrappers(condition.displayChildren())) {
                spec.line(Component.literal("• ").withStyle(TooltipBuilder.HINT)
                        .append(displayDescription(child).copy().withStyle(TooltipBuilder.LABEL)));
            }
        } else if (condition.displayChildren().size() == 1) {
            ConditionPresentation onlyChild = condition.displayChildren().getFirst();
            Component childDesc = displayDescription(onlyChild);
            if (!childDesc.getString().equals(titleText) && !ProbabilityFormat.isGenericWrapper(condition)) {
                spec.line(childDesc, TooltipBuilder.LABEL);
            }
        }

        if (JournalTooltipSpec.showAdvancedIds()) {
            spec.line(Component.literal(condition.conditionType().toString()), TooltipBuilder.HINT);
        }

        if (!explicit) {
            spec.line(ScenarioSession.text(Boolean.TRUE.equals(outcome) ? "conditions.click_uncheck" : "conditions.click_check"),
                    TooltipBuilder.HINT);
        }
        return spec.build().lines();
    }

    /** 地点条件的两个选项对应位于部件内和外（羊皮纸浅底用）。 */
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

    public static Component displayDescription(ConditionPresentation node) {
        return node.description().copy();
    }

    /**
     * 从暗底上下文安全提取纯文本条件短名称（保留语义但剥离羊皮纸文字着色）。
     */
    public static Component plainShortLabel(ConditionPresentation condition) {
        return Component.literal(shortConditionLabel(condition).getString());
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
