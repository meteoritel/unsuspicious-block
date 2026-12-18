package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiControlGroup;
import com.meteorite.meteosuikit.api.control.UiControls;
import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiOverlay;
import com.meteorite.meteosuikit.api.control.UiWidgetRow;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.UiChildren;
import com.meteorite.meteosuikit.api.input.UiInputContainer;
import com.meteorite.meteosuikit.api.input.UiInputContext;
import com.meteorite.meteosuikit.api.input.UiInputTarget;
import com.meteorite.meteosuikit.api.input.UiPointer;
import com.meteorite.meteosuikit.api.input.UiPointerHit;
import com.meteorite.meteosuikit.api.layout.UiFlowLayout;
import com.meteorite.meteosuikit.api.layout.UiLinearLayout;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiLayer;
import com.meteorite.meteosuikit.api.render.UiTooltipPresenter;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.meteosuikit.api.text.TextScroll;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.overlay.JournalOverlays;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioParamsOverlay;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.GroupChoiceState;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModSummary;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.Row;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioUi;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalControls;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Option;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 网格页顶栏打开的分层条件与模组选择浮层：上方集中展示工具栏、计算地点与实时说明、独立模组开关条，
 * 下方滚动列表按地点模式专注呈现原表与当前计入模组的可调条件。
 */
final class ScenarioConditionOverlay implements JournalOverlays.Surface, UiInputContainer {
    private static final UiTextScheme TEXT_COLORS = UnsuspiciousUiTheme.PARCHMENT.textScheme();
    private static final int OVERLAY_MAX_WIDTH = 316;
    private static final int LIST_ROW_HEIGHT = 16;
    private static final int ENV_ROW_HEIGHT = 16;
    private static final int MOD_CHIP_HEIGHT = 16;
    private static final int MOD_CHIP_GAP = 4;
    private static final int MOD_CHIP_MIN_WIDTH = 46;

    private final JournalOverlays owner;
    private final ResourceLocation table;
    private final SimulationOptions options;
    private ScenarioParams params;
    private final ScenarioSession session;
    private final ScenarioSession.Draft baseDraft;
    private @Nullable Component error;
    private List<Component> probeNotes = List.of();
    private @Nullable Runnable cancelProbe;
    private ScenarioSession.CalculationState calculation = Status.UNCOMPUTED;
    private boolean discardOnClose;
    private final Set<String> draftConditions = new LinkedHashSet<>();
    private final Set<String> disabledMods = new LinkedHashSet<>();
    private Environment draftEnvironment;
    private final boolean hasMods;
    private final boolean showEnvironmentSelector;
    private final Map<Environment, UiControl> environmentButtons = new EnumMap<>(Environment.class);
    private final UiWidgetRow environmentRow = new UiWidgetRow(4, UiWidgetRow.Alignment.START);
    private final UiControlGroup modControls = new UiControlGroup();
    private final Map<String, UiControl> modButtons = new LinkedHashMap<>();
    private Map<String, ModSummary> modSummaries = Map.of();
    private ScenarioTableSnapshot summarySnapshot;
    private SimulationInput summaryInput;
    private sealed interface ConditionRow permits Heading, GroupChoice, Independent {}
    private record Heading(Component title) implements ConditionRow {}
    private record GroupChoice(ExclusiveScenarioGroup group, Option option, Component title,
                               GroupChoiceState state) implements ConditionRow {}
    private record Independent(Row row) implements ConditionRow {}

    private List<ConditionRow> rows = List.of();
    private SimulationInput rowInput;
    private Selection rowWorld;
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private final UiListView<ConditionRow> list;
    private final UiChildren<UiControl> actions = new UiChildren<>();
    private final UiControl probe;
    private final UiControl paramsButton;
    private final UiControl clear;
    private final UiControl primaryButton;
    private final UiControl applyOnlyButton;
    private final UiWidgetRow confirmationRow = new UiWidgetRow(4, UiWidgetRow.Alignment.START);
    private final UiLayer layer;
    private UiRect bounds = new UiRect(0, 0, 1, 1);
    private UiRect statusPillBounds = new UiRect(0, 0, 0, 0);
    private UiRect envCaptionBounds = new UiRect(0, 0, 0, 0);
    private UiRect feedbackBounds = new UiRect(0, 0, 0, 0);
    private @Nullable Component envCaption;
    private int modBarTop;

    ScenarioConditionOverlay(JournalOverlays owner, ResourceLocation table, SimulationOptions options,
                             List<String> currentConditions, ScenarioParams currentParams) {
        this.owner = owner;
        this.table = table;
        this.options = options;
        session = JournalClientConnection.scenario();
        baseDraft = session.editorDraft(table, currentConditions, currentParams);
        params = baseDraft.input().params();
        draftConditions.addAll(baseDraft.input().enabledConditions());
        disabledMods.addAll(baseDraft.input().disabledMods());
        draftEnvironment = baseDraft.input().environment();
        hasMods = !options.controls().mods().isEmpty();
        showEnvironmentSelector = ScenarioControlsView.hasEnvironmentSelector(options);
        modControls.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT);

        Font font = Minecraft.getInstance().font;
        list = new UiListView<>(() -> UnsuspiciousUiTheme.PARCHMENT, this::renderConditionRow);
        list.setRowHeight(LIST_ROW_HEIGHT);
        list.setSelectionMarkerVisible(false);
        list.setEmptyMessage(Component.empty());
        list.setActivateOnSingleClick(true);
        list.setOnActivate(this::toggle);
        refreshConditionRows();

        UiRect unlaid = new UiRect(0, 0, 0, 0);
        probe = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, ScenarioSession.text("probe.short"), UiAtlas.SYNC_PLAYER, List.of(), this::syncPlayer);
        paramsButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, ScenarioSession.text("params.short"), UiAtlas.icon(UiAtlas.Icon.PARAMS), List.of(), () ->
                owner.push(new ScenarioParamsOverlay(owner, options, draft(), updated -> {
                    params = updated;
                    error = null;
                })));
        clear = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, ScenarioSession.text("scope.reset_default"), UiAtlas.icon(UiAtlas.Icon.RESET), List.of(), () -> {
                    var defaults = options.defaultInput(params);
                    draftConditions.clear();
                    draftConditions.addAll(defaults.enabledConditions());
                    disabledMods.clear();
                    draftEnvironment = defaults.environment();
                    error = null;
                    refreshConditionRows();
                    syncEnvironmentButtons();
                });

        if (showEnvironmentSelector) {
            for (Environment environment : ScenarioControlsView.environmentOrder()) {
                Component label = ScenarioControlsView.environmentLabel(environment);
                UiControl envButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                        unlaid, font, label, () -> selectDraftEnvironment(environment));
                environmentButtons.put(environment, envButton);
                environmentRow.add(envButton, UiLinearLayout.Child.remain());
            }
            syncEnvironmentButtons();
        }

        primaryButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.PRIMARY,
                unlaid, font, ScenarioSession.text("params.apply_calculate"), this::submitPrimary);
        applyOnlyButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, ScenarioSession.text("params.apply_only"), () -> submitDraft(session::applyDraft));
        var cancelButton = UiControls.button(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY,
                unlaid, font, Component.translatable("gui.cancel"), () -> {
            session.discardDraft(baseDraft);
            discardOnClose = true;
            owner.pop();
        });
        actions.addAll(List.of(probe, paramsButton, clear));
        for (UiControl action : List.of(primaryButton, applyOnlyButton, cancelButton)) {
            confirmationRow.add(action, UiLinearLayout.Child.remain());
        }

        children.add(actions);
        if (showEnvironmentSelector) children.add(environmentRow);
        if (hasMods) children.add(modControls);
        children.add(list);
        children.add(confirmationRow);
        layer = owner.layer(new UiOverlay(this),
                (graphics, rowFont, pointer, depth) -> render(graphics, rowFont, pointer));
    }

    private void syncPlayer() {
        error = null;
        probeNotes = List.of();
        cancelProbe = session.requestPlayerProbeForDraft(draft(), result -> {
            cancelProbe = null;
            probeNotes = result.notes();
            var input = result.input();
            if (input == null) return;
            draftConditions.clear();
            draftConditions.addAll(input.enabledConditions());
            disabledMods.clear();
            disabledMods.addAll(input.disabledMods());
            params = input.params();
            draftEnvironment = input.environment();
            refreshConditionRows();
            syncEnvironmentButtons();
        });
    }

    private void refreshModSummaries(SimulationInput input) {
        var current = session.snapshot(table);
        if (current == summarySnapshot && input.equals(summaryInput)) {
            return;
        }
        summaryInput = input;
        summarySnapshot = current;
        if (current == null) {
            modSummaries = Map.of();
            return;
        }
        var resolved = options.resolve(input.enabledConditions(), input.disabledMods(), input.params(), input.environment());
        String draftKey = resolved.map(SimulationInput::key).orElse("");
        modSummaries = ScenarioControlsView.Modifiers.draft(current, draftKey).summaries();
    }

    private void renderConditionRow(GuiGraphics graphics, Font rowFont, ConditionRow option, int index, UiRect row,
                                    boolean selected, boolean hovered, boolean focused) {
        int textY = row.y() + (row.height() - rowFont.lineHeight) / 2;
        if (option instanceof Heading(var title)) {
            graphics.fill(row.x() + 1, row.y() + 1, row.right() - 1, row.bottom(), JournalPalette.CARD_SUBTLE_LIGHT);
            String clipped = TextScroll.trimToWidth(rowFont, title.getString(), row.width() - 14, TextScroll.DEFAULT_ELLIPSIS);
            graphics.drawString(rowFont, clipped, row.x() + 7, textY, TEXT_COLORS.title(), false);
            return;
        }

        Component title;
        UiIcon icon;
        int color;
        int badgeReserve = 0;
        if (option instanceof GroupChoice choice) {
            var state = choice.state();
            title = choice.title();
            icon = state.icon();
            color = state.nameColor(TEXT_COLORS.positive());
        } else {
            Row condition = ((Independent) option).row();
            var state = condition.state(options, rowInput, rowWorld);
            title = condition.title();
            icon = condition.icon(state);
            color = condition.nameColor(state);
            Component badge = condition.statusBadge(state);
            if (badge != null) {
                int badgeWidth = rowFont.width(badge);
                badgeReserve = badgeWidth + 10;
                graphics.drawString(rowFont, badge, row.right() - 6 - badgeWidth, textY,
                        condition.statusColor(state), false);
            }
        }
        int textX = row.x() + 7;
        if (icon != null) {
            icon.render(graphics, textX, row.y() + (row.height() - UiAtlas.ICON_SIZE) / 2);
            textX += UiAtlas.ICON_SIZE + 4;
        }
        int nameWidth = Math.max(0, row.right() - 6 - badgeReserve - textX);
        String clipped = TextScroll.trimToWidth(rowFont, title.getString(), nameWidth, TextScroll.DEFAULT_ELLIPSIS);
        graphics.drawString(rowFont, clipped, textX, textY, color, false);
    }

    private void refreshConditionRows() {
        rowInput = draft().input();
        rowWorld = options.worldSelection(rowInput);
        List<ConditionRow> next = new ArrayList<>();
        for (var group : ScenarioControlsView.activeGroups(options, rowInput)) {
            next.add(new Heading(ScenarioLabel.groupTitle(group)));
            for (var option : ScenarioControlsView.groupChoices(group)) {
                next.add(new GroupChoice(group, option, ScenarioLabel.groupOptionLabel(options, group, option),
                        ScenarioControlsView.groupChoiceState(options, group, option, rowInput)));
            }
        }
        for (Row row : ScenarioControlsView.activeConditionRows(options, disabledMods)) {
            next.add(row.condition() == null ? new Heading(row.title()) : new Independent(row));
        }
        if (!rows.equals(next)) {
            rows = List.copyOf(next);
            list.setItems(rows);
        }
        if (!list.focusState().isVisible()) list.setSelectedIndex(-1);
    }

    private void selectDraftEnvironment(Environment environment) {
        if (draftEnvironment == environment) return;
        applyEnvironmentEdit(options.withEnvironment(draft().input(), environment));
    }

    private void applyEnvironmentEdit(SimulationInput edited) {
        draftEnvironment = edited.environment();
        draftConditions.clear();
        draftConditions.addAll(edited.enabledConditions());
        error = null;
        refreshConditionRows();
        syncEnvironmentButtons();
    }

    private void syncEnvironmentButtons() {
        environmentButtons.forEach((environment, control) -> {
            control.setSelected(environment == draftEnvironment);
            control.setEnabled(cancelProbe == null);
        });
    }

    private boolean modConflict(String modId) {
        return options.modConflict(modId, draftConditions, disabledMods, draftEnvironment);
    }

    private void toggleMod(String modId) {
        if (modConflict(modId)) return;
        if (!disabledMods.add(modId)) {
            disabledMods.remove(modId);
        }
        applyEnvironmentEdit(ScenarioSession.withoutInactiveGroupSelections(options, draft().input()));
    }

    private void toggle(ConditionRow row) {
        switch (row) {
            case Heading ignored -> {
                if (!list.focusState().isVisible()) list.setSelectedIndex(-1);
            }
            case GroupChoice choice -> {
                var group = choice.group();
                var option = choice.option();
                var input = draft().input();
                if (choice.state().selected() || choice.state().disabled()) {
                    if (!list.focusState().isVisible()) list.setSelectedIndex(-1);
                    return;
                }
                options.selectGroup(input, group.id(), option.id()).ifPresentOrElse(this::applyEnvironmentEdit,
                        () -> error = ScenarioSession.text("scope.location_conflict_state"));
            }
            case Independent(var independent) -> {
                var condition = independent.condition();
                if (condition == null) return;
                editCondition(condition, options.cycleConditionChange(condition, rowInput.enabledConditions(),
                        rowInput.disabledMods(), rowInput.environment(), rowWorld));
            }
        }
    }

    private void editCondition(ConditionOption condition, @Nullable SimulationOptions.ConditionChange change) {
        if (change == null) return;
        draftConditions.clear();
        draftConditions.addAll(change.enabled());
        draftEnvironment = options.conditionEnvironment(condition, draftEnvironment);
        error = null;
        refreshConditionRows();
        syncEnvironmentButtons();
    }

    /** 右键撤销命中条件的显式选择，并拦截同次点击的循环动作。 */
    @Override
    public boolean mousePressed(UiInputContext context) {
        if (context.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT && context.hit() != null) {
            int index = context.hit().rowIndex(list);
            if (index >= 0) {
                if (context.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT && cancelProbe == null
                        && rows.get(index) instanceof Independent(var row) && row.canReset(rowInput)) {
                    var condition = row.condition();
                    if (condition != null) editCondition(condition, options.setCondition(
                            condition, rowInput.enabledConditions(), rowInput.disabledMods(), rowInput.environment(), null));
                }
                return true;
            }
        }
        return UiInputContainer.super.mousePressed(context);
    }

    private ScenarioSession.Draft draft() {
        return baseDraft.withInput(new SimulationInput(List.copyOf(draftConditions), List.copyOf(disabledMods), params, draftEnvironment));
    }

    private void submitPrimary() {
        submitDraft(calculation.status() == Status.CACHED ? session::applyDraft : session::applyDraftAndSimulate);
    }

    private void submitDraft(Function<ScenarioSession.Draft, ScenarioSession.CommitResult> submit) {
        var result = submit.apply(draft());
        if (!result.applied()) {
            error = result.error();
            return;
        }
        discardOnClose = true;
        owner.pop();
    }

    @Override
    public void closed() {
        if (cancelProbe != null) cancelProbe.run();
        var current = draft();
        if (!discardOnClose && !current.input().equals(baseDraft.input())) session.preserveDraft(current);
    }

    private List<Component> buildStatusPillTooltip() {
        Status status = calculation.status();
        ChatFormatting titleStyle = switch (status) {
            case CACHED -> TooltipBuilder.POSITIVE;
            case PENDING, QUERYING, RETRIEVING -> TooltipBuilder.TITLE;
            case FAILED, QUERY_FAILED -> TooltipBuilder.NEGATIVE;
            case UNCOMPUTED -> TooltipBuilder.BODY;
        };
        List<Component> tip = new ArrayList<>();
        tip.add(ScenarioSession.text("results.status." + status.key()).copy().withStyle(titleStyle));
        if (calculation instanceof ScenarioSession.Failed(var reason)) {
            tip.add(ScenarioSession.text("failure." + reason).copy().withStyle(TooltipBuilder.NEGATIVE));
        } else if (status != Status.CACHED) {
            tip.add(ScenarioSession.text(status.key())
                    .copy().withStyle(TooltipBuilder.LABEL));
        }
        if (status.canCalculate()) {
            tip.add(ScenarioSession.text("results.status.recalculate_hint").copy().withStyle(TooltipBuilder.HINT));
        }
        return List.copyOf(tip);
    }

    private void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        ScenarioUi.renderPage(graphics, bounds);
        graphics.drawString(font, ScenarioSession.text(hasMods ? "scope.overlay_title" : "conditions.overlay_title"),
                bounds.x() + 8, bounds.y() + 9, TEXT_COLORS.title(), false);

        graphics.drawString(font, ScenarioSession.text("params.simulation_only"),
                bounds.x() + 8, bounds.y() + 20, TEXT_COLORS.hint(), false);
        Status status = calculation.status();
        Component statusLabel = statusLabel();
        JournalPalette.drawStatPill(graphics, statusPillBounds.x(), statusPillBounds.y(),
                statusPillBounds.width(), statusPillBounds.height(), pointer.contains(statusPillBounds));
        UiAtlas.statusBadge(status).render(graphics, statusPillBounds.right() - 14, statusPillBounds.y() + 1);
        graphics.drawString(font, statusLabel, statusPillBounds.x() + 5,
                statusPillBounds.y() + 3, statusPillColor(status), false);

        graphics.fill(bounds.x() + 8, bounds.y() + 32, bounds.right() - 8, bounds.y() + 33, JournalPalette.SEPARATOR);
        for (UiControl action : actions) action.render(graphics, font, pointer);
        if (showEnvironmentSelector) {
            environmentRow.render(graphics, font, pointer);
            if (envCaption != null) {
                String caption = TextScroll.trimToWidth(font, envCaption.getString(), envCaptionBounds.width(), TextScroll.DEFAULT_ELLIPSIS);
                graphics.drawString(font, caption, envCaptionBounds.x(), envCaptionBounds.y(),
                        TEXT_COLORS.label(), false);
            }
        }
        if (hasMods) {
            graphics.drawString(font, ScenarioSession.text("scope.bar_label"),
                    bounds.x() + 8, modBarTop + (MOD_CHIP_HEIGHT - font.lineHeight) / 2,
                    TEXT_COLORS.label(), false);
            modControls.render(graphics, font, pointer);
        }

        list.render(graphics, font, pointer);
        if (rows.isEmpty()) {
            JournalPalette.drawEmptyState(graphics, font, list.bounds(), new ItemStack(Items.COMPASS),
                    emptyListMessage(), UnsuspiciousUiTheme.PARCHMENT.textScheme());
        }
        if (error != null || !probeNotes.isEmpty()) {
            Component message = error == null ? probeNotes.getFirst() : error;
            String clipped = TextScroll.trimToWidth(font, message.getString(), feedbackBounds.width(), TextScroll.DEFAULT_ELLIPSIS);
            graphics.drawString(font, clipped, feedbackBounds.x(), feedbackBounds.y(),
                    error == null ? TEXT_COLORS.label() : TEXT_COLORS.negative(), false);
        }
        graphics.fill(bounds.x() + 8, bounds.bottom() - 35, bounds.right() - 8, bounds.bottom() - 34, JournalPalette.SEPARATOR);
        confirmationRow.render(graphics, font, pointer);
        UiTooltipPresenter.renderResolved(graphics, font, pointer, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
    }

    private int statusPillColor(Status status) {
        return switch (status) {
            case FAILED, QUERY_FAILED -> TEXT_COLORS.negative();
            case CACHED -> TEXT_COLORS.positive();
            default -> TEXT_COLORS.label();
        };
    }

    private Component emptyListMessage() {
        if (!hasMods) {
            return ScenarioSession.text("conditions.overlay_empty");
        }
        if (!disabledMods.isEmpty() && ScenarioControlsView.uniqueConditionCount(options) > 0) {
            return ScenarioSession.text("scope.overlay_conditions_hidden");
        }
        return ScenarioSession.text("scope.overlay_no_conditions");
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        if (statusPillBounds.contains(x, y)) {
            var hit = UiPointerHit.leaf(this, x, y).withTextTooltip(buildStatusPillTooltip(), statusPillBounds);
            return JournalRichTooltip.attachText(hit, UnsuspiciousUiTheme.JOURNAL_TOOLTIP).within(this);
        }
        if (envCaption != null && envCaptionBounds.contains(x, y)) {
            var hit = UiPointerHit.leaf(this, x, y).withTextTooltip(
                    ScenarioControlsView.environmentTooltip(options, draftEnvironment), envCaptionBounds);
            return JournalRichTooltip.attachText(hit, UnsuspiciousUiTheme.JOURNAL_TOOLTIP).within(this);
        }
        if ((error != null || !probeNotes.isEmpty()) && feedbackBounds.contains(x, y)) {
            List<Component> notes = error == null ? probeNotes : List.of(error);
            return JournalRichTooltip.attachText(
                    UiPointerHit.leaf(this, x, y).withTextTooltip(notes, feedbackBounds), UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
        }
        if (hasMods) {
            boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;
            for (var entry : modButtons.entrySet()) {
                UiControl control = entry.getValue();
                if (!control.isEnabled() && control.bounds().contains(x, y) && modConflict(entry.getKey())) {
                    String modId = entry.getKey();
                    Component modName = options.controls().mods().get(modId);
                    var hit = UiPointerHit.leaf(control, x, y).withTextTooltip(
                            ScenarioControlsView.modToggleTooltip(modName, !disabledMods.contains(modId), true,
                                    modSummaries.get(modId), advanced), control.bounds());
                    return JournalRichTooltip.attachText(hit, UnsuspiciousUiTheme.JOURNAL_TOOLTIP).within(this);
                }
            }
        }
        UiPointerHit hit = children.hitTest(x, y);
        if (hit == null) {
            return null;
        }
        int index = hit.rowIndex(list);
        if (index >= 0 && index < rows.size()) {
            switch (rows.get(index)) {
                case Heading ignored -> { }
                case GroupChoice choice -> {
                    var spec = ScenarioControlsView.groupTooltipSpec(options, choice.group(), choice.option(), choice.state());
                    hit = JournalRichTooltip.attach(hit.withTextTooltip(spec.lines(), list.bounds()),
                            spec, UnsuspiciousUiTheme.JOURNAL_TOOLTIP);
                }
                case Independent(var row) -> {
                    List<Component> lines = row.tooltip(row.state(options, rowInput, rowWorld), true);
                    if (!lines.isEmpty()) hit = hit.withTextTooltip(lines, list.bounds());
                }
            }
        } else if (hit.owns(probe)) {
            hit = hit.withTextTooltip(List.of(
                    ScenarioSession.text("probe.button").copy().withStyle(TooltipBuilder.TITLE),
                    ScenarioSession.text("probe.hint").copy().withStyle(TooltipBuilder.LABEL)
            ), probe.bounds());
        } else if (hit.owns(paramsButton)) {
            hit = hit.withTextTooltip(List.of(
                    ScenarioSession.text("params.title").copy().withStyle(TooltipBuilder.TITLE),
                    ScenarioSession.text("params.tooltip_open").copy().withStyle(TooltipBuilder.LABEL)
            ), paramsButton.bounds());
        } else if (hit.owns(clear)) {
            hit = hit.withTextTooltip(List.of(
                    ScenarioSession.text("scope.reset_default_hint")
                            .copy().withStyle(TooltipBuilder.LABEL)
            ), clear.bounds());
        } else if (hit.owns(applyOnlyButton)) {
            hit = hit.withTextTooltip(List.of(
                    ScenarioSession.text("params.confirm_help").copy().withStyle(TooltipBuilder.LABEL)
            ), applyOnlyButton.bounds());
        } else if (showEnvironmentSelector) {
            for (var entry : environmentButtons.entrySet()) {
                if (!hit.owns(entry.getValue())) continue;
                hit = hit.withTextTooltip(
                        ScenarioControlsView.environmentTooltip(options, entry.getKey()),
                        entry.getValue().bounds());
                break;
            }
        }
        return JournalRichTooltip.attachText(hit, UnsuspiciousUiTheme.JOURNAL_TOOLTIP).within(this);
    }

    @Override
    public UiChildren<UiInputTarget> inputChildren() {
        return children;
    }

    @Override
    public UiLayer layer() {
        return layer;
    }

    @Override
    public void prepare(Font font) {
        boolean syncing = cancelProbe != null;
        boolean wasCached = calculation.status() == Status.CACHED;
        var draft = draft();
        calculation = session.draftCalculation(draft);
        boolean cached = calculation.status() == Status.CACHED;
        rowInput = draft.input();
        refreshModSummaries(rowInput);
        if (wasCached != cached) {
            Component applyLabel = ScenarioSession.text(cached ? "params.apply" : "params.apply_calculate");
            primaryButton.configure(font, applyLabel, null, List.of(), this::submitPrimary);
            primaryButton.setAccessibleName(applyLabel);
        }
        primaryButton.setEnabled(!syncing);
        applyOnlyButton.setVisible(!cached);
        applyOnlyButton.setEnabled(!syncing);

        if (probe.isEnabled() == syncing) {
            Component probeLabel = ScenarioSession.text(syncing ? "probe.syncing" : "probe.short");
            probe.configure(font, probeLabel, UiAtlas.SYNC_PLAYER, List.of(), this::syncPlayer);
            probe.setAccessibleName(probeLabel);
        }
        probe.setEnabled(!syncing);
        paramsButton.setEnabled(!syncing);
        list.setEnabled(!syncing);
        syncEnvironmentButtons();

        int width = Math.clamp(owner.width() - 20, 0, OVERLAY_MAX_WIDTH);
        int innerWidth = Math.max(0, width - 16);
        int sideLabelWidth = 0;
        if (hasMods) {
            sideLabelWidth = Math.max(sideLabelWidth, font.width(ScenarioSession.text("scope.bar_label")) + 6);
        }
        envCaption = showEnvironmentSelector ? ScenarioControlsView.environmentCaption(
                options, draftEnvironment) : null;
        int captionHeight = font.lineHeight + 3;
        int envSectionHeight = showEnvironmentSelector ? ENV_ROW_HEIGHT + 5 : 0;

        UiFlowLayout.Wrap modWrap = null;
        if (hasMods) {
            int modsAvailWidth = Math.max(MOD_CHIP_MIN_WIDTH, innerWidth - sideLabelWidth);
            var modEntries = options.controls().mods().entrySet().stream().toList();
            int[] chipWidths = new int[modEntries.size()];
            for (int index = 0; index < modEntries.size(); index++) {
                int nameWidth = font.width(modEntries.get(index).getValue());
                chipWidths[index] = Math.clamp(UiAtlas.ICON_SIZE + 4 + nameWidth + 12, MOD_CHIP_MIN_WIDTH, modsAvailWidth);
            }
            modWrap = UiFlowLayout.wrap(chipWidths, modsAvailWidth, MOD_CHIP_GAP, MOD_CHIP_HEIGHT);
        }
        int modSectionHeight = modWrap == null ? 0 : modWrap.height() + 5;
        int errorReserve = error != null || !probeNotes.isEmpty() ? font.lineHeight + 4 : 0;
        int listOffsetFromTop = 58 + envSectionHeight + (envCaption != null ? captionHeight : 0) + modSectionHeight;
        int chromeHeight = listOffsetFromTop + 39 + errorReserve;
        int sizingRows = rows.size();
        int desiredHeight = sizingRows == 0
                ? chromeHeight + 68
                : Math.min(chromeHeight + sizingRows * LIST_ROW_HEIGHT + 6, 276);
        int height = Math.clamp(owner.height() - 20, 0, desiredHeight);
        bounds = new UiRect((owner.width() - width) / 2, (owner.height() - height) / 2, width, height);
        int left = bounds.x() + 8;

        boolean showClear = !rows.isEmpty() || showEnvironmentSelector || hasMods;
        clear.setVisible(showClear);
        clear.setEnabled(!syncing && ScenarioControlsView.hasCustomSelection(options, rowInput));

        int utilY = bounds.y() + 36;
        if (!showClear) {
            int twoWidth = Math.max(0, (innerWidth - 4) / 2);
            probe.setBounds(left, utilY, twoWidth, 18);
            paramsButton.setBounds(left + twoWidth + 4, utilY, innerWidth - twoWidth - 4, 18);
        } else {
            int utilWidth = Math.max(0, (innerWidth - 8) / 3);
            probe.setBounds(left, utilY, utilWidth, 18);
            paramsButton.setBounds(left + utilWidth + 4, utilY, utilWidth, 18);
            clear.setBounds(left + (utilWidth + 4) * 2, utilY, innerWidth - (utilWidth + 4) * 2, 18);
        }

        int cursorY = utilY + 22;
        if (showEnvironmentSelector) {
            int envBarTop = cursorY;
            environmentRow.setBounds(left, envBarTop, innerWidth, ENV_ROW_HEIGHT);
            cursorY += envSectionHeight;
            if (envCaption != null) {
                envCaptionBounds = new UiRect(left, envBarTop + ENV_ROW_HEIGHT + 3, innerWidth, font.lineHeight);
                cursorY += captionHeight;
            }
        }
        if (modWrap != null) {
            modBarTop = cursorY;
            syncModControls(font, left + sideLabelWidth, modBarTop, modWrap);
            cursorY += modSectionHeight;
        }

        int listBottom = bounds.bottom() - 39 - errorReserve;
        list.setBounds(left, cursorY, innerWidth, Math.max(0, listBottom - cursorY));
        feedbackBounds = new UiRect(left, bounds.bottom() - 36 - font.lineHeight, innerWidth, font.lineHeight);
        confirmationRow.setBounds(left, bounds.bottom() - 28, innerWidth, 20);
        updateStatusPillBounds(font);
    }

    private Component statusLabel() {
        return ScenarioSession.text("results.status." + calculation.status().key());
    }

    private void updateStatusPillBounds(Font font) {
        int pillWidth = font.width(statusLabel()) + 22;
        statusPillBounds = new UiRect(bounds.right() - 8 - pillWidth, bounds.y() + 6, pillWidth, 14);
    }

    private void syncModControls(Font font, int originX, int originY, UiFlowLayout.Wrap wrap) {
        boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;
        modControls.beginUpdate();
        modButtons.clear();
        int index = 0;
        for (var entry : options.controls().mods().entrySet()) {
            String modId = entry.getKey();
            Component modName = entry.getValue();
            boolean included = !disabledMods.contains(modId);
            boolean conflict = modConflict(modId);
            UiRect chipRect = wrap.bounds(index++);
            UiControl control = modControls.obtain(modId, UiControlRole.SECONDARY);
            control.setBounds(originX + chipRect.x(), originY + chipRect.y(), chipRect.width(), chipRect.height());
            control.setSelected(included && !conflict);
            control.setFocusable(true);
            UiIcon icon = conflict ? UiAtlas.icon(UiAtlas.Icon.DISABLED)
                    : included ? UiAtlas.TOGGLE_ON : UiAtlas.TOGGLE_OFF;
            int textColor = conflict || !included ? TEXT_COLORS.hint() : TEXT_COLORS.title();
            List<Component> tooltip = ScenarioControlsView.modToggleTooltip(
                    modName, included, conflict, modSummaries.get(modId), advanced);
            control.configure(font, modName, textColor, icon, tooltip, () -> toggleMod(modId));
            control.setAccessibleName(modName.copy().append(" · ").append(tooltip.get(1)));
            control.setEnabled(!conflict && cancelProbe == null);
            modButtons.put(modId, control);
        }
        JournalControls.finishRows(modControls);
    }
}
