package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.input.UiAction;
import com.meteorite.meteosuikit.api.layout.UiNode;
import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.panel.ScenarioBranchCondition.IndexedCondition;
import com.meteorite.unsuspiciousblock.client.ui.panel.ScenarioBranches.BranchKind;
import com.meteorite.unsuspiciousblock.client.ui.panel.ScenarioBranches.EvaluatedGroup;
import com.meteorite.unsuspiciousblock.client.ui.panel.ScenarioBranches.Group;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.ModifierRowKey;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView.Row;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioControlsView;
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
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator.BranchStatus;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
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
import java.util.List;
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

    enum Heading {
        SECTION_NEUTRAL,
        SECTION_AVAILABLE,
        SECTION_BLOCKED,
        SECTION_UNCERTAIN,
        SECTION_EXCLUDED,
        SECTION_MODIFIERS,
        ENTRY
    }

    private record BranchContext(ScenarioTableSnapshot snapshot, SimulationOptions options,
                                 SimulationInput input, Selection world,
                                 Consumer<SimulationAssistTarget> recommendTarget, Sections sections) {
    }

    /** 普通书页的折叠偏好不改变场景真值与宽屏布局。 */
    record Sections(Set<Heading> folded, Consumer<Heading> toggle, UiAction expand,
                    Consumer<ModifierRowKey> inspectSource) {}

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
                        List.of(text("scope.reset_default").withStyle(TooltipBuilder.BODY),
                                text("scope.reset_default_hint").withStyle(TooltipBuilder.HINT)),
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

        resetIcons = appendModIntegrationSection(content, snapshot, options, rows, input, world, resetIcons,
                toggleCondition, toggleMod, locate, sections.inspectSource());

        var groups = ScenarioBranches.evaluate(snapshot, input, world);
        if (groups.isEmpty()) {
            if (ScenarioBranches.allUnconditional(snapshot, options)) {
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
            for (var evaluated : groups) {
                switch (evaluated.kind()) {
                    case BLOCKED -> blocked.add(evaluated);
                    case EXCLUDED -> excluded.add(evaluated);
                    case UNCERTAIN -> uncertain.add(evaluated);
                    case TRIGGERABLE, AVAILABLE -> available.add(evaluated);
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
                                                                       SimulationInput input,
                                                                       Selection world,
                                                                       List<UiNode.InlineIcon> resetIcons,
                                                                       Consumer<String> toggleCondition,
                                                                       Consumer<String> toggleMod,
                                                                       BiConsumer<String, String> locate,
                                                                       Consumer<ModifierRowKey> inspectSource) {
        var mods = ScenarioControlsView.modifierRows(snapshot, options, rows, Minecraft.getInstance().options.advancedItemTooltips);
        if (mods.isEmpty()) {
            return resetIcons;
        }

        if (!content.isEmpty() && !(content.getLast() instanceof UiNode.Gap)) {
            content.add(new UiNode.Gap(6));
        }
        content.add(sectionHeading(Heading.SECTION_MODIFIERS, text("scope.heading"), resetIcons,
                List.of(text("modifiers.heading_hint").withStyle(TooltipBuilder.LABEL))));

        if (mods.stream().anyMatch(ScenarioControlsView.ModifierRow::canToggle)) {
            content.add(new UiNode.Row(text("params.simulation_only"), TEXT_COLORS.hint()));
        }
        for (var mod : mods) {
            var key = mod.key();
            UiAction action = mod.canToggle() ? () -> toggleMod.accept(key.ownerId()) : () -> inspectSource.accept(key);
            var sourceTip = new ArrayList<>(mod.tooltip());
            if (!mod.canToggle()) sourceTip.add(text("scope.view_source").withStyle(TooltipBuilder.HINT));
            content.add(new UiNode.Row(6, UiNode.NO_PARENT,
                    new UiNode.InlineIcon(mod.icon(), sourceTip, null, action),
                    mod.label(), mod.color(), List.of(), sourceTip, key, action));
            for (String signature : mod.removed()) {
                var target = snapshot.target("item", signature);
                UiAction jump = () -> locate.accept("item", signature);
                var tip = List.of(target.name(), text("conditions.locate"));
                content.add(new UiNode.Row(14, UiNode.NO_PARENT,
                        new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.DISABLED), tip, null, jump),
                        target.name(), TEXT_COLORS.hint(), List.of(), tip, null, jump));
            }
            for (Row condition : mod.conditions()) {
                appendControlConditionRow(content, condition, options, input, world, 14, toggleCondition);
            }
        }
        content.add(new UiNode.Gap(6));
        return List.of();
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
                new UiNode.InlineIcon(icon, lines, null, fold), heading.text(), heading.color(),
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
        Group group = evaluated.group();
        List<ScenarioBranch> branches = evaluated.branches();
        BranchStatus status = evaluated.status();
        BranchKind appearance = evaluated.kind();
        nodes.add(new UiNode.Gap(4));
        int parent = nodes.size();

        int constraints = ScenarioBranches.constraintCount(group);
        boolean singleCondition = ScenarioBranches.isSingleCollapsibleBranch(group, constraints);
        SimulationAssistTarget solveTarget = appearance == BranchKind.BLOCKED
                ? ScenarioBranchCondition.recommendableTarget(snapshot, branches) : null;
        List<UiNode.InlineIcon> actions = solveTarget == null ? List.of() : List.of(
                new UiNode.InlineIcon(UiAtlas.icon(UiAtlas.Icon.RECOMMEND),
                        List.of(text("recommend.branch_tooltip").withStyle(TooltipBuilder.HINT)),
                        null, () -> context.recommendTarget().accept(solveTarget)));
        if (appearance != BranchKind.UNCERTAIN && appearance != BranchKind.EXCLUDED && singleCondition
                && (solveTarget == null || !group.conditions().isEmpty() || !group.extras().isEmpty())) {
            addCollapsedBranchHeader(nodes, group, context, actions);
        } else {
            Component badgeText = text(appearance.labelKey);
            UiIcon headIcon = appearance == BranchKind.UNCERTAIN
                    ? ScenarioBranchCondition.sourceIcon(group.source()) : appearance.icon;
            MutableComponent title = ScenarioBranches.summarizeGroup(group, evaluated.ordinal(), constraints).withStyle(ChatFormatting.BOLD);
            if (appearance == BranchKind.TRIGGERABLE || appearance == BranchKind.EXCLUDED) {
                title.append(Component.literal(" · ").withStyle(style -> style.withColor(TEXT_COLORS.hint())))
                        .append(badgeText.copy().withStyle(style -> style.withBold(false).withColor(appearance.color)));
            }

            List<Component> branchTooltip = new ArrayList<>();
            if (!group.source().isEmpty() && !group.source().equals("observed")) {
                branchTooltip.add(text("injection.known", group.source()).withStyle(TooltipBuilder.ACCENT));
            }
            List<Component> immutableBranchTooltip = List.copyOf(branchTooltip);

            nodes.add(new UiNode.Row(4, UiNode.NO_PARENT,
                    new UiNode.InlineIcon(headIcon, immutableBranchTooltip, status, null),
                    title, TEXT_COLORS.title(), actions, immutableBranchTooltip,
                    Heading.ENTRY, null));

            for (IndexedCondition condition : ScenarioBranchCondition.sortByTruth(group.conditions(), context.input(), context.world())) {
                addConditionNode(nodes, condition.condition(), context, ITEM_INDENT, parent,
                        evaluated.editable(), false, null, List.of());
            }
            for (IndexedCondition extra : ScenarioBranchCondition.sortByTruth(group.extras(), context.input(), context.world())) {
                addConditionNode(nodes, extra.condition(), context, ITEM_INDENT, parent,
                        evaluated.editable(), true, null, List.of());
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
            UiIcon icon;
            if (branch.kind().equals("item")) {
                var signature = LootResultSignature.fromStoredKey(branch.target());
                if (signature == null) continue;
                icon = new UiIcon.Item(JournalClientConnection.previewSignature(signature));
            } else {
                icon = new UiIcon.Item(new ItemStack(branch.kind().equals("table") ? Items.BOOK : Items.NAME_TAG));
            }
            var tooltip = appearance.targetTooltip(target.name(), branch.kind());
            UiAction action = () -> locate.accept(branch.kind(), branch.target());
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

    private static void addCollapsedBranchHeader(List<UiNode> nodes, Group group, BranchContext context,
                                                 List<UiNode.InlineIcon> actions) {
        if (!group.conditions().isEmpty()) {
            addConditionNode(nodes, group.conditions().getFirst(), context, 4, UiNode.NO_PARENT,
                    true, false, Heading.ENTRY, actions);
        } else if (!group.extras().isEmpty()) {
            addConditionNode(nodes, group.extras().getFirst(), context, 4, UiNode.NO_PARENT,
                    true, false, Heading.ENTRY, actions);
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

    private static void addConditionNode(List<UiNode> nodes, ConditionPresentation condition, BranchContext context,
                                         int indent, int parent, boolean editable, boolean secondary,
                                         @Nullable Object payload, List<UiNode.InlineIcon> actions) {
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
                actions, tooltip, payload, action));
        for (ConditionPresentation child : row.detail().displayChildren()) {
            addConditionNode(nodes, child, context, indent + INDENT_STEP, self, editable, secondary, null, List.of());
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
