package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModifierRowKey;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;

import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.layout.UiNode;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.panel.ScenarioBranchCondition.IndexedCondition;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModSummary;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.Row;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGrid;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator.BranchStatus;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 场景详情文档构建器：按「计算地点 → 原表条件 → 模组联动 → 掉落分支」输出与条件浮层同源的紧凑排版节点。
 * 严格遵守未发现物品防剧透约定：未解锁目标只渲染占位图标且不暴露名称与跳转。
 */
final class ScenarioPageBuilder {
    private static final UiTextScheme TEXT_COLORS = UnsuspiciousUiTheme.PARCHMENT.textScheme();
    private static final int INDENT_STEP = 6;
    private static final int ITEM_INDENT = 8;
    private static final int ICONS_PER_ROW = 6;
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    enum Heading {
        SECTION_NEUTRAL,
        SECTION_AVAILABLE,
        SECTION_BLOCKED,
        SECTION_UNCERTAIN,
        SECTION_EXCLUDED,
        SECTION_MODIFIERS,
        ENTRY
    }

    private record Group(List<LootConditionInfo> conditions, List<LootConditionInfo> extras, LuckGate luck,
                         boolean uncertain, String source) {
    }

    private record GroupKey(List<String> conditionKeys, List<String> extraKeys, LuckGate luck,
                            boolean uncertain, boolean hiddenConditions, String source) {
    }

    private record GroupEntry(Group group, List<ScenarioBranch> branches) {
    }

    private record EvaluatedGroup(int ordinal, Group group, List<ScenarioBranch> branches, BranchStatus status,
                                  BranchAppearance appearance) {
    }

    private record BranchContext(ScenarioTableSnapshot snapshot, SimulationOptions options,
                                 SimulationInput input, Selection world,
                                 Consumer<SimulationAssistTarget> recommendTarget, Sections sections) {
    }

    private enum BranchAppearance {
        BLOCKED("branch.unmet", JournalTextColors.SEVERE, UiAtlas.STATUS_BLOCKED, TooltipBuilder.NEGATIVE),
        EXCLUDED("scope.excluded_card", TEXT_COLORS.hint(), UiAtlas.icon(UiAtlas.Icon.HIDE_LOCKED), TooltipBuilder.HINT),
        UNCERTAIN("branch.uncertain", JournalTextColors.PROB_UNKNOWN, UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW), TooltipBuilder.LABEL),
        NEUTRAL("", TEXT_COLORS.title(), UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW), TooltipBuilder.LABEL),
        TRIGGERABLE("branch.triggerable", JournalTextColors.PROB_PROBABILISTIC, UiAtlas.CHANCE_DICE, TooltipBuilder.TITLE),
        AVAILABLE("branch.met", JournalTextColors.COMPLETED, UiAtlas.icon(UiAtlas.Icon.ENABLED), TooltipBuilder.POSITIVE);

        private final String labelKey;
        private final int color;
        private final UiIcon icon;
        private final ChatFormatting tooltipStyle;

        BranchAppearance(String labelKey, int color, UiIcon icon, ChatFormatting tooltipStyle) {
            this.labelKey = labelKey;
            this.color = color;
            this.icon = icon;
            this.tooltipStyle = tooltipStyle;
        }

        private static BranchAppearance from(BranchStatus status, boolean uncertainSource) {
            if (!status.allDeterministicSatisfied()) {
                return BLOCKED;
            }
            if (status.hasUnresolvedCondition() || uncertainSource) {
                return UNCERTAIN;
            }
            return status.hasRandomCondition() ? TRIGGERABLE : AVAILABLE;
        }
    }

    /** 普通书页的折叠偏好不改变场景真值与宽屏布局。 */
    record Sections(Set<Heading> folded, Consumer<Heading> toggle, UiAction expand) {}

    private ScenarioPageBuilder() {
    }

    static List<UiNode> buildConditions(ScenarioTableSnapshot snapshot,
                                        SimulationOptions options,
                                        Runnable dismissNotes,
                                        Runnable clearConditions,
                                        Consumer<String> toggleCondition,
                                        Consumer<String> toggleMod,
                                        Consumer<Environment> selectEnvironment,
                                        BiConsumer<String, String> selectGroup,
                                        BiConsumer<String, String> locate,
                                        Consumer<SimulationAssistTarget> recommendTarget, Sections sections) {
        var choice = snapshot.choice();
        ScenarioParams params = choice.params();
        List<Component> notes = snapshot.notes();
        Set<String> disabled = Set.copyOf(choice.disabledMods());
        var effective = options.resolve(choice.conditions(), choice.disabledMods(), params, choice.environment()).orElseThrow();
        var input = new SimulationInput(effective.enabledConditions(), effective.disabledMods(), params, choice.environment());
        var world = options.worldSelection(input);
        List<UiNode> content = new ArrayList<>();

        if (!notes.isEmpty()) {
            List<Component> dismissTip = List.of(text("notes.dismiss").withStyle(TooltipBuilder.BODY));
            content.add(new UiNode.Row(4, UiNode.NO_PARENT,
                    new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.CLOSE), dismissTip, null, dismissNotes::run),
                    text("notes.header").withStyle(ChatFormatting.BOLD),
                    TEXT_COLORS.accent(), List.of(),
                    dismissTip, null, dismissNotes::run));
            for (Component note : notes) {
                content.add(new UiNode.Row(10, UiNode.NO_PARENT, note, TEXT_COLORS.body(),
                        List.of(), List.of(), null, null));
            }
            content.add(new UiNode.Gap(6));
        }

        boolean hasCustom = ScenarioControlsView.hasCustomSelection(options, choice.input());
        List<UiNode.InlineIcon> resetIcons = hasCustom ? List.of(
                new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.RESET),
                        List.of(text("scope.reset_default").withStyle(TooltipBuilder.BODY)),
                        null, clearConditions::run)) : List.of();

        if (ScenarioControlsView.hasEnvironmentSelector(options)) {
            content.add(sectionHeading(Heading.SECTION_NEUTRAL, text("environment.heading"), resetIcons, List.of()));
            resetIcons = List.of();
            Component naturalPlace = ScenarioLabel.naturalLocationLabel(options, true);
            for (Environment environment : ScenarioControlsView.environmentOrder()) {
                boolean selected = choice.environment() == environment;
                int color = selected ? JournalTextColors.COMPLETED : TEXT_COLORS.body();
                MutableComponent label = ScenarioControlsView.environmentLabel(environment)
                        .withStyle(style -> style.withColor(color));
                if (environment == Environment.NATURAL && naturalPlace != null) {
                    appendSuffix(label, naturalPlace, selected ? TEXT_COLORS.body() : TEXT_COLORS.label());
                }
                List<Component> tip = ScenarioControlsView.environmentTooltip(options, environment);
                UiIcon icon = selected ? UiAtlas.RADIO_SELECTED : UiAtlas.RADIO_UNSELECTED;
                UiAction action = selected ? null : () -> selectEnvironment.accept(environment);
                content.add(new UiNode.Row(6, UiNode.NO_PARENT,
                        new UiNode.InlineIcon(icon, tip, null, action),
                        label, color, List.of(), tip, null, action));
            }
        }

        for (var group : ScenarioControlsView.activeGroups(options, input)) {
            content.add(new UiNode.Row(4, UiNode.NO_PARENT, ScenarioLabel.groupTitle(group),
                    TEXT_COLORS.title(), resetIcons, List.of(), null, null));
            resetIcons = List.of();
            for (var option : ScenarioControlsView.groupChoices(group)) {
                var state = ScenarioControlsView.groupChoiceState(options, group, option, input);
                int color = state.nameColor(JournalTextColors.COMPLETED);
                UiAction action = state.selected() || state.disabled()
                        ? null : () -> selectGroup.accept(group.id(), option.id());
                List<Component> tip = ScenarioControlsView.groupTooltip(options, group, option, state);
                content.add(new UiNode.Row(6, UiNode.NO_PARENT, new UiNode.InlineIcon(state.icon(), tip, null, action),
                        ScenarioLabel.groupOptionLabel(options, group, option), color, List.of(), tip, null, action));
            }
        }

        List<Row> rows = ScenarioControlsView.rows(options);
        List<Row> baseConditionRows = rows.stream()
                .filter(row -> row.base() && row.condition() != null)
                .toList();
        if (!baseConditionRows.isEmpty()) {
            content.add(sectionHeading(Heading.SECTION_NEUTRAL, text("scope.table"), resetIcons, List.of()));
            resetIcons = List.of();
            for (Row row : baseConditionRows) {
                appendControlConditionRow(content, row, options, input, world, 6, toggleCondition);
            }
            content.add(new UiNode.Gap(6));
        }

        resetIcons = appendModIntegrationSection(content, snapshot, options, rows, disabled, input, world, resetIcons,
                toggleCondition, toggleMod, locate);

        Map<GroupKey, GroupEntry> groups = new LinkedHashMap<>();
        for (ScenarioBranch branch : snapshot.descriptor().branches()) {
            List<LootConditionInfo> visibleConditions = ScenarioBranchCondition.visibleConditions(branch.conditions());
            List<LootConditionInfo> visibleExtras = ScenarioBranchCondition.visibleConditions(branch.requirements());
            boolean hidden = ScenarioBranchCondition.hasHiddenConditions(branch);
            boolean threshold = ScenarioBranchCondition.hasVisibleThreshold(branch, visibleConditions, visibleExtras);
            boolean showConditions = hidden ? !visibleConditions.isEmpty() || !visibleExtras.isEmpty() : branch.uncertain();
            if (!threshold && !showConditions) {
                continue;
            }
            GroupKey key = new GroupKey(
                    visibleConditions.stream().map(ScenarioBranchCondition::displayKey).toList(),
                    visibleExtras.stream().map(ScenarioBranchCondition::displayKey).toList(),
                    branch.luck(), branch.uncertain(), hidden, branch.sourceKey());
            groups.computeIfAbsent(key, ignored -> new GroupEntry(
                    new Group(visibleConditions, visibleExtras, branch.luck(),
                            hidden || branch.uncertain(), branch.injectionSource()),
                    new ArrayList<>())).branches().add(branch);
        }

        if (groups.isEmpty()) {
            if (snapshot.modifierNotices().isEmpty() && snapshot.removedItemsByOwner().isEmpty() && options.controls().mods().isEmpty()
                    && ScenarioBranchCondition.allUnconditional(snapshot.descriptor().branches())) {
                content.add(sectionHeading(Heading.SECTION_NEUTRAL, text("conditions.branches"), resetIcons, List.of()));
                content.add(new UiNode.Gap(4));
                content.add(new UiNode.Row(6, UiNode.NO_PARENT,
                        new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.ENABLED), List.of(), null, null),
                        text("conditions.all_unconditional"), JournalTextColors.COMPLETED,
                        List.of(), List.of(), null, null));
            }
        } else {
            List<EvaluatedGroup> available = new ArrayList<>();
            List<EvaluatedGroup> blocked = new ArrayList<>();
            List<EvaluatedGroup> uncertain = new ArrayList<>();
            List<EvaluatedGroup> excluded = new ArrayList<>();
            BranchContext context = new BranchContext(snapshot, options, input, world, recommendTarget, sections);
            int ordinal = 0;
            for (GroupEntry entry : groups.values()) {
                Group group = entry.group();
                List<ScenarioBranch> branches = entry.branches();
                BranchStatus status = ScenarioConditionEvaluator.evaluateBranch(
                        branches.getFirst(), input, world, JournalClientConnection.scenario().conditionRegistries());
                var first = branches.getFirst();
                BranchAppearance appearance = disabled.contains(first.sourceKey()) ? BranchAppearance.EXCLUDED
                        : ScenarioBranchCondition.hasHiddenConditions(first) ? BranchAppearance.NEUTRAL
                        : BranchAppearance.from(status, group.uncertain());
                EvaluatedGroup evaluated = new EvaluatedGroup(++ordinal, group, branches, status, appearance);
                switch (appearance) {
                    case BLOCKED -> blocked.add(evaluated);
                    case EXCLUDED -> excluded.add(evaluated);
                    case UNCERTAIN -> uncertain.add(evaluated);
                    case TRIGGERABLE, AVAILABLE -> available.add(evaluated);
                    case NEUTRAL -> addBranch(content, context, evaluated, locate);
                }
            }

            appendBucket(content, context,
                    Heading.SECTION_AVAILABLE,
                    text("branches.available", available.size()),
                    List.of(text("branches.available_hint").withStyle(TooltipBuilder.LABEL)),
                    available, locate);
            appendBucket(content, context,
                    Heading.SECTION_BLOCKED,
                    text("branches.blocked", blocked.size()),
                    List.of(text("branches.blocked_hint").withStyle(TooltipBuilder.LABEL)),
                    blocked, locate);
            appendBucket(content, context,
                    Heading.SECTION_UNCERTAIN,
                    text("branches.uncertain", uncertain.size()),
                    List.of(),
                    uncertain, locate);
            appendBucket(content, context,
                    Heading.SECTION_EXCLUDED,
                    text("branches.excluded", excluded.size()),
                    List.of(text("branches.excluded_hint").withStyle(TooltipBuilder.LABEL)),
                    excluded, locate);
        }

        return List.copyOf(content);
    }

    private static List<UiNode.InlineIcon> appendModIntegrationSection(List<UiNode> content,
                                                                       ScenarioTableSnapshot snapshot,
                                                                       SimulationOptions options,
                                                                       List<Row> rows,
                                                                       Set<String> disabled,
                                                                       SimulationInput input,
                                                                       Selection world,
                                                                       List<UiNode.InlineIcon> resetIcons,
                                                                       Consumer<String> toggleCondition,
                                                                       Consumer<String> toggleMod,
                                                                       BiConsumer<String, String> locate) {
        var choice = snapshot.choice();
        Map<String, Component> controlMods = options.controls().mods();
        var sources = ScenarioControlsView.Modifiers.current(snapshot);
        Map<String, ModSummary> modSummaries = sources.summaries();
        List<ModSummary> noticeOnlyMods = modSummaries.values().stream()
                .filter(summary -> !controlMods.containsKey(summary.modId()))
                .toList();
        if (controlMods.isEmpty() && noticeOnlyMods.isEmpty()) {
            return resetIcons;
        }

        if (!content.isEmpty() && !(content.getLast() instanceof UiNode.Gap)) {
            content.add(new UiNode.Gap(6));
        }
        content.add(sectionHeading(Heading.SECTION_MODIFIERS, text("scope.heading"), resetIcons,
                List.of(text("scope.heading_hint").withStyle(TooltipBuilder.LABEL))));

        content.add(new UiNode.Row(text("params.simulation_only"), TEXT_COLORS.hint()));
        boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;
        Map<String, List<Row>> conditionsByMod = new LinkedHashMap<>();
        for (Row row : rows) {
            if (!row.base() && row.condition() != null) {
                conditionsByMod.computeIfAbsent(row.source(), ignored -> new ArrayList<>()).add(row);
            }
        }

        for (var entry : controlMods.entrySet()) {
            String modId = entry.getKey();
            Component modName = entry.getValue();
            ModSummary summary = modSummaries.get(modId);
            boolean active = !disabled.contains(modId);
            boolean conflict = options.modConflict(modId, choice.conditions(), disabled, choice.environment());
            UiIcon icon = conflict ? UiAtlas.icon(UiAtlas.Icon.DISABLED)
                    : active ? UiAtlas.TOGGLE_ON : UiAtlas.TOGGLE_OFF;
            UiAction action = conflict ? null : () -> toggleMod.accept(modId);
            int nameColor = conflict || !active ? TEXT_COLORS.hint() : TEXT_COLORS.title();

            MutableComponent label = modName.copy().withStyle(style -> style.withColor(nameColor));
            if (conflict) {
                appendSuffix(label, text("scope.location_conflict_short"), TEXT_COLORS.hint());
            } else if (!active) {
                appendSuffix(label, text("scope.state_excluded"), TEXT_COLORS.hint());
            } else if (summary != null && summary.hasExcludedBaseline()) {
                appendSuffix(label, text("modifiers.dynamic_tag"), JournalTextColors.PROB_PROBABILISTIC);
            } else if (summary != null) {
                appendSuffix(label, summary.impactText(), TEXT_COLORS.label());
            }

            List<Component> tip = ScenarioControlsView.modToggleTooltip(modName, active, conflict, summary, advanced);
            content.add(new UiNode.Row(6, UiNode.NO_PARENT,
                    new UiNode.InlineIcon(icon, tip, null, action),
                    label, nameColor, List.of(), tip, new ModifierRowKey(modId), action));

            addRemovedItems(content, snapshot, sources, modId, locate);
            if (active) {
                List<Row> modConditions = conditionsByMod.getOrDefault(modId, List.of());
                for (Row condRow : modConditions) {
                    appendControlConditionRow(content, condRow, options, input, world, 14, toggleCondition);
                }
            }
        }

        for (ModSummary noticeMod : noticeOnlyMods) {
            MutableComponent label = noticeMod.displayName().copy()
                    .withStyle(style -> style.withColor(TEXT_COLORS.title()));
            appendSuffix(label, noticeMod.impactText(), TEXT_COLORS.label());
            if (noticeMod.hasExcludedBaseline()) {
                appendSuffix(label, text("modifiers.dynamic_tag"), JournalTextColors.PROB_PROBABILISTIC);
            }
            List<Component> tip = ScenarioControlsView.modNoticeTooltip(noticeMod, advanced);
            content.add(new UiNode.Row(6, UiNode.NO_PARENT,
                    new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.CHILD_BADGE), tip, null, null),
                    label, TEXT_COLORS.body(), List.of(), tip, new ModifierRowKey(noticeMod.modId()), null));
            addRemovedItems(content, snapshot, sources, noticeMod.modId(), locate);
        }

        content.add(new UiNode.Gap(6));
        return List.of();
    }

    private static void addRemovedItems(List<UiNode> content, ScenarioTableSnapshot snapshot, ScenarioControlsView.Modifiers sources, String owner,
                                        BiConsumer<String, String> locate) {
        for (String signature : sources.removedItems().getOrDefault(owner, List.of())) {
            var target = snapshot.target("item", signature);
            UiAction action = () -> locate.accept("item", signature);
            var tip = List.of(target.name(), text("conditions.locate"));
            content.add(new UiNode.Row(14, UiNode.NO_PARENT,
                    new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.DISABLED), tip, null, action),
                    target.name(), TEXT_COLORS.hint(), List.of(), tip, null, action));
        }
    }

    private static void appendSuffix(MutableComponent target, Component badge, int badgeColor) {
        target.append(Component.literal(" · ").withStyle(style -> style.withColor(TEXT_COLORS.hint())))
                .append(badge.copy().withStyle(style -> style.withColor(badgeColor)));
    }

    private static void appendControlConditionRow(List<UiNode> content,
                                                  Row row,
                                                  SimulationOptions options,
                                                  SimulationInput input,
                                                  Selection world,
                                                  int indent,
                                                  Consumer<String> toggleCondition) {
        ConditionOption condition = row.condition();
        if (condition == null) return;
        var state = row.state(options, input, world);
        UiIcon icon = row.icon(state);
        List<Component> tip = row.tooltip(state, false);
        UiAction action = state.conflict() || !state.active() ? null : () -> toggleCondition.accept(condition.id());
        content.add(new UiNode.Row(indent, UiNode.NO_PARENT,
                icon == null ? null : new UiNode.InlineIcon(icon, tip, null, action),
                row.styledLabel(state), row.nameColor(state),
                List.of(), tip, null, action));
    }

    private static void appendBucket(List<UiNode> content,
                                     BranchContext context,
                                     Heading headingKind,
                                     Component title,
                                     List<Component> tooltip,
                                     List<EvaluatedGroup> bucket,
                                     BiConsumer<String, String> locate) {
        if (bucket.isEmpty()) {
            return;
        }
        if (!content.isEmpty() && !(content.getLast() instanceof UiNode.Gap)) {
            content.add(new UiNode.Gap(6));
        }
        var sections = context.sections();
        boolean folded = sections.folded().contains(headingKind);
        var toggle = text(folded ? "branch.expand" : "branch.collapse");
        UiAction fold = () -> sections.toggle().accept(headingKind);
        var icon = UiAtlas.icon(folded ? UiAtlas.Icon.TREE_COLLAPSED : UiAtlas.Icon.TREE_EXPANDED);
        var wide = new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.EXPAND),
                List.of(text("frame.expand")), null, sections.expand());
        var lines = new ArrayList<>(tooltip);
        lines.add(toggle.withStyle(TooltipBuilder.HINT));
        var heading = sectionHeading(headingKind, title, List.of(wide), lines);
        content.add(new UiNode.Row(heading.indent(), UiNode.NO_PARENT,
                new UiNode.InlineIcon(icon, lines, null, null), heading.text(), heading.color(),
                heading.icons(), lines, headingKind, fold));
        if (folded) {
            return;
        }
        for (EvaluatedGroup evaluated : bucket) {
            addBranch(content, context, evaluated, locate);
        }
    }

    private static void addBranch(List<UiNode> nodes,
                                  BranchContext context,
                                  EvaluatedGroup evaluated,
                                  BiConsumer<String, String> locate) {
        ScenarioTableSnapshot snapshot = context.snapshot();
        var table = snapshot.structure();
        Group group = evaluated.group();
        List<ScenarioBranch> branches = evaluated.branches();
        BranchStatus status = evaluated.status();
        BranchAppearance appearance = evaluated.appearance();
        nodes.add(new UiNode.Gap(4));
        int parent = nodes.size();

        int constraints = constraintCount(group);
        boolean singleCondition = isSingleCollapsibleBranch(group, constraints);
        SimulationAssistTarget solveTarget = appearance == BranchAppearance.BLOCKED
                ? ScenarioBranchCondition.recommendableTarget(snapshot, branches) : null;
        if (appearance != BranchAppearance.UNCERTAIN && appearance != BranchAppearance.EXCLUDED
                && solveTarget == null && singleCondition) {
            addCollapsedBranchHeader(nodes, group, context);
        } else {
            Component badgeText = appearance == BranchAppearance.NEUTRAL ? Component.empty() : text(appearance.labelKey);
            UiIcon headIcon = appearance == BranchAppearance.UNCERTAIN || appearance == BranchAppearance.NEUTRAL
                    ? ScenarioBranchCondition.sourceIcon(group.source()) : appearance.icon;
            MutableComponent title = summarizeGroup(group, evaluated.ordinal(), constraints).withStyle(ChatFormatting.BOLD);
            if (appearance == BranchAppearance.TRIGGERABLE || appearance == BranchAppearance.EXCLUDED) {
                title.append(Component.literal(" · ").withStyle(style -> style.withColor(TEXT_COLORS.hint())))
                        .append(badgeText.copy().withStyle(style -> style.withBold(false).withColor(appearance.color)));
            }

            List<Component> branchTooltip = new ArrayList<>();
            if (!group.source().isEmpty() && !group.source().equals("observed")) {
                branchTooltip.add(text("injection.known", group.source()).withStyle(TooltipBuilder.ACCENT));
            }
            List<Component> immutableBranchTooltip = List.copyOf(branchTooltip);

            List<UiNode.InlineIcon> actions = solveTarget == null ? List.of() : List.of(
                    new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.RECOMMEND),
                            List.of(Component.translatable(KEY_PREFIX + "lightbox.card_solve_hint")
                                    .withStyle(TooltipBuilder.HINT)),
                            null, () -> context.recommendTarget().accept(solveTarget)));
            nodes.add(new UiNode.Row(4, UiNode.NO_PARENT,
                    new UiNode.InlineIcon(headIcon, immutableBranchTooltip, appearance == BranchAppearance.NEUTRAL ? null : status, null),
                    title, TEXT_COLORS.title(), actions, immutableBranchTooltip,
                    Heading.ENTRY, null));

            for (IndexedCondition condition : ScenarioBranchCondition.sortByTruth(group.conditions(), context.input(), context.world())) {
                addConditionNode(nodes, condition.condition(), context, ITEM_INDENT, parent,
                        appearance != BranchAppearance.EXCLUDED, false, null);
            }
            for (IndexedCondition extra : ScenarioBranchCondition.sortByTruth(group.extras(), context.input(), context.world())) {
                addConditionNode(nodes, extra.condition(), context, ITEM_INDENT, parent,
                        appearance != BranchAppearance.EXCLUDED, true, null);
            }
            addLuckRows(nodes, group.luck(), context.input().params(), ITEM_INDENT, parent, null);
        }

        Set<String> seen = new HashSet<>();
        List<UiNode.InlineIcon> icons = new ArrayList<>();
        for (ScenarioBranch branch : branches) {
            if (!seen.add(branch.kind() + "#" + branch.target())) {
                continue;
            }
            var target = snapshot.target(branch.kind(), branch.target());
            UiIcon icon = UiAtlas.UNKNOWN_ITEM;
            List<Component> tooltip = List.of(
                    text("conditions.undiscovered").withStyle(TooltipBuilder.LABEL),
                    Component.translatable(KEY_PREFIX + "tooltip.undiscovered_hint").withStyle(TooltipBuilder.HINT)
            );
            UiAction action = null;
            if (target.visible()) {
                Component name;
                if (branch.kind().equals("item")) {
                    var signature = LootResultSignature.fromStoredKey(branch.target());
                    if (signature == null) {
                        continue;
                    }
                    icon = new UiIcon.Item(JournalClientConnection.previewSignature(signature));
                    name = table.items().stream()
                            .filter(item -> item.signature().equals(signature))
                            .map(ItemDefinition::displayName)
                            .findFirst()
                            .orElse(Component.literal(signature.itemId().toString()));
                } else {
                    icon = new UiIcon.Item(new ItemStack(branch.kind().equals("table") ? Items.BOOK : Items.NAME_TAG));
                    name = target.name();
                }
                var lines = new ArrayList<Component>();
                lines.add(name.copy().withStyle(TooltipBuilder.BODY));
                lines.add(text("conditions.target_kind." + branch.kind()).withStyle(TooltipBuilder.LABEL));
                if (appearance != BranchAppearance.NEUTRAL) {
                    lines.add(text(appearance.labelKey).withStyle(appearance.tooltipStyle));
                }
                lines.add(text("conditions.locate").withStyle(TooltipBuilder.HINT));
                tooltip = List.copyOf(lines);
                action = () -> locate.accept(branch.kind(), branch.target());
            }
            icons.add(new UiNode.InlineIcon(icon, tooltip, branch, action));
            if (icons.size() == ICONS_PER_ROW) {
                nodes.add(candidateRow(parent, List.copyOf(icons)));
                icons.clear();
            }
        }
        if (!icons.isEmpty()) {
            nodes.add(candidateRow(parent, List.copyOf(icons)));
        }
    }

    private static boolean isSingleCollapsibleBranch(Group group, int constraints) {
        if (group.uncertain() || !group.source().isEmpty() || constraints != 1) {
            return false;
        }
        return group.conditions().stream().allMatch(ScenarioBranchCondition::fitsSingleRow)
                && group.extras().stream().allMatch(ScenarioBranchCondition::fitsSingleRow);
    }

    private static int luckConstraintCount(LuckGate luck) {
        int count = 0;
        if (luck.minLuck().isPresent()) {
            count++;
        }
        if (luck.rangeLimited()) {
            count++;
        }
        if (luck.bonusRollsGate().isPresent()) {
            count++;
        }
        return count;
    }

    private static int constraintCount(Group group) {
        return group.conditions().size() + group.extras().size() + luckConstraintCount(group.luck());
    }

    private static void addCollapsedBranchHeader(List<UiNode> nodes, Group group, BranchContext context) {
        if (!group.conditions().isEmpty()) {
            addConditionNode(nodes, group.conditions().getFirst(), context, 4, UiNode.NO_PARENT,
                    true, false, Heading.ENTRY);
        } else if (!group.extras().isEmpty()) {
            addConditionNode(nodes, group.extras().getFirst(), context, 4, UiNode.NO_PARENT,
                    true, false, Heading.ENTRY);
        } else {
            addLuckRows(nodes, group.luck(), context.input().params(), 4, UiNode.NO_PARENT, Heading.ENTRY);
        }
    }

    private static void addLuckRows(List<UiNode> nodes,
                                    LuckGate luck, ScenarioParams params,
                                    int indent, int parent, @Nullable Object payload) {
        if (luck.isTrivial()) {
            return;
        }
        if (luck.minLuck().isPresent()) {
            double threshold = luck.minLuck().getAsDouble();
            boolean luckOk = LuckGrid.reaches(params.luck(), threshold);
            String formatted = ProbabilityFormat.formatLuck(threshold);
            Component shortText = text("conditions.luck_gate_short", formatted);
            List<Component> tooltip = luckThresholdTooltip(
                    text("conditions.luck_gate", formatted), params.luck(), luckOk);
            nodes.add(new UiNode.Row(indent, parent,
                    new UiNode.InlineIcon(readOnlyTruthIcon(luckOk ? ConditionTree.Truth.TRUE : ConditionTree.Truth.FALSE),
                            tooltip, null, null),
                    shortText, luckOk ? JournalTextColors.COMPLETED : JournalTextColors.SEVERE,
                    List.of(), tooltip, payload, null));
        }
        if (luck.rangeLimited()) {
            List<Component> tooltip = List.of(text("conditions.luck_range").withStyle(TooltipBuilder.LABEL));
            nodes.add(new UiNode.Row(indent, parent,
                    new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.HELP), tooltip, null, null),
                    text("conditions.luck_range_short"), TEXT_COLORS.label(),
                    List.of(), tooltip, payload, null));
        }
        if (luck.bonusRollsGate().isPresent()) {
            double threshold = luck.bonusRollsGate().getAsDouble();
            boolean bonusOk = LuckGrid.reaches(params.luck(), threshold);
            String formatted = ProbabilityFormat.formatLuck(threshold);
            Component shortText = text("conditions.bonus_luck_short", formatted);
            List<Component> tooltip = luckThresholdTooltip(
                    text("conditions.bonus_luck", formatted), params.luck(), bonusOk);
            nodes.add(new UiNode.Row(indent, parent,
                    new UiNode.InlineIcon(readOnlyTruthIcon(bonusOk ? ConditionTree.Truth.TRUE : ConditionTree.Truth.FALSE),
                            tooltip, null, null),
                    shortText, bonusOk ? JournalTextColors.COMPLETED : JournalTextColors.SEVERE,
                    List.of(), tooltip, payload, null));
        }
    }

    private static List<Component> luckThresholdTooltip(Component requirement, float currentLuck, boolean met) {
        return List.of(
                requirement.copy().withStyle(TooltipBuilder.BODY),
                text("conditions.current_luck", ProbabilityFormat.formatLuck(currentLuck))
                        .withStyle(met ? TooltipBuilder.POSITIVE : TooltipBuilder.NEGATIVE)
        );
    }

    private static MutableComponent summarizeGroup(Group group, int ordinal, int constraintCount) {
        if (group.source().equals("observed")) {
            return text("injection.observed");
        }
        if (!group.source().isEmpty()) {
            return text("injection.known", group.source());
        }
        if (constraintCount > 1) {
            return text("conditions.combo_summary", constraintCount);
        }
        if (!group.conditions().isEmpty()) {
            return ScenarioLabel.shortConditionLabel(group.conditions().getFirst()).copy();
        }
        if (!group.extras().isEmpty()) {
            return ScenarioLabel.shortConditionLabel(group.extras().getFirst()).copy();
        }
        return text("conditions.branch", ordinal);
    }

    private static void addConditionNode(List<UiNode> nodes, ConditionPresentation condition, BranchContext context,
                                         int indent, int parent, boolean editable, boolean secondary,
                                         @Nullable Object payload) {
        int self = nodes.size();
        ScenarioBranchCondition row = ScenarioBranchCondition.evaluate(condition, context.input(), context.world());
        ConditionOption option = editable ? row.editableOption(context.options(), context.input().disabledMods()) : null;
        boolean threeState = ScenarioBranchCondition.threeState(option, context.options(), context.input(), context.world());
        UiAction action = option == null ? null : () -> row.edit(
                JournalClientConnection.scenario(), context.snapshot().structure().id(), option);
        List<Component> tooltip = row.tooltip(option, threeState, false);
        MutableComponent label = Component.empty();
        if (condition instanceof LootConditionInfo info && ScenarioConditionEvaluator.isRandomCondition(info)) {
            label.append(text("conditions.random_trigger").withStyle(style -> style.withColor(JournalTextColors.PROB_PROBABILISTIC)))
                    .append(" · ");
        }
        label.append(row.label(Component.literal(ScenarioLabel.conditionText(row.detail()).getString())));

        nodes.add(new UiNode.Row(indent, parent,
                new UiNode.InlineIcon(row.icon(option, threeState), tooltip, null, action), label, row.textColor(secondary),
                List.of(), tooltip, payload, action));
        for (ConditionPresentation child : row.detail().displayChildren()) {
            addConditionNode(nodes, child, context, indent + INDENT_STEP, self, editable, secondary, null);
        }
    }

    private static UiIcon readOnlyTruthIcon(ConditionTree.Truth truth) {
        return switch (truth) {
            case TRUE -> UiAtlas.icon(UiAtlas.Icon.ENABLED);
            case FALSE -> UiAtlas.STATUS_BLOCKED;
            case UNKNOWN -> UiAtlas.icon(UiAtlas.Icon.HELP);
        };
    }

    private static UiNode.Row candidateRow(int parent, List<UiNode.InlineIcon> icons) {
        return new UiNode.Row(ITEM_INDENT, parent,
                null,
                Component.empty(), TEXT_COLORS.accent(), icons,
                List.of(), null, null);
    }

    private static UiNode.Row sectionHeading(Heading kind,
                                             Component value,
                                             List<UiNode.InlineIcon> icons,
                                             List<Component> tooltip) {
        UiNode.InlineIcon leading = switch (kind) {
            case SECTION_AVAILABLE -> new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.ENABLED), tooltip, null, null);
            case SECTION_BLOCKED -> new UiNode.InlineIcon(UiAtlas.STATUS_BLOCKED, tooltip, null, null);
            case SECTION_UNCERTAIN -> new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.HELP), tooltip, null, null);
            case SECTION_EXCLUDED -> new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.HIDE_LOCKED), tooltip, null, null);
            case SECTION_NEUTRAL, SECTION_MODIFIERS, ENTRY -> null;
        };
        int color = switch (kind) {
            case SECTION_AVAILABLE -> JournalTextColors.COMPLETED;
            case SECTION_BLOCKED -> JournalTextColors.SEVERE;
            case SECTION_UNCERTAIN -> JournalTextColors.PROB_UNKNOWN;
            case SECTION_EXCLUDED -> TEXT_COLORS.hint();
            case SECTION_NEUTRAL, SECTION_MODIFIERS, ENTRY -> TEXT_COLORS.title();
        };
        return new UiNode.Row(4, UiNode.NO_PARENT, leading, value.copy().withStyle(ChatFormatting.BOLD),
                color, icons, tooltip, kind, null);
    }

    private static MutableComponent text(String key, Object... args) {
        return ScenarioSession.text(key, args).copy();
    }
}
