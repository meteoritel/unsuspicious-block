package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModSummary;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.meteorite.unsuspiciousblock.client.state.ScenarioSession.text;

/**
 * 网格页的紧凑条件栏：展示当前条件勾选摘要、打开条件勾选浮层与触发计算。
 */
public final class ScenarioPanel implements UiInputContainer {
    /** 场景选择器文本带之外的固定占用：左右内边距、下拉图标与图标间隔。 */
    private static final int SCENE_LABEL_RESERVED = 2 + UiAtlas.ICON_SIZE + 3 + 2;
    private static final int ACTION_WIDTH = 64;
    private static final int ACTION_LABEL_PADDING = 10;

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
    @Nullable
    private UiControl sceneControl;
    @Nullable
    private UiControl actionControl;
    private UiRichTooltipSpec sceneTooltip = UiRichTooltipSpec.EMPTY;
    private UiRichTooltipSpec actionTooltip = UiRichTooltipSpec.EMPTY;

    /** 创建共享当前右页布局的场景栏。 */
    public ScenarioPanel(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        controls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT);
        children.add(controls);
    }

    /** 响应书页尺寸变化并重新测量摘要。 */
    public void applyLayout(JournalBookBackground.BookLayout layout) {
        this.layout = layout;
        headerKey = "";
    }

    /** 切换当前场景栏所属的战利品表。 */
    public void setTable(@Nullable ResourceLocation value) {
        if (Objects.equals(table, value)) {
            return;
        }
        table = value;
        headerKey = "";
    }

    /** 绑定条件浮层的打开动作。 */
    public void setOpenScenes(@Nullable Runnable value) {
        openConditions = value;
    }

    /** 绑定当前表的修改器说明入口。 */
    public void setOpenModifiers(@Nullable UiAction action) {
        openModifiers = action != null ? action : () -> {
        };
    }

    private void sync(Font font) {
        ScenarioTableSnapshot presentation = JournalClientConnection.scenario().snapshot(table);
        if (presentation == null || presentation.descriptor().options() == null) {
            controls.beginUpdate();
            controls.endUpdate();
            sceneControl = null;
            actionControl = null;
            sceneTooltip = UiRichTooltipSpec.EMPTY;
            actionTooltip = UiRichTooltipSpec.EMPTY;
            headerKey = "";
            return;
        }
        var choice = presentation.choice();
        var structure = presentation.structure();
        String input = presentation.inputKey();
        boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;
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
        var options = presentation.descriptor().options();
        var result = presentation.measurement();
        Status status = presentation.status();
        boolean ready = status == Status.CACHED;
        boolean excluded = ready && JournalProbability.hasExcludedEntries(result);
        Component excludedLabel = JournalProbability.excludedEntriesLabel();
        int actionWidth = excluded ? Math.max(ACTION_WIDTH, font.width(excludedLabel) + ACTION_LABEL_PADDING) : ACTION_WIDTH;
        var modifiers = structure.modifierNotices();

        UiControl scene = place("scene", UiControlRole.SECONDARY, x, y + 6, width - actionWidth - 2);
        scene.setSkin(UnsuspiciousUiTheme.QUIET_BUTTON_SKIN);
        Component summary = fitSceneSummary(font, ScenarioLabel.selectionSummary(options, choice.input()),
                width - actionWidth - 2);
        sceneTooltip = ScenarioLabel.selectionTooltipSpec(options, choice.input());
        scene.configure(font, summary, UnsuspiciousUiTheme.PARCHMENT.textScheme().title(),
                UiAtlas.icon(UiAtlas.Icon.CHEVRON_DOWN),
                sceneTooltip.lines(),
                () -> {
                    if (openConditions != null) {
                        openConditions.run();
                    }
                });
        sceneControl = scene;

        boolean canCalculate = status.canCalculate();
        boolean showModifierAction = ready && (!modifiers.isEmpty() || !options.controls().mods().isEmpty());
        var current = result == null ? structure : result;
        var projectionCoverage = current.projectionCoverage();
        List<Component> projectionHints = new ArrayList<>();
        if (current.possibleUnlisted()) {
            projectionHints.add(text("projection.runtime_outputs").copy().withStyle(TooltipBuilder.HINT));
        }
        if (advanced && !projectionCoverage.pathsComplete()) {
            String label = projectionCoverage.candidatesComplete() ? "paths" : "candidates";
            projectionHints.add(text("projection." + label).copy().withStyle(TooltipBuilder.HINT));
            projectionCoverage.gaps().stream().sorted().forEach(gap ->
                    projectionHints.add(text("projection.reason." + gap.name().toLowerCase(Locale.ROOT))
                            .copy().withStyle(TooltipBuilder.HINT)));
        }

        UiControlRole actionRole = excluded || showModifierAction ? UiControlRole.SECONDARY : UiControlRole.PRIMARY;
        UiControl calculate = place("calculate", actionRole, x + width - actionWidth, y + 6, actionWidth);
        if (excluded) {
            List<Component> tooltip = new ArrayList<>();
            tooltip.add(JournalProbability.excludedEntriesHint());
            if (showModifierAction) {
                boolean hasBaseline = ScenarioControlsView.hasBaselineProbability(result);
                Set<ResourceLocation> excludedRules = ScenarioControlsView.collectBaselineExcludedRules(result);
                boolean conditionalOnly = hasBaseline && allConditionalAssumptions(modifiers, excludedRules);
                tooltip.addAll(buildModifierTooltipSpec(modifiers, options.controls().mods(),
                        choice.disabledMods(), hasBaseline, conditionalOnly, excludedRules, advanced).lines());
            }
            tooltip.addAll(projectionHints);
            actionTooltip = UiRichTooltipSpec.of(tooltip);
            calculate.configure(font, excludedLabel, null, actionTooltip.lines(),
                    showModifierAction ? openModifiers : null);
            calculate.setAccessibleName(excludedLabel);
            calculate.setEnabled(true);
            calculate.setFocusable(showModifierAction);
        } else if (showModifierAction) {
            calculate.setFocusable(true);
            boolean hasBaseline = ScenarioControlsView.hasBaselineProbability(result);
            Set<ResourceLocation> excludedRules = ScenarioControlsView.collectBaselineExcludedRules(result);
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
            var modifierTooltip = buildModifierTooltipSpec(modifiers, options.controls().mods(),
                    choice.disabledMods(), hasBaseline, conditionalOnly, excludedRules, advanced);
            List<Component> tooltip = new ArrayList<>(modifierTooltip.lines());
            tooltip.addAll(projectionHints);
            actionTooltip = UiRichTooltipSpec.of(tooltip);
            calculate.configure(font, scope, null, actionTooltip.lines(), openModifiers);
            calculate.setAccessibleName(scope);
            calculate.setEnabled(true);
        } else {
            calculate.setFocusable(true);
            String labelKey = canCalculate ? "calculate" : "results.status." + status.key();
            String coverage = result == null ? "" : result.coverage();
            List<Component> tooltip = new ArrayList<>(buildCalculateTooltipLines(presentation.calculation(), canCalculate));
            if (!coverage.isEmpty()) {
                tooltip.add(text("results.coverage." + coverage + ".hint").copy().withStyle(TooltipBuilder.HINT));
            }
            tooltip.addAll(projectionHints);
            Component displayStatus = coverage.isEmpty() || "full".equals(coverage)
                    ? text(labelKey) : text("results.coverage." + coverage);
            actionTooltip = UiRichTooltipSpec.of(tooltip);
            calculate.configure(font, displayStatus,
                    null, List.copyOf(tooltip),
                    () -> JournalClientConnection.scenario().request(table, true));
            calculate.setAccessibleName(displayStatus);
            calculate.setEnabled(canCalculate);
        }
        actionControl = calculate;

        controls.endUpdate();
    }

    private static boolean allConditionalAssumptions(ModifierNotice.Summary modifiers, Set<ResourceLocation> excludedRules) {
        if (excludedRules.isEmpty()) return false;
        Map<ResourceLocation, ModifierNotice> noticeById = new LinkedHashMap<>();
        for (ModifierNotice notice : modifiers.notices()) {
            noticeById.putIfAbsent(notice.id(), notice);
        }
        for (ResourceLocation ruleId : excludedRules) {
            ModifierNotice notice = noticeById.get(ruleId);
            if (notice == null || notice.incomplete() || !hasHypotheticalCondition(notice.conditions())) {
                return false;
            }
        }
        return true;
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

    private static UiRichTooltipSpec buildModifierTooltipSpec(ModifierNotice.Summary modifiers,
                                                               Map<String, Component> controlMods,
                                                               List<String> disabledMods,
                                                               boolean hasBaseline,
                                                               boolean conditionalOnly,
                                                               Set<ResourceLocation> excludedRules,
                                                               boolean advanced) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        spec.line(text("scope.heading").copy().withStyle(TooltipBuilder.TITLE));
        if (hasBaseline) {
            String baselineHint = conditionalOnly ? "modifiers.conditional_baseline_hint" : "modifiers.baseline_hint";
            spec.iconLine(UiAtlas.TT_SPECIAL,
                    text(baselineHint).copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC), 0, false);
        } else if (!disabledMods.isEmpty()) {
            spec.line(text("modifiers.excluded_hint").copy().withStyle(TooltipBuilder.LABEL));
        }

        Map<String, ModSummary> summaries = ScenarioControlsView.summarizeModifiers(modifiers, excludedRules, controlMods);
        Set<String> disabledSet = Set.copyOf(disabledMods);
        Set<String> shownMods = new LinkedHashSet<>();
        for (var entry : controlMods.entrySet()) {
            String modId = entry.getKey();
            shownMods.add(modId);
            boolean excluded = disabledSet.contains(modId);
            ModSummary summary = summaries.get(modId);
            Component impact = excluded
                    ? text("scope.state_excluded").copy().withStyle(TooltipBuilder.HINT)
                    : (summary != null ? summary.impactText() : text("modifiers.impact_short.add"))
                            .copy().withStyle(TooltipBuilder.LABEL);
            spec.iconLine(UiAtlas.TT_MOD, entry.getValue().copy()
                    .withStyle(excluded ? TooltipBuilder.HINT : TooltipBuilder.ACCENT)
                    .append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                    .append(impact), 0, false);
        }
        for (ModSummary summary : summaries.values()) {
            if (!shownMods.add(summary.modId())) continue;
            spec.iconLine(UiAtlas.TT_MOD, summary.displayName().copy().withStyle(TooltipBuilder.BODY)
                    .append(Component.literal(" · ").withStyle(TooltipBuilder.HINT))
                    .append(summary.impactText().copy().withStyle(TooltipBuilder.LABEL)), 0, false);
        }

        if (advanced) {
            if (!excludedRules.isEmpty()) {
                spec.divider();
                String header = conditionalOnly ? "modifiers.excluded_assumptions_header" : "modifiers.unmodeled_header";
                spec.line(text(header).copy().withStyle(TooltipBuilder.HINT));
                spec.line(Component.literal(String.join(", ", excludedRules.stream()
                        .map(ResourceLocation::toString).toList())).copy().withStyle(TooltipBuilder.HINT));
            }
            Set<ResourceLocation> modeledIds = new LinkedHashSet<>();
            for (ModSummary summary : summaries.values()) {
                modeledIds.addAll(summary.modeledRuleIds());
            }
            if (!modeledIds.isEmpty()) {
                if (excludedRules.isEmpty()) {
                    spec.divider();
                }
                spec.line(text("modifiers.modeled_header").copy().withStyle(TooltipBuilder.HINT));
                spec.line(Component.literal(String.join(", ", modeledIds.stream()
                        .map(ResourceLocation::toString).toList())).copy().withStyle(TooltipBuilder.HINT));
            }
        }
        spec.divider();
        spec.line(text("modifiers.open_hint").copy().withStyle(TooltipBuilder.HINT));
        return spec.build();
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

    /**
     * 场景选择器摘要按控件实际可用文本宽度预裁剪：kit 控件内部只做硬裁，这里先以省略号收尾。
     *
     * <p>可用宽度按 kit 控件的文本带推算：左内边距 2 + 图标 10 + 间隔 3 + 右内边距 2。</p>
     */
    private static Component fitSceneSummary(Font font, Component summary, int controlWidth) {
        int available = controlWidth - SCENE_LABEL_RESERVED;
        String text = summary.getString();
        if (available <= 0 || font.width(text) <= available) {
            return summary;
        }
        return Component.literal(TextScroll.trimToWidth(font, text, available, TextScroll.DEFAULT_ELLIPSIS)).withStyle(summary.getStyle());
    }

    private UiControl place(String key, UiControlRole role, int left, int top, int controlWidth) {
        UiControl control = controls.obtain(key, role);
        control.setBounds(left, top, controlWidth, 16);
        return control;
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        UiPointerHit hit = UiInputContainer.super.hitTest(x, y);
        if (hit == null) {
            return null;
        }
        if (sceneControl != null && hit.owns(sceneControl)) {
            return JournalRichTooltip.attach(hit, sceneTooltip, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
        }
        if (actionControl != null && hit.owns(actionControl)) {
            return JournalRichTooltip.attach(hit, actionTooltip, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
        }
        return JournalRichTooltip.attachText(hit, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    @Override
    public UiChildren<UiInputTarget> inputChildren() {
        return children;
    }

    /** 按最新场景快照刷新控件。 */
    public void prepareUi() {
        sync(Minecraft.getInstance().font);
    }

    /** 绘制当前书页的场景控件。 */
    public void renderControls(GuiGraphics graphics, Font font, UiPointer pointer) {
        controls.render(graphics, font, pointer);
    }
}
