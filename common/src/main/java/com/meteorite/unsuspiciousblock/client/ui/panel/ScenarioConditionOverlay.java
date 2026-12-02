package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.unsuspiciousblock.client.state.ScenarioSession.Status;

import com.meteorite.meteosuikit.api.control.UiControl;
import com.meteorite.meteosuikit.api.control.UiListView;
import com.meteorite.meteosuikit.api.control.UiOverlay;
import com.meteorite.meteosuikit.api.control.UiWidgetRow;
import com.meteorite.meteosuikit.api.geometry.UiRect;
import com.meteorite.meteosuikit.api.input.*;
import com.meteorite.meteosuikit.api.layout.UiLinearLayout;
import com.meteorite.meteosuikit.api.render.UiLayer;
import com.meteorite.meteosuikit.api.render.UiTooltipPresenter;
import com.meteorite.meteosuikit.api.style.UiControlRole;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.state.SimulationPreferenceStore;
import com.meteorite.unsuspiciousblock.client.ui.overlay.JournalOverlays;
import com.meteorite.unsuspiciousblock.client.ui.overlay.ScenarioParamsOverlay;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.Row;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioUi;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalPalette;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalRichTooltip;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 网格页顶栏打开的紧凑条件勾选浮层：允许玩家直接勾选想要组合测试的环境条件，
 * 并可一键同步自身状态、跳转参数配置或立即发起模拟计算。
 */
final class ScenarioConditionOverlay implements JournalOverlays.Surface, UiInputContainer {
    private final JournalOverlays owner;
    private final ResourceLocation table;
    private final SimulationOptions options;
    private final ScenarioParams params;
    private final ScenarioSession session;
    private final ScenarioSession.Draft baseDraft;
    private @Nullable Component error;
    private final Set<String> draftConditions = new LinkedHashSet<>();
    private final Set<String> disabledMods = new LinkedHashSet<>();
    private Environment draftEnvironment;
    private final boolean showEnvironmentSelector;
    private final Map<Environment, UiControl> environmentButtons = new EnumMap<>(Environment.class);
    private final UiWidgetRow environmentRow = new UiWidgetRow(4, UiWidgetRow.Alignment.START);
    private final List<Row> rows;
    private final UiChildren<UiInputTarget> children = new UiChildren<>();
    private final UiListView<Row> list;
    private final UiChildren<UiControl> actions = new UiChildren<>();
    private final UiControl probe;
    private final UiControl paramsButton;
    private final UiControl clear;
    private final UiControl applyOnlyButton;
    private final UiWidgetRow confirmationRow = new UiWidgetRow(4, UiWidgetRow.Alignment.START);
    private final UiLayer layer;
    private UiRect bounds = new UiRect(0, 0, 1, 1);

    ScenarioConditionOverlay(JournalOverlays owner, ResourceLocation table, SimulationOptions options,
                             List<String> currentConditions, ScenarioParams params) {
        this.owner = owner;
        this.table = table;
        this.options = options;
        this.params = params;
        session = JournalClientConnection.scenario();
        baseDraft = session.draft(table, currentConditions, params);
        this.draftConditions.addAll(currentConditions);
        disabledMods.addAll(baseDraft.input().disabledMods());
        draftEnvironment = baseDraft.input().environment();
        showEnvironmentSelector = options.naturalEnvironment()
                || options.conditions().stream().anyMatch(ConditionOption::location);
        rows = ScenarioControlsView.rows(options);

        boolean hasMods = !options.controls().mods().isEmpty();
        Font font = Minecraft.getInstance().font;
        list = new UiListView<>(() -> UnsuspiciousUiTheme.PARCHMENT,
                (graphics, rowFont, option, index, row, selected, hovered, focused) -> {
                    boolean heading = option.condition() == null;
                    boolean active = option.active(disabledMods);
                    boolean conflict = conflicts(option);
                    int muted = UiTextScheme.PARCHMENT.hint();
                    if (heading) {
                        if (index > 0) {
                            graphics.fill(row.x() + 2, row.y(), row.right() - 2, row.y() + 1, JournalPalette.SEPARATOR);
                        }
                        int bg = active ? JournalPalette.CARD_SUBTLE_LIGHT : JournalPalette.CARD_MUTED_HOVER;
                        graphics.fill(row.x() + 1, row.y() + 1, row.right() - 1, row.bottom() - 1, bg);
                    } else {
                        int guideX = row.x() + 8;
                        int midY = row.y() + row.height() / 2;
                        graphics.fill(guideX, row.y(), guideX + 1, option.lastInGroup() ? midY + 1 : row.bottom(),
                                JournalPalette.SEPARATOR);
                        graphics.fill(guideX, midY, guideX + 5, midY + 1, JournalPalette.SEPARATOR);
                    }
                    int indent = heading ? 5 : 15;
                    UiAtlas.Icon icon = conflict ? UiAtlas.Icon.DISABLED : option.icon(draftConditions, disabledMods);
                    int textX = row.x() + indent;
                    if (icon != null) {
                        UiAtlas.icon(icon).render(graphics, textX, row.y() + (row.height() - UiAtlas.ICON_SIZE) / 2);
                        textX += UiAtlas.ICON_SIZE + 4;
                    }
                    Component badge = conflict ? ScenarioSession.text("scope.location_conflict_short")
                            : option.statusBadge(draftConditions, disabledMods);
                    int badgeReserve = 0;
                    int textY = row.y() + (row.height() - rowFont.lineHeight) / 2;
                    if (badge != null) {
                        int badgeWidth = rowFont.width(badge);
                        badgeReserve = badgeWidth + 10;
                        graphics.drawString(rowFont, badge, row.right() - 6 - badgeWidth, textY,
                                conflict ? muted : option.statusColor(draftConditions, disabledMods), false);
                    }
                    int maxNameWidth = Math.max(0, row.right() - 6 - badgeReserve - textX);
                    String clipped = rowFont.plainSubstrByWidth(option.title().getString(), maxNameWidth);
                    graphics.drawString(rowFont, clipped, textX, textY,
                            conflict ? muted : option.nameColor(draftConditions, disabledMods), false);
                });
        list.setItems(rows).setRowHeight(22);
        list.setEmptyMessage(Component.empty());
        list.setActivateOnSingleClick(true);
        list.setOnActivate(this::toggle);

        probe = button(font, ScenarioSession.text("probe.short"), UiAtlas.Icon.BIOME, () -> {
            var applied = session.applyDraft(draft());
            if (!applied.applied()) {
                error = applied.error();
                return;
            }
            session.requestPlayerProbe(table);
            owner.close();
        });
        paramsButton = button(font, ScenarioSession.text("params.short"), UiAtlas.Icon.PARAMS, () ->
                owner.open(new ScenarioParamsOverlay(owner, options, draft())));
        clear = button(font, ScenarioSession.text(hasMods ? "scope.reset_default" : "conditions.clear"), null, () -> {
            draftConditions.clear();
            disabledMods.clear();
            draftEnvironment = options.naturalEnvironment() ? Environment.NATURAL : Environment.ALL;
            error = null;
            syncEnvironmentButtons();
        });
        if (showEnvironmentSelector) {
            List<Environment> order = options.naturalEnvironment()
                    ? List.of(Environment.NATURAL, Environment.ALL, Environment.SPECIFIC)
                    : List.of(Environment.ALL, Environment.SPECIFIC);
            for (Environment environment : order) {
                Component label = ScenarioSession.text(switch (environment) {
                    case NATURAL -> "environment.natural_short";
                    case ALL -> "environment.all";
                    case SPECIFIC -> "environment.specific";
                });
                UiControl envButton = button(font, label, null, () -> selectDraftEnvironment(environment));
                actions.remove(envButton);
                environmentButtons.put(environment, envButton);
                environmentRow.add(envButton, UiLinearLayout.Child.remain());
            }
            syncEnvironmentButtons();
        }
        var calculateButton = button(font, ScenarioSession.text("params.apply_calculate"), null,
                () -> submitDraft(session::applyDraftAndSimulate));
        calculateButton.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.PRIMARY);
        applyOnlyButton = button(font, ScenarioSession.text("params.apply_only"), null,
                () -> submitDraft(session::applyDraft));
        var cancelButton = button(font, Component.translatable("gui.cancel"), null, owner::close);
        List<UiControl> confirmationActions = List.of(calculateButton, applyOnlyButton, cancelButton);
        for (UiControl action : confirmationActions) {
            actions.remove(action);
            confirmationRow.add(action, UiLinearLayout.Child.remain());
        }

        children.add(list);
        children.add(actions);
        if (showEnvironmentSelector) children.add(environmentRow);
        children.add(confirmationRow);
        layer = new UiOverlay(this).layer(() -> new UiRect(0, 0, owner.width(), owner.height()), 0x88000000,
                (graphics, rowFont, pointer, depth) -> render(graphics, rowFont, pointer));
    }

    private UiControl button(Font font, Component label, @Nullable UiAtlas.Icon icon, UiAction action) {
        UiControl button = new UiControl();
        button.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT, UiControlRole.SECONDARY);
        button.setFocusable(true);
        button.configure(font, label, icon == null ? null : UiAtlas.icon(icon), List.of(), action);
        button.setAccessibleName(label);
        actions.add(button);
        return button;
    }

    private void selectDraftEnvironment(Environment environment) {
        if (draftEnvironment == environment || environmentConflict(environment)) return;
        draftEnvironment = environment;
        if (environment == Environment.ALL) {
            Set<String> locationIds = options.conditions().stream().filter(ConditionOption::location)
                    .map(ConditionOption::id).collect(Collectors.toSet());
            draftConditions.removeAll(locationIds);
        }
        error = null;
        syncEnvironmentButtons();
    }

    private void syncEnvironmentButtons() {
        environmentButtons.forEach((environment, control) -> {
            control.setTheme(() -> UnsuspiciousUiTheme.PARCHMENT,
                    environment == draftEnvironment ? UiControlRole.PRIMARY : UiControlRole.SECONDARY);
            control.setEnabled(!environmentConflict(environment));
        });
    }

    private boolean environmentConflict(Environment environment) {
        return environment == Environment.NATURAL && options.locationConflict(draftConditions, disabledMods, environment);
    }

    private boolean conflicts(Row row) {
        return row.conflicts(options, draftConditions, disabledMods, draftEnvironment);
    }

    private void toggle(Row row) {
        var condition = row.condition();
        if (condition != null) {
            if (!row.active(disabledMods)) return;
            var next = options.cycleCondition(condition, draftConditions, disabledMods);
            if (next == null) return;
            draftConditions.clear();
            draftConditions.addAll(next);
            if (condition.location()) draftEnvironment = Environment.SPECIFIC;
        } else {
            if (row.base() || conflicts(row)) return;
            if (!disabledMods.add(row.source())) {
                disabledMods.remove(row.source());
            }
        }
        error = null;
        syncEnvironmentButtons();
    }

    private ScenarioSession.Draft draft() {
        return baseDraft.withInput(new SimulationInput(List.copyOf(draftConditions), List.copyOf(disabledMods), params, draftEnvironment));
    }

    private void submitDraft(Function<ScenarioSession.Draft, ScenarioSession.CommitResult> submit) {
        var result = submit.apply(draft());
        if (!result.applied()) {
            error = result.error();
            return;
        }
        owner.close();
    }

    private void render(GuiGraphics graphics, Font font, UiPointer pointer) {
        ScenarioUi.renderPage(graphics, bounds);
        boolean hasMods = !options.controls().mods().isEmpty();
        graphics.drawString(font, ScenarioSession.text(hasMods ? "scope.overlay_title" : "conditions.overlay_title"),
                bounds.x() + 8, bounds.y() + 9, UiTextScheme.PARCHMENT.title(), false);
        var selection = new SimulationPreferenceStore.Selection(draft().input());
        ScenarioTableSnapshot presentation = session.snapshot(table, selection);
        Status status = presentation == null ? Status.UNCOMPUTED : presentation.status();
        Component statusLabel = ScenarioSession.text("results.status." + status.key());
        int statusWidth = font.width(statusLabel);
        int pillWidth = statusWidth + 22;
        JournalPalette.drawStatPill(graphics, bounds.right() - 8 - pillWidth, bounds.y() + 6, pillWidth, 14, false);
        UiAtlas.statusBadge(status).render(graphics, bounds.right() - 22, bounds.y() + 7);
        graphics.drawString(font, statusLabel, bounds.right() - 26 - statusWidth,
                bounds.y() + 9, UiTextScheme.PARCHMENT.label(), false);
        graphics.fill(bounds.x() + 8, bounds.y() + 23, bounds.right() - 8, bounds.y() + 24, JournalPalette.SEPARATOR);
        int envOffset = showEnvironmentSelector ? 20 : 0;
        if (hasMods && !rows.isEmpty()) {
            Component note = ScenarioSession.text("scope.computation_only");
            String clippedNote = font.plainSubstrByWidth(note.getString(), Math.max(0, bounds.width() - 16));
            graphics.drawString(font, clippedNote, bounds.x() + 8, bounds.y() + 49 + envOffset, UiTextScheme.PARCHMENT.hint(), false);
        }
        list.render(graphics, font, pointer);
        if (rows.isEmpty()) {
            JournalPalette.drawEmptyState(graphics, font, list.bounds(), new ItemStack(Items.COMPASS),
                    ScenarioSession.text("conditions.overlay_empty"));
        }
        graphics.fill(bounds.x() + 8, bounds.bottom() - 35, bounds.right() - 8, bounds.bottom() - 34, JournalPalette.SEPARATOR);
        if (error != null) graphics.drawString(font, font.plainSubstrByWidth(error.getString(),
                Math.max(0, bounds.width() - 16)), bounds.x() + 8, bounds.bottom() - 40, UiTextScheme.PARCHMENT.negative(), false);
        for (UiControl action : actions) action.render(graphics, font, pointer);
        if (showEnvironmentSelector) environmentRow.render(graphics, font, pointer);
        confirmationRow.render(graphics, font, pointer);
        if (pointer.allowsTooltip() && pointer.hit() != null) {
            UiTooltipPresenter.render(graphics, font, pointer.hit(), UnsuspiciousUiTheme.PARCHMENT.tooltipSkin(),
                    (int) pointer.x(), (int) pointer.y());
        }
    }

    @Override
    public @Nullable UiPointerHit hitTest(double x, double y) {
        UiControl natural = environmentButtons.get(Environment.NATURAL);
        if (natural != null && !natural.isEnabled() && natural.bounds().contains(x, y)) {
            var hit = UiPointerHit.leaf(natural, x, y).withTextTooltip(List.of(
                    ScenarioSession.text("environment.natural").copy().withStyle(TooltipBuilder.TITLE),
                    ScenarioSession.text("scope.location_conflict").copy().withStyle(TooltipBuilder.LABEL)
            ), natural.bounds());
            return JournalRichTooltip.attachText(hit).within(this);
        }
        UiPointerHit hit = children.hitTest(x, y);
        if (hit == null) {
            return null;
        }
        int index = hit.rowIndex(list);
        if (index >= 0 && index < rows.size()) {
            var row = rows.get(index);
            List<Component> lines = row.tooltip(draftConditions, disabledMods, conflicts(row));
            hit = hit.withTextTooltip(lines, list.bounds());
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
            boolean hasMods = !options.controls().mods().isEmpty();
            hit = hit.withTextTooltip(List.of(
                    ScenarioSession.text(hasMods ? "scope.reset_default_hint" : "conditions.clear_hint")
                            .copy().withStyle(TooltipBuilder.LABEL)
            ), clear.bounds());
        } else if (hit.owns(applyOnlyButton)) {
            hit = hit.withTextTooltip(List.of(
                    ScenarioSession.text("params.confirm_help").copy().withStyle(TooltipBuilder.LABEL)
            ), applyOnlyButton.bounds());
        } else if (showEnvironmentSelector) {
            for (var entry : environmentButtons.entrySet()) {
                if (!hit.owns(entry.getValue())) continue;
                var env = entry.getKey();
                Component title = ScenarioSession.text(switch (env) {
                    case NATURAL -> "environment.natural";
                    case ALL -> "environment.all";
                    case SPECIFIC -> "environment.specific";
                });
                Component hint = ScenarioSession.text(switch (env) {
                    case NATURAL -> "environment.natural_hint";
                    case ALL -> "environment.all_hint";
                    case SPECIFIC -> "environment.specific_hint";
                });
                hit = hit.withTextTooltip(List.of(
                        title.copy().withStyle(TooltipBuilder.TITLE),
                        hint.copy().withStyle(TooltipBuilder.LABEL)
                ), entry.getValue().bounds());
                break;
            }
        }
        return JournalRichTooltip.attachText(hit).within(this);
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
        boolean empty = rows.isEmpty();
        boolean hasMods = !options.controls().mods().isEmpty();
        int envOffset = showEnvironmentSelector ? 20 : 0;
        int width = Math.clamp(owner.width() - 20, 0, 316);
        int baseHeight = (hasMods ? 108 : 96) + envOffset;
        int desiredHeight = empty
                ? 156 + envOffset
                : Math.clamp(baseHeight + rows.size() * 22L + 10, 152, 270);
        int height = Math.clamp(owner.height() - 20, 0, desiredHeight);
        bounds = new UiRect((owner.width() - width) / 2, (owner.height() - height) / 2, width, height);
        int innerWidth = Math.max(0, width - 16);
        int left = bounds.x() + 8;

        clear.setVisible(!empty || showEnvironmentSelector);
        clear.setEnabled(ScenarioControlsView.hasCustomSelection(options, draftConditions, disabledMods, draftEnvironment));

        int utilY = bounds.y() + 27;
        if (empty && !showEnvironmentSelector) {
            int twoWidth = Math.max(0, (innerWidth - 4) / 2);
            probe.setBounds(left, utilY, twoWidth, 18);
            paramsButton.setBounds(left + twoWidth + 4, utilY, innerWidth - twoWidth - 4, 18);
        } else {
            int utilWidth = Math.max(0, (innerWidth - 8) / 3);
            probe.setBounds(left, utilY, utilWidth, 18);
            paramsButton.setBounds(left + utilWidth + 4, utilY, utilWidth, 18);
            clear.setBounds(left + (utilWidth + 4) * 2, utilY, innerWidth - (utilWidth + 4) * 2, 18);
        }

        if (showEnvironmentSelector) {
            environmentRow.setBounds(left, utilY + 22, innerWidth, 16);
        }

        int listTop = bounds.y() + (hasMods && !empty ? 61 : 49) + envOffset;
        list.setBounds(left, listTop, innerWidth, Math.max(0, bounds.bottom() - 39 - listTop));

        confirmationRow.setBounds(left, bounds.bottom() - 28, innerWidth, 20);
    }
}
