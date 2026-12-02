package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.meteorite.unsuspiciousblock.client.state.ScenarioSession.text;

/**
 * 网格页的紧凑条件栏：展示当前条件勾选摘要、打开条件勾选浮层与触发计算。
 */
public final class ScenarioPanel implements UiInputContainer {
    private final UiControlGroup controls = new UiControlGroup();
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private JournalBookBackground.BookLayout layout;
    @Nullable
    private ResourceLocation table;
    @Nullable
    private Runnable openConditions;
    private UiAction openModifiers = () -> {
    };
    @Nullable
    private Font measuredFont;
    private String headerKey = "";

    public ScenarioPanel(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT);
        children.add(controls);
    }

    public void applyLayout(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        headerKey = "";
    }

    public void setTable(@Nullable ResourceLocation value) {
        if (Objects.equals(table, value)) {
            return;
        }
        table = value;
        headerKey = "";
        if (value != null) {
            JournalClientConnection.scenario().queryCache(value, false);
        }
    }

    public void setOpenScenes(@Nullable Runnable value) {
        openConditions = value;
    }

    /** 绑定当前表的修改器说明入口。 */
    public void setOpenModifiers(@Nullable UiAction action) {
        openModifiers = action != null ? action : () -> {
        };
    }

    private void sync(Font font) {
        if (table != null) {
            JournalClientConnection.scenario().ensureCacheQuery(table);
        }
        ScenarioTableSnapshot presentation = JournalClientConnection.scenario().snapshot(table);
        if (presentation == null || presentation.structure().options() == null) {
            controls.beginUpdate();
            controls.endUpdate();
            headerKey = "";
            return;
        }
        var choice = presentation.choice();
        var structure = presentation.structure();
        String input = presentation.inputKey();
        boolean advanced = JournalTooltipSpec.showAdvancedIds();
        String key = table + "#" + structure.hash() + "#" + input + "#" + presentation.status() + "#"
                + presentation.revision() + "#" + advanced + "#"
                + Minecraft.getInstance().getLanguageManager().getSelected();
        if (headerKey.equals(key) && measuredFont == font) {
            return;
        }
        headerKey = key;
        measuredFont = font;
        controls.beginUpdate();

        int x = layout.rightPageX() + 4;
        int y = layout.rightPageY() + 6;
        int width = layout.rightPageWidth() - 8;
        int actionWidth = 64;
        var modifiers = structure.modifierNotices();

        UiControl scene = place("scene", x, y + 6, width - actionWidth - 2);
        scene.setSkin(UiAtlas.QUIET_BUTTON_SKIN);
        var effective = structure.options().resolve(choice.conditions(), choice.disabledMods(), choice.params(), choice.environment()).orElseThrow();
        Component summary = ScenarioLabel.selectionSummary(structure.options(), effective.enabledConditions(),
                choice.disabledMods(), choice.environment());
        scene.configure(font, summary, UiTextScheme.PARCHMENT.title(),
                UiAtlas.icon(UiAtlas.Icon.CHEVRON_DOWN),
                ScenarioLabel.selectionTooltipLines(structure.options(), effective.enabledConditions(),
                        choice.disabledMods(), choice.params(), choice.environment()),
                () -> {
                    if (openConditions != null) {
                        openConditions.run();
                    }
                });

        Status status = presentation.status();
        boolean canCalculate = status.canCalculate();
        boolean ready = status == Status.CACHED;
        boolean showModifierAction = ready && (!modifiers.isEmpty() || !structure.options().controls().mods().isEmpty());
        var result = JournalClientConnection.scenario().result(table, input);

        UiControl calculate = place("calculate", x + width - actionWidth, y + 6, actionWidth);
        if (showModifierAction) {
            calculate.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY);
            boolean hasBaseline = hasBaselineProbability(result);
            Set<ResourceLocation> excludedRules = collectBaselineExcludedRules(result);
            boolean conditionalOnly = hasBaseline && allConditionalAssumptions(modifiers, excludedRules);
            Component scope;
            if (!choice.disabledMods().isEmpty()) {
                scope = text("scope.excluded_count", choice.disabledMods().size());
            } else if (conditionalOnly) {
                scope = text("modifiers.conditional_baseline_button");
            } else if (hasBaseline) {
                scope = text("modifiers.baseline_button");
            } else {
                scope = text("modifiers.affected_button");
            }
            calculate.configure(font, scope,
                    null, buildModifierTooltipLines(modifiers, hasBaseline, conditionalOnly, excludedRules, !choice.disabledMods().isEmpty(), advanced), openModifiers);
            calculate.setAccessibleName(scope);
            calculate.setEnabled(true);
        } else {
            calculate.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.PRIMARY);
            String labelKey = canCalculate ? "calculate" : "results.status." + status.key();
            String coverage = result == null ? "" : result.coverage();
            List<Component> tooltip = new ArrayList<>(buildCalculateTooltipLines(presentation.calculation(), canCalculate));
            if (!coverage.isEmpty()) {
                tooltip.add(text("results.coverage." + coverage + ".hint").copy().withStyle(TooltipBuilder.HINT));
            }
            Component displayStatus = coverage.isEmpty() || "full".equals(coverage)
                    ? text(labelKey) : text("results.coverage." + coverage);
            calculate.configure(font, displayStatus,
                    null, List.copyOf(tooltip),
                    () -> JournalClientConnection.scenario().request(table, true));
            calculate.setAccessibleName(displayStatus);
            calculate.setEnabled(canCalculate);
        }

        controls.endUpdate();
    }

    private static boolean hasBaselineProbability(@Nullable CatalogTableDto result) {
        if (result == null) return false;
        return result.items().stream().anyMatch(item -> item.probability() instanceof Probability.Baseline)
                || result.childProbabilities().stream().anyMatch(child -> child.probability() instanceof Probability.Baseline)
                || result.sourceGroups().values().stream().anyMatch(Probability.Baseline.class::isInstance);
    }

    private static Set<ResourceLocation> collectBaselineExcludedRules(@Nullable CatalogTableDto result) {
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

    private static boolean allConditionalAssumptions(ModifierNotice.Summary modifiers, Set<ResourceLocation> excludedRules) {
        if (excludedRules.isEmpty()) return false;
        Map<ResourceLocation, ModifierNotice> noticeById = new LinkedHashMap<>();
        for (ModifierNotice notice : modifiers.notices()) {
            noticeById.putIfAbsent(notice.id(), notice);
        }
        for (ResourceLocation ruleId : excludedRules) {
            ModifierNotice notice = noticeById.get(ruleId);
            if (notice == null || isDegradedDiagnostic(notice.diagnostic()) || !hasHypotheticalCondition(notice.conditions())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDegradedDiagnostic(String diagnostic) {
        return switch (diagnostic) {
            case "bytecode", "bytecode: loop fixed point", "bytecode + declarative",
                    "bytecode + declarative condition", "declarative", "built_in", "compiled" -> false;
            default -> true;
        };
    }

    private static boolean hasHypotheticalCondition(List<LootConditionInfo> conditions) {
        for (LootConditionInfo condition : conditions) {
            if (condition.semantics() instanceof ConditionSemantics.Controlled(var control)
                    && control == ConditionSemantics.Controlled.Control.HYPOTHETICAL) {
                return true;
            }
            if (hasHypotheticalCondition(condition.logicChildren())) return true;
        }
        return false;
    }

    private static List<Component> buildModifierTooltipLines(ModifierNotice.Summary modifiers, boolean hasBaseline,
                                                             boolean conditionalOnly,
                                                             Set<ResourceLocation> excludedRules,
                                                             boolean hasExcludedMods, boolean advanced) {
        List<Component> tip = new ArrayList<>();
        tip.add(text("modifiers.short_heading").copy().withStyle(TooltipBuilder.TITLE));
        if (hasBaseline) {
            tip.add(text(conditionalOnly ? "modifiers.conditional_baseline_hint" : "modifiers.baseline_hint")
                    .copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC));
        } else if (hasExcludedMods) {
            tip.add(text("modifiers.excluded_hint").copy().withStyle(TooltipBuilder.LABEL));
        }
        Map<ResourceLocation, ModifierNotice> noticeById = new LinkedHashMap<>();
        Set<String> seenSummaries = new LinkedHashSet<>();
        for (ModifierNotice notice : modifiers.notices()) {
            noticeById.putIfAbsent(notice.id(), notice);
            Component summary = text(impactKey(notice.impact()), notice.source());
            if (seenSummaries.add(summary.getString())) {
                tip.add(Component.literal("• ").withStyle(TooltipBuilder.HINT)
                        .append(summary.copy().withStyle(TooltipBuilder.LABEL)));
            }
        }
        for (ResourceLocation ruleId : excludedRules) {
            if (noticeById.containsKey(ruleId)) continue;
            Component summary = text("modifiers.may_change", fallbackRuleSource(ruleId));
            if (seenSummaries.add(summary.getString())) {
                tip.add(Component.literal("• ").withStyle(TooltipBuilder.HINT)
                        .append(summary.copy().withStyle(TooltipBuilder.LABEL)));
            }
        }
        if (modifiers.omitted() > 0) {
            tip.add(text("modifiers.omitted", modifiers.omitted()).copy().withStyle(TooltipBuilder.HINT));
        }
        if (advanced) {
            if (!excludedRules.isEmpty()) {
                tip.add(text(conditionalOnly ? "modifiers.excluded_assumptions_header" : "modifiers.unmodeled_header")
                        .copy().withStyle(TooltipBuilder.HINT));
                for (ResourceLocation ruleId : excludedRules) {
                    ModifierNotice notice = noticeById.get(ruleId);
                    var line = Component.literal("  • " + ruleId).withStyle(TooltipBuilder.HINT);
                    if (notice != null) {
                        line.append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                                .append(text(impactShortKey(notice.impact())).copy().withStyle(TooltipBuilder.HINT));
                    }
                    tip.add(line);
                }
            }
            Set<String> seenOtherIds = new LinkedHashSet<>();
            List<Component> modeledLines = new ArrayList<>();
            for (ModifierNotice notice : modifiers.notices()) {
                if (excludedRules.contains(notice.id())) continue;
                String entry = notice.id() + " (" + notice.diagnostic() + ")";
                if (seenOtherIds.add(entry)) {
                    modeledLines.add(Component.literal("  • " + entry).withStyle(TooltipBuilder.HINT));
                }
            }
            if (!modeledLines.isEmpty()) {
                tip.add(text("modifiers.modeled_header").copy().withStyle(TooltipBuilder.HINT));
                tip.addAll(modeledLines);
            }
        }
        tip.add(text("modifiers.open_hint").copy().withStyle(TooltipBuilder.HINT));
        return List.copyOf(tip);
    }

    private static Component fallbackRuleSource(ResourceLocation ruleId) {
        String namespace = ruleId.getNamespace();
        if ("minecraft".equals(namespace) || Services.PLATFORM.isModLoaded(namespace)) {
            String name = Services.PLATFORM.getModDisplayName(namespace);
            if (!name.isBlank()) return Component.literal(name);
        }
        String humanized = LootReadableFormat.humanizePath(ruleId.getPath());
        return Component.literal(humanized.isBlank() ? ruleId.toString() : humanized);
    }

    private static String impactShortKey(ModifierNotice.Impact impact) {
        return switch (impact) {
            case ADD -> "modifiers.impact_short.add";
            case REMOVE -> "modifiers.impact_short.remove";
            case REPLACE -> "modifiers.impact_short.replace";
            case MAY_CHANGE -> "modifiers.impact_short.may_change";
        };
    }

    private static String impactKey(ModifierNotice.Impact impact) {
        return switch (impact) {
            case ADD -> "modifiers.add";
            case REMOVE -> "modifiers.remove";
            case REPLACE -> "modifiers.replace";
            case MAY_CHANGE -> "modifiers.may_change";
        };
    }

    private static List<Component> buildCalculateTooltipLines(ScenarioSession.CalculationState state,
                                                            boolean canCalculate) {
        List<Component> lines = new ArrayList<>();
        if (state instanceof ScenarioSession.Failed(var reason)) {
            lines.add(text("failure." + reason).copy().withStyle(TooltipBuilder.NEGATIVE));
        } else {
            lines.add(text(state.status().key()).copy().withStyle(TooltipBuilder.LABEL));
        }
        if (canCalculate) {
            lines.add(text("calculate_action").copy().withStyle(TooltipBuilder.HINT));
        }
        return List.copyOf(lines);
    }

    private UiControl place(String key, int left, int top, int controlWidth) {
        UiControl control = controls.obtain(key);
        control.setBounds(left, top, controlWidth, 16);
        return control;
    }

    @Override
    public UiChildren<UiInputTarget> inputChildren() {
        return children;
    }

    public void prepareUi() {
        sync(Minecraft.getInstance().font);
    }

    public void renderControls(GuiGraphics graphics, Font font, UiPointer pointer) {
        controls.render(graphics, font, pointer);
    }
}
