package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec.Chip;
import com.meteorite.meteosuikit.api.render.UiRichTooltipSpec;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.panel.ItemGridPanel;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.DisplayCondition;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.DisplayPath;
import com.meteorite.unsuspiciousblock.client.ui.support.AcquisitionPathSimplifier.SimplifiedPaths;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootPathQuantity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ParameterKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.PathHint;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.text.ClientTooltipBridge;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import static com.meteorite.unsuspiciousblock.client.ui.support.JournalProbability.Scope.CHILD;

/**
 * 考古笔记物品、子表与标签的图标化富文本 Tooltip 构建器。
 *
 * <p>顶部核心统计（产出概率、累计获得、单次数量、幸运趋势）收敛为紧凑指标芯片条；
 * 多途径规则经 {@link AcquisitionPathSimplifier} 去重、同构归并与提取公共条件后再渲染，
 * 并通过图标行、途径竖标与灯箱深度查看引导避免冗长重复与屏幕截断。</p>
 */
public final class JournalTooltipBuilder {

    private static final int MAX_FUNCTION_RULE_DEPTH = 8;
    private static final int INLINE_RULE_MAX_ITEMS = 3;
    private static final int MAX_TOOLTIP_PATHS = 5;
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";

    private JournalTooltipBuilder() {
    }

    /**
     * 判断已发现物品是否包含足够的途径/条件/效果信息，适合在宽屏灯箱中深度查看。
     */
    public static boolean hasLightboxDetail(ItemGridPanel.TooltipData data) {
        if (!data.discovered()) {
            return false;
        }
        if (data.removal() != null || data.identityProbability() != null || !data.adjustmentHints().isEmpty() || !data.declaredChances().isEmpty()) {
            return true;
        }
        if (data.acquisitionPaths().size() > 1) {
            return true;
        }
        return AcquisitionPathSimplifier.simplify(data.acquisitionPaths(), false).hasDetails();
    }

    /**
     * 构建物品格图标化富文本 Tooltip 规格（含可选标本箱预览图）。
     */
    public static UiRichTooltipSpec buildRich(ItemGridPanel.TooltipData data) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        if (!data.discovered()) {
            spec.line(Component.translatable(KEY_PREFIX + "undiscovered").withStyle(TooltipBuilder.LABEL));
            spec.line(Component.translatable(KEY_PREFIX + "tooltip.undiscovered_hint").withStyle(TooltipBuilder.HINT));
            return spec.build();
        }

        Component title = data.displayName() != null ? data.displayName() : data.stack().getHoverName();
        spec.line(title.copy().withStyle(TooltipBuilder.BODY));
        if (data.signature() != null && data.signature().isDisplayReference()) {
            var variant = data.signature().variantLabel();
            spec.line(Component.translatable(KEY_PREFIX + "target_variant", variant).withStyle(TooltipBuilder.HINT));
        }
        if (data.signature() != null && data.signature().similarInjectionSource() != null) {
            var signature = data.signature();
            spec.line(Component.literal(signature.itemId().toString()).withStyle(TooltipBuilder.HINT));
            List<Chip> stats = new ArrayList<>();
            if (data.probability() != null) {
                var value = JournalProbability.tooltipValue(data.probability());
                stats.add(new Chip(UiAtlas.TT_CHANCE, value, true));
            }
            if (data.count() >= 0) {
                stats.add(new Chip(UiAtlas.TT_COUNT, Component.literal(Integer.toString(data.count())), true));
            }
            if (!stats.isEmpty()) {
                spec.statStrip(stats, 0);
            }
            if (data.probability() != null) {
                JournalProbability.appendDetails(spec, data.probability());
            }
            spec.line(Component.translatable(KEY_PREFIX + "item_hint.similar_injection_source",
                    LootReadableFormat.modDisplayName(signature.similarInjectionSource())).withStyle(TooltipBuilder.LABEL));
            return spec.build();
        }

        if (data.removal() != null) {
            var name = LootReadableFormat.modDisplayName(data.removal().ownerModId());
            spec.iconLine(UiAtlas.TT_MOD, Component.translatable(KEY_PREFIX + "removed_by", name)
                    .withStyle(TooltipBuilder.ACCENT), 0, false);
            spec.line(Component.translatable(KEY_PREFIX + "removal_locate").withStyle(TooltipBuilder.HINT));
        }
        if (Minecraft.getInstance().options.advancedItemTooltips) {
            var invocation = JournalClientConnection.scenario().visibleInvocation();
            if (invocation != null) {
                spec.line(Component.literal("/usb journal catalog explain table " + invocation.address().tableId())
                        .withStyle(TooltipBuilder.HINT));
            }
            if (data.removal() != null) {
                spec.line(Component.literal("remove_item · " + data.removal().modifierId()).withStyle(TooltipBuilder.HINT));
            }
        }

        List<Component> details = new ArrayList<>();
        JournalItemDetailAppender.append(details, data.stack());
        for (Component detail : details) {
            spec.line(detail);
        }

        // 顶部紧凑指标芯片条：将产出概率、累计获得、单次数量与幸运方向合并呈现，取代冗长标签堆叠。
        List<Chip> stats = new ArrayList<>();
        if (data.probability() != null && data.identityProbability() == null) {
            stats.add(new Chip(UiAtlas.TT_CHANCE, JournalProbability.tooltipValue(data.probability()), true));
        }
        if (data.count() >= 0) {
            ChatFormatting countColor = data.count() > 0 ? TooltipBuilder.POSITIVE : TooltipBuilder.LABEL;
            stats.add(new Chip(UiAtlas.TT_COUNT, Component.literal(Integer.toString(data.count())).withStyle(countColor), true));
        }
        String dropCount = extractDropCountSummary(data.acquisitionPaths());
        boolean countSummarized = dropCount != null;
        if (countSummarized) {
            stats.add(new Chip(UiAtlas.TT_STACK, Component.literal(dropCount).withStyle(TooltipBuilder.BODY), true));
        }
        boolean hasLuckAdjustmentHint = data.adjustmentHints().stream()
                .anyMatch(hint -> hint instanceof PathHint.LuckThreshold
                        || hint instanceof PathHint.ReferencesParameter param && param.kind() == ParameterKind.LUCK);
        List<String> bonusGates = appendLuckChip(stats, data.acquisitionPaths(), hasLuckAdjustmentHint);
        if (!stats.isEmpty()) {
            spec.statStrip(stats, 0);
        }

        JournalProbability.appendItemEvidence(spec, data.signature(), data.probability(), data.identityProbability());
        if (!data.declaredChances().isEmpty()) {
            spec.iconLine(UiAtlas.TT_CHANCE, Component.translatable(KEY_PREFIX + "probability_trigger",
                    ProbabilityFormat.formatDeclaredChances(data.declaredChances())
                            .copy().withStyle(TooltipBuilder.CONDITION_PROBABILISTIC))
                            .withStyle(TooltipBuilder.LABEL), 0, false);
        }
        for (String threshold : bonusGates) {
            spec.iconLine(UiAtlas.TT_LUCK_UP,
                    Component.translatable(KEY_PREFIX + "path_hint.luck_bonus_rolls", threshold).withStyle(TooltipBuilder.HINT), 0, false);
        }

        List<String> sources = data.acquisitionPaths().stream().map(LootAcquisitionPath::flattenedModSource)
                .filter(source -> source != null && !source.equals(data.activeSourceGroup()))
                .distinct().sorted().toList();
        for (String source : sources) {
            spec.iconLine(UiAtlas.TT_MOD,
                    Component.translatable(KEY_PREFIX + "injected_source", LootReadableFormat.modDisplayName(source))
                            .withStyle(TooltipBuilder.ACCENT), 0, false);
        }
        if (data.injected() && sources.isEmpty() && data.activeSourceGroup() == null) {
            spec.iconLine(UiAtlas.TT_MOD,
                    Component.translatable(KEY_PREFIX + "injected_loot").withStyle(TooltipBuilder.ACCENT), 0, false);
        }
        if (!data.acquisitionPaths().isEmpty()
                && data.acquisitionPaths().stream().noneMatch(LootAcquisitionPath::countsForCompletion)) {
            spec.line(Component.translatable(KEY_PREFIX + "optional_completion_hint").withStyle(TooltipBuilder.HINT));
        }
        if (data.signature() == null && data.hint() != null) {
            spec.line(data.hint().copy().withStyle(TooltipBuilder.HINT, ChatFormatting.ITALIC));
        }

        boolean hidePromotedSingleCount = countSummarized && data.acquisitionPaths().size() == 1
                && simpleCountRule(data.acquisitionPaths().getFirst());
        SimplifiedPaths simplified = AcquisitionPathSimplifier.simplify(data.acquisitionPaths(), hidePromotedSingleCount);
        boolean canOpenLightbox = hasLightboxDetail(data);
        if (canOpenLightbox) {
            spec.overflowHint(omitted -> Component.translatable(KEY_PREFIX + "tooltip.overflow_lightbox", omitted)
                    .withStyle(TooltipBuilder.ACCENT));
        }

        boolean hasRules = simplified.hasDetails();
        boolean inlineSimple = hasRules && isCompactSinglePath(simplified);
        boolean willExpandRules = hasRules && (ClientTooltipBridge.isExpandKeyDown() || inlineSimple);

        if (!willExpandRules) {
            appendAdjustmentHints(spec, data.adjustmentHints());
        }

        if (hasRules) {
            spec.divider();
            if (willExpandRules) {
                appendSimplifiedPaths(spec, simplified);
                if (canOpenLightbox && (simplified.foldedAnyList() || simplified.paths().size() > 1)) {
                    spec.divider();
                    spec.iconLine(UiAtlas.TT_LIGHTBOX,
                            Component.translatable(KEY_PREFIX + "tooltip.click_item_lightbox").withStyle(TooltipBuilder.HINT), 0, false);
                }
            } else {
                Component shiftKey = Component.literal(TooltipBuilder.SHIFT_KEY_LABEL).withStyle(TooltipBuilder.ACCENT);
                spec.line(Component.translatable(TooltipBuilder.EXPAND_HINT_KEY, shiftKey).withStyle(TooltipBuilder.HINT));
                if (canOpenLightbox) {
                    spec.iconLine(UiAtlas.TT_LIGHTBOX,
                            Component.translatable(KEY_PREFIX + "tooltip.click_item_lightbox").withStyle(TooltipBuilder.HINT), 0, false);
                }
            }
        } else if (canOpenLightbox) {
            spec.divider();
            spec.iconLine(UiAtlas.TT_LIGHTBOX,
                    Component.translatable(KEY_PREFIX + "tooltip.click_item_lightbox").withStyle(TooltipBuilder.HINT), 0, false);
        }

        data.stack().getTooltipImage().ifPresent(spec::image);
        return spec.build();
    }

    /**
     * 构建子表入口 Tooltip 规格（卡片已显示名称、概率与四叶草角标，仅补充 ID、图标化入口条件与操作提示）。
     */
    public static UiRichTooltipSpec buildChildTableRich(Component displayName, ResourceLocation tableId,
                                                         Probability probability,
                                                         List<LootConditionInfo> conditions,
                                                         boolean luckAffected, List<PathHint> adjustmentHints) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        spec.line(displayName.copy().withStyle(TooltipBuilder.BODY));
        if (Minecraft.getInstance().options.advancedItemTooltips) {
            spec.line(Component.literal(tableId.toString()).copy().withStyle(TooltipBuilder.HINT));
        }
        List<Chip> stats = new ArrayList<>();
        stats.add(new Chip(UiAtlas.TT_CHANCE, JournalProbability.tooltipValue(probability), true));
        if (luckAffected) {
            stats.add(new Chip(UiAtlas.TT_LUCK_UP,
                    Component.translatable(KEY_PREFIX + "luck_chip.affected").withStyle(TooltipBuilder.ACCENT), true));
        }
        spec.statStrip(stats, 0);
        JournalProbability.appendValue(spec, CHILD, probability);
        JournalProbability.appendDetails(spec, probability);
        JournalProbability.appendCauses(spec, probability, tableId.toString());

        List<DisplayCondition> visibleConditions = AcquisitionPathSimplifier.describeConditions(conditions);
        List<PathHint> additional = visibleConditions.isEmpty() ? adjustmentHints
                : adjustmentHints.stream().filter(PathHint.LuckThreshold.class::isInstance).toList();
        appendAdjustmentHints(spec, additional);
        if (!visibleConditions.isEmpty()) {
            spec.divider();
            spec.line(Component.translatable(KEY_PREFIX + "parent_table_conditions_header").withStyle(TooltipBuilder.TITLE));
            for (DisplayCondition cond : visibleConditions) {
                appendDisplayCondition(spec, cond, 0, false, 4);
            }
        }
        spec.divider();
        spec.line(Component.translatable(KEY_PREFIX + "child_table_open").withStyle(TooltipBuilder.HINT));
        return spec.build();
    }

    /** 构建物品标签合集入口 Tooltip 规格。 */
    public static UiRichTooltipSpec buildTagRich(ResourceLocation tagId) {
        return buildCollectionGroupRich(localizedTagName(tagId), "#" + tagId, null, null,
                KEY_PREFIX + "tag_group_open");
    }

    /** 构建模组来源分组入口 Tooltip 规格。 */
    public static UiRichTooltipSpec buildSourceGroupRich(String sourceNamespace, Component displayName,
                                                          @Nullable Probability probability, Component progress) {
        return buildCollectionGroupRich(displayName, sourceNamespace, probability, progress,
                KEY_PREFIX + "source_group_open");
    }

    /** 构建网格合集成员页「返回」格子的共享 Tooltip 规格。 */
    public static UiRichTooltipSpec buildGroupBackRich(Component title, @Nullable String advancedId) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        spec.line(title.copy().withStyle(TooltipBuilder.BODY));
        if (Minecraft.getInstance().options.advancedItemTooltips && advancedId != null && !advancedId.isBlank()) {
            spec.line(Component.literal(advancedId).copy().withStyle(TooltipBuilder.HINT));
        }
        spec.line(Component.translatable(KEY_PREFIX + "tag_group_back_tooltip").withStyle(TooltipBuilder.HINT));
        return spec.build();
    }

    private static UiRichTooltipSpec buildCollectionGroupRich(Component title, @Nullable String advancedId,
                                                               @Nullable Probability probability,
                                                               @Nullable Component progress, String openKey) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        spec.line(title.copy().withStyle(TooltipBuilder.BODY));
        if (Minecraft.getInstance().options.advancedItemTooltips && advancedId != null && !advancedId.isBlank()) {
            spec.line(Component.literal(advancedId).copy().withStyle(TooltipBuilder.HINT));
        }
        if (probability != null || progress != null) {
            List<Chip> chips = new ArrayList<>();
            if (probability != null) {
                chips.add(new Chip(UiAtlas.TT_CHANCE, JournalProbability.tooltipValue(probability), true));
            }
            if (progress != null) {
                chips.add(new Chip(UiAtlas.TT_COUNT, progress.copy().withStyle(TooltipBuilder.LABEL), true));
            }
            spec.statStrip(chips, 0);
            if (probability != null) {
                JournalProbability.appendValue(spec, JournalProbability.outputScope(), probability);
                JournalProbability.appendDetails(spec, probability);
                if (advancedId != null) JournalProbability.appendCauses(spec, probability, advancedId);
            }
            spec.divider();
        }
        spec.line(Component.translatable(openKey).withStyle(TooltipBuilder.HINT));
        return spec.build();
    }

    /** 构建网格右上角「推荐求解」星标的 Tooltip 规格。 */
    public static UiRichTooltipSpec buildRecommendRich(Component targetName) {
        UiRichTooltipSpec.Builder spec = UiRichTooltipSpec.builder();
        spec.line(Component.translatable(KEY_PREFIX + "tooltip.recommend_desc", targetName).withStyle(TooltipBuilder.TITLE));
        spec.line(ScenarioSession.text("recommend.branch_tooltip").copy().withStyle(TooltipBuilder.HINT));
        return spec.build();
    }

    /** 构建物品纯文本 Tooltip 行列表（向后兼容旧只读调用方）。 */
    public static List<Component> build(ItemGridPanel.TooltipData data) {
        return buildRich(data).lines();
    }

    /** 将物品标签 ID 转换为本地化名称，缺省时退回可读路径名，不暴露裸 {@code #namespace:path}。 */
    public static Component localizedTagName(ResourceLocation tagId) {
        String key = "tag.item." + tagId.getNamespace() + "." + tagId.getPath().replace('/', '.');
        String fallback = LootReadableFormat.humanizePath(tagId.getPath());
        return Component.translatableWithFallback(key, fallback.isBlank() ? tagId.getPath() : fallback);
    }

    private static boolean isCompactSinglePath(SimplifiedPaths simplified) {
        if (simplified.paths().size() != 1 || simplified.foldedAnyList()) {
            return false;
        }
        DisplayPath only = simplified.paths().getFirst();
        int items = only.conditions().size() + only.sources().size() + only.luckLines().size() + only.functions().size();
        boolean hasNested = only.conditions().stream().anyMatch(c -> !c.children().isEmpty())
                || only.functions().stream().anyMatch(f -> f.hasConditions() || !f.children().isEmpty());
        return !hasNested && items <= INLINE_RULE_MAX_ITEMS;
    }

    private static void appendSimplifiedPaths(UiRichTooltipSpec.Builder spec, SimplifiedPaths simplified) {
        int listLimit = simplified.listLimitForTooltip();
        boolean advanced = Minecraft.getInstance().options.advancedItemTooltips;

        // 1. 单路径直接扁平展示，消除无意义的「路径 1 → 掉落条件」多层套娃
        if (simplified.paths().size() == 1) {
            DisplayPath only = simplified.paths().getFirst();
            if (!only.conditions().isEmpty()) {
                spec.line(Component.translatable(KEY_PREFIX + "conditions_header").withStyle(TooltipBuilder.TITLE));
                for (DisplayCondition cond : only.conditions()) {
                    appendDisplayCondition(spec, cond, 0, false, listLimit);
                }
            }
            for (Component luck : only.luckLines()) {
                spec.iconLine(UiAtlas.TT_LUCK_UP, luck, 0, false);
            }
            for (Component source : only.sources()) {
                spec.iconLine(UiAtlas.TT_MOD, source, 0, false);
            }
            if (!only.functions().isEmpty()) {
                if (!only.conditions().isEmpty() || !only.sources().isEmpty() || !only.luckLines().isEmpty()) {
                    spec.divider();
                }
                spec.line(Component.translatable(KEY_PREFIX + "function.rules_header").withStyle(TooltipBuilder.TITLE));
                appendFunctionList(spec, only.functions(), 0, false, 0);
            }
            if (advanced && !only.advancedIds().isEmpty()) {
                appendAdvancedRuleIdLine(spec, only.advancedIds(), 0, false);
            }
            return;
        }

        // 2. 多路径：优先以紧凑芯片流呈现所有途径共有的条件与公共效果
        boolean hasCommon = !simplified.commonConditions().isEmpty()
                || !simplified.commonLuck().isEmpty()
                || !simplified.commonSources().isEmpty()
                || !simplified.commonFunctions().isEmpty();
        if (hasCommon) {
            spec.line(Component.translatable(KEY_PREFIX + "common_conditions_header").withStyle(TooltipBuilder.TITLE));
            List<Chip> chips = new ArrayList<>();
            List<DisplayCondition> longCommon = new ArrayList<>();
            for (DisplayCondition cond : simplified.commonConditions()) {
                if (cond.isChipFriendly()) {
                    chips.add(new Chip(cond.icon(), cond.compactText(listLimit), true));
                } else {
                    longCommon.add(cond);
                }
            }
            for (Component luck : simplified.commonLuck()) {
                chips.add(new Chip(UiAtlas.TT_LUCK_UP, luck, true));
            }
            for (Component source : simplified.commonSources()) {
                chips.add(new Chip(UiAtlas.TT_MOD, source, true));
            }
            if (!chips.isEmpty()) {
                spec.statStrip(chips, 0);
            }
            for (DisplayCondition cond : longCommon) {
                appendDisplayCondition(spec, cond, 0, false, listLimit);
            }
            if (!simplified.commonFunctions().isEmpty()) {
                appendFunctionList(spec, simplified.commonFunctions(), 0, false, 0);
            }
            if (advanced && !simplified.commonAdvancedIds().isEmpty()) {
                appendAdvancedRuleIdLine(spec, simplified.commonAdvancedIds(), 0, false);
            }
            spec.divider();
        }

        // 3. 多路径差异区：使用铜金序号徽章与左竖标区隔，最多展示 MAX_TOOLTIP_PATHS 条，其余归入溢出提示
        spec.line(Component.translatable(KEY_PREFIX + "acquisition_paths_alternatives_header").withStyle(TooltipBuilder.TITLE));
        int totalPaths = simplified.paths().size();
        int shown = Math.min(totalPaths, MAX_TOOLTIP_PATHS);
        for (int i = 0; i < shown; i++) {
            DisplayPath path = simplified.paths().get(i);
            Component subtitle = path.isEmpty()
                    ? Component.translatable(KEY_PREFIX + "acquisition_path_unconditional").withStyle(TooltipBuilder.POSITIVE)
                    : null;
            spec.sectionHeader(Component.literal("#" + path.index()), subtitle);
            Component quantity = describePathQuantity(path.rawPaths());
            if (quantity != null) spec.iconLine(UiAtlas.TT_STACK, quantity, 4, true);
            for (DisplayCondition cond : path.conditions()) {
                appendDisplayCondition(spec, cond, 4, true, listLimit);
            }
            for (Component luck : path.luckLines()) {
                spec.iconLine(UiAtlas.TT_LUCK_UP, luck, 4, true);
            }
            for (Component source : path.sources()) {
                spec.iconLine(UiAtlas.TT_MOD, source, 4, true);
            }
            if (!path.functions().isEmpty()) {
                appendFunctionList(spec, path.functions(), 4, true, 0);
            }
            if (advanced && !path.advancedIds().isEmpty()) {
                appendAdvancedRuleIdLine(spec, path.advancedIds(), 4, true);
            }
        }
        if (totalPaths > shown) {
            spec.iconLine(UiAtlas.TT_LIGHTBOX,
                    Component.translatable(KEY_PREFIX + "tooltip.more_paths", totalPaths - shown).withStyle(TooltipBuilder.ACCENT), 0, false);
        }
    }

    private static void appendDisplayCondition(UiRichTooltipSpec.Builder spec, DisplayCondition cond,
                                               int indent, boolean accentBar, int listLimit) {
        spec.iconLine(cond.icon(), cond.compactText(listLimit), indent, accentBar);
        for (DisplayCondition child : cond.children()) {
            appendDisplayCondition(spec, child, indent + 10, accentBar, listLimit);
        }
    }

    private static void appendAdvancedRuleIdLine(UiRichTooltipSpec.Builder spec, Set<ResourceLocation> ids,
                                                 int indent, boolean accentBar) {
        String joined = String.join(", ", ids.stream().map(ResourceLocation::toString).toList());
        spec.line(Component.literal(joined).withStyle(TooltipBuilder.HINT), indent, accentBar);
    }

    private static void appendFunctionList(UiRichTooltipSpec.Builder spec, List<LootFunctionInfo> chain,
                                           int indent, boolean accentBar, int depth) {
        List<LootFunctionInfo> visible = AcquisitionPathSimplifier.visibleFunctions(chain, false);
        if (visible.isEmpty()) {
            return;
        }
        if (depth >= MAX_FUNCTION_RULE_DEPTH) {
            spec.line(Component.translatable(KEY_PREFIX + "function.rules_nested_truncated", MAX_FUNCTION_RULE_DEPTH)
                    .withStyle(TooltipBuilder.LABEL), indent, accentBar);
            return;
        }
        int index = 0;
        while (index < visible.size()) {
            LootFunctionInfo first = visible.get(index);
            String sig = functionCompactSignature(first);
            int run = 1;
            while (index + run < visible.size() && sig.equals(functionCompactSignature(visible.get(index + run)))) {
                run++;
            }
            MutableComponent head = first.description().copy().withStyle(TooltipBuilder.BODY);
            if (run > 1) {
                head.append(Component.literal(" "))
                        .append(Component.translatable(KEY_PREFIX + "function.rules_repeat", run - 1)
                                .withStyle(TooltipBuilder.LABEL));
            }
            spec.iconLine(iconForFunction(first), head, indent, accentBar);
            if (first.hasConditions()) {
                for (DisplayCondition cond : AcquisitionPathSimplifier.describeConditions(first.conditions())) {
                    appendDisplayCondition(spec, cond, indent + 10, accentBar, 3);
                }
            }
            if (!first.children().isEmpty()) {
                appendFunctionList(spec, first.children(), indent + 10, accentBar, depth + 1);
            }
            if (first.metadata().containsKey(LootFunctionInfo.METADATA_TRUNCATED)) {
                spec.line(Component.translatable(KEY_PREFIX + "function.rules_truncated")
                        .withStyle(TooltipBuilder.LABEL), indent + 10, accentBar);
            }
            index += run;
        }
    }

    private static UiIcon iconForFunction(LootFunctionInfo fn) {
        String path = fn.functionType().getPath();
        if (path.contains("enchant")) {
            return UiAtlas.TT_ENCHANT;
        }
        if (path.contains("count")) {
            return UiAtlas.TT_STACK;
        }
        return UiAtlas.TT_EFFECT;
    }

    private static String functionCompactSignature(LootFunctionInfo fn) {
        StringBuilder sb = new StringBuilder(fn.description().getString());
        if (fn.hasConditions()) {
            sb.append('|').append(fn.conditions().size());
        }
        if (!fn.children().isEmpty()) {
            sb.append('>').append(fn.children().size());
        }
        return sb.toString();
    }

    private static void appendAdjustmentHints(UiRichTooltipSpec.Builder spec, List<PathHint> hints) {
        List<Component> lines = ProbabilityFormat.describePathHints(hints);
        if (lines.isEmpty()) return;
        spec.divider();
        spec.line(Component.translatable(KEY_PREFIX + "probability_needs_condition_detail").withStyle(TooltipBuilder.NEGATIVE));
        for (Component hint : lines) {
            spec.iconLine(UiAtlas.TT_SPECIAL, hint.copy().withStyle(TooltipBuilder.BODY), 0, false);
        }
    }

    private static @Nullable String extractDropCountSummary(List<LootAcquisitionPath> paths) {
        var quantity = sharedQuantity(paths);
        if (quantity == null || quantity.min() == 1 && quantity.max() == 1) return null;
        return quantity.min() == quantity.max() ? Integer.toString(quantity.min())
                : quantity.min() + "–" + quantity.max();
    }

    private static boolean simpleCountRule(LootAcquisitionPath path) {
        List<LootFunctionInfo> visible = AcquisitionPathSimplifier.visibleFunctions(path.functions(), false);
        return visible.size() == 1 && visible.getFirst().staticCount() != null
                && !visible.getFirst().hasConditions() && !visible.getFirst().staticCount().add();
    }

    private static @Nullable LootPathQuantity sharedQuantity(List<LootAcquisitionPath> paths) {
        if (paths.isEmpty()) return null;
        var quantity = paths.getFirst().quantity();
        return quantity != null && paths.stream().allMatch(path -> quantity.equals(path.quantity()))
                ? quantity : null;
    }

    /** 返回获取路径的最终数量说明，供 Tooltip 与物品详情共用。 */
    public static @Nullable Component describePathQuantity(List<LootAcquisitionPath> paths) {
        var quantity = sharedQuantity(paths);
        if (quantity == null) return paths.size() == 1
                ? Component.translatable(KEY_PREFIX + "item_hint.path_quantity_unknown") : null;
        return quantity.min() == quantity.max()
                ? Component.translatable(KEY_PREFIX + "item_hint.set_count", quantity.min())
                : Component.translatable(KEY_PREFIX + "item_hint.set_count_range", quantity.min(), quantity.max());
    }

    private static List<String> appendLuckChip(List<Chip> stats, List<LootAcquisitionPath> paths,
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
        if (!anyAffected && combinedTrend == LuckGate.Trend.NONE) {
            return List.copyOf(bonusGates);
        }
        switch (combinedTrend) {
            case INCREASES -> stats.add(new Chip(UiAtlas.TT_LUCK_UP,
                    Component.translatable(KEY_PREFIX + "luck_chip.increases").withStyle(TooltipBuilder.POSITIVE), true));
            case DECREASES -> stats.add(new Chip(UiAtlas.TT_LUCK_DOWN,
                    Component.translatable(KEY_PREFIX + "luck_chip.decreases").withStyle(TooltipBuilder.NEGATIVE), true));
            case MIXED -> stats.add(new Chip(UiAtlas.TT_LUCK_UP,
                    Component.translatable(KEY_PREFIX + "luck_chip.mixed").withStyle(TooltipBuilder.ACCENT), true));
            case NONE -> stats.add(new Chip(UiAtlas.TT_LUCK_UP,
                    Component.translatable(KEY_PREFIX + "luck_chip.affected").withStyle(TooltipBuilder.ACCENT), true));
        }
        return List.copyOf(bonusGates);
    }
}
