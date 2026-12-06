package com.meteorite.unsuspiciousblock.client.ui.panel;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.state.ScenarioTableSnapshot;
import com.meteorite.unsuspiciousblock.client.ui.support.ScenarioLabel;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree.Truth;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioWorldConstraints.Selection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** 将分支条件的显示行、外层真值和可编辑原子条件对应起来，供书页和灯箱复用。 */
record ScenarioBranchCondition(ConditionPresentation detail, boolean negated, @Nullable Truth truth,
                               @Nullable LootConditionInfo atom, Environment environment) {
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
            truth = ScenarioConditionEvaluator.evaluate(info, input, world);
            if (core.kind() == ConditionTree.Kind.LEAF && core.semantics() instanceof Controlled
                    && ConditionIdentity.isStable(core)) {
                atom = core;
            }
        }
        return new ScenarioBranchCondition(displayDetail(detail), negated, truth, atom, input.environment());
    }

    static boolean fitsSingleRow(LootConditionInfo condition) {
        return displayDetail(ScenarioLabel.unwrapNegation(condition)).displayChildren().isEmpty();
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
        if (negated) {
            Boolean value = truth != Truth.TRUE ? Boolean.FALSE : threeState(option) ? null : Boolean.TRUE;
            session.setCondition(table, option.id(), value);
        } else if (truth != Truth.TRUE) {
            session.setCondition(table, option.id(), Boolean.TRUE);
        } else if (threeState(option)) {
            session.setCondition(table, option.id(), Boolean.FALSE);
        } else {
            session.toggleCondition(table, option.id());
        }
    }

    UiIcon icon(@Nullable ConditionOption option) {
        if (truth == null) {
            return UiAtlas.icon(UiAtlas.Icon.BRANCH_ARROW);
        }
        if (!negated && option != null) {
            return switch (truth) {
                case TRUE -> UiAtlas.icon(UiAtlas.Icon.CHECKBOX_CHECKED);
                case FALSE -> threeState(option) ? UiAtlas.TRISTATE_FALSE : UiAtlas.icon(UiAtlas.Icon.CHECKBOX_UNCHECKED);
                case UNKNOWN -> UiAtlas.TRISTATE_UNSET;
            };
        }
        return switch (truth) {
            case TRUE -> UiAtlas.icon(UiAtlas.Icon.ENABLED);
            case FALSE -> UiAtlas.STATUS_BLOCKED;
            case UNKNOWN -> UiAtlas.icon(UiAtlas.Icon.HELP);
        };
    }

    List<Component> tooltip(@Nullable ConditionOption option, boolean canReset) {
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
            lines.add(ScenarioSession.text(truth == Truth.TRUE ? "conditions.click_uncheck" : "conditions.click_check")
                    .copy().withStyle(TooltipBuilder.HINT));
        }
        if (canReset) {
            lines.add(ScenarioLabel.rightClickResetHint());
        }
        if (JournalTooltipSpec.showAdvancedIds()) {
            lines.add(Component.literal(detail.conditionType().toString()).withStyle(TooltipBuilder.HINT));
        }
        return lines;
    }

    boolean threeState(ConditionOption option) {
        return option.condition().semantics() instanceof Controlled controlled && controlled.explicit()
                && (option.location() || environment != Environment.CONCRETE);
    }
}
