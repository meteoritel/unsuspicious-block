package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability;
import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.text.UiLabelPresentation;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.JournalBookBackground;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalControls;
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
    private static final int STATUS_WIDTH = 18;
    private static final int CONTROL_GAP = 2;
    private static final int BUTTON_PADDING = 10;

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
            JournalControls.finishRows(controls);
            sceneControl = null;
            actionControl = null;
            sceneTooltip = UiRichTooltipSpec.EMPTY;
            actionTooltip = UiRichTooltipSpec.EMPTY;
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
        var modifiers = presentation.modifierNotices();

        var sources = ScenarioControlsView.Modifiers.current(presentation);
        var controlMods = options.controls().mods();
        boolean showMods = !modifiers.isEmpty() || !controlMods.isEmpty() || !sources.summaries().isEmpty();
        var projectionCoverage = presentation.projectionCoverage();
        List<Component> projectionHints = new ArrayList<>();
        boolean missingSite = result != null && result.missingProbeSite();
        if (missingSite) {
            projectionHints.add(text("modifiers.no_loaded_chunk").copy().withStyle(TooltipBuilder.HINT));
        }
        if (presentation.possibleUnlisted()) {
            projectionHints.add(text("projection.runtime_outputs").copy().withStyle(TooltipBuilder.HINT));
        }
        if (advanced && !projectionCoverage.pathsComplete()) {
            String label = projectionCoverage.candidatesComplete() ? "paths" : "candidates";
            projectionHints.add(text("projection." + label).copy().withStyle(TooltipBuilder.HINT));
            projectionCoverage.gaps().stream().sorted().forEach(gap ->
                    projectionHints.add(text("projection.reason." + gap.name().toLowerCase(Locale.ROOT))
                            .copy().withStyle(TooltipBuilder.HINT)));
        }

        String coverage = result == null ? "" : result.coverage(projectionCoverage.candidatesComplete());
        boolean showStatus = !ready || sources.hasBaseline() || !"full".equals(coverage) || !projectionHints.isEmpty();
        boolean canCalculate = status.canCalculate();
        Component action = text(status.actionKey());
        var owners = new LinkedHashSet<>(controlMods.keySet());
        owners.addAll(sources.summaries().keySet());
        Component mods = text("mods_count", owners.size());
        var baseline = text(sources.hasBaseline() && allConditionalAssumptions(modifiers, sources.excludedRules())
                ? "modifiers.conditional_baseline_hint" : "modifiers.baseline_hint");
        int statusWidth = canCalculate ? font.width(action) + BUTTON_PADDING : STATUS_WIDTH;
        int available = width - (showStatus ? statusWidth + CONTROL_GAP : 0);
        if (showMods && font.width(mods) + BUTTON_PADDING > available / 2) {
            mods = text("mods_short");
        }
        int modsWidth = font.width(mods) + BUTTON_PADDING;
        int sceneWidth = width;
        if (showStatus) {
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
            case ITEM, FINAL, CHILD -> selection;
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
        if (showStatus) {
            var role = canCalculate ? UiControlRole.PRIMARY : UiControlRole.SECONDARY;
            var slot = place("calculate", role, x + sceneWidth + CONTROL_GAP, rowY, statusWidth);
            var tooltip = new ArrayList<Component>();
            if (!ready) tooltip.addAll(ScenarioControlsView.calculationTooltip(presentation.calculation()));
            if (!coverage.isEmpty() && !"full".equals(coverage)) {
                tooltip.add(text("results.coverage." + coverage + ".hint").copy().withStyle(TooltipBuilder.HINT));
            }
            if (sources.hasBaseline()) {
                tooltip.add(baseline.copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC));
            }
            tooltip.addAll(projectionHints);
            if (canCalculate) {
                slot.configure(font, action, null, tooltip, () -> JournalClientConnection.scenario().request(table, true));
                slot.setAccessibleName(action);
            } else {
                var icon = ready ? UiAtlas.icon(UiAtlas.Icon.HELP) : UiAtlas.statusBadge(status);
                UiControls.configureIcon(slot, font, icon, tooltip, null);
                Component statusLabel = text("results.status." + status.key());
                if (ready && sources.hasBaseline()) {
                    statusLabel = baseline;
                } else if (ready && !coverage.isEmpty() && !"full".equals(coverage)) {
                    statusLabel = text("results.coverage." + coverage + ".hint");
                } else if (ready && !projectionHints.isEmpty()) {
                    statusLabel = projectionHints.getFirst();
                }
                slot.setAccessibleName(statusLabel);
            }
            slot.setEnabled(true);
            actionControl = slot;
            actionTooltip = UiRichTooltipSpec.of(tooltip);
        }

        if (showMods) {
            var description = new ArrayList<Component>();
            description.add(text("mods_count", owners.size()).copy().withStyle(TooltipBuilder.TITLE));
            description.add(text("modifiers.open_hint").copy().withStyle(TooltipBuilder.HINT));
            if (missingSite) description.add(text("modifiers.no_loaded_chunk").copy().withStyle(TooltipBuilder.HINT));
            var button = place("modifiers", UiControlRole.SECONDARY, x + width - modsWidth, rowY, modsWidth);
            button.configure(font, mods, null, description, openModifiers);
            button.setAccessibleName(text("mods_count", owners.size()).copy().append(" · ").append(text("modifiers.open_hint")));
        }

        JournalControls.finishRows(controls);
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
