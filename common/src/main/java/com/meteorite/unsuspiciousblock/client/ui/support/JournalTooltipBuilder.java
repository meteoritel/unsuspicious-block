package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.platform.Services;

import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel;
import com.meteorite.unsuspiciousblock.client.ui.tooltip.JournalTooltipSpec;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionFidelity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ParameterKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.PathHint;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 考古笔记物品、子表与标签 Tooltip 构建器。
 *
 * <p>遵循 {@link TooltipBuilder} 语义色表与 Minecraft 原生分段排版：
 * 去除卡片/按钮上已可见的图标与状态标签复现，剥离 {@link PathHint} 与条件树之间的重复叙述，
 * 同时保留数量、触发率、概率、幸运影响、条件树与函数效果等关键信息。</p>
 */
public final class JournalTooltipBuilder {

    private static final int MAX_FUNCTION_RULE_DEPTH = 8;
    private static final int EXPANDABLE_RULE_LINE_THRESHOLD = 4;
    private static final ResourceLocation SET_COUNT_ID = ResourceLocation.withDefaultNamespace("set_count");
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    private JournalTooltipBuilder() {
    }

    /**
     * 构建物品格 Tooltip 规格（含可选标本箱预览图）。
     *
     * <p>核心摘要（名称、变体、累计获得、概率、数量摘要、幸运方向/门槛、未满足原因）始终直接可见；
     * 复杂的获取路径或较长规则树自动采用 Shift 展开，减少日常悬停遮挡。</p>
     */
    public static JournalTooltipSpec buildRich(ItemGridPanel.TooltipData data) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        if (!data.discovered()) {
            spec.line(Component.translatable(KEY_PREFIX + "undiscovered"), TooltipBuilder.LABEL);
            spec.line(Component.translatable(KEY_PREFIX + "tooltip.undiscovered_hint"), TooltipBuilder.HINT);
            return spec.build();
        }

        Component title = data.displayName() != null ? data.displayName() : data.stack().getHoverName();
        spec.line(title, TooltipBuilder.BODY);

        List<Component> details = new ArrayList<>();
        JournalItemDetailAppender.append(details, data.stack());
        for (Component detail : details) {
            spec.line(detail);
        }
        if (!details.isEmpty()) {
            spec.blank();
        }

        if (data.count() >= 0) {
            ChatFormatting countColor = data.count() > 0 ? TooltipBuilder.POSITIVE : TooltipBuilder.LABEL;
            spec.labelValue(KEY_PREFIX + "acquired_value",
                    Component.literal(Integer.toString(data.count())).withStyle(countColor));
        }

        if (data.probability() != null) {
            JournalProbability.appendValue(spec, JournalProbability.Scope.ITEM, data.probability());
        }

        boolean countSummarized = appendDropCountSummary(spec, data.acquisitionPaths());

        if (data.probability() != null) {
            JournalProbability.appendDetails(spec, data.probability());
        }

        if (!data.declaredChances().isEmpty()) {
            spec.labelValue(KEY_PREFIX + "probability_trigger",
                    ProbabilityFormat.formatDeclaredChances(data.declaredChances())
                            .copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC));
        }

        boolean hasLuckAdjustmentHint = data.adjustmentHints().stream()
                .anyMatch(hint -> hint instanceof PathHint.LuckThreshold
                        || hint instanceof PathHint.ReferencesParameter param && param.kind() == ParameterKind.LUCK);
        appendLuckSummary(spec, data.acquisitionPaths(), hasLuckAdjustmentHint);

        List<String> sources = data.acquisitionPaths().stream().map(LootAcquisitionPath::inlineSource)
                .filter(source -> source != null && !source.equals(data.activeSourceGroup()))
                .distinct().sorted().toList();
        for (String source : sources) {
            spec.line(Component.translatable(KEY_PREFIX + "injected_source",
                    Services.PLATFORM.getModDisplayName(source)), TooltipBuilder.ACCENT);
        }
        if (data.injected() && sources.isEmpty() && data.activeSourceGroup() == null) {
            spec.line(Component.translatable(KEY_PREFIX + "injected_loot"), TooltipBuilder.ACCENT);
        }
        if (!data.acquisitionPaths().isEmpty()
                && data.acquisitionPaths().stream().noneMatch(LootAcquisitionPath::countsForCompletion)) {
            spec.line(Component.translatable(KEY_PREFIX + "optional_completion_hint"), TooltipBuilder.HINT);
        }
        if (data.signature() == null && data.hint() != null) {
            spec.line(data.hint().copy().withStyle(TooltipBuilder.HINT, ChatFormatting.ITALIC));
        }

        boolean hidePromotedSingleCount = countSummarized && data.acquisitionPaths().size() == 1;
        List<Component> ruleLines = buildAcquisitionDetailLines(data.acquisitionPaths(), hidePromotedSingleCount);
        boolean willExpandRules = !ruleLines.isEmpty()
                && (ClientTooltipBridge.isExpandKeyDown()
                || (data.acquisitionPaths().size() == 1 && ruleLines.size() < EXPANDABLE_RULE_LINE_THRESHOLD));

        if (!willExpandRules) appendAdjustmentHints(spec, data.adjustmentHints());

        if (!ruleLines.isEmpty()) {
            spec.blank();
            if (willExpandRules) {
                for (Component line : ruleLines) {
                    spec.line(line);
                }
            } else {
                Component shiftKey = Component.literal(TooltipBuilder.SHIFT_KEY_LABEL).withStyle(TooltipBuilder.ACCENT);
                spec.line(Component.translatable(TooltipBuilder.EXPAND_HINT_KEY, shiftKey), TooltipBuilder.HINT);
            }
        }
        data.stack().getTooltipImage().ifPresent(spec::image);
        return spec.build();
    }

    /**
     * 构建子表入口 Tooltip 规格（卡片已显示名称、概率与四叶草角标，仅补充 ID、幸运文本、入口条件与操作提示）。
     */
    public static JournalTooltipSpec buildChildTableRich(Component displayName, ResourceLocation tableId,
                                                           Probability probability,
                                                           List<LootConditionInfo> conditions,
                                                           boolean luckAffected, List<PathHint> adjustmentHints) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        spec.line(displayName, TooltipBuilder.BODY);
        if (JournalTooltipSpec.showAdvancedIds()) {
            spec.line(Component.literal(tableId.toString()), TooltipBuilder.HINT);
        }
        JournalProbability.appendSummary(spec, JournalProbability.Scope.CHILD, probability);
        List<ConditionPresentation> visibleConditions = ProbabilityFormat.flattenGenericWrappers(conditions);
        List<PathHint> additional = visibleConditions.isEmpty() ? adjustmentHints
                : adjustmentHints.stream().filter(PathHint.LuckThreshold.class::isInstance).toList();
        appendAdjustmentHints(spec, additional);
        if (luckAffected) {
            spec.line(Component.translatable(KEY_PREFIX + "probability_luck_dependent"), TooltipBuilder.ACCENT);
        }
        if (!visibleConditions.isEmpty()) {
            spec.blank();
            spec.section(Component.translatable(KEY_PREFIX + "parent_table_conditions_header"));
            appendConditionTree(spec, visibleConditions, "");
        }
        spec.blank();
        spec.line(Component.translatable(KEY_PREFIX + "child_table_open"), TooltipBuilder.HINT);
        return spec.build();
    }

    /**
     * 构建物品标签合集入口 Tooltip 规格（卡片已显示标签名称与 X/Y 进度，仅补充高级 ID 与操作提示）。
     */
    public static JournalTooltipSpec buildTagRich(ResourceLocation tagId) {
        return buildCollectionGroupRich(localizedTagName(tagId), "#" + tagId, null, null,
                KEY_PREFIX + "tag_group_open");
    }

    /**
     * 构建模组来源分组入口 Tooltip 规格（与标签分组共享标题、高级 ID、进度与引导结构，额外附带整组聚合概率）。
     */
    public static JournalTooltipSpec buildSourceGroupRich(String sourceNamespace, Component displayName,
                                                          @Nullable Probability probability, Component progress) {
        return buildCollectionGroupRich(displayName, sourceNamespace, probability, progress,
                KEY_PREFIX + "source_group_open");
    }

    /**
     * 构建网格合集（物品标签或模组来源）成员页「返回」格子的共享 Tooltip 规格。
     */
    public static JournalTooltipSpec buildGroupBackRich(Component title, @Nullable String advancedId) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        spec.line(title, TooltipBuilder.BODY);
        if (JournalTooltipSpec.showAdvancedIds() && advancedId != null && !advancedId.isBlank()) {
            spec.line(Component.literal(advancedId), TooltipBuilder.HINT);
        }
        spec.line(Component.translatable(KEY_PREFIX + "tag_group_back_tooltip"), TooltipBuilder.HINT);
        return spec.build();
    }

    private static JournalTooltipSpec buildCollectionGroupRich(Component title, @Nullable String advancedId,
                                                               @Nullable Probability probability,
                                                               @Nullable Component progress, String openKey) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        spec.line(title, TooltipBuilder.BODY);
        if (JournalTooltipSpec.showAdvancedIds() && advancedId != null && !advancedId.isBlank()) {
            spec.line(Component.literal(advancedId), TooltipBuilder.HINT);
        }
        if (probability != null) {
            JournalProbability.appendSummary(spec, JournalProbability.Scope.ITEM, probability);
        }
        if (progress != null) {
            spec.line(progress, TooltipBuilder.LABEL);
        }
        if (probability != null || progress != null) {
            spec.blank();
        }
        spec.line(Component.translatable(openKey), TooltipBuilder.HINT);
        return spec.build();
    }

    /**
     * 构建网格右上角「推荐求解」星标的 Tooltip 规格（去重为两行清晰说明）。
     */
    public static JournalTooltipSpec buildRecommendRich(Component targetName) {
        JournalTooltipSpec.Builder spec = JournalTooltipSpec.builder();
        spec.line(Component.translatable(KEY_PREFIX + "tooltip.recommend_desc", targetName), TooltipBuilder.TITLE);
        spec.line(ScenarioSession.text("recommend.branch_tooltip"), TooltipBuilder.HINT);
        return spec.build();
    }

    /**
     * 构建物品纯文本 Tooltip 行列表。
     */
    public static List<Component> build(ItemGridPanel.TooltipData data) {
        return buildRich(data).lines();
    }

    /**
     * 将物品标签 ID 转换为本地化名称，缺省时退回 {@code #namespace:path}。
     */
    public static Component localizedTagName(ResourceLocation tagId) {
        return Component.translatableWithFallback(
                "tag.item." + tagId.getNamespace() + "." + tagId.getPath().replace('/', '.'),
                "#" + tagId);
    }

    private static void appendAdjustmentHints(JournalTooltipSpec.Builder spec, List<PathHint> hints) {
        List<Component> lines = ProbabilityFormat.describePathHints(hints);
        if (lines.isEmpty()) return;
        spec.blank();
        spec.line(Component.translatable(KEY_PREFIX + "probability_needs_condition_detail"), TooltipBuilder.NEGATIVE);
        for (Component hint : lines) {
            spec.line(Component.literal("• ").withStyle(TooltipBuilder.HINT)
                    .append(hint.copy().withStyle(TooltipBuilder.BODY)));
        }
    }

    /** 提取路径中无条件、非累加的简单 {@code set_count} 数量摘要前置展示；有展示时返回 {@code true}。 */
    private static boolean appendDropCountSummary(JournalTooltipSpec.Builder spec, List<LootAcquisitionPath> paths) {
        Set<String> counts = new LinkedHashSet<>();
        for (LootAcquisitionPath path : paths) {
            String value = simpleStaticCountOf(path);
            if (value != null) {
                counts.add(value);
            }
        }
        if (counts.isEmpty()) {
            return false;
        }
        MutableComponent joined = Component.empty();
        int idx = 0;
        for (String count : counts) {
            if (idx++ > 0) {
                joined.append(Component.translatable(KEY_PREFIX + "item_hint.alternative_separator"));
            }
            joined.append(Component.literal(count));
        }
        spec.labelValue(KEY_PREFIX + "drop_count_value", joined.withStyle(TooltipBuilder.BODY));
        return true;
    }

    private static String simpleStaticCountOf(LootAcquisitionPath path) {
        List<LootFunctionInfo> visible = displayFunctions(path.functions(), 0, false);
        String found = null;
        for (LootFunctionInfo fn : visible) {
            if (!SET_COUNT_ID.equals(fn.functionType())) {
                continue;
            }
            var count = fn.staticCount();
            if (fn.hasConditions() || count == null || count.add()) return null;
            found = formatCount(count.min());
            if (count.min() != count.max()) found += "–" + formatCount(count.max());
        }
        return found;
    }

    private static String formatCount(double value) {
        return value >= Long.MIN_VALUE && value < -(double) Long.MIN_VALUE && value == Math.rint(value)
                ? Long.toString((long) value) : Double.toString(value);
    }

    /** 按幸运方向趋势与额外抽取门槛清晰展示幸运影响（区分增率、降率、双向与间接影响）。 */
    private static void appendLuckSummary(JournalTooltipSpec.Builder spec, List<LootAcquisitionPath> paths,
                                          boolean skipBonusGateDetail) {
        boolean anyAffected = false;
        LuckGate.Trend combinedTrend = LuckGate.Trend.NONE;
        Set<String> bonusGates = new LinkedHashSet<>();
        for (LootAcquisitionPath path : paths) {
            anyAffected |= path.luckAffected();
            LuckGate gate = path.luckGate();
            if (gate != null) {
                combinedTrend = combinedTrend.combine(gate.trend());
                if (!skipBonusGateDetail) {
                    gate.bonusRollsGate().ifPresent(v -> bonusGates.add(ProbabilityFormat.formatLuck(v)));
                }
            }
        }
        if (!anyAffected && combinedTrend == LuckGate.Trend.NONE && bonusGates.isEmpty()) {
            return;
        }
        switch (combinedTrend) {
            case INCREASES -> spec.line(Component.translatable(KEY_PREFIX + "luck_trend.increases"),
                    TooltipBuilder.POSITIVE);
            case DECREASES -> spec.line(Component.translatable(KEY_PREFIX + "luck_trend.decreases"),
                    TooltipBuilder.NEGATIVE);
            case MIXED -> spec.line(Component.translatable(KEY_PREFIX + "luck_trend.mixed"),
                    TooltipBuilder.ACCENT);
            case NONE -> spec.line(Component.translatable(KEY_PREFIX + "probability_luck_dependent"),
                    TooltipBuilder.ACCENT);
        }
        for (String threshold : bonusGates) {
            spec.line(Component.translatable(KEY_PREFIX + "path_hint.luck_bonus_rolls", threshold),
                    TooltipBuilder.HINT);
        }
    }

    private static List<Component> buildAcquisitionDetailLines(List<LootAcquisitionPath> paths,
                                                               boolean skipPromotedSetCount) {
        if (!hasAcquisitionDetails(paths, skipPromotedSetCount)) {
            return List.of();
        }
        JournalTooltipSpec.Builder temp = JournalTooltipSpec.builder();
        if (paths.size() == 1) {
            appendSinglePath(temp, paths.getFirst(), skipPromotedSetCount);
        } else {
            temp.section(Component.translatable(KEY_PREFIX + "acquisition_paths_alternatives_header"));
            for (int i = 0; i < paths.size(); i++) {
                boolean isLast = i == paths.size() - 1;
                String branch = isLast ? "└─ " : "├─ ";
                String childPrefix = isLast ? "   " : "│  ";
                temp.line(Component.literal(branch).withStyle(TooltipBuilder.HINT)
                        .append(Component.translatable(KEY_PREFIX + "acquisition_path", i + 1)
                                .withStyle(TooltipBuilder.ACCENT)));
                appendPathDetails(temp, paths.get(i), childPrefix);
            }
        }
        return temp.build().lines();
    }

    private static boolean hasAcquisitionDetails(List<LootAcquisitionPath> paths, boolean skipPromotedSetCount) {
        return paths.stream().anyMatch(path -> hasVisibleConditions(path)
                || path.sourceChildTable() != null
                || path.sourceItemTag() != null
                || hasPathLuckGate(path)
                || !displayFunctions(path.functions(), 0, skipPromotedSetCount).isEmpty());
    }

    private static boolean hasVisibleConditions(LootAcquisitionPath path) {
        return !ProbabilityFormat.flattenGenericWrappers(path.inheritedConditions()).isEmpty()
                || !ProbabilityFormat.flattenGenericWrappers(path.entryConditions()).isEmpty();
    }

    private static boolean hasPathLuckGate(LootAcquisitionPath path) {
        return path.luckGate() != null && !path.luckGate().isTrivial();
    }

    private static void appendSinglePath(JournalTooltipSpec.Builder spec, LootAcquisitionPath path,
                                         boolean skipPromotedSetCount) {
        List<ConditionPresentation> inherited = ProbabilityFormat.flattenGenericWrappers(path.inheritedConditions());
        List<ConditionPresentation> entry = ProbabilityFormat.flattenGenericWrappers(path.entryConditions());
        boolean hasConditions = !inherited.isEmpty() || !entry.isEmpty();
        List<Component> sources = collectSources(path);
        List<LootFunctionInfo> functions = displayFunctions(path.functions(), 0, skipPromotedSetCount);
        if (hasConditions) {
            spec.section(Component.translatable(KEY_PREFIX + "conditions_header"));
            if (!inherited.isEmpty() && !entry.isEmpty()) {
                spec.line(Component.literal("├─ ").withStyle(TooltipBuilder.HINT)
                        .append(Component.translatable(KEY_PREFIX + "inherited_conditions_header")
                                .withStyle(TooltipBuilder.ACCENT)));
                appendConditionTree(spec, inherited, "│  ");
                appendConditionTree(spec, entry, "");
            } else {
                appendConditionTree(spec, !inherited.isEmpty() ? inherited : entry, "");
            }
        }
        if (!sources.isEmpty()) {
            if (hasConditions) {
                spec.blank();
            }
            for (Component source : sources) {
                spec.line(source);
            }
        }
        if (!functions.isEmpty()) {
            if (hasConditions || !sources.isEmpty()) {
                spec.blank();
            }
            spec.section(Component.translatable(KEY_PREFIX + "function.rules_header"));
            appendFunctionChain(spec, functions, "", 0, skipPromotedSetCount);
        }
    }

    private static void appendPathDetails(JournalTooltipSpec.Builder spec, LootAcquisitionPath path, String prefix) {
        List<ConditionPresentation> inherited = ProbabilityFormat.flattenGenericWrappers(path.inheritedConditions());
        List<ConditionPresentation> entry = ProbabilityFormat.flattenGenericWrappers(path.entryConditions());
        boolean hasConditions = !inherited.isEmpty() || !entry.isEmpty();
        List<Component> sources = collectSources(path);
        List<Component> luckLines = collectPathLuckLines(path);
        List<LootFunctionInfo> functions = displayFunctions(path.functions(), 0, false);
        boolean hasFunctions = !functions.isEmpty();
        boolean hasLuck = !luckLines.isEmpty();
        boolean conditionsLast = sources.isEmpty() && !hasLuck && !hasFunctions;
        if (hasConditions) {
            appendTreeLabel(spec, prefix, conditionsLast, KEY_PREFIX + "conditions_header");
            String condPrefix = prefix + (conditionsLast ? "   " : "│  ");
            if (!inherited.isEmpty() && !entry.isEmpty()) {
                appendTreeLabel(spec, condPrefix, false, KEY_PREFIX + "inherited_conditions_header");
                appendConditionTree(spec, inherited, condPrefix + "│  ");
                appendConditionTree(spec, entry, condPrefix);
            } else {
                appendConditionTree(spec, !inherited.isEmpty() ? inherited : entry, condPrefix);
            }
        } else if (!hasFunctions && !hasLuck && sources.isEmpty()) {
            spec.line(Component.literal(prefix + "└─ ").withStyle(TooltipBuilder.HINT)
                    .append(Component.translatable(KEY_PREFIX + "acquisition_path_conditions_unconditional")
                            .withStyle(TooltipBuilder.POSITIVE)));
        }
        for (int index = 0; index < luckLines.size(); index++) {
            boolean isLast = index == luckLines.size() - 1 && sources.isEmpty() && !hasFunctions;
            spec.line(Component.literal(prefix + (isLast ? "└─ " : "├─ ")).withStyle(TooltipBuilder.HINT)
                    .append(luckLines.get(index)));
        }
        for (int index = 0; index < sources.size(); index++) {
            boolean isLast = index == sources.size() - 1 && !hasFunctions;
            spec.line(Component.literal(prefix + (isLast ? "└─ " : "├─ ")).withStyle(TooltipBuilder.HINT)
                    .append(sources.get(index)));
        }
        if (hasFunctions) {
            boolean compactSingleFunction = !hasConditions && !hasLuck && sources.isEmpty()
                    && functions.size() == 1
                    && !functions.getFirst().hasConditions()
                    && functions.getFirst().children().isEmpty()
                    && !functions.getFirst().metadata().containsKey(LootFunctionInfo.METADATA_TRUNCATED);
            if (compactSingleFunction) {
                appendFunctionChain(spec, functions, prefix, 0, false);
            } else {
                appendTreeLabel(spec, prefix, true, KEY_PREFIX + "function.rules_header");
                appendFunctionChain(spec, functions, prefix + "   ", 0, false);
            }
        }
    }

    private static List<Component> collectPathLuckLines(LootAcquisitionPath path) {
        return PathHint.LuckThreshold.from(path.luckGate()).stream()
                .map(luck -> (Component) ProbabilityFormat.describeLuckThreshold(luck).copy().withStyle(TooltipBuilder.ACCENT))
                .toList();
    }

    private static void appendTreeLabel(JournalTooltipSpec.Builder spec, String prefix, boolean isLast,
                                        String key, Object... args) {
        spec.line(Component.literal(prefix + (isLast ? "└─ " : "├─ ")).withStyle(TooltipBuilder.HINT)
                .append(Component.translatable(key, args).withStyle(TooltipBuilder.ACCENT)));
    }

    private static List<Component> collectSources(LootAcquisitionPath path) {
        List<Component> sources = new ArrayList<>();
        if (path.sourceChildTable() != null
                && ArchaeologyJournalClientState.getCatalog().containsKey(path.sourceChildTable())) {
            Component childTableName = ClientLootTableLanguageStore.displayName(path.sourceChildTable());
            sources.add(Component.translatable(KEY_PREFIX + "from_child_table", childTableName)
                    .withStyle(TooltipBuilder.ACCENT, ChatFormatting.ITALIC));
        }
        if (path.sourceItemTag() != null) {
            sources.add(Component.translatable(KEY_PREFIX + "from_item_tag", localizedTagName(path.sourceItemTag()))
                    .withStyle(TooltipBuilder.ACCENT, ChatFormatting.ITALIC));
        }
        return sources;
    }

    private static void appendConditionTree(JournalTooltipSpec.Builder spec,
                                            List<? extends ConditionPresentation> rawConditions,
                                            String prefix) {
        List<ConditionPresentation> conditions = ProbabilityFormat.flattenGenericWrappers(rawConditions);
        for (int i = 0; i < conditions.size(); i++) {
            ConditionPresentation info = conditions.get(i);
            boolean isLast = i == conditions.size() - 1;
            String branch = isLast ? "└─ " : "├─ ";
            String childPrefix = isLast ? "   " : "│  ";

            MutableComponent text = info.description().copy().withStyle(getConditionColor(info));
            if (isFidelityIncomplete(info)) {
                text.withStyle(ChatFormatting.ITALIC);
            }
            spec.line(Component.literal(prefix + branch).withStyle(TooltipBuilder.HINT).append(text));
            if (JournalTooltipSpec.showAdvancedIds() && shouldShowAdvancedConditionId(info)) {
                spec.line(Component.literal(prefix + childPrefix + info.conditionType()), TooltipBuilder.HINT);
            }
            if (!info.displayChildren().isEmpty()) {
                appendConditionTree(spec, info.displayChildren(), prefix + childPrefix);
            }
        }
    }

    private static void appendFunctionChain(JournalTooltipSpec.Builder spec, List<LootFunctionInfo> chain,
                                            String prefix, int recursionDepth, boolean skipPromotedSetCount) {
        chain = displayFunctions(chain, recursionDepth, skipPromotedSetCount);
        if (chain.isEmpty()) {
            return;
        }
        if (recursionDepth >= MAX_FUNCTION_RULE_DEPTH) {
            spec.line(Component.literal(prefix + "└─ ").withStyle(TooltipBuilder.HINT)
                    .append(Component.translatable(KEY_PREFIX + "function.rules_nested_truncated",
                            MAX_FUNCTION_RULE_DEPTH).withStyle(TooltipBuilder.LABEL)));
            return;
        }
        List<List<Component>> rendered = new ArrayList<>(chain.size());
        for (LootFunctionInfo info : chain) {
            rendered.add(renderFunctionPlainSignature(info, recursionDepth));
        }
        int index = 0;
        while (index < chain.size()) {
            List<Component> first = rendered.get(index);
            int run = 1;
            while (index + run < chain.size() && sameLines(first, rendered.get(index + run))) {
                run++;
            }
            boolean isLast = index + run == chain.size();
            String branch = isLast ? "└─ " : "├─ ";
            String childPrefix = prefix + (isLast ? "   " : "│  ");

            LootFunctionInfo info = chain.get(index);
            MutableComponent head = info.description().copy().withStyle(TooltipBuilder.BODY);
            if (run > 1) {
                head.append(Component.literal(" ").append(Component.translatable(
                                KEY_PREFIX + "function.rules_repeat", run - 1))
                        .withStyle(TooltipBuilder.LABEL));
            }
            spec.line(Component.literal(prefix + branch).withStyle(TooltipBuilder.HINT).append(head));

            boolean truncated = info.metadata().containsKey(LootFunctionInfo.METADATA_TRUNCATED);
            if (info.hasConditions()) {
                boolean hasFollowing = !info.children().isEmpty() || truncated;
                appendTreeLabel(spec, childPrefix, !hasFollowing, KEY_PREFIX + "function.conditions_header");
                appendConditionTree(spec, info.conditions(), childPrefix + (hasFollowing ? "│  " : "   "));
            }
            if (!info.children().isEmpty()) {
                appendFunctionChain(spec, info.children(), childPrefix, recursionDepth + 1, false);
            }
            if (truncated) {
                spec.line(Component.literal(childPrefix + "└─ ").withStyle(TooltipBuilder.HINT)
                        .append(Component.translatable(KEY_PREFIX + "function.rules_truncated")
                                .withStyle(TooltipBuilder.LABEL)));
            }
            index += run;
        }
    }

    private static List<Component> renderFunctionPlainSignature(LootFunctionInfo info, int depth) {
        List<Component> lines = new ArrayList<>();
        lines.add(info.description());
        boolean truncated = info.metadata().containsKey(LootFunctionInfo.METADATA_TRUNCATED);
        if (info.hasConditions()) {
            lines.add(Component.translatable(KEY_PREFIX + "function.conditions_header"));
            for (ConditionPresentation condition : ProbabilityFormat.flattenGenericWrappers(info.conditions())) {
                lines.add(condition.description());
            }
        }
        if (!info.children().isEmpty() && depth + 1 < MAX_FUNCTION_RULE_DEPTH) {
            for (LootFunctionInfo child : displayFunctions(info.children(), depth + 1, false)) {
                lines.addAll(renderFunctionPlainSignature(child, depth + 1));
            }
        }
        if (truncated) {
            lines.add(Component.translatable(KEY_PREFIX + "function.rules_truncated"));
        }
        return lines;
    }

    private static List<LootFunctionInfo> displayFunctions(List<LootFunctionInfo> functions, int depth,
                                                           boolean skipPromotedSetCount) {
        List<LootFunctionInfo> result = new ArrayList<>();
        appendDisplayFunctions(functions, depth, skipPromotedSetCount, result);
        return result;
    }

    private static void appendDisplayFunctions(List<LootFunctionInfo> functions, int depth,
                                               boolean skipPromotedSetCount, List<LootFunctionInfo> result) {
        boolean showTechnical = JournalTooltipSpec.showAdvancedIds();
        for (LootFunctionInfo info : functions) {
            if (info.semantics().displayNoOp()) {
                continue;
            }
            if (!showTechnical && info.isTechnicalDetail() && !info.hasConditions()) {
                continue;
            }
            if (skipPromotedSetCount && info.staticCount() != null
                    && !info.hasConditions() && !info.staticCount().add()) {
                continue;
            }
            boolean transparent = "minecraft".equals(info.functionType().getNamespace())
                    && ("sequence".equals(info.functionType().getPath())
                    || "reference".equals(info.functionType().getPath()))
                    && !info.hasConditions() && !info.children().isEmpty()
                    && info.fidelity() == FunctionFidelity.FULL
                    && !info.metadata().containsKey(LootFunctionInfo.METADATA_TRUNCATED);
            if (transparent && depth < MAX_FUNCTION_RULE_DEPTH) {
                appendDisplayFunctions(info.children(), depth + 1, skipPromotedSetCount, result);
            } else {
                result.add(info);
            }
        }
    }

    private static boolean sameLines(List<Component> first, List<Component> second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            if (!first.get(index).getString().equals(second.get(index).getString())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isFidelityIncomplete(ConditionPresentation info) {
        return info.metadata().containsKey(LootConditionHandlers.FIDELITY_METADATA_KEY);
    }

    private static ChatFormatting getConditionColor(ConditionPresentation info) {
        if (isFidelityUnreadable(info)) {
            return TooltipBuilder.CONDITION_UNREADABLE;
        }
        LootConditionHandler handler = LootConditionHandlers.get(info.conditionType());
        if (handler == null) {
            if (info instanceof LootConditionInfo conditionInfo) {
                return switch (conditionInfo.semantics()) {
                    case ConditionSemantics.Chance ignored -> TooltipBuilder.CONDITION_PROBABILISTIC;
                    case ConditionSemantics.EnchantedChance ignored -> TooltipBuilder.CONDITION_PROBABILISTIC;
                    case ConditionSemantics.Controlled ignored -> TooltipBuilder.CONDITION_RUNTIME;
                    case ConditionSemantics.ToolPredicate ignored -> TooltipBuilder.CONDITION_RUNTIME;
                    case ConditionSemantics.Unknown ignored -> TooltipBuilder.CONDITION_UNREADABLE;
                };
            }
            return TooltipBuilder.CONDITION_UNREADABLE;
        }
        return switch (handler.uncertaintyLevel()) {
            case NONE -> TooltipBuilder.CONDITION_STATIC;
            case PROBABILISTIC -> TooltipBuilder.CONDITION_PROBABILISTIC;
            case RUNTIME -> TooltipBuilder.CONDITION_RUNTIME;
        };
    }

    private static boolean isFidelityUnreadable(ConditionPresentation info) {
        return LootConditionHandlers.FIDELITY_UNREADABLE.equals(
                info.metadata().get(LootConditionHandlers.FIDELITY_METADATA_KEY));
    }

    private static boolean shouldShowAdvancedConditionId(ConditionPresentation info) {
        return info.displayChildren().isEmpty()
                && (isFidelityUnreadable(info)
                || LootConditionHandlers.get(info.conditionType()) == null
                || !"minecraft".equals(info.conditionType().getNamespace()));
    }
}
