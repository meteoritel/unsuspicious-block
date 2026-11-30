package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Comparator;

/** 考古笔记卡片、提示和排序共用的概率呈现规则。 */
public final class JournalProbability {
    private static final String KEY = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int SIGNIFICANT_DIGITS = 3;

    /** 区间按上界、下界比较，同为零时抽样零命中排在可证零之前。 */
    public static final Comparator<Probability> ORDER = Comparator
            .comparingInt((Probability value) -> value.upperBound() >= 0 ? 2 : value instanceof Probability.Baseline ? 1 : 0)
            .thenComparingDouble(value -> value instanceof Probability.Baseline baseline ? baseline.upper() : value.upperBound())
            .thenComparingDouble(value -> value instanceof Probability.Baseline baseline ? baseline.lower() : value.lowerBound())
            .thenComparing(Probability::isZeroHit).reversed();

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
            case Probability.Interval interval -> Component.literal(range(interval.lower(), interval.upper()));
            case Probability.Baseline baseline -> text("probability_baseline",
                    baseline.lower() == baseline.upper() ? percent(baseline.lower(), RoundingMode.HALF_UP)
                            : range(baseline.lower(), baseline.upper()));
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? text("probability_miss")
                    : text("probability_approximate", percent(sampled.fraction(), RoundingMode.HALF_UP));
            case Probability.Unknown ignored -> text("probability_question");
            case Probability.NeedsCondition needed -> text(ProbabilityFormat.hasUnresolvedConditions(needed.hints())
                    ? "probability_unresolved_condition" : "probability_needs_condition");
        };
    }

    /** 羊皮纸浅底卡片的文字颜色，随概率类型区分。 */
    public static int color(Probability probability) {
        return switch (probability) {
            case Probability.Exact ignored -> JournalTextColors.PROB_DEFAULT;
            case Probability.Interval ignored -> JournalTextColors.PROB_RUNTIME;
            case Probability.Baseline ignored -> JournalTextColors.PROB_RUNTIME;
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? JournalTextColors.PROB_UNKNOWN
                    : JournalTextColors.PROB_PROBABILISTIC;
            case Probability.Unknown ignored -> JournalTextColors.PROB_UNKNOWN;
            case Probability.NeedsCondition ignored -> JournalTextColors.PROB_UNKNOWN;
        };
    }

    /** 暗底 Tooltip 中按概率类型着色的数值文本（用颜色与字重区分精确、估算、区间与状态）。 */
    public static MutableComponent tooltipValue(Probability probability) {
        MutableComponent text = card(probability).copy();
        return switch (probability) {
            case Probability.Exact ignored -> text.withStyle(TooltipBuilder.TITLE);
            case Probability.Interval ignored -> text.withStyle(TooltipBuilder.NAME);
            case Probability.Baseline ignored -> text.withStyle(TooltipBuilder.NAME);
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? text.withStyle(TooltipBuilder.LABEL)
                    : text.withStyle(TooltipBuilder.ACCENT, ChatFormatting.ITALIC);
            case Probability.Unknown ignored -> text.withStyle(TooltipBuilder.LABEL);
            case Probability.NeedsCondition ignored -> text.withStyle(TooltipBuilder.LABEL);
        };
    }

    /** 追加当前抽取口径与必要说明；精确值与常规估算值通过颜色与样式直接区分，技术明细仅在 F3+H 下显示。 */
    public static void appendSummary(JournalTooltipSpec.Builder spec, Scope scope, Probability probability) {
        boolean advanced = JournalTooltipSpec.showAdvancedIds();
        spec.labelValue(scope.key, tooltipValue(probability));
        switch (probability) {
            case Probability.Exact ignored -> {
            }
            case Probability.Interval interval -> {
                if (interval.reason() == UnknownReason.WORLD_FACT) {
                    spec.line(playerReason(interval.reason()), TooltipBuilder.HINT);
                } else if (advanced) {
                    spec.line(advancedReason(interval.reason()), TooltipBuilder.HINT);
                }
            }
            case Probability.Baseline baseline -> {
                spec.line(text("probability_baseline_hint"), TooltipBuilder.HINT);
                if (advanced) spec.line(advancedReason(baseline.reason()), TooltipBuilder.HINT);
            }
            case Probability.Sampled sampled -> {
                if (sampled.hits() == 0) {
                    spec.line(text("probability_miss_hint"), TooltipBuilder.HINT);
                }
                if (advanced) {
                    spec.line(text("probability_samples_detail", sampled.hits(), sampled.draws()), TooltipBuilder.HINT);
                }
            }
            case Probability.Unknown unknown ->
                    spec.line(advanced ? advancedReason(unknown.reason()) : playerReason(unknown.reason()),
                            TooltipBuilder.HINT);
            case Probability.NeedsCondition ignored -> {
            }
        }
    }

    private static Component playerReason(UnknownReason reason) {
        return text(switch (reason) {
            case NOT_SIMULATED -> "unknown_reason.not_simulated";
            case WORLD_FACT -> "unknown_reason.world_fact";
            case UNCOVERED -> "unknown_reason.uncovered";
            case UNPARSED, SIMULATION_FAILED, UNSUPPORTED_EXECUTION, BUDGET_EXHAUSTED ->
                    "unknown_reason.unavailable";
        });
    }

    private static Component advancedReason(UnknownReason reason) {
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

    private static String range(double lower, double upper) {
        return percent(lower, RoundingMode.FLOOR) + "–" + percent(upper, RoundingMode.CEILING);
    }

    private static String percent(double value, RoundingMode rounding) {
        return BigDecimal.valueOf(value).movePointRight(2)
                .round(new MathContext(SIGNIFICANT_DIGITS, rounding)).stripTrailingZeros().toPlainString() + "%";
    }

    private static Component text(String key, Object... args) {
        return Component.translatable(KEY + key, args);
    }
}
