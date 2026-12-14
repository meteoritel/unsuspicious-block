package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.unsuspiciousblock.client.ui.theme.JournalTextColors;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** 考古笔记卡片、提示和排序共用的概率呈现规则。 */
public final class JournalProbability {
    private static final String KEY = "screen.unsuspiciousblock.archaeology_journal.";
    private static final int SIGNIFICANT_DIGITS = 3;
    private static final BigDecimal MIN_PERCENT = new BigDecimal("0.01");
    private static final BigDecimal FULL_PERCENT = BigDecimal.valueOf(100);
    private static final MathContext DENOISE = new MathContext(10, RoundingMode.HALF_UP);

    /** 按卡片数值的上界与下界排序，同为零时抽样零命中排在可证零之前。 */
    public static final Comparator<Probability> ORDER = Comparator
            .comparingDouble(JournalProbability::displayUpper)
            .thenComparingDouble(JournalProbability::displayLower)
            .thenComparing(Probability::isZeroHit).reversed();

    /** 保留完整证据供详情展开，数值、排序与操作只读取主证据。 */
    public record ChanceReading(Scope scope, Probability evidence, boolean allVariants) {
        /** 签名暂无数值时才借用全部变体的汇总。 */
        public static ChanceReading item(Probability signature, @Nullable Probability identity) {
            boolean aggregate = signature.primaryReading() instanceof Probability.Unknown && identity != null && hasNumericValue(identity);
            return new ChanceReading(outputScope(), aggregate ? identity : signature, aggregate);
        }

        /** 卡片只标明偏离整页口径的变体汇总。 */
        public Component label() {
            return allVariants ? text("probability_identity_card", card(evidence)) : card(evidence);
        }

        /** 未知原因由证据承载，按当前调用的口径输出。 */
        public Component summary() {
            return Component.translatable(scope.key, tooltipValue(evidence)).withStyle(TooltipBuilder.LABEL);
        }
    }

    private static double displayUpper(Probability value) {
        var primary = value.primaryReading();
        return primary instanceof Probability.Baseline baseline ? baseline.upper() : primary.upperBound();
    }

    private static double displayLower(Probability value) {
        var primary = value.primaryReading();
        return primary instanceof Probability.Baseline baseline ? baseline.lower() : primary.lowerBound();
    }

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
            case Probability.Joint joint -> card(joint.primary());
            case Probability.Exact exact -> Component.literal(percent(exact.fraction(), RoundingMode.HALF_UP));
            case Probability.Interval interval -> Component.literal(range(interval.lower(), interval.upper()));
            case Probability.Baseline baseline -> text("probability_baseline_card", baselineNumeric(baseline));
            case Probability.Estimated estimated when estimated.isZeroHit() -> text("probability_miss");
            case Probability.Estimated(var lower, var upper) ->
                    text("probability_approximate", lower == upper ? percent(upper, RoundingMode.HALF_UP)
                    : range(lower, upper));
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? text("probability_miss")
                    : text("probability_approximate", percent(sampled.fraction(), RoundingMode.HALF_UP));
            case Probability.Observed observed -> {
                if (observed.isZeroHit()) {
                    yield text("probability_miss");
                }
                String value = observed.confirmed() == observed.possible()
                        ? percent(observed.lowerBound(), RoundingMode.HALF_UP)
                        : range(observed.lowerBound(), observed.upperBound());
                yield text("probability_approximate", value);
            }
            case Probability.Unknown(var reason) -> text(switch (reason) {
                case NOT_SIMULATED -> "probability_waiting";
                case SIMULATION_FAILED -> "probability_failed";
                case STEP_ONLY -> "probability_unconfirmed";
                default -> "probability_unknown_group";
            });
            case Probability.Excluded ignored -> text("simulation.scope.excluded_card");
            case Probability.NeedsCondition needed -> text(ProbabilityFormat.hasUnresolvedConditions(needed.hints())
                    ? "probability_unresolved_condition" : "probability_needs_condition");
        };
    }

    /** 是否有可呈现的数值、区间、参考值或样本。 */
    public static boolean hasNumericValue(Probability probability) {
        if (probability instanceof Probability.Joint joint) return hasNumericValue(joint.primary());
        return probability.upperBound() >= 0 || probability instanceof Probability.Baseline
                || probability instanceof Probability.Sampled;
    }

    /** 羊皮纸浅底卡片的文字颜色，随概率类型区分。 */
    public static int color(Probability probability) {
        if (!(probability instanceof Probability.Evidence evidence)) return JournalTextColors.PROB_UNKNOWN;
        if (evidence instanceof Probability.Joint joint) return color(joint.primary());
        return switch (evidence.level()) {
            case IMPOSSIBLE -> JournalTextColors.PROB_IMPOSSIBLE;
            case EXACT -> evidence instanceof Probability.Baseline ? JournalTextColors.PROB_BASELINE : JournalTextColors.PROB_DEFAULT;
            case BOUNDED -> JournalTextColors.PROB_RUNTIME;
            case ESTIMATE -> JournalTextColors.PROB_PROBABILISTIC;
            case UNKNOWN -> JournalTextColors.PROB_UNKNOWN;
        };
    }

    /** 暗底 Tooltip 中按概率类型着色的数值文本（以颜色与样式区分精确、估算、区间、参考基线与状态）。 */
    public static MutableComponent tooltipValue(Probability probability) {
        return switch (probability) {
            case Probability.Joint joint -> tooltipValue(joint.primary());
            case Probability.Exact ignored -> card(probability).copy().withStyle(TooltipBuilder.TITLE);
            case Probability.Interval ignored -> card(probability).copy().withStyle(TooltipBuilder.NAME);
            case Probability.Baseline baseline -> text("probability_baseline_value", baselineNumeric(baseline)).copy()
                    .withStyle(TooltipBuilder.ACCENT)
                    .withStyle(style -> style.withItalic(baseline.referenceReason() != null));
            case Probability.Estimated estimated -> card(estimated).copy().withStyle(TooltipBuilder.ACCENT);
            case Probability.Sampled sampled -> sampled.hits() == 0
                    ? card(probability).copy().withStyle(TooltipBuilder.LABEL)
                    : card(probability).copy().withStyle(TooltipBuilder.ACCENT, ChatFormatting.ITALIC);
            case Probability.Observed observed -> card(observed).copy().withStyle(TooltipBuilder.ACCENT);
            case Probability.Unknown ignored -> card(probability).copy().withStyle(TooltipBuilder.LABEL);
            case Probability.Excluded ignored -> card(probability).copy().withStyle(TooltipBuilder.LABEL);
            case Probability.NeedsCondition ignored -> card(probability).copy().withStyle(TooltipBuilder.LABEL);
        };
    }

    /** 追加当前抽取口径与必要说明，表级规则明细由顶栏与「场景」页承载，物品级仅保留单行简洁提示。 */
    public static void appendSummary(UiRichTooltipSpec.Builder spec, Scope scope, Probability probability) {
        appendValue(spec, scope, probability);
        appendDetails(spec, probability);
    }

    /** 仅追加「产出概率：…」单行数值，便于调用方将数量等核心数值紧邻排布后再附说明。 */
    public static void appendValue(UiRichTooltipSpec.Builder spec, Scope scope, Probability probability) {
        spec.line(new ChanceReading(scope, probability, false).summary());
    }

    /** 按证据类型生成玩家说明，额外运算证据仅在高级提示中展示。 */
    public static void appendDetails(UiRichTooltipSpec.Builder spec, Probability probability) {
        for (Detail detail : details(probability)) {
            spec.line(detail.text().copy().withStyle(detail.color()));
        }
    }

    /** 标记不确定性与排除状态，精确度与条件满足分开呈现。 */
    public static UiIcon noteIcon(@Nullable Probability probability) {
        if (probability == null) return UiAtlas.icon(UiAtlas.Icon.HELP);
        return switch (probability.primaryReading()) {
            case Probability.Unknown(var reason) -> UiAtlas.icon(
                    reason == UnknownReason.NOT_SIMULATED ? UiAtlas.Icon.CLOCK : UiAtlas.Icon.HELP);
            case Probability.NeedsCondition ignored -> UiAtlas.icon(UiAtlas.Icon.HELP);
            case Probability.Excluded ignored -> UiAtlas.icon(UiAtlas.Icon.HIDE_LOCKED);
            default -> UiAtlas.icon(UiAtlas.Icon.NOTE_BADGE);
        };
    }

    private static List<Detail> details(Probability probability) {
        boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;
        List<Detail> out = new ArrayList<>();
        switch (probability) {
            case Probability.Joint joint -> {
                if (!advanced) return details(joint.primary());
                if (!(joint.model() instanceof Probability.Unknown)) {
                    out.addAll(details(joint.model()));
                }
                for (var layer : joint.layers()) {
                    String value = layer.lower() == layer.upper()
                            ? percent(layer.lower(), RoundingMode.HALF_UP) : range(layer.lower(), layer.upper());
                    Component estimate = layer.possible() == 0 ? text("probability_miss") : text("probability_approximate", value);
                    out.add(new Detail(text("joint_layer", layer.biome().toString(), layer.region() + 1, estimate,
                            layer.confirmed(), layer.possible(), layer.draws(), layer.quantity()), TooltipBuilder.HINT));
                    if (layer.stratified()) {
                        out.add(new Detail(text("joint_weights", percent(layer.prefixMass(), RoundingMode.HALF_UP),
                                layer.retained(), layer.prefix(), layer.confirmed() - layer.retained(),
                                layer.draws() - layer.prefix()), TooltipBuilder.HINT));
                    }
                    var bounds = layer.confidence();
                    if (bounds == null) {
                        out.add(new Detail(text("sample_descriptive"), TooltipBuilder.HINT));
                    } else {
                        boolean precise = layer.confirmed() == layer.possible() && bounds.precise(layer.lower());
                        out.add(new Detail(text(precise ? "joint_precise" : "joint_interval",
                                range(bounds.lower(), bounds.upper())), TooltipBuilder.HINT));
                    }
                }
                out.add(new Detail(text("joint_budget"), TooltipBuilder.HINT));
                if (joint.observation() != null) out.addAll(details(joint.observation()));
            }
            case Probability.Exact ignored -> {
            }
            case Probability.Interval interval -> {
                if (readableReason(interval.reason())) {
                    out.add(new Detail(intervalDescription(interval.reason()), TooltipBuilder.CONDITION_PROBABILISTIC));
                }
            }
            case Probability.Baseline baseline -> {
                var actualRange = baseline.actualRange();
                if (actualRange != null) {
                    out.add(new Detail(text("probability_actual_range", range(actualRange.lower(), actualRange.upper())),
                            TooltipBuilder.CONDITION_PROBABILISTIC));
                }
                if (baseline.referenceReason() != null && readableReason(baseline.referenceReason())) {
                    out.add(new Detail(intervalDescription(baseline.referenceReason()),
                            TooltipBuilder.CONDITION_PROBABILISTIC));
                }
            }
            case Probability.Sampled sampled -> {
                out.add(new Detail(text(sampled.isZeroHit() ? "probability_miss_hint" : "condition_estimate"), TooltipBuilder.HINT));
                if (!advanced) return out;
                out.add(new Detail(text("probability_samples_detail", sampled.hits(), sampled.draws()),
                        TooltipBuilder.HINT));
                var confidence = sampled.confidence();
                if (confidence == null) {
                    out.add(new Detail(text("sample_descriptive"), TooltipBuilder.HINT));
                } else {
                    String reason = confidence.precise(sampled.fraction()) ? "sample_precise" : "sample_budget";
                    out.add(new Detail(text(reason, range(confidence.lower(), confidence.upper())), TooltipBuilder.HINT));
                }
            }
            case Probability.Estimated estimated -> out.add(new Detail(
                    text(estimated.isZeroHit() ? "probability_miss_hint" : "condition_estimate"), TooltipBuilder.HINT));
            case Probability.Observed(var confirmed, var possible, var draws) -> {
                if (!advanced) {
                    out.add(new Detail(text(possible == 0 ? "probability_miss_hint"
                            : confirmed == possible ? "observed_hint" : "observed_range_hint"), TooltipBuilder.HINT));
                    return out;
                }
                Component counts = confirmed == possible
                        ? text("probability_observed", confirmed, draws)
                        : text("probability_observed_range", confirmed, possible, draws);
                out.add(new Detail(counts, TooltipBuilder.HINT));
            }
            case Probability.Unknown(var reason) -> {
                if (reason != UnknownReason.NOT_SIMULATED && reason != UnknownReason.SIMULATION_FAILED) {
                    out.add(new Detail(playerReason(reason), TooltipBuilder.HINT));
                }
                if (advanced && switch (reason) {
                    case UNPARSED, SIMULATION_FAILED, UNSUPPORTED_EXECUTION, BUDGET_EXHAUSTED -> true;
                    default -> false;
                }) out.add(new Detail(advancedReason(reason), TooltipBuilder.HINT));
            }
            case Probability.Excluded ignored ->
                    out.add(new Detail(text("simulation.scope.excluded_hint"), TooltipBuilder.HINT));
            case Probability.NeedsCondition ignored -> {
            }
        }
        return out;
    }

    /** 单条附注文本及其语义色。 */
    private record Detail(Component text, ChatFormatting color) {
    }

    /** 对同一目标保留口径、变体身份和运算证据，供 Tooltip 与详情头卡共用。 */
    public record ItemReading(Component label, Probability evidence, String target) {
        /** 在主读数之外只附加影响理解的说明和主动开启的高级证据。 */
        public void appendNotes(UiRichTooltipSpec.Builder spec) {
            appendDetails(spec, evidence);
            appendCauses(spec, evidence, target);
        }
    }

    /** 以网格主读数为首项。证据对象相等时合并，格式化后碰巧相同的值仍分别展示。 */
    public static List<ItemReading> itemReadings(@Nullable LootResultSignature signature,
                                                 @Nullable Probability probability, @Nullable Probability identity) {
        if (signature == null || probability == null) return List.of();
        var primary = ChanceReading.item(probability, identity);
        if (identity == null || Objects.equals(probability, identity)) {
            return List.of(new ItemReading(primary.summary(), probability, signature.toStoredKey()));
        }
        var variant = new ItemReading(text("probability_signature", tooltipValue(probability)), probability,
                signature.toStoredKey());
        var any = new ItemReading(text("probability_identity", tooltipValue(identity)), identity,
                "identity:" + signature.itemId());
        var first = primary.allVariants() ? any : variant;
        var second = primary.allVariants() ? variant : any;
        if (primary.scope() != Scope.ITEM) {
            var scope = text("probability_output." + primary.scope().name().toLowerCase(Locale.ROOT));
            first = new ItemReading(text("probability_scoped", scope, first.label()), first.evidence(), first.target());
        }
        return List.of(first, second);
    }

    private static List<ObservationCause> causes(String target) {
        var session = JournalClientConnection.scenario();
        var ref = session.visibleInvocation();
        var snapshot = ref == null ? null : session.snapshot(ref.address().tableId());
        return snapshot == null || snapshot.measurement() == null
                ? List.of() : snapshot.measurement().causes().getOrDefault(target, List.of());
    }

    /** 在高级提示中显示有可读依据的概率运算位置。 */
    public static void appendCauses(UiRichTooltipSpec.Builder spec, Probability probability, String target) {
        if (!Minecraft.getInstance().options.advancedItemTooltips
                || probability instanceof Probability.Unknown || probability instanceof Probability.Estimated) return;
        for (ObservationCause cause : causes(target)) {
            if (!readableReason(cause.reason())) continue;
            var stage = text("probability_stage." + cause.stage().toLowerCase(Locale.ROOT));
            var operation = Component.literal(cause.operation());
            for (var site : cause.path()) {
                operation.append(" / ").append(site.target().toString()).append(" ").append(site.position());
            }
            spec.line(text("probability_operation", stage, advancedReason(cause.reason()), operation).copy().withStyle(TooltipBuilder.HINT));
        }
    }

    private static boolean readableReason(UnknownReason reason) {
        return switch (reason) {
            case UNPARSED, UNSUPPORTED_EXECUTION, UNMODELED_MODIFIER -> false;
            default -> true;
        };
    }

    /** 当前页面的物品和来源概率口径。 */
    public static Scope outputScope() {
        var ref = JournalClientConnection.scenario().visibleInvocation();
        if (ref == null) return Scope.ITEM;
        return switch (ref.address().mode()) {
            case FULL -> Scope.FINAL;
            case PREVIEW_RAW -> Scope.PREVIEW;
            case NATIVE_RAW, MODIFIER_RAW, MODIFIER_SPLIT_RAW, MODIFIER_FRESH_RAW, MODIFIER_FULL -> Scope.WITHIN_CALL;
        };
    }

    private static Component baselineNumeric(Probability.Baseline baseline) {
        String value = baseline.lower() == baseline.upper()
                ? percent(baseline.lower(), RoundingMode.HALF_UP)
                : range(baseline.lower(), baseline.upper());
        return baseline.estimated() ? text("probability_approximate", value) : Component.literal(value);
    }

    private static Component intervalDescription(UnknownReason reason) {
        return reason == UnknownReason.ENVIRONMENT_RANGE ? text("probability_environment_range")
                : text("probability_interval_cause", playerReason(reason));
    }

    private static Component playerReason(UnknownReason reason) {
        return text(switch (reason) {
            case STEP_ONLY -> "unknown_reason.step_only";
            case MISSING_INPUT -> "unknown_reason.missing_input";
            case NOT_SIMULATED -> "unknown_reason.not_simulated";
            case WORLD_FACT -> "unknown_reason.world_fact";
            case ENVIRONMENT_RANGE -> "probability_environment_range";
            case PLAYER_STATE -> "unknown_reason.player_state";
            case EXPLORATION_MAP -> "unknown_reason.exploration_map";
            case ENCHANTMENT_LEVELS -> "unknown_reason.enchantment_levels";
            case BOUNDED_TRIGGER -> "unknown_reason.bounded_trigger";
            case UNCOVERED -> "unknown_reason.uncovered";
            case NO_REACHABLE_ENVIRONMENT -> "unknown_reason.no_reachable_environment";
            case UNMODELED_MODIFIER -> "unknown_reason.mod_change";
            case UNPARSED, SIMULATION_FAILED, UNSUPPORTED_EXECUTION, BUDGET_EXHAUSTED ->
                    "unknown_reason.unavailable";
        });
    }

    private static Component advancedReason(UnknownReason reason) {
        return text(switch (reason) {
            case UNCOVERED -> "unknown_reason.uncovered";
            case NO_REACHABLE_ENVIRONMENT -> "unknown_reason.no_reachable_environment";
            case UNPARSED -> "unknown_reason.unparsed";
            case STEP_ONLY -> "unknown_reason.step_only";
            case MISSING_INPUT -> "unknown_reason.missing_input";
            case NOT_SIMULATED -> "unknown_reason.not_simulated";
            case SIMULATION_FAILED -> "unknown_reason.simulation_failed";
            case UNSUPPORTED_EXECUTION, UNMODELED_MODIFIER -> "unknown_reason.unsupported_execution";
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
        boolean point = rounding == RoundingMode.HALF_UP;
        var normalized = point ? percent.round(DENOISE) : percent;
        var displayed = normalized.round(new MathContext(SIGNIFICANT_DIGITS, rounding));
        if (point && value > 0 && displayed.compareTo(MIN_PERCENT) < 0) {
            return "<0.01%";
        }
        if (point && value < 1 && displayed.compareTo(FULL_PERCENT) >= 0) {
            return ">99.9%";
        }
        return displayed.stripTrailingZeros().toPlainString() + "%";
    }

    private static Component text(String key, Object... args) {
        return Component.translatable(KEY + key, args);
    }
}
