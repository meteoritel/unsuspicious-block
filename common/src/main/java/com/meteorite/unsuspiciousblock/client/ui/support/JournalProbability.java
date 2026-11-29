package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.network.chat.Component;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Comparator;

/** 考古笔记卡片、提示和排序共用的概率呈现规则。 */
public final class JournalProbability {
    private static final String KEY = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int SIGNIFICANT_DIGITS = 3;

    /** 区间按上界、下界比较，同为零时抽样零命中排在可证零之前。 */
    public static final Comparator<Probability> ORDER = Comparator.comparingDouble(Probability::upperBound)
            .thenComparingDouble(Probability::lowerBound).thenComparing(Probability::isZeroHit).reversed();

    /** Tooltip 所描述的抽取口径。 */
    public enum Scope {
        ITEM("probability"),
        CHILD("probability_child_entry");

        private final String key;

        Scope(String key) {
            this.key = KEY + key;
        }
    }

    private JournalProbability() {}

    /** 卡片所用的简短概率文本。 */
    public static Component card(Probability probability) {
        return switch (probability) {
            case Probability.Exact exact -> Component.literal(percent(exact.fraction(), RoundingMode.HALF_UP));
            case Probability.Interval interval -> Component.literal(percent(interval.lower(), RoundingMode.FLOOR)
                    + "–" + percent(interval.upper(), RoundingMode.CEILING));
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? text("probability_miss")
                    : text("probability_approximate", percent(sampled.fraction(), RoundingMode.HALF_UP));
            case Probability.Unknown ignored -> text("probability_question");
            case Probability.NeedsCondition needed -> text(ProbabilityFormat.hasUnresolvedConditions(needed.hints())
                    ? "probability_unresolved_condition" : "probability_needs_condition");
        };
    }

    /** 卡片文字颜色随证据变化。 */
    public static int color(Probability probability) {
        return switch (probability) {
            case Probability.Exact ignored -> JournalTextColors.PROB_DEFAULT;
            case Probability.Interval ignored -> JournalTextColors.PROB_RUNTIME;
            case Probability.Sampled ignored -> JournalTextColors.PROB_PROBABILISTIC;
            case Probability.Unknown ignored -> JournalTextColors.PROB_UNKNOWN;
            case Probability.NeedsCondition ignored -> JournalTextColors.PROB_UNKNOWN;
        };
    }

    /** 追加当前抽取口径、证据来源及未知原因。 */
    public static void appendSummary(JournalTooltipSpec.Builder spec, Scope scope, Probability probability) {
        spec.labelValue(scope.key, card(probability).copy().withColor(color(probability)));
        switch (probability) {
            case Probability.Exact ignored -> spec.line(text("probability_exact_detail"), TooltipBuilder.HINT);
            case Probability.Interval interval -> spec.line(reason(interval.reason()), TooltipBuilder.HINT);
            case Probability.Sampled sampled -> {
                spec.line(text("probability_samples_detail", sampled.hits(), sampled.draws()), TooltipBuilder.HINT);
                if (sampled.hits() == 0) spec.line(text("probability_miss_hint"), TooltipBuilder.HINT);
            }
            case Probability.Unknown unknown -> spec.line(reason(unknown.reason()), TooltipBuilder.HINT);
            case Probability.NeedsCondition ignored -> {}
        }
    }

    private static Component reason(UnknownReason reason) {
        return text(switch (reason) {
            case UNCOVERED -> "unknown_reason.uncovered";
            case UNPARSED -> "unknown_reason.unparsed";
            case NOT_SIMULATED -> "unknown_reason.not_simulated";
            case SIMULATION_FAILED -> "unknown_reason.simulation_failed";
            case UNSUPPORTED_EXECUTION -> "unknown_reason.unsupported_execution";
            case BUDGET_EXHAUSTED -> "unknown_reason.budget_exhausted";
            case WORLD_FACT -> "unknown_reason.world_fact";
        });
    }

    private static String percent(double value, RoundingMode rounding) {
        return BigDecimal.valueOf(value).movePointRight(2)
                .round(new MathContext(SIGNIFICANT_DIGITS, rounding)).stripTrailingZeros().toPlainString() + "%";
    }

    private static Component text(String key, Object... args) {
        return Component.translatable(KEY + key, args);
    }
}
