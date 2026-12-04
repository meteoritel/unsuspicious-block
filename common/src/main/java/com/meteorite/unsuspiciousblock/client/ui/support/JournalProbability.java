package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import org.jetbrains.annotations.Nullable;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/** 考古笔记卡片、提示和排序共用的概率呈现规则。 */
public final class JournalProbability {
    private static final String KEY = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int SIGNIFICANT_DIGITS = 3;
    private static final MathContext DENOISE = new MathContext(10, RoundingMode.HALF_UP);

    /** 区间按上界、下界比较，同为零时抽样零命中排在可证零之前。 */
    public static final Comparator<Probability> ORDER = Comparator
            .comparingInt((Probability value) -> value.upperBound() >= 0 ? 2 : value instanceof Probability.Baseline ? 1 : 0)
            .thenComparingDouble(value -> value instanceof Probability.Baseline baseline ? baseline.upper() : value.upperBound())
            .thenComparingDouble(value -> value instanceof Probability.Baseline baseline ? baseline.lower() : value.lowerBound())
            .thenComparing(Probability::isZeroHit).reversed();

    /** Tooltip 所描述的抽取口径。 */
    public enum Scope {
        ITEM("probability"),
        FINAL("probability_invocation_final"),
        WITHIN_CALL("probability_invocation_child"),
        PREVIEW("probability_invocation_preview"),
        CHILD("probability_child_entry");

        private final String key;

        Scope(String key) {
            this.key = KEY + key;
        }
    }

    private JournalProbability() {}

    /** 卡片所用的简短概率文本（基线使用紧凑星标并以冷石青色区分，避免满屏重复前缀）。 */
    public static Component card(Probability probability) {
        return switch (probability) {
            case Probability.Exact exact -> Component.literal(percent(exact.fraction(), RoundingMode.HALF_UP));
            case Probability.Interval interval -> Component.literal(range(interval.lower(), interval.upper()));
            case Probability.Baseline baseline -> text("probability_baseline_card", baselineNumeric(baseline));
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? text("probability_miss")
                    : text("probability_approximate", percent(sampled.fraction(), RoundingMode.HALF_UP));
            case Probability.Unknown ignored -> text("probability_question");
            case Probability.Excluded ignored -> text("simulation.scope.excluded_card");
            case Probability.NeedsCondition needed -> text(ProbabilityFormat.hasUnresolvedConditions(needed.hints())
                    ? "probability_unresolved_condition" : "probability_needs_condition");
        };
    }

    /** 卡片标明当前数值覆盖该物品的全部变体。 */
    public static Component identityCard(Probability probability) {
        return text("probability_identity_card", card(probability));
    }

    /** 是否有可呈现的数值、区间、参考值或样本。 */
    public static boolean hasNumericValue(Probability probability) {
        return probability.upperBound() >= 0 || probability instanceof Probability.Baseline
                || probability instanceof Probability.Sampled;
    }

    /** 羊皮纸浅底卡片的文字颜色，随概率类型区分。 */
    public static int color(Probability probability) {
        return switch (probability) {
            case Probability.Exact ignored -> JournalTextColors.PROB_DEFAULT;
            case Probability.Interval ignored -> JournalTextColors.PROB_RUNTIME;
            case Probability.Baseline baseline -> baseline.referenceReason() == null
                    ? JournalTextColors.PROB_BASELINE : JournalTextColors.PROB_RUNTIME;
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? JournalTextColors.PROB_UNKNOWN
                    : JournalTextColors.PROB_PROBABILISTIC;
            case Probability.Unknown ignored -> JournalTextColors.PROB_UNKNOWN;
            case Probability.Excluded ignored -> JournalTextColors.PROB_UNKNOWN;
            case Probability.NeedsCondition ignored -> JournalTextColors.PROB_UNKNOWN;
        };
    }

    /** 暗底 Tooltip 中按概率类型着色的数值文本（以颜色与样式区分精确、估算、区间、参考基线与状态）。 */
    public static MutableComponent tooltipValue(Probability probability) {
        return switch (probability) {
            case Probability.Exact ignored -> card(probability).copy().withStyle(TooltipBuilder.TITLE);
            case Probability.Interval ignored -> card(probability).copy().withStyle(TooltipBuilder.NAME);
            case Probability.Baseline baseline -> text("probability_baseline_value", baselineNumeric(baseline)).copy()
                    .withStyle(TooltipBuilder.ACCENT)
                    .withStyle(style -> style.withItalic(baseline.referenceReason() != null));
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? card(probability).copy().withStyle(TooltipBuilder.LABEL)
                    : card(probability).copy().withStyle(TooltipBuilder.ACCENT, ChatFormatting.ITALIC);
            case Probability.Unknown ignored -> card(probability).copy().withStyle(TooltipBuilder.LABEL);
            case Probability.Excluded ignored -> card(probability).copy().withStyle(TooltipBuilder.LABEL);
            case Probability.NeedsCondition ignored -> card(probability).copy().withStyle(TooltipBuilder.LABEL);
        };
    }

    /** 追加当前抽取口径与必要说明，表级规则明细由顶栏与「场景」页承载，物品级仅保留单行简洁提示。 */
    public static void appendSummary(JournalTooltipSpec.Builder spec, Scope scope, Probability probability) {
        appendValue(spec, scope, probability);
        appendDetails(spec, probability);
    }

    /** 仅追加「产出概率：…」单行数值，便于调用方将数量等核心数值紧邻排布后再附说明。 */
    public static void appendValue(JournalTooltipSpec.Builder spec, Scope scope, Probability probability) {
        spec.labelValue(scope.key, tooltipValue(probability));
    }

    /** 追加概率的必要简短附注（参考值原因、区间说明、未命中提示或 F3+H 诊断）。 */
    public static void appendDetails(JournalTooltipSpec.Builder spec, Probability probability) {
        boolean advanced = JournalTooltipSpec.showAdvancedIds();
        switch (probability) {
            case Probability.Exact ignored -> {
            }
            case Probability.Interval interval -> {
                spec.line(intervalDescription(interval.reason()),
                        TooltipBuilder.CONDITION_PROBABILISTIC);
                if (advanced) spec.line(advancedReason(interval.reason()), TooltipBuilder.HINT);
            }
            case Probability.Baseline baseline -> {
                var actualRange = baseline.actualRange();
                if (actualRange != null) {
                    spec.line(text("probability_actual_range", range(actualRange.lower(), actualRange.upper())),
                            TooltipBuilder.CONDITION_PROBABILISTIC);
                }
                if (baseline.referenceReason() != null) {
                    spec.line(intervalDescription(baseline.referenceReason()),
                            TooltipBuilder.CONDITION_PROBABILISTIC);
                }
                spec.line(baselineSummary(baseline.reason()), TooltipBuilder.HINT);
                if (!baseline.excludedRules().isEmpty()) {
                    spec.line(text("probability_baseline_rules", baseline.excludedRules().stream()
                            .map(Object::toString).collect(Collectors.joining(", "))), TooltipBuilder.HINT);
                }
            }
            case Probability.Sampled sampled -> {
                if (sampled.hits() == 0) {
                    spec.line(text("probability_miss_hint"), TooltipBuilder.HINT);
                }
                spec.line(text("probability_samples_detail", sampled.hits(), sampled.draws()), TooltipBuilder.HINT);
            }
            case Probability.Unknown unknown ->
                    spec.line(advanced ? advancedReason(unknown.reason()) : playerReason(unknown.reason()),
                            TooltipBuilder.HINT);
            case Probability.Excluded ignored -> spec.line(text("simulation.scope.excluded_hint"), TooltipBuilder.HINT);
            case Probability.NeedsCondition ignored -> {
            }
        }
    }

    /** 显示同一调用中的物品与有效签名证据，并按各自目标附上原因。 */
    public static void appendItemEvidence(JournalTooltipSpec.Builder spec, @Nullable LootResultSignature signature,
                                          @Nullable Probability signatureProbability,
                                          @Nullable Probability identityProbability) {
        if (signature == null) return;
        if (Objects.equals(signatureProbability, identityProbability)) identityProbability = null;
        if (identityProbability != null) {
            Scope scope = outputScope();
            if (scope != Scope.ITEM) {
                spec.line(text("probability_output." + scope.name().toLowerCase(Locale.ROOT)), TooltipBuilder.LABEL);
            }
            spec.labelValue(KEY + "probability_identity", tooltipValue(identityProbability));
            appendDetails(spec, identityProbability);
            appendCauses(spec, causes("identity:" + signature.itemId()));
        }
        if (signatureProbability != null) {
            if (identityProbability == null) appendValue(spec, outputScope(), signatureProbability);
            else spec.labelValue(KEY + "probability_signature", tooltipValue(signatureProbability));
            appendDetails(spec, signatureProbability);
            appendCauses(spec, causes(signature.toStoredKey()));
        }
    }

    /** 用测量目标身份读取与结果一起发布的原因。 */
    public static List<ObservationCause> causes(String target) {
        var session = JournalClientConnection.scenario();
        var ref = session.visibleInvocation();
        var snapshot = ref == null ? null : session.snapshot(ref.address().tableId());
        return snapshot == null || snapshot.measurement() == null
                ? List.of() : snapshot.measurement().causes().getOrDefault(target, List.of());
    }

    /** 在结果旁显示每个受影响的阶段、原因及运算位置。 */
    public static void appendCauses(JournalTooltipSpec.Builder spec, List<ObservationCause> causes) {
        for (ObservationCause cause : causes) {
            var stage = text("probability_stage." + cause.stage().toLowerCase(Locale.ROOT));
            var operation = cause.operation();
            if (!cause.path().isEmpty()) {
                var edge = cause.path().getLast();
                operation = edge.target() + " / " + edge.position() + " / " + operation;
            }
            spec.line(text("probability_operation", stage, playerReason(cause.reason()), operation), TooltipBuilder.HINT);
        }
    }

    /** 当前页面的物品和来源概率口径。 */
    public static Scope outputScope() {
        var ref = JournalClientConnection.scenario().visibleInvocation();
        if (ref == null) return Scope.ITEM;
        return switch (ref.address().mode()) {
            case FULL -> Scope.FINAL;
            case PREVIEW_RAW -> Scope.PREVIEW;
            case NATIVE_RAW, MODIFIER_RAW, MODIFIER_SPLIT_RAW, MODIFIER_FRESH_RAW -> Scope.WITHIN_CALL;
        };
    }

    private static Component baselineSummary(UnknownReason reason) {
        return switch (reason) {
            case WORLD_FACT -> text("probability_baseline_world_fact");
            case PLAYER_STATE -> text("probability_baseline_player_state");
            default -> text("probability_baseline_hint");
        };
    }

    private static String baselineNumeric(Probability.Baseline baseline) {
        return baseline.lower() == baseline.upper()
                ? percent(baseline.lower(), RoundingMode.HALF_UP)
                : range(baseline.lower(), baseline.upper());
    }

    private static Component intervalDescription(UnknownReason reason) {
        return reason == UnknownReason.ENVIRONMENT_RANGE ? text("probability_environment_range")
                : text("probability_interval_cause", playerReason(reason));
    }

    private static Component playerReason(UnknownReason reason) {
        return text(switch (reason) {
            case NOT_SIMULATED -> "unknown_reason.not_simulated";
            case WORLD_FACT -> "unknown_reason.world_fact";
            case ENVIRONMENT_RANGE -> "probability_environment_range";
            case PLAYER_STATE -> "unknown_reason.player_state";
            case EXPLORATION_MAP -> "unknown_reason.exploration_map";
            case ENCHANTMENT_LEVELS -> "unknown_reason.enchantment_levels";
            case BOUNDED_TRIGGER -> "unknown_reason.bounded_trigger";
            case UNCOVERED -> "unknown_reason.uncovered";
            case NO_REACHABLE_ENVIRONMENT -> "unknown_reason.no_reachable_environment";
            case UNPARSED, SIMULATION_FAILED, UNSUPPORTED_EXECUTION, BUDGET_EXHAUSTED ->
                    "unknown_reason.unavailable";
        });
    }

    private static Component advancedReason(UnknownReason reason) {
        return text(switch (reason) {
            case UNCOVERED -> "unknown_reason.uncovered";
            case NO_REACHABLE_ENVIRONMENT -> "unknown_reason.no_reachable_environment";
            case UNPARSED -> "unknown_reason.unparsed";
            case NOT_SIMULATED -> "unknown_reason.not_simulated";
            case SIMULATION_FAILED -> "unknown_reason.simulation_failed";
            case UNSUPPORTED_EXECUTION -> "unknown_reason.unsupported_execution";
            case BUDGET_EXHAUSTED -> "unknown_reason.budget_exhausted";
            case WORLD_FACT -> "unknown_reason.world_fact";
            case ENVIRONMENT_RANGE -> "probability_environment_range";
            case PLAYER_STATE -> "unknown_reason.player_state";
            case EXPLORATION_MAP -> "unknown_reason.exploration_map";
            case ENCHANTMENT_LEVELS -> "unknown_reason.enchantment_levels";
            case BOUNDED_TRIGGER -> "unknown_reason.bounded_trigger";
        });
    }

    private static String range(double lower, double upper) {
        return percent(lower, RoundingMode.FLOOR) + "–" + percent(upper, RoundingMode.CEILING);
    }

    private static String percent(double value, RoundingMode rounding) {
        BigDecimal percent = BigDecimal.valueOf(value).movePointRight(2);
        if (rounding == RoundingMode.HALF_UP) {
            percent = percent.round(DENOISE);
        }
        return percent.round(new MathContext(SIGNIFICANT_DIGITS, rounding)).stripTrailingZeros().toPlainString() + "%";
    }

    private static Component text(String key, Object... args) {
        return Component.translatable(KEY + key, args);
    }
}
