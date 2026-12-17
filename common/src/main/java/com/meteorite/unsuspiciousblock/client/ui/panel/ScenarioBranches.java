package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.style.UiTextScheme;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator.BranchStatus;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;

/** 普通书页与宽屏共享的分支口径。布局只决定折叠、密度和筛选。 */
final class ScenarioBranches {
    private static final UiTextScheme TEXT_COLORS = UnsuspiciousUiTheme.PARCHMENT.textScheme();

    private ScenarioBranches() {}

    enum FilterBucket { ALL, AVAILABLE, BLOCKED, UNCERTAIN, EXCLUDED }

    enum BranchKind {
        BLOCKED("branch.unmet", JournalTextColors.SEVERE, UiAtlas.STATUS_BLOCKED, TooltipBuilder.NEGATIVE),
        EXCLUDED("scope.excluded_card", TEXT_COLORS.hint(), UiAtlas.icon(UiAtlas.Icon.HIDE_LOCKED), TooltipBuilder.HINT),
        UNCERTAIN("branch.uncertain", JournalTextColors.PROB_UNKNOWN, UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW), TooltipBuilder.LABEL),
        TRIGGERABLE("branch.triggerable", JournalTextColors.PROB_PROBABILISTIC, UiAtlas.CHANCE_DICE, TooltipBuilder.TITLE),
        AVAILABLE("branch.met", JournalTextColors.COMPLETED, UiAtlas.icon(UiAtlas.Icon.ENABLED), TooltipBuilder.POSITIVE);

        final String labelKey;
        final int color;
        final UiIcon icon;
        final ChatFormatting tooltipStyle;

        BranchKind(String labelKey, int color, UiIcon icon, ChatFormatting tooltipStyle) {
            this.labelKey = labelKey;
            this.color = color;
            this.icon = icon;
            this.tooltipStyle = tooltipStyle;
        }

        private static BranchKind from(BranchStatus status, boolean uncertainSource) {
            if (!status.allDeterministicSatisfied()) {
                return BLOCKED;
            }
            if (status.hasUnresolvedCondition() || uncertainSource) {
                return UNCERTAIN;
            }
            return status.hasRandomCondition() ? TRIGGERABLE : AVAILABLE;
        }
        FilterBucket bucket() {
            return switch (this) {
                case AVAILABLE, TRIGGERABLE -> FilterBucket.AVAILABLE;
                case BLOCKED -> FilterBucket.BLOCKED;
                case UNCERTAIN -> FilterBucket.UNCERTAIN;
                case EXCLUDED -> FilterBucket.EXCLUDED;
            };
        }

        List<Component> targetTooltip(Component name, String targetType) {
            var lines = new ArrayList<Component>();
            lines.add(name.copy().withStyle(TooltipBuilder.BODY));
            lines.add(ScenarioSession.text("conditions.target_kind." + targetType).copy().withStyle(TooltipBuilder.LABEL));
            lines.add(ScenarioSession.text(labelKey).copy().withStyle(tooltipStyle));
            lines.add(ScenarioSession.text("conditions.locate").copy().withStyle(TooltipBuilder.HINT));
            return List.copyOf(lines);
        }
    }

    record Group(List<LootConditionInfo> conditions, List<LootConditionInfo> extras, LuckGate luck,
                         boolean uncertain, String source) {
    }

    private record GroupKey(List<ConditionIdentity> conditions, List<ConditionIdentity> requirements,
                            LuckGate luck, String owner, BranchStatus status, BranchKind kind) {}

    record EvaluatedGroup(int ordinal, Group group, List<ScenarioBranch> branches, BranchStatus status,
                          BranchKind kind) {
        boolean editable() {
            return kind != BranchKind.EXCLUDED;
        }
    }

    static boolean allUnconditional(ScenarioTableSnapshot snapshot, SimulationOptions options) {
        return snapshot.modifierNotices().isEmpty() && snapshot.removedItemsByOwner().isEmpty()
                && options.controls().mods().isEmpty()
                && snapshot.descriptor().branches().stream()
                .filter(branch -> snapshot.target(branch.kind(), branch.target()).visible())
                .noneMatch(branch -> branch.uncertain() || ScenarioBranchCondition.hasHiddenConditions(branch));
    }

    static List<EvaluatedGroup> evaluate(ScenarioTableSnapshot snapshot, SimulationInput input, Selection world) {
        var visible = new ArrayList<ScenarioBranch>();
        var sources = new LinkedHashSet<String>();
        for (var branch : snapshot.descriptor().branches()) {
            if (snapshot.target(branch.kind(), branch.target()).visible()) {
                visible.add(branch);
                sources.add(branch.sourceKey());
            }
        }

        var groups = new LinkedHashMap<GroupKey, List<ScenarioBranch>>();
        var registries = JournalClientConnection.scenario().conditionRegistries();
        for (var branch : visible) {
            var conditions = ScenarioBranchCondition.visibleConditions(branch.conditions());
            var requirements = ScenarioBranchCondition.visibleConditions(branch.requirements());
            boolean hidden = ScenarioBranchCondition.hasHiddenConditions(branch);
            boolean threshold = ScenarioBranchCondition.hasVisibleThreshold(branch, conditions, requirements);
            boolean excluded = input.disabledMods().contains(branch.sourceKey());
            if (!threshold && !excluded && sources.size() <= 1 && !branch.uncertain()) {
                continue;
            }
            if (hidden && !excluded && !threshold && conditions.isEmpty() && requirements.isEmpty()) {
                continue;
            }

            var status = ScenarioConditionEvaluator.evaluateBranch(branch, input, world, registries);
            BranchKind kind = excluded ? BranchKind.EXCLUDED
                    : hidden ? BranchKind.UNCERTAIN : BranchKind.from(status, branch.uncertain());
            var key = new GroupKey(identities(branch.conditions()), identities(branch.requirements()),
                    branch.luck(), branch.sourceKey(), status, kind);
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(branch);
        }

        var evaluated = new ArrayList<EvaluatedGroup>();
        for (var entry : groups.entrySet()) {
            var key = entry.getKey();
            var first = entry.getValue().getFirst();
            var group = new Group(ScenarioBranchCondition.visibleConditions(first.conditions()),
                    ScenarioBranchCondition.visibleConditions(first.requirements()), first.luck(),
                    first.uncertain() || key.kind() == BranchKind.UNCERTAIN, first.injectionSource());
            evaluated.add(new EvaluatedGroup(evaluated.size() + 1, group, List.copyOf(entry.getValue()),
                    key.status(), key.kind()));
        }
        return List.copyOf(evaluated);
    }

    private static List<ConditionIdentity> identities(List<LootConditionInfo> conditions) {
        // 逐物品的恒真配置开关不区分卡片，其他不可读条件仍需按原始身份区分。
        return conditions.stream()
                .filter(condition -> !ProbabilityFormat.isTrivialConfigCondition(condition))
                .map(LootConditionInfo::identity)
                .toList();
    }

    static boolean isSingleCollapsibleBranch(Group group, int constraints) {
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

    static int constraintCount(Group group) {
        return group.conditions().size() + group.extras().size() + luckConstraintCount(group.luck());
    }

    static MutableComponent summarizeGroup(Group group, int ordinal, int constraintCount) {
        if (group.source().equals("observed")) {
            return ScenarioSession.text("injection.observed").copy();
        }
        if (!group.source().isEmpty()) {
            return ScenarioSession.text("injection.known", group.source()).copy();
        }
        if (constraintCount > 1) {
            return ScenarioSession.text("conditions.combo_summary", constraintCount).copy();
        }
        if (!group.conditions().isEmpty()) {
            return ScenarioLabel.shortConditionLabel(group.conditions().getFirst()).copy();
        }
        if (!group.extras().isEmpty()) {
            return ScenarioLabel.shortConditionLabel(group.extras().getFirst()).copy();
        }
        return ScenarioSession.text("conditions.branch", ordinal).copy();
    }

}
