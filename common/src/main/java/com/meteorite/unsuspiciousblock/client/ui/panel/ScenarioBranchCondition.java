package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.theme.UnsuspiciousUiTheme;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Chance;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree.Truth;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** 将分支条件的显示行、外层真值和可编辑原子条件对应起来，供书页和灯箱复用。 */
record ScenarioBranchCondition(ConditionPresentation detail, boolean negated, @Nullable Truth truth,
                               @Nullable LootConditionInfo atom) {
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    record IndexedCondition(int index, LootConditionInfo condition, Truth truth) {
    }

    static List<LootConditionInfo> visibleConditions(List<LootConditionInfo> raw) {
        return AcquisitionPathSimplifier.readableConditions(raw).stream()
                .filter(condition -> !ProbabilityFormat.isTrivialConfigCondition(condition)).toList();
    }

    static boolean hasVisibleThreshold(ScenarioBranch branch, List<LootConditionInfo> conditions,
                                       List<LootConditionInfo> requirements) {
        return !branch.luck().isTrivial()
                || conditions.stream().anyMatch(condition -> !(condition.semantics() instanceof Chance))
                || requirements.stream().anyMatch(condition -> !(condition.semantics() instanceof Chance));
    }

    static boolean hasHiddenConditions(ScenarioBranch branch) {
        if (branch.kind().equals("item")) {
            var signature = LootResultSignature.fromStoredKey(branch.target());
            if (signature != null && signature.similarInjectionSource() != null) {
                return true;
            }
        }
        return branch.conditions().stream().anyMatch(condition -> !AcquisitionPathSimplifier.readableCondition(condition))
                || branch.requirements().stream().anyMatch(condition -> !AcquisitionPathSimplifier.readableCondition(condition));
    }

    static boolean allUnconditional(List<ScenarioBranch> branches) {
        return branches.stream().noneMatch(branch -> branch.uncertain() || hasHiddenConditions(branch));
    }

    static UiIcon sourceIcon(String source) {
        if ("observed".equals(source)) {
            return UiAtlas.icon(UiAtlas.Icon.NOTE_BADGE);
        }
        return UiAtlas.icon(source.isEmpty() ? UiAtlas.Icon.BRANCH_ARROW : UiAtlas.Icon.CHILD_BADGE);
    }

    static List<IndexedCondition> sortByTruth(List<LootConditionInfo> conditions, SimulationInput input, Selection world) {
        List<IndexedCondition> sorted = new ArrayList<>(conditions.size());
        int index = 0;
        for (LootConditionInfo condition : AcquisitionPathSimplifier.readableConditions(conditions)) {
            sorted.add(new IndexedCondition(index++, condition, ScenarioConditionEvaluator.evaluate(condition, input, world, JournalClientConnection.scenario().conditionRegistries())));
        }
        sorted.sort(Comparator.comparingInt(entry -> truthOrder(entry.truth())));
        return sorted;
    }

    static int truthOrder(Truth truth) {
        return switch (truth) {
            case FALSE -> 0;
            case UNKNOWN -> 1;
            case TRUE -> 2;
        };
    }

    static ScenarioBranchCondition evaluate(ConditionPresentation node, SimulationInput input, Selection world) {
        ConditionPresentation detail = node;
        LootConditionInfo atom = null;
        boolean negated = false;
        Truth truth = null;
        if (node instanceof LootConditionInfo info) {
            LootConditionInfo core = ScenarioLabel.unwrapNegation(info);
            for (LootConditionInfo wrapper = info; wrapper != core; wrapper = wrapper.logicChildren().getFirst()) {
                negated = !negated;
            }
            detail = core;
            truth = ScenarioConditionEvaluator.evaluate(info, input, world, JournalClientConnection.scenario().conditionRegistries());
            if (core.kind() == ConditionTree.Kind.LEAF && core.semantics() instanceof Controlled
                    && ConditionIdentity.isStable(core)) {
                atom = core;
            }
        }
        return new ScenarioBranchCondition(displayDetail(detail), negated, truth, atom);
    }

    static boolean fitsSingleRow(LootConditionInfo condition) {
        return AcquisitionPathSimplifier.readableCondition(condition)
                && displayDetail(ScenarioLabel.unwrapNegation(condition)).displayChildren().isEmpty();
    }

    private static ConditionPresentation displayDetail(ConditionPresentation detail) {
        while (ProbabilityFormat.isGenericWrapper(detail) && detail.displayChildren().size() == 1) {
            detail = detail.displayChildren().getFirst();
        }
        return detail;
    }

    static String displayKey(LootConditionInfo condition) {
        if (condition.semantics() instanceof Controlled && ConditionIdentity.isStable(condition)) {
            return "ctrl:" + condition.identity().key();
        }
        String fidelity = condition.metadata().getOrDefault(LootConditionHandlers.FIDELITY_METADATA_KEY, "");
        return condition.kind() + ":" + condition.description().getString() + "|" + fidelity
                + condition.logicChildren().stream().map(ScenarioBranchCondition::displayKey).toList();
    }

    static @Nullable SimulationAssistTarget recommendableTarget(ScenarioTableSnapshot snapshot,
                                                                List<ScenarioBranch> branches) {
        for (ScenarioBranch branch : branches) {
            if (branch.recommendable() && snapshot.target(branch.kind(), branch.target()).visible()) {
                return SimulationAssistTarget.branch(branch.reference());
            }
        }
        return null;
    }

    Component label(Component text) {
        return negated ? Component.translatable(LootConditionHandlers.I18N_PREFIX + "op.not").append(text) : text;
    }

    @Nullable ConditionOption editableOption(SimulationOptions options, Collection<String> disabled) {
        if (atom == null) {
            return null;
        }
        for (ConditionOption option : options.conditions()) {
            if (option.id().equals(atom.identity().key()) && option.active(disabled)) {
                return option;
            }
        }
        return null;
    }

    void edit(ScenarioSession session, ResourceLocation table, ConditionOption option) {
        if (negated && truth == Truth.UNKNOWN) {
            session.setCondition(table, option.id(), Boolean.FALSE);
        } else {
            session.toggleCondition(table, option.id());
        }
    }

    UiIcon icon(@Nullable ConditionOption option, boolean threeState) {
        if (truth == null) {
            return UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW);
        }
        if (!negated && option != null) {
            return switch (truth) {
                case TRUE -> UiAtlas.icon(UiAtlas.Icon.CHECKBOX_CHECKED);
                case FALSE -> threeState ? UiAtlas.TRISTATE_FALSE : UiAtlas.icon(UiAtlas.Icon.CHECKBOX_UNCHECKED);
                case UNKNOWN -> threeState ? UiAtlas.TRISTATE_UNSET : UiAtlas.icon(UiAtlas.Icon.CHECKBOX_UNCHECKED);
            };
        }
        return switch (truth) {
            case TRUE -> UiAtlas.icon(UiAtlas.Icon.ENABLED);
            case FALSE -> UiAtlas.STATUS_BLOCKED;
            case UNKNOWN -> UiAtlas.icon(UiAtlas.Icon.HELP);
        };
    }

    int textColor(boolean secondary) {
        return switch (truth) {
            case FALSE -> JournalTextColors.SEVERE;
            case TRUE -> !secondary || negated ? JournalTextColors.COMPLETED : UnsuspiciousUiTheme.PARCHMENT.textScheme().label();
            case UNKNOWN -> secondary ? UnsuspiciousUiTheme.PARCHMENT.textScheme().label() : JournalTextColors.PROB_PROBABILISTIC;
            case null -> UnsuspiciousUiTheme.PARCHMENT.textScheme().label();
        };
    }

    List<Component> tooltip(@Nullable ConditionOption option, boolean threeState, boolean canReset) {
        List<Component> lines = new ArrayList<>();
        if (truth != null) {
            String fidelity = detail.metadata().get(LootConditionHandlers.FIDELITY_METADATA_KEY);
            lines.add(switch (truth) {
                case TRUE -> ScenarioSession.text("branch.met").copy().withStyle(TooltipBuilder.POSITIVE);
                case FALSE -> ScenarioSession.text("branch.unmet").copy().withStyle(TooltipBuilder.NEGATIVE);
                case UNKNOWN -> ScenarioSession.text(fidelity == null ? "branch.uncertain" : "conditions." + fidelity)
                        .copy().withStyle(TooltipBuilder.LABEL);
            });
        }
        lines.addAll(ClientTooltipBridge.splitLines(label(ScenarioLabel.displayDescription(detail))
                .copy().withStyle(TooltipBuilder.BODY), TooltipBuilder.DEFAULT_MAX_LINE_WIDTH));
        if (option != null) {
            lines.add(Component.translatable(KEY_PREFIX + "tooltip.toggle").withStyle(TooltipBuilder.HINT));
        }
        if (canReset) {
            lines.add(threeState ? ScenarioLabel.rightClickResetHint()
                    : Component.translatable("key.mouse.right").append(" · ")
                            .append(ScenarioSession.text("scope.reset_default")).withStyle(TooltipBuilder.HINT));
        }
        if (Minecraft.getInstance().options.advancedItemTooltips) {
            lines.add(Component.literal(detail.conditionType().toString()).withStyle(TooltipBuilder.HINT));
        }
        return lines;
    }

    static boolean threeState(@Nullable ConditionOption option, SimulationOptions options, SimulationInput input,
                              Selection world) {
        return option != null && options.conditionCanBeUnset(option, input, world);
    }

    static boolean canReset(ConditionOption option, SimulationInput input) {
        return option.hasOverride(input.enabledConditions());
    }
}
