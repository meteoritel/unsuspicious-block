package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTypeDescriptor;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ParameterKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.PathHint;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 从已编译的获取路径提取可调整参数和条件提示。 */
public final class PathHintAnalyzer {
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final String KEY_LUCK_AT_LEAST = KEY_PREFIX + "path_hint.luck_at_least";
    private static final String KEY_LUCK_RANGE_LIMITED = KEY_PREFIX + "path_hint.luck_range_limited";
    private static final String KEY_LUCK_BONUS_ROLLS = KEY_PREFIX + "path_hint.luck_bonus_rolls";
    private PathHintAnalyzer() {
    }

    /**
     * 收集该条目全部获取路径引用到的旋钮与场景条件。
     * 参数提示按 {@link ParameterKind} 的声明顺序排在前，场景条件合并为一条排在最后——
     * 先读"要调什么"、再读"要满足什么"。
     * <p>
     * 幸运提示优先给出**逐路径幸运门槛**的具体数值（"需要幸运 ≥ 0.34"）：那是玩家能直接照着填的值。
     * 门槛为"区间受限"或不可数时降级为对应陈述；只有连门槛都算不出来（路径只带
     * {@code luckAffected} 标记）时才退回无具体目标的那条文案。
     */
    public static List<PathHint> hintsFor(List<LootAcquisitionPath> paths) {
        Map<ParameterKind, Map<String, Component>> parameterDetails = new EnumMap<>(ParameterKind.class);
        LinkedHashMap<String, LootConditionInfo> scenarioConditions = new LinkedHashMap<>();
        LinkedHashMap<String, LootConditionInfo> unresolvedConditions = new LinkedHashMap<>();
        LinkedHashMap<String, Component> luckDetails = new LinkedHashMap<>();
        boolean luckReferenced = false;

        for (LootAcquisitionPath path : paths) {
            luckReferenced |= path.luckAffected();
            Component luckDetail = luckDetail(path.luckGate());
            if (luckDetail != null) {
                luckDetails.putIfAbsent(luckDetail.getString(), luckDetail);
            }
            for (LootConditionInfo condition : path.allConditions()) {
                collect(condition, parameterDetails, scenarioConditions, unresolvedConditions);
            }
        }
        return assembleHints(luckDetails, luckReferenced, parameterDetails, scenarioConditions,
                unresolvedConditions);
    }

    /**
     * 把一组**不在任何获取路径上**的条件翻译成同样的提示——目前只有子表入口用它。
     * <p>
     * 注入边声明的入口门槛不写在任何 JSON 里，因此也不在任何 {@link LootAcquisitionPath} 上；
     * 但它的分类规则与物品完全共用（{@link #collect}），所以同一个条件在物品 tooltip 与子表入口
     * tooltip 上说同一句话，不会出现"物品说要附魔、子表入口却说别的东西"。
     */
    public static List<PathHint> hintsForConditions(List<LootConditionInfo> conditions) {
        Map<ParameterKind, Map<String, Component>> parameterDetails = new EnumMap<>(ParameterKind.class);
        LinkedHashMap<String, LootConditionInfo> scenarioConditions = new LinkedHashMap<>();
        LinkedHashMap<String, LootConditionInfo> unresolvedConditions = new LinkedHashMap<>();
        for (LootConditionInfo condition : conditions) {
            collect(condition, parameterDetails, scenarioConditions, unresolvedConditions);
        }
        return assembleHints(new LinkedHashMap<>(), false, parameterDetails, scenarioConditions,
                unresolvedConditions);
    }

    /**
     * 为子表入口条目分析路径提示，同时纳入来自父表引用位置的入口幸运门槛与幸运敏感度。
     */
    public static List<PathHint> hintsForChildEntry(List<LootConditionInfo> conditions,
                                                    @Nullable LuckGate entryLuckGate,
                                                    boolean luckAffected) {
        LuckGate normalized = entryLuckGate != null && entryLuckGate.isTrivial() ? null : entryLuckGate;
        if (normalized == null && !luckAffected) {
            return hintsForConditions(conditions);
        }
        return hintsFor(List.of(new LootAcquisitionPath(
                null, null, conditions, List.of(),
                LootConditionHandler.UncertaintyLevel.NONE,
                luckAffected, normalized)));
    }

    private static List<PathHint> assembleHints(LinkedHashMap<String, Component> luckDetails,
                                                boolean luckReferenced,
                                                Map<ParameterKind, Map<String, Component>> parameterDetails,
                                                LinkedHashMap<String, LootConditionInfo> scenarioConditions,
                                                LinkedHashMap<String, LootConditionInfo> unresolvedConditions) {
        List<PathHint> hints = new ArrayList<>();
        for (Component detail : luckDetails.values()) {
            hints.add(new PathHint.ReferencesParameter(ParameterKind.LUCK, detail));
        }
        if (luckDetails.isEmpty() && luckReferenced) {
            addParameter(parameterDetails, ParameterKind.LUCK, "", null);
        }
        for (ParameterKind kind : ParameterKind.values()) {
            Map<String, Component> details = parameterDetails.get(kind);
            if (details == null) {
                continue;
            }
            for (Component detail : details.values()) {
                hints.add(new PathHint.ReferencesParameter(kind, detail));
            }
        }
        if (!scenarioConditions.isEmpty()) {
            hints.add(new PathHint.ReferencesScenario(List.copyOf(scenarioConditions.values())));
        }
        if (!unresolvedConditions.isEmpty()) {
            hints.add(new PathHint.UnresolvedConditions(List.copyOf(unresolvedConditions.values())));
        }
        return List.copyOf(hints);
    }

    /**
     * 把逐路径幸运门槛渲染成一条静态陈述；无可陈述内容时返回 {@code null}。
     * <p>
     * 三种形态各自有专属文案：可填的数值门槛、只报"区间受限"不给数值、以及只有额外抽取门槛。
     * 不可达由 {@code Probability.Unreachable} 承担，不在这里再写一遍——同一个结论两处表达
     * 迟早会互相矛盾。
     */
    @Nullable
    private static Component luckDetail(@Nullable LuckGate gate) {
        if (gate == null || gate.isTrivial() || gate.impossible()) {
            return null;
        }
        if (gate.minLuck().isPresent()) {
            return Component.translatable(KEY_LUCK_AT_LEAST, ProbabilityFormat.formatLuck(gate.minLuck().getAsDouble()));
        }
        if (gate.rangeLimited()) {
            return Component.translatable(KEY_LUCK_RANGE_LIMITED);
        }
        if (gate.bonusRollsGate().isPresent()) {
            return Component.translatable(KEY_LUCK_BONUS_ROLLS,
                    ProbabilityFormat.formatLuck(gate.bonusRollsGate().getAsDouble()));
        }
        return null;
    }

    // 递归分类单条条件；组合条件只按类型本身归类，其子条件各自递归
    private static void collect(LootConditionInfo condition,
                                Map<ParameterKind, Map<String, Component>> parameterDetails,
                                LinkedHashMap<String, LootConditionInfo> scenarioConditions,
                                LinkedHashMap<String, LootConditionInfo> unresolvedConditions) {
        ResourceLocation type = condition.conditionType();
        boolean composite = ConditionTree.kind(condition) != ConditionTree.Kind.LEAF;
        if (LootConditionHandlers.FIDELITY_UNREADABLE.equals(
                condition.metadata().get(LootConditionHandlers.FIDELITY_METADATA_KEY))
                && (!composite || ConditionTree.logicChildren(condition).isEmpty())) {
            unresolvedConditions.putIfAbsent(detailKey(condition), condition);
        }
        if (LootConditionHandlers.supports(type, ConditionTypeDescriptor.Capability.TOOL)) {
            // 决策 8：match_tool 不再由场景伪造布尔，工具真实求值，因此它是"工具"旋钮的引用
            addParameter(parameterDetails, ParameterKind.TOOL, detailKey(condition), condition.description());
        }
        if (LootConditionHandlers.supports(type, ConditionTypeDescriptor.Capability.ENCHANTMENT_LEVEL)) {
            // 附魔等级是函数/条件在运行时读取的输入（决策 26），不是条件谓词
            addParameter(parameterDetails, ParameterKind.ENCHANT_LEVEL, detailKey(condition),
                    condition.description());
        } else if (SimulationScenarioPlanner.isScenarioControlled(type)) {
            scenarioConditions.putIfAbsent(detailKey(condition), condition);
        }
        // 只有**组合条件**的子节点是"另一条条件"；其它类型的子节点是同一条条件的**展示子行**
        // （例：{@code tool_enchantment} 的"概率：基础 20%，每级变化 10%"子行）。递归进去会把同一条门槛
        // 重复列一遍，还会把概率子行写成"该路径需要工具带 概率：… 附魔"这种读不通的句子。
        if (composite) {
            for (LootConditionInfo child : ConditionTree.logicChildren(condition)) {
                collect(child, parameterDetails, scenarioConditions, unresolvedConditions);
            }
        }
    }

    private static void addParameter(Map<ParameterKind, Map<String, Component>> target,
                                     ParameterKind kind, String detailKey, @Nullable Component detail) {
        Map<String, Component> details = target.computeIfAbsent(kind, ignored -> new LinkedHashMap<>());
        // 无 detail 的引用用空串占位，保证 LUCK 这类"无具体目标"的旋钮只出现一次
        details.putIfAbsent(detailKey, detail == null ? Component.empty() : detail);
    }

    // 同一语义条件复用身份，opaque 按出处分别保留。
    private static String detailKey(LootConditionInfo condition) {
        return condition.identity().key();
    }
}
