package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.DeclaredChance;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ParameterKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.PathHint;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 条件、声明触发率与幸运值的共享文本格式。 */
public final class ProbabilityFormat {

    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    private ProbabilityFormat() {
    }

    // 声明值不套用抽样精度或零出现阈值，0、微小概率及区间均保留原值。
    public static Component formatDeclaredChances(List<DeclaredChance> chances) {
        var result = Component.empty();
        for (int i = 0; i < chances.size(); i++) {
            if (i > 0) {
                result.append(Component.translatable(
                        KEY_PREFIX + "item_hint.alternative_separator"));
            }
            DeclaredChance chance = chances.get(i);
            String lower = roundedPercent(chance.lower());
            result.append(chance.lower() == chance.upper()
                    ? lower : lower + "-" + roundedPercent(chance.upper()));
        }
        return result;
    }

    /**
     * 将 [0, 1] 比例转为受控精度百分比：最多保留 4 位小数以吸收 2^24 步长离散尾数，
     * 极小非零值退回 2 位有效数字以免被误舍入为 0%。
     */
    public static String roundedPercent(double fraction) {
        if (!Double.isFinite(fraction)) {
            return "?%";
        }
        BigDecimal percent = BigDecimal.valueOf(fraction).movePointRight(2);
        BigDecimal scaled = percent.setScale(4, RoundingMode.HALF_UP);
        if (scaled.signum() == 0 && percent.signum() != 0) {
            scaled = percent.round(new MathContext(2, RoundingMode.HALF_UP));
        }
        return scaled.stripTrailingZeros().toPlainString() + "%";
    }

    /** 将单精度声明概率转为百分比，使用最短十进制表示避免 {@code float -> double} 精度尾数。 */
    public static String exactPercent(float fraction) {
        if (!Float.isFinite(fraction)) {
            return "?%";
        }
        return new BigDecimal(Float.toString(fraction)).movePointRight(2).stripTrailingZeros().toPlainString() + "%";
    }

    /** 静态信息性提示的逐行文案；只说"这条路径引用了什么"，不承诺可达成（决策 34）。 */
    public static List<Component> describePathHints(List<PathHint> hints) {
        Set<Component> enchantDetails = new HashSet<>();
        for (PathHint hint : hints) {
            if (hint instanceof PathHint.ReferencesParameter(ParameterKind kind, Component detail)
                    && kind == ParameterKind.ENCHANT_LEVEL && detail != null) {
                enchantDetails.add(detail);
            }
        }
        List<Component> lines = new ArrayList<>(hints.size());
        for (PathHint hint : hints) {
            switch (hint) {
                case PathHint.ReferencesParameter parameter -> {
                    // 工具附魔条件同时声明 TOOL 与 ENCHANT_LEVEL 能力时，避免重复列出相同附魔名
                    if (parameter.kind() == ParameterKind.TOOL
                            && parameter.detail() != null
                            && enchantDetails.contains(parameter.detail())) {
                        continue;
                    }
                    lines.add(describeParameterReference(parameter));
                }
                case PathHint.ReferencesScenario scenario ->
                        lines.add(Component.translatable(KEY_PREFIX + "path_hint.scenario",
                                joinConditionDescriptions(scenario)));
                case PathHint.UnresolvedConditions unresolved ->
                        lines.add(Component.translatable(KEY_PREFIX + "path_hint.unresolved",
                                joinDescriptions(unresolved.conditions())));
                case PathHint.LuckThreshold luck ->
                        lines.add(Component.translatable(KEY_PREFIX + "path_hint.luck_detail", describeLuckThreshold(luck)));
            }
        }
        return List.copyOf(lines);
    }

    /** 将相同的门槛事实用于总览提示和单条获取路径。 */
    public static Component describeLuckThreshold(PathHint.LuckThreshold luck) {
        return switch (luck.kind()) {
            case MINIMUM -> Component.translatable(KEY_PREFIX + "path_hint.luck_at_least", formatLuck(luck.value()));
            case LIMITED_RANGE -> Component.translatable(KEY_PREFIX + "path_hint.luck_range_limited");
            case BONUS_ROLLS -> Component.translatable(KEY_PREFIX + "path_hint.luck_bonus_rolls", formatLuck(luck.value()));
        };
    }

    /** 未读到的条件可能影响抽样，但不能据此断言它必然阻止掉落。 */
    public static boolean hasUnresolvedConditions(List<PathHint> hints) {
        return hints.stream().anyMatch(PathHint.UnresolvedConditions.class::isInstance);
    }

    private static Component describeParameterReference(PathHint.ReferencesParameter parameter) {
        Component detail = parameter.detail();
        boolean hasDetail = detail != null && !detail.getString().isBlank();
        return switch (parameter.kind()) {
            case LUCK -> Component.translatable(KEY_PREFIX
                    + (hasDetail ? "path_hint.luck_detail" : "path_hint.luck"), hasDetail ? detail : Component.empty());
            case TOOL -> {
                if (!hasDetail) {
                    yield Component.translatable(KEY_PREFIX + "path_hint.tool_unspecified");
                }
                yield hasSelfPrefix(detail, "match_tool")
                        ? detail
                        : Component.translatable(KEY_PREFIX + "path_hint.tool", detail);
            }
            case ENCHANT_LEVEL -> {
                if (!hasDetail) {
                    yield Component.translatable(KEY_PREFIX + "path_hint.enchant_level_unspecified");
                }
                yield hasSelfPrefix(detail, "table_bonus")
                        || hasSelfPrefix(detail, "random_chance_with_enchanted_bonus")
                        ? detail
                        : Component.translatable(KEY_PREFIX + "path_hint.enchant_level", detail);
            }
        };
    }

    private static boolean hasSelfPrefix(Component detail, String conditionPrefix) {
        return detail.getContents() instanceof TranslatableContents contents
                && contents.getKey().startsWith(LootConditionHandlers.I18N_PREFIX + conditionPrefix);
    }

    /**
     * 幸运门槛的数值渲染：固定两位小数并去掉无意义的尾零（{@code 0.34} / {@code 3}）。
     * <p>
     * 用 {@link BigDecimal} 而不是字符串截断：门槛值已经在 {@code LuckGateAnalysis} 里对齐到
     * 0.01 网格并用真实公式回验过，这里的渲染只负责让它"能被照着填进输入框"，
     * 不能引入新的舍入误差（{@code 0.1 + 0.2} 那类浮点尾巴会显示成 {@code 0.30000000000000004}）。
     */
    public static String formatLuck(double luck) {
        return BigDecimal.valueOf(luck).setScale(2, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }

    // 场景条件逐条列出，用与条件树相同的分隔符拼接；保留条件本身的保真度标记不动
    private static Component joinConditionDescriptions(PathHint.ReferencesScenario scenario) {
        return joinDescriptions(scenario.conditions());
    }

    /**
     * 剥离纯容器型父条件（如通用 location_check / weather_check），提取更具象的展示条件列表。
     */
    public static List<ConditionPresentation> flattenGenericWrappers(List<? extends ConditionPresentation> conditions) {
        List<ConditionPresentation> flattened = new ArrayList<>();
        appendVisibleConditions(conditions, flattened);
        return List.copyOf(flattened);
    }

    private static void appendVisibleConditions(List<? extends ConditionPresentation> conditions,
                                                List<ConditionPresentation> flattened) {
        for (ConditionPresentation condition : conditions) {
            if (isTrivialConfigCondition(condition)) {
                continue;
            }
            if (isGenericWrapper(condition)) {
                appendVisibleConditions(condition.displayChildren(), flattened);
            } else {
                flattened.add(condition);
            }
        }
    }

    /**
     * 判断条件是否为恒真（100%）的模组配置开关，仅用于展示层隐藏，不影响服务端求值与缓存指纹。
     */
    public static boolean isTrivialConfigCondition(ConditionPresentation condition) {
        if (!(condition.description().getContents() instanceof TranslatableContents contents)) {
            return false;
        }
        if (!(LootConditionHandlers.I18N_PREFIX + "loot_config").equals(contents.getKey())) {
            return false;
        }
        if (condition instanceof LootConditionInfo info) {
            if (info.semantics() instanceof ConditionSemantics.Chance(float probability)) {
                return probability >= 1.0F;
            }
            if (info.probability() != null) {
                return info.probability() >= 1.0F;
            }
        }
        Object[] args = contents.getArgs();
        return args.length == 1 && "100%".equals(String.valueOf(args[0]));
    }

    /**
     * 判断条件节点是否仅作通用容器且已有子条件可完整替代其语义。
     */
    public static boolean isGenericWrapper(ConditionPresentation condition) {
        if (condition.displayChildren().isEmpty()) {
            return false;
        }
        if (!(condition.description().getContents() instanceof TranslatableContents contents)) {
            return false;
        }
        String key = contents.getKey();
        return (LootConditionHandlers.I18N_PREFIX + "location_check").equals(key)
                || (LootConditionHandlers.I18N_PREFIX + "weather_check").equals(key)
                || (LootConditionHandlers.I18N_PREFIX + "entity_properties_fishing").equals(key)
                || (LootConditionHandlers.I18N_PREFIX + "entity_properties_target").equals(key)
                || (LootConditionHandlers.I18N_PREFIX + "damage_source_properties").equals(key)
                || (LootConditionHandlers.I18N_PREFIX + "world_source.context").equals(key)
                || (LootConditionHandlers.I18N_PREFIX + "world_source.this").equals(key)
                || (LootConditionHandlers.I18N_PREFIX + "world_source.truncate").equals(key);
    }

    private static Component joinDescriptions(List<LootConditionInfo> conditions) {
        List<ConditionPresentation> flattened = flattenGenericWrappers(conditions);
        var result = Component.empty();
        for (int index = 0; index < flattened.size(); index++) {
            if (index > 0) {
                result.append(Component.translatable(KEY_PREFIX + "item_hint.separator"));
            }
            result.append(flattened.get(index).description().copy());
        }
        return result;
    }

}
