package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.text.UiLabelPresentation;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalControls;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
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
 * 网格页的紧凑条件栏：展示当前条件勾选摘要、打开条件勾选浮层、触发计算与查看模组联动/概率说明。
 */
public final class ScenarioPanel implements UiInputContainer {
    private static final int STATUS_WIDTH = 18;
    private static final int CONTROL_GAP = 2;
    private static final int BUTTON_PADDING = 10;
    private static final int DETAIL_INDENT = 8;
    private static final String LIST_SEPARATOR_KEY = "screen.unsuspiciousblock.archaeology_journal.function.param.list_separator";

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
    @Nullable
    private UiControl modsControl;
    private UiRichTooltipSpec sceneTooltip = UiRichTooltipSpec.EMPTY;
    private UiRichTooltipSpec actionTooltip = UiRichTooltipSpec.EMPTY;
    private UiRichTooltipSpec modsTooltip = UiRichTooltipSpec.EMPTY;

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
            JournalControls.finishRows(controls);
            sceneControl = null;
            actionControl = null;
            modsControl = null;
            sceneTooltip = UiRichTooltipSpec.EMPTY;
            actionTooltip = UiRichTooltipSpec.EMPTY;
            modsTooltip = UiRichTooltipSpec.EMPTY;
            headerKey = "";
            return;
        }
        var choice = presentation.choice();
        String input = presentation.inputKey();
        boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;
        String key = table + "#" + presentation.descriptor().ref().token() + "#" + input + "#" + presentation.status() + "#"
                + presentation.revision() + "#" + advanced + "#"
                + Minecraft.getInstance().getLanguageManager().getSelected();
        if (headerKey.equals(key) && measuredFont == font) {
            return;
        }
        headerKey = key;
        measuredFont = font;
        controls.beginUpdate();

        int x = layout.rightPageX() + 4;
        int width = layout.rightPageWidth() - 8;
        var session = JournalClientConnection.scenario();
        var personal = session.personal(table);
        int rowY = layout.rightPageY() + 12;
        if (personal != null) {
            int top = layout.rightPageY() + 2;
            var bar = place("personal", UiControlRole.SECONDARY, x, top, width);
            PersonalScenarioBar.configure(bar, font, session, personal, advanced);
            rowY = top + PersonalScenarioBar.ROW_STEP;
        }
        var options = presentation.descriptor().options();
        var result = presentation.measurement();
        Status status = presentation.status();
        boolean ready = status == Status.CACHED;
        boolean canCalculate = status.canCalculate();
        boolean inProgress = !ready && !canCalculate;
        var modifiers = presentation.modifierNotices();

        var sources = ScenarioControlsView.Modifiers.current(presentation);
        var controlMods = options.controls().mods();
        boolean showMods = !modifiers.isEmpty() || !controlMods.isEmpty() || !sources.summaries().isEmpty();
        var projectionCoverage = presentation.projectionCoverage();
        List<Component> advancedHints = new ArrayList<>();
        if (advanced && !projectionCoverage.pathsComplete()) {
            String label = projectionCoverage.candidatesComplete() ? "paths" : "candidates";
            advancedHints.add(text("projection." + label).copy().withStyle(TooltipBuilder.HINT));
            projectionCoverage.gaps().stream().sorted().forEach(gap ->
                    advancedHints.add(text("projection.reason." + gap.name().toLowerCase(Locale.ROOT))
                            .copy().withStyle(TooltipBuilder.HINT)));
        }

        boolean missingSite = result != null && result.missingProbeSite();
        boolean hasBaseline = sources.hasBaseline();
        boolean excludedEntries = result != null && result.excludedEntries();
        boolean possibleUnlisted = presentation.possibleUnlisted();
        String coverage = result == null ? "" : result.coverage(projectionCoverage.candidatesComplete());
        boolean hasPartialFallback = "partial".equals(coverage)
                && !hasBaseline && !possibleUnlisted && !missingSite && !excludedEntries;
        boolean hasCoverageNotice = "unknown".equals(coverage) || "empty".equals(coverage) || hasPartialFallback;
        boolean hasNotices = hasBaseline || missingSite || possibleUnlisted || excludedEntries
                || hasCoverageNotice || !advancedHints.isEmpty();

        // 可计算状态保留独立的计算主按钮；等待与就绪提示在存在模组入口时合并到单个按钮中。
        boolean showActionButton = canCalculate || (!showMods && (inProgress || hasNotices));
        Component action = text(status.actionKey());
        Component baseline = text(hasBaseline && allConditionalAssumptions(modifiers, sources.excludedRules())
                ? "modifiers.conditional_baseline_hint" : "modifiers.baseline_hint");
        List<Component> excludedSources = hasBaseline ? sources.excludedBaselineSources() : List.of();
        List<Component> calculationLines = ready ? List.of() : ScenarioControlsView.calculationTooltip(presentation.calculation());

        int statusWidth = canCalculate ? font.width(action) + BUTTON_PADDING : STATUS_WIDTH;
        int available = width - (showActionButton ? statusWidth + CONTROL_GAP : 0);

        modsControl = null;
        modsTooltip = UiRichTooltipSpec.EMPTY;
        int modsWidth = 0;
        if (showMods) {
            var owners = new LinkedHashSet<>(controlMods.keySet());
            owners.addAll(sources.summaries().keySet());
            UiIcon modsIcon = inProgress ? UiAtlas.statusBadge(status)
                    : hasNotices ? UiAtlas.icon(UiAtlas.Icon.NOTICE) : null;
            UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder()
                    .iconLine(UiAtlas.TT_MOD, text("modifiers.heading").copy().withStyle(TooltipBuilder.TITLE), 0, false);
            if (inProgress) {
                calculationLines.forEach(spec::line);
            }
            if (hasNotices) {
                spec.divider();
                appendNoticeEntries(spec, missingSite, hasBaseline, baseline, excludedSources,
                        possibleUnlisted, excludedEntries, coverage, hasPartialFallback, advancedHints);
            }
            if (inProgress || hasNotices) {
                spec.divider();
            }
            spec.line(text("modifiers.open_hint").copy().withStyle(TooltipBuilder.HINT));
            modsTooltip = spec.build();

            UiControl button = place("modifiers", UiControlRole.SECONDARY, x, rowY, width);
            Component modsLabel = text("mods_count", owners.size());
            button.configure(font, modsLabel, modsIcon, modsTooltip.lines(), openModifiers);
            int padPerSide = BUTTON_PADDING / 2;
            if (button.preferredWidth(font, padPerSide) > available / 2) {
                modsLabel = text("mods_short");
                button.configure(font, modsLabel, modsIcon, modsTooltip.lines(), openModifiers);
            }
            modsWidth = button.preferredWidth(font, padPerSide);
            button.setBounds(x + width - modsWidth, rowY, modsWidth, 16);
            button.setAccessibleName(buildModsAccessibleName(owners.size(), inProgress, status,
                    hasBaseline, baseline, hasNotices, coverage, missingSite, possibleUnlisted, excludedEntries));
            modsControl = button;
        }

        int sceneWidth = width;
        if (showActionButton) {
            sceneWidth -= statusWidth + CONTROL_GAP;
        }
        if (showMods) {
            sceneWidth -= modsWidth + CONTROL_GAP;
        }

        UiControl scene = place("scene", UiControlRole.SECONDARY, x, rowY, sceneWidth);
        scene.setSkin(UnsuspiciousUiTheme.QUIET_BUTTON_SKIN);
        var selection = ScenarioLabel.selectionSummary(options, choice.input());
        Component summary = switch (JournalProbability.outputScope()) {
            case WITHIN_CALL -> text("within_call").copy().append(" · ").append(selection);
            case PREVIEW -> text("preview").copy().append(" · ").append(selection);
            case ITEM, FINAL, CHILD, SOURCE_GROUP -> selection;
        };
        sceneTooltip = ScenarioLabel.selectionTooltipSpec(options, choice.input());
        scene.setTextOverflow(UiLabelPresentation.Overflow.ELLIPSIS);
        scene.configure(font, summary,
                UnsuspiciousUiTheme.PARCHMENT.textScheme().title(), UiAtlas.icon(UiAtlas.Icon.CHEVRON_DOWN),
                sceneTooltip.lines(), openConditions == null ? null : openConditions::run);
        scene.setAccessibleName(summary);
        sceneControl = scene;

        actionControl = null;
        actionTooltip = UiRichTooltipSpec.EMPTY;
        if (showActionButton) {
            var role = canCalculate ? UiControlRole.PRIMARY : UiControlRole.SECONDARY;
            var slot = place("calculate", role, x + sceneWidth + CONTROL_GAP, rowY, statusWidth);
            UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
            if (canCalculate) {
                calculationLines.forEach(spec::line);
                actionTooltip = spec.build();
                slot.configure(font, action, null, actionTooltip.lines(),
                        () -> JournalClientConnection.scenario().request(table, true));
                slot.setAccessibleName(action);
            } else {
                if (inProgress) {
                    calculationLines.forEach(spec::line);
                    if (hasNotices) {
                        spec.divider();
                    }
                } else {
                    spec.line(text("results.notice_title").copy().withStyle(TooltipBuilder.TITLE));
                }
                if (hasNotices) {
                    appendNoticeEntries(spec, missingSite, hasBaseline, baseline, excludedSources,
                            possibleUnlisted, excludedEntries, coverage, hasPartialFallback, advancedHints);
                }
                actionTooltip = spec.build();
                UiIcon icon = inProgress ? UiAtlas.statusBadge(status) : UiAtlas.icon(UiAtlas.Icon.NOTICE);
                UiControls.configureIcon(slot, font, icon, actionTooltip.lines(), null);
                Component statusLabel = inProgress ? text("results.status." + status.key())
                        : firstNoticeSummary(hasBaseline, baseline, missingSite, possibleUnlisted,
                        excludedEntries, coverage, advancedHints);
                slot.setAccessibleName(statusLabel);
            }
            slot.setEnabled(true);
            actionControl = slot;
        }

        JournalControls.finishRows(controls);
    }

    private static void appendNoticeEntries(UiRichTooltipSpec.Builder spec, boolean missingSite, boolean hasBaseline,
                                            Component baselineHint, List<Component> excludedSources,
                                            boolean possibleUnlisted, boolean excludedEntries, String coverage,
                                            boolean hasPartialFallback, List<Component> advancedHints) {
        if (hasBaseline) {
            spec.line(baselineHint.copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC));
            if (!excludedSources.isEmpty()) {
                spec.line(text("modifiers.excluded_sources", joinNames(excludedSources))
                        .copy().withStyle(TooltipBuilder.LABEL), DETAIL_INDENT, false);
            }
        }
        if (missingSite) {
            spec.line(text("modifiers.no_loaded_chunk").copy().withStyle(TooltipBuilder.LABEL));
        }
        if (possibleUnlisted) {
            spec.line(text("projection.runtime_outputs").copy().withStyle(TooltipBuilder.LABEL));
        }
        if (excludedEntries) {
            spec.line(text("results.excluded_entries_hint").copy().withStyle(TooltipBuilder.LABEL));
        }
        if ("unknown".equals(coverage)) {
            spec.line(text("results.coverage.unknown").copy().withStyle(TooltipBuilder.BODY));
            spec.line(text("results.coverage.unknown.hint").copy().withStyle(TooltipBuilder.HINT));
        } else if ("empty".equals(coverage)) {
            spec.line(text("results.coverage.empty.hint").copy().withStyle(TooltipBuilder.LABEL));
        } else if (hasPartialFallback) {
            spec.line(text("results.coverage.partial.hint").copy().withStyle(TooltipBuilder.LABEL));
        }
        if (!advancedHints.isEmpty()) {
            spec.divider();
            advancedHints.forEach(spec::line);
        }
    }

    private static Component firstNoticeSummary(boolean hasBaseline, Component baselineHint, boolean missingSite,
                                                  boolean possibleUnlisted, boolean excludedEntries,
                                                  String coverage, List<Component> advancedHints) {
        if (hasBaseline) return baselineHint;
        if (missingSite) return text("modifiers.no_loaded_chunk");
        if (possibleUnlisted) return text("projection.runtime_outputs");
        if (excludedEntries) return text("results.excluded_entries_hint");
        if (!coverage.isEmpty() && !"full".equals(coverage)) return text("results.coverage." + coverage + ".hint");
        return advancedHints.isEmpty() ? text("results.notice_title") : advancedHints.getFirst();
    }

    private static Component buildModsAccessibleName(int modCount, boolean inProgress, Status status,
                                                       boolean hasBaseline, Component baselineHint, boolean hasNotices,
                                                       String coverage, boolean missingSite, boolean possibleUnlisted,
                                                       boolean excludedEntries) {
        MutableComponent name = text("mods_count", modCount).copy();
        if (inProgress) {
            name.append(": ").append(text("results.status." + status.key()));
        } else if (hasNotices) {
            name.append(": ").append(firstNoticeSummary(hasBaseline, baselineHint, missingSite,
                    possibleUnlisted, excludedEntries, coverage, List.of()));
        }
        return name.append(": ").append(text("modifiers.open_hint"));
    }

    private static Component joinNames(List<Component> names) {
        Component separator = Component.translatable(LIST_SEPARATOR_KEY);
        MutableComponent joined = Component.empty().append(names.getFirst().copy());
        for (int index = 1; index < names.size(); index++) {
            joined.append(separator).append(names.get(index).copy());
        }
        return joined;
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

    private UiControl place(String key, UiControlRole role, int left, int top, int controlWidth) {
        UiControl control = controls.obtain(key, role);
        control.setLayoutKey("journal/scenario/" + key);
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
        if (modsControl != null && hit.owns(modsControl)) {
            return JournalRichTooltip.attach(hit, modsTooltip, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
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
