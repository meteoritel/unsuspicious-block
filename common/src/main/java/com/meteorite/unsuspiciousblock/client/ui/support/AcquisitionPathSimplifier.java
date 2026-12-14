package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.render.UiIcon;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.client.ui.theme.UiAtlas;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionFidelity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootPathQuantity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.PathHint;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.text.TooltipBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 物品获取路径的客户端纯展示化简引擎。
 *
 * <p>在不改写服务端路径语义与缓存指纹的前提下，依次执行三阶段展示压缩：
 * 1）扁平化通用包装（如 {@code location_check}、{@code world_source}）并分类绑定暗底语义图标；
 * 2）合并完全等价路径以及仅在单一位置集合（维度 / 群系 / 结构）不同的逻辑同构路径；
 * 3）对剩余多路径提取公共条件、公共来源、公共幸运门槛与公共效果至顶部公共区，消除重复刷屏。</p>
 */
public final class AcquisitionPathSimplifier {
    private static final String KEY_PREFIX = "screen.unsuspiciousblock.archaeology_journal.";
    private static final String COND_PREFIX = LootConditionHandlers.I18N_PREFIX;
    private static final String LIST_SEPARATOR_KEY = KEY_PREFIX + "function.param.list_separator";
    private static final int MAX_FUNCTION_RULE_DEPTH = 8;
    private static final int TOOLTIP_LIST_LIMIT_MULTI = 2;
    private static final int TOOLTIP_LIST_LIMIT_SINGLE = 4;

    private AcquisitionPathSimplifier() {
    }

    /** 条件的展示语义分类，用于统一图标映射、前缀精简与同构列表合并。 */
    public enum ConditionKind {
        DIMENSION(UiAtlas.TT_DIMENSION, true),
        BIOME(UiAtlas.TT_BIOME, true),
        STRUCTURE(UiAtlas.TT_STRUCTURE, true),
        LOCATION(UiAtlas.TT_LOCATION, false),
        PLAYER(UiAtlas.TT_PLAYER, false),
        TOOL(UiAtlas.TT_TOOL, false),
        ENCHANT(UiAtlas.TT_ENCHANT, false),
        WEATHER(UiAtlas.TT_WEATHER, false),
        TIME(UiAtlas.TT_TIME, false),
        CHANCE(UiAtlas.TT_CHANCE, false),
        SPECIAL(UiAtlas.TT_SPECIAL, false),
        OTHER(UiAtlas.TT_LOCATION, false);

        private final UiIcon icon;
        private final boolean mergeableList;

        ConditionKind(UiIcon icon, boolean mergeableList) {
            this.icon = icon;
            this.mergeableList = mergeableList;
        }

        public UiIcon icon() {
            return icon;
        }

        public boolean mergeableList() {
            return mergeableList;
        }
    }

    /**
     * 单条展示条件：同时保留完整值列表（供灯箱展开）与紧凑短文本（供 Tooltip 展示）。
     */
    public record DisplayCondition(
            String key,
            ConditionKind kind,
            UiIcon icon,
            Component fullText,
            List<Component> listItems,
            ChatFormatting color,
            boolean italic,
            List<DisplayCondition> children,
            @Nullable ResourceLocation advancedRuleId,
            List<ConditionPresentation> sources
    ) {
        public DisplayCondition {
            listItems = List.copyOf(listItems);
            children = List.copyOf(children);
            sources = List.copyOf(sources);
        }

        /** 按展示上限格式化带图标右侧正文；超过上限时自动折叠为代表项与总数。 */
        public Component compactText(int listLimit) {
            if (!listItems.isEmpty() && listLimit > 0 && listItems.size() > listLimit) {
                Component sep = Component.translatable(LIST_SEPARATOR_KEY);
                MutableComponent preview = Component.empty();
                for (int i = 0; i < listLimit; i++) {
                    if (i > 0) {
                        preview.append(sep);
                    }
                    preview.append(listItems.get(i).copy());
                }
                return applyStyle(ScenarioSession.text("conditions.list_compact", preview, listItems.size()));
            }
            if (!listItems.isEmpty()) {
                return applyStyle(joinItems(listItems));
            }
            return applyStyle(fullText);
        }

        /** 是否因包含较长列表而在 Tooltip 紧凑模式下被折叠。 */
        public boolean isFoldedInTooltip(int listLimit) {
            return !listItems.isEmpty() && listLimit > 0 && listItems.size() > listLimit;
        }

        /** 是否适合作为公共条件流中的单行短芯片展示。 */
        public boolean isChipFriendly() {
            return children.isEmpty() && (listItems.isEmpty() || listItems.size() <= 2);
        }

        private Component applyStyle(Component raw) {
            MutableComponent copy = raw.copy().withStyle(color);
            if (italic) {
                copy.withStyle(ChatFormatting.ITALIC);
            }
            return copy;
        }
    }

    /** 化简后的单条展示路径（多路径场景下仅保留相对公共区的差异内容）。 */
    public record DisplayPath(
            int index,
            List<DisplayCondition> conditions,
            List<Component> sources,
            List<Component> luckLines,
            List<LootFunctionInfo> functions,
            Set<ResourceLocation> advancedIds,
            List<LootAcquisitionPath> rawPaths
    ) {
        public DisplayPath {
            conditions = List.copyOf(conditions);
            sources = List.copyOf(sources);
            luckLines = List.copyOf(luckLines);
            functions = List.copyOf(functions);
            advancedIds = Set.copyOf(advancedIds);
            rawPaths = List.copyOf(rawPaths);
        }

        public boolean isEmpty() {
            return conditions.isEmpty() && sources.isEmpty() && luckLines.isEmpty() && functions.isEmpty();
        }
    }

    /** 跨路径合并与公共条件提取后的完整展示结果。 */
    public record SimplifiedPaths(
            List<DisplayCondition> commonConditions,
            List<Component> commonSources,
            List<Component> commonLuck,
            List<LootFunctionInfo> commonFunctions,
            Set<ResourceLocation> commonAdvancedIds,
            List<DisplayPath> paths,
            boolean foldedAnyList,
            int rawPathCount
    ) {
        public SimplifiedPaths {
            commonConditions = List.copyOf(commonConditions);
            commonSources = List.copyOf(commonSources);
            commonLuck = List.copyOf(commonLuck);
            commonFunctions = List.copyOf(commonFunctions);
            commonAdvancedIds = Set.copyOf(commonAdvancedIds);
            paths = List.copyOf(paths);
        }

        public boolean hasDetails() {
            return !commonConditions.isEmpty() || !commonSources.isEmpty()
                    || !commonLuck.isEmpty() || !commonFunctions.isEmpty()
                    || paths.stream().anyMatch(path -> !path.isEmpty());
        }

        public int listLimitForTooltip() {
            return paths.size() <= 1 ? TOOLTIP_LIST_LIMIT_SINGLE : TOOLTIP_LIST_LIMIT_MULTI;
        }
    }

    /** 内部工作路径，用于合并与公共因子提取阶段。 */
    private record WorkingPath(
            List<DisplayCondition> conditions,
            List<Component> sources,
            List<Component> luckLines,
            List<LootFunctionInfo> functions,
            String functionSignature,
            Set<ResourceLocation> advancedIds,
            List<LootAcquisitionPath> rawPaths
    ) {
        String nonConditionSignature() {
            StringBuilder sb = new StringBuilder();
            for (Component src : sources) sb.append("S:").append(src.getString()).append('|');
            for (Component luck : luckLines) sb.append("L:").append(luck.getString()).append('|');
            sb.append("F:").append(functionSignature).append("|Q:").append(rawPaths.getFirst().quantity());
            return sb.toString();
        }

        String fullSignature() {
            StringBuilder sb = new StringBuilder(nonConditionSignature()).append("#C:");
            for (DisplayCondition cond : conditions) sb.append(cond.key()).append(';');
            return sb.toString();
        }
    }

    /**
     * 对单个物品的全部获取路径执行去重、同构归并与公共因子提取。
     */
    public static SimplifiedPaths simplify(List<LootAcquisitionPath> rawPaths, boolean showPathQuantity) {
        if (rawPaths.isEmpty()) {
            return new SimplifiedPaths(List.of(), List.of(), List.of(), List.of(), Set.of(), List.of(), false, 0);
        }
        boolean quantityShown = showPathQuantity || rawPaths.size() > 1;
        List<WorkingPath> working = new ArrayList<>(rawPaths.size());
        for (LootAcquisitionPath raw : rawPaths) {
            working.add(buildWorkingPath(raw, quantityShown));
        }

        // 阶段 1：完全等价路径去重
        working = deduplicateExact(working);
        // 阶段 2：同构位置维度/群系/结构归并（严格布尔等价：(R∧A)∨(R∧B) ≡ R∧(A∪B)）
        working = mergeIsomorphicPaths(working);

        if (working.size() == 1) {
            WorkingPath only = working.getFirst();
            DisplayPath single = new DisplayPath(1, only.conditions(), only.sources(), only.luckLines(),
                    only.functions(), only.advancedIds(), only.rawPaths());
            boolean folded = hasFoldedCondition(only.conditions(), TOOLTIP_LIST_LIMIT_SINGLE);
            return new SimplifiedPaths(List.of(), List.of(), List.of(), List.of(), Set.of(),
                    List.of(single), folded, rawPaths.size());
        }

        // 阶段 3：多路径公共因子提取
        List<DisplayCondition> commonConditions = extractCommonConditions(working);
        Set<String> commonCondKeys = new LinkedHashSet<>();
        for (DisplayCondition cond : commonConditions) {
            commonCondKeys.add(cond.key());
        }

        List<Component> commonSources = extractCommonComponents(working.stream().map(WorkingPath::sources).toList());
        Set<String> commonSourceText = textSet(commonSources);

        List<Component> commonLuck = extractCommonComponents(working.stream().map(WorkingPath::luckLines).toList());
        Set<String> commonLuckText = textSet(commonLuck);

        boolean sameFunctions = working.stream().map(WorkingPath::functionSignature).distinct().count() == 1;
        List<LootFunctionInfo> commonFunctions = sameFunctions ? working.getFirst().functions() : List.of();

        Set<ResourceLocation> commonAdvancedIds = extractCommonAdvancedIds(working);

        List<DisplayPath> displayPaths = new ArrayList<>(working.size());
        boolean folded = hasFoldedCondition(commonConditions, TOOLTIP_LIST_LIMIT_MULTI);
        for (int i = 0; i < working.size(); i++) {
            WorkingPath path = working.get(i);
            List<DisplayCondition> diffConditions = path.conditions().stream()
                    .filter(cond -> !commonCondKeys.contains(cond.key()))
                    .toList();
            List<Component> diffSources = path.sources().stream()
                    .filter(src -> !commonSourceText.contains(src.getString()))
                    .toList();
            List<Component> diffLuck = path.luckLines().stream()
                    .filter(luck -> !commonLuckText.contains(luck.getString()))
                    .toList();
            List<LootFunctionInfo> diffFunctions = sameFunctions ? List.of() : path.functions();
            Set<ResourceLocation> diffIds = new LinkedHashSet<>(path.advancedIds());
            diffIds.removeAll(commonAdvancedIds);

            folded |= hasFoldedCondition(diffConditions, TOOLTIP_LIST_LIMIT_MULTI);
            displayPaths.add(new DisplayPath(i + 1, diffConditions, diffSources, diffLuck,
                    diffFunctions, diffIds, path.rawPaths()));
        }

        // 若所有路径在提取公共因子后均无差异（例如原仅内部细节不同），退回单路径公共展示
        if (displayPaths.stream().allMatch(DisplayPath::isEmpty)) {
            DisplayPath collapsed = new DisplayPath(1, commonConditions, commonSources, commonLuck,
                    commonFunctions, commonAdvancedIds, rawPaths);
            return new SimplifiedPaths(List.of(), List.of(), List.of(), List.of(), Set.of(),
                    List.of(collapsed), hasFoldedCondition(commonConditions, TOOLTIP_LIST_LIMIT_SINGLE), rawPaths.size());
        }

        return new SimplifiedPaths(commonConditions, commonSources, commonLuck, commonFunctions,
                commonAdvancedIds, displayPaths, folded, rawPaths.size());
    }

    /**
     * 将单条条件树节点转换为带暗底图标与精简短值的展示条件（供子表入口与场景提示共用）。
     */
    public static List<DisplayCondition> describeConditions(List<? extends ConditionPresentation> rawConditions) {
        List<ConditionPresentation> flattened = ProbabilityFormat.flattenGenericWrappers(rawConditions);
        Map<String, DisplayCondition> dedup = new LinkedHashMap<>();
        for (ConditionPresentation node : flattened) {
            DisplayCondition built = toDisplayCondition(node);
            if (built == null) continue;
            dedup.putIfAbsent(built.key(), built);
        }
        return List.copyOf(dedup.values());
    }

    /**
     * 依据条件语义分类与描述解析对应的暗底图标（供场景摘要、顶栏与条件树共享一致视觉词汇）。
     */
    public static ConditionKind classifyCondition(ConditionPresentation condition) {
        String key = translationKey(condition.description());
        if (key.startsWith(COND_PREFIX)) {
            String sub = key.substring(COND_PREFIX.length());
            switch (sub) {
                case "location_check_dimension" -> {
                    return ConditionKind.DIMENSION;
                }
                case "location_check_biomes" -> {
                    return ConditionKind.BIOME;
                }
                case "location_check_structures" -> {
                    return ConditionKind.STRUCTURE;
                }
                case "mod_requires_player", "killed_by_player" -> {
                    return ConditionKind.PLAYER;
                }
                case "loot_config" -> {
                    return ConditionKind.CHANCE;
                }
                case "mod_special_context", "unreadable_entry" -> {
                    return ConditionKind.SPECIAL;
                }
                default -> {
                    if (sub.startsWith("location_check") || sub.startsWith("offset.")) return ConditionKind.LOCATION;
                    if (sub.startsWith("match_tool_enchantment") || sub.startsWith("match_tool_stored_enchantment")
                            || sub.startsWith("tool_enchantment") || sub.startsWith("table_bonus")
                            || sub.startsWith("enchantment_")) {
                        return ConditionKind.ENCHANT;
                    }
                    if (sub.startsWith("match_tool")) return ConditionKind.TOOL;
                    if (sub.startsWith("weather_check")) return ConditionKind.WEATHER;
                    if (sub.startsWith("time_check")) return ConditionKind.TIME;
                    if (sub.startsWith("random_chance")) return ConditionKind.CHANCE;
                    if (sub.startsWith("unknown")) return ConditionKind.SPECIAL;
                }
            }
        }
        if (condition instanceof LootConditionInfo info) {
            return switch (info.semantics()) {
                case ConditionSemantics.Chance ignored -> ConditionKind.CHANCE;
                case ConditionSemantics.UniformChance ignored -> ConditionKind.CHANCE;
                case ConditionSemantics.SurvivesExplosion ignored -> ConditionKind.CHANCE;
                case ConditionSemantics.AttackerChance ignored -> ConditionKind.ENCHANT;
                case ConditionSemantics.EnchantedChance ignored -> ConditionKind.ENCHANT;
                case ConditionSemantics.ToolPredicate ignored -> ConditionKind.TOOL;
                case ConditionSemantics.ToolAbility ignored -> ConditionKind.TOOL;
                case ConditionSemantics.Unknown ignored -> ConditionKind.SPECIAL;
                case ConditionSemantics.Controlled controlled ->
                        controlled.mode() == ConditionSemantics.Controlled.Control.PLAYER_CONTEXT
                                ? ConditionKind.PLAYER : ConditionKind.LOCATION;
            };
        }
        return isFidelityUnreadable(condition) ? ConditionKind.SPECIAL : ConditionKind.OTHER;
    }

    /** 过滤并透传透明包装后的可见函数列表，与 Tooltip 及详情灯箱共用同一口径。 */
    public static List<LootFunctionInfo> visibleFunctions(List<LootFunctionInfo> functions) {
        List<LootFunctionInfo> result = new ArrayList<>();
        appendDisplayFunctions(functions, 0, result);
        return List.copyOf(result);
    }

    /** 判断某条展示条件的颜色槽（复用原条件语义色规则）。 */
    public static ChatFormatting conditionColor(ConditionPresentation info) {
        if (isFidelityUnreadable(info)) {
            return TooltipBuilder.CONDITION_UNREADABLE;
        }
        LootConditionHandler handler = LootConditionHandlers.get(info.conditionType());
        if (handler == null) {
            if (info instanceof LootConditionInfo conditionInfo) {
                return switch (conditionInfo.semantics()) {
                    case ConditionSemantics.Chance ignored -> TooltipBuilder.CONDITION_PROBABILISTIC;
                    case ConditionSemantics.UniformChance ignored -> TooltipBuilder.CONDITION_PROBABILISTIC;
                    case ConditionSemantics.SurvivesExplosion ignored -> TooltipBuilder.CONDITION_PROBABILISTIC;
                    case ConditionSemantics.AttackerChance ignored -> TooltipBuilder.CONDITION_PROBABILISTIC;
                    case ConditionSemantics.EnchantedChance ignored -> TooltipBuilder.CONDITION_PROBABILISTIC;
                    case ConditionSemantics.Controlled ignored -> TooltipBuilder.CONDITION_RUNTIME;
                    case ConditionSemantics.ToolPredicate ignored -> TooltipBuilder.CONDITION_RUNTIME;
                    case ConditionSemantics.ToolAbility ignored -> TooltipBuilder.CONDITION_RUNTIME;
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

    /** 路径终值只替代本路径中唯一、无条件且等值的数量赋值，保留累加和组合规则。 */
    private record QuantityReading(LootPathQuantity range, LootAcquisitionPath source) {
        List<LootFunctionInfo> distinctFunctions(List<LootFunctionInfo> functions) {
            var setters = source.functions().stream().filter(function -> switch (function.effect()) {
                case COUNT, UNKNOWN, WRAPPER -> true;
                default -> false;
            }).toList();
            if (setters.size() != 1) return functions;
            var assignment = setters.getFirst();
            var count = assignment.staticCount();
            if (count == null || count.add() || assignment.hasConditions() || !assignment.children().isEmpty()) {
                return functions;
            }
            if (count.min() == range.min() && count.max() == range.max()) {
                return functions.stream().filter(function -> function != assignment).toList();
            }
            return functions;
        }
    }

    private static WorkingPath buildWorkingPath(LootAcquisitionPath path, boolean showPathQuantity) {
        List<ConditionPresentation> combined = new ArrayList<>();
        combined.addAll(ProbabilityFormat.flattenGenericWrappers(readableConditions(path.inheritedConditions())));
        combined.addAll(ProbabilityFormat.flattenGenericWrappers(readableConditions(path.entryConditions())));

        Map<String, DisplayCondition> dedup = new LinkedHashMap<>();
        Set<ResourceLocation> advancedIds = new LinkedHashSet<>();
        for (ConditionPresentation raw : combined) {
            DisplayCondition built = toDisplayCondition(raw);
            if (built == null) continue;
            dedup.putIfAbsent(built.key(), built);
            collectAdvancedIds(built, advancedIds);
        }

        List<Component> sources = collectSources(path);
        List<Component> luckLines = collectPathLuckLines(path);
        List<LootFunctionInfo> functions = visibleFunctions(path.functions());
        if (showPathQuantity && path.quantity() != null) {
            var quantity = new QuantityReading(path.quantity(), path);
            functions = quantity.distinctFunctions(functions);
        }
        String fnSig = buildFunctionSignature(functions, 0);
        return new WorkingPath(List.copyOf(dedup.values()), sources, luckLines, functions,
                fnSig, Set.copyOf(advancedIds), List.of(path));
    }

    private static @Nullable DisplayCondition toDisplayCondition(ConditionPresentation info) {
        if (!readableCondition(info)) return null;
        ConditionKind kind = classifyCondition(info);
        ChatFormatting color = conditionColor(info);
        boolean italic = info.metadata().containsKey(LootConditionHandlers.FIDELITY_METADATA_KEY);
        List<DisplayCondition> children = new ArrayList<>();
        for (ConditionPresentation child : ProbabilityFormat.flattenGenericWrappers(info.displayChildren())) {
            var visible = toDisplayCondition(child);
            if (visible != null) children.add(visible);
        }

        if (children.isEmpty() && info instanceof LootConditionInfo condition
                && condition.kind() != ConditionTree.Kind.LEAF && !info.displayChildren().isEmpty()) return null;
        Component fullText = formatConciseText(info);
        List<Component> listItems = extractMergeableItems(info, kind);
        ResourceLocation advancedId = shouldShowAdvancedConditionId(info) ? info.conditionType() : null;
        String key = buildConditionKey(kind, fullText, listItems, children, color, italic);
        return new DisplayCondition(key, kind, kind.icon(), fullText, listItems, color, italic,
                children, advancedId, List.of(info));
    }

    /**
     * 针对已由行首图标承载类别语义的条件，剥离冗余前缀（如「维度：」「群系：」），并为模组特殊规则补全模组名。
     */
    private static Component formatConciseText(ConditionPresentation info) {
        Component raw = info.description();
        if (!(raw.getContents() instanceof TranslatableContents contents)) {
            return raw.copy();
        }
        String key = contents.getKey();
        Object[] args = contents.getArgs();
        if (key.startsWith(COND_PREFIX)) {
            String sub = key.substring(COND_PREFIX.length());
            if (("location_check_dimension".equals(sub)
                    || "location_check_biomes".equals(sub)
                    || "location_check_structures".equals(sub)
                    || "match_tool_items".equals(sub)
                    || "time_check_day_period".equals(sub))
                    && args.length == 1) {
                return asComponent(args[0]);
            }
            if ("mod_special_context".equals(sub)) {
                String ns = info.conditionType().getNamespace();
                if (!"minecraft".equals(ns)) {
                    return Component.translatable(COND_PREFIX + "mod_special_context_named",
                            LootReadableFormat.modDisplayName(ns));
                }
            }
        }
        return raw.copy();
    }

    private static List<Component> extractMergeableItems(ConditionPresentation info, ConditionKind kind) {
        if (!kind.mergeableList() && kind != ConditionKind.TOOL) {
            return List.of();
        }
        if (!(info.description().getContents() instanceof TranslatableContents contents)) {
            return List.of();
        }
        String key = contents.getKey();
        if (!key.startsWith(COND_PREFIX) || contents.getArgs().length != 1) {
            return List.of();
        }
        String sub = key.substring(COND_PREFIX.length());
        if (!("location_check_dimension".equals(sub)
                || "location_check_biomes".equals(sub)
                || "location_check_structures".equals(sub)
                || "match_tool_items".equals(sub))) {
            return List.of();
        }
        Component arg = asComponent(contents.getArgs()[0]);
        List<Component> extracted = splitJoinedList(arg);
        return extracted.isEmpty() ? List.of(arg) : extracted;
    }

    /** 拆分由 {@code function.param.list_separator} 拼接的展示列表；非拼接列表返回空。 */
    public static List<Component> splitJoinedList(Component component) {
        List<Component> parts = new ArrayList<>();
        boolean emptyRoot = component.getContents() instanceof PlainTextContents plain && plain.text().isEmpty();
        if (!emptyRoot) {
            parts.add(MutableComponent.create(component.getContents()).setStyle(component.getStyle()));
        }
        parts.addAll(component.getSiblings());
        if (parts.size() < 3 || parts.size() % 2 == 0) {
            return List.of();
        }
        List<Component> items = new ArrayList<>((parts.size() + 1) / 2);
        for (int i = 0; i < parts.size(); i++) {
            Component part = parts.get(i);
            if (i % 2 == 1) {
                if (!(part.getContents() instanceof TranslatableContents sep)
                        || !LIST_SEPARATOR_KEY.equals(sep.getKey())) {
                    return List.of();
                }
            } else {
                items.add(part.copy());
            }
        }
        return List.copyOf(items);
    }

    private static List<WorkingPath> deduplicateExact(List<WorkingPath> paths) {
        Map<String, WorkingPath> unique = new LinkedHashMap<>();
        for (WorkingPath path : paths) {
            String sig = path.fullSignature();
            unique.merge(sig, path, (existing, incoming) -> {
                List<LootAcquisitionPath> mergedRaw = new ArrayList<>(existing.rawPaths());
                mergedRaw.addAll(incoming.rawPaths());
                Set<ResourceLocation> mergedIds = new LinkedHashSet<>(existing.advancedIds());
                mergedIds.addAll(incoming.advancedIds());
                return new WorkingPath(existing.conditions(), existing.sources(), existing.luckLines(),
                        existing.functions(), existing.functionSignature(), Set.copyOf(mergedIds), List.copyOf(mergedRaw));
            });
        }
        return new ArrayList<>(unique.values());
    }

    /**
     * 迭代归并除某一可合并位置条件（维度 / 群系 / 结构）外其余部分完全一致的路径。
     */
    private static List<WorkingPath> mergeIsomorphicPaths(List<WorkingPath> initial) {
        List<WorkingPath> current = new ArrayList<>(initial);
        boolean merged;
        do {
            merged = false;
            for (ConditionKind kind : List.of(ConditionKind.BIOME, ConditionKind.DIMENSION, ConditionKind.STRUCTURE)) {
                List<WorkingPath> next = mergeAlongKind(current, kind);
                if (next.size() < current.size()) {
                    current = next;
                    merged = true;
                }
            }
        } while (merged);
        return current;
    }

    private static List<WorkingPath> mergeAlongKind(List<WorkingPath> paths, ConditionKind targetKind) {
        Map<String, List<WorkingPath>> buckets = new LinkedHashMap<>();
        List<WorkingPath> unmergeable = new ArrayList<>();
        for (WorkingPath path : paths) {
            List<DisplayCondition> matching = path.conditions().stream()
                    .filter(cond -> cond.kind() == targetKind && !cond.listItems().isEmpty() && cond.children().isEmpty())
                    .toList();
            if (matching.size() != 1) {
                unmergeable.add(path);
                continue;
            }
            DisplayCondition pivot = matching.getFirst();
            StringBuilder restSig = new StringBuilder(path.nonConditionSignature())
                    .append("#K:").append(pivot.color().name()).append(':').append(pivot.italic()).append("#R:");
            for (DisplayCondition cond : path.conditions()) {
                if (cond != pivot) {
                    restSig.append(cond.key()).append(';');
                }
            }
            buckets.computeIfAbsent(restSig.toString(), ignored -> new ArrayList<>()).add(path);
        }

        List<WorkingPath> result = new ArrayList<>(paths.size());
        for (List<WorkingPath> group : buckets.values()) {
            if (group.size() == 1) {
                result.add(group.getFirst());
                continue;
            }
            result.add(combineGroup(group, targetKind));
        }
        result.addAll(unmergeable);
        return result;
    }

    private static WorkingPath combineGroup(List<WorkingPath> group, ConditionKind targetKind) {
        WorkingPath base = group.getFirst();
        Map<String, Component> unionItems = new LinkedHashMap<>();
        List<ConditionPresentation> unionSources = new ArrayList<>();
        Set<ResourceLocation> mergedIds = new LinkedHashSet<>();
        List<LootAcquisitionPath> mergedRaw = new ArrayList<>();
        for (WorkingPath path : group) {
            mergedIds.addAll(path.advancedIds());
            mergedRaw.addAll(path.rawPaths());
            for (DisplayCondition cond : path.conditions()) {
                if (cond.kind() == targetKind) {
                    for (Component item : cond.listItems()) {
                        unionItems.putIfAbsent(item.getString(), item);
                    }
                    unionSources.addAll(cond.sources());
                }
            }
        }
        List<Component> items = List.copyOf(unionItems.values());
        Component mergedText = joinItems(items);
        List<DisplayCondition> rebuilt = new ArrayList<>(base.conditions().size());
        for (DisplayCondition cond : base.conditions()) {
            if (cond.kind() == targetKind) {
                String key = buildConditionKey(cond.kind(), mergedText, items, List.of(), cond.color(), cond.italic());
                rebuilt.add(new DisplayCondition(key, cond.kind(), cond.icon(), mergedText, items,
                        cond.color(), cond.italic(), List.of(), cond.advancedRuleId(), unionSources));
            } else {
                rebuilt.add(cond);
            }
        }
        return new WorkingPath(List.copyOf(rebuilt), base.sources(), base.luckLines(), base.functions(),
                base.functionSignature(), Set.copyOf(mergedIds), List.copyOf(mergedRaw));
    }

    private static List<DisplayCondition> extractCommonConditions(List<WorkingPath> paths) {
        if (paths.size() < 2) {
            return List.of();
        }
        List<DisplayCondition> candidates = paths.getFirst().conditions();
        List<DisplayCondition> common = new ArrayList<>();
        for (DisplayCondition cond : candidates) {
            boolean inAll = true;
            for (int i = 1; i < paths.size(); i++) {
                boolean found = paths.get(i).conditions().stream().anyMatch(other -> other.key().equals(cond.key()));
                if (!found) {
                    inAll = false;
                    break;
                }
            }
            if (inAll) {
                common.add(cond);
            }
        }
        return List.copyOf(common);
    }

    private static List<Component> extractCommonComponents(List<List<Component>> lists) {
        if (lists.size() < 2 || lists.getFirst().isEmpty()) {
            return List.of();
        }
        List<Component> common = new ArrayList<>();
        for (Component item : lists.getFirst()) {
            String text = item.getString();
            boolean inAll = true;
            for (int i = 1; i < lists.size(); i++) {
                if (lists.get(i).stream().noneMatch(other -> other.getString().equals(text))) {
                    inAll = false;
                    break;
                }
            }
            if (inAll) {
                common.add(item);
            }
        }
        return List.copyOf(common);
    }

    private static Set<ResourceLocation> extractCommonAdvancedIds(List<WorkingPath> paths) {
        if (paths.size() < 2 || paths.getFirst().advancedIds().isEmpty()) {
            return Set.of();
        }
        Set<ResourceLocation> common = new LinkedHashSet<>(paths.getFirst().advancedIds());
        for (int i = 1; i < paths.size(); i++) {
            common.retainAll(paths.get(i).advancedIds());
        }
        return Set.copyOf(common);
    }

    private static void collectAdvancedIds(DisplayCondition cond, Set<ResourceLocation> out) {
        if (cond.advancedRuleId() != null) {
            out.add(cond.advancedRuleId());
        }
        for (DisplayCondition child : cond.children()) {
            collectAdvancedIds(child, out);
        }
    }

    private static boolean hasFoldedCondition(List<DisplayCondition> conditions, int listLimit) {
        for (DisplayCondition cond : conditions) {
            if (cond.isFoldedInTooltip(listLimit) || hasFoldedCondition(cond.children(), listLimit)) {
                return true;
            }
        }
        return false;
    }

    private static List<Component> collectSources(LootAcquisitionPath path) {
        List<Component> sources = new ArrayList<>();
        if (path.sourceChildTable() != null
                && ArchaeologyJournalClientState.catalogTables().containsKey(path.sourceChildTable())) {
            Component childTableName = ClientLootTableLanguageStore.displayName(path.sourceChildTable());
            sources.add(Component.translatable(KEY_PREFIX + "from_child_table", childTableName)
                    .withStyle(TooltipBuilder.ACCENT, ChatFormatting.ITALIC));
        }
        if (path.sourceItemTag() != null) {
            sources.add(Component.translatable(KEY_PREFIX + "from_item_tag",
                            JournalTooltipBuilder.localizedTagName(path.sourceItemTag()))
                    .withStyle(TooltipBuilder.ACCENT, ChatFormatting.ITALIC));
        }
        return List.copyOf(sources);
    }

    private static List<Component> collectPathLuckLines(LootAcquisitionPath path) {
        return PathHint.LuckThreshold.from(path.luckGate()).stream()
                .map(luck -> (Component) ProbabilityFormat.describeLuckThreshold(luck)
                        .copy().withStyle(TooltipBuilder.ACCENT))
                .toList();
    }

    private static void appendDisplayFunctions(List<LootFunctionInfo> functions, int depth,
                                               List<LootFunctionInfo> result) {
        boolean showTechnical = Minecraft.getInstance().options.advancedItemTooltips;
        for (LootFunctionInfo info : functions) {
            if (info.semantics().displayNoOp()) {
                continue;
            }
            if (!showTechnical && info.isTechnicalDetail() && !info.hasConditions()) {
                continue;
            }
            boolean transparent = "minecraft".equals(info.functionType().getNamespace())
                    && ("sequence".equals(info.functionType().getPath())
                    || "reference".equals(info.functionType().getPath()))
                    && !info.hasConditions() && !info.children().isEmpty()
                    && info.fidelity() == FunctionFidelity.FULL
                    && !info.metadata().containsKey(LootFunctionInfo.METADATA_TRUNCATED);
            if (transparent && depth < MAX_FUNCTION_RULE_DEPTH) {
                appendDisplayFunctions(info.children(), depth + 1, result);
            } else {
                result.add(info);
            }
        }
    }

    private static String buildFunctionSignature(List<LootFunctionInfo> functions, int depth) {
        if (functions.isEmpty() || depth >= MAX_FUNCTION_RULE_DEPTH) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (LootFunctionInfo fn : functions) {
            sb.append(fn.description().getString());
            if (fn.hasConditions()) {
                sb.append('[');
                for (ConditionPresentation c : ProbabilityFormat.flattenGenericWrappers(fn.conditions())) {
                    sb.append(c.description().getString()).append(',');
                }
                sb.append(']');
            }
            if (!fn.children().isEmpty()) {
                sb.append('{').append(buildFunctionSignature(fn.children(), depth + 1)).append('}');
            }
            if (fn.metadata().containsKey(LootFunctionInfo.METADATA_TRUNCATED)) {
                sb.append("...");
            }
            sb.append(';');
        }
        return sb.toString();
    }

    private static String buildConditionKey(ConditionKind kind, Component fullText, List<Component> items,
                                            List<DisplayCondition> children, ChatFormatting color, boolean italic) {
        StringBuilder sb = new StringBuilder();
        sb.append(kind.name()).append('|').append(color.name()).append('|').append(italic).append('|');
        if (!items.isEmpty()) {
            for (Component item : items) sb.append(item.getString()).append(',');
        } else {
            sb.append(fullText.getString());
        }
        if (!children.isEmpty()) {
            sb.append('(');
            for (DisplayCondition child : children) sb.append(child.key()).append(';');
            sb.append(')');
        }
        return sb.toString();
    }

    private static Component joinItems(List<Component> items) {
        Component sep = Component.translatable(LIST_SEPARATOR_KEY);
        MutableComponent joined = Component.empty();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) joined.append(sep);
            joined.append(items.get(i).copy());
        }
        return joined;
    }

    private static Component asComponent(Object value) {
        return value instanceof Component component ? component.copy() : Component.literal(String.valueOf(value));
    }

    private static String translationKey(Component component) {
        return component.getContents() instanceof TranslatableContents contents ? contents.getKey() : "";
    }

    private static Set<String> textSet(List<Component> components) {
        Set<String> set = new LinkedHashSet<>();
        for (Component c : components) set.add(c.getString());
        return set;
    }

    /** 只展示完整可读的节点，避免将部分 OR 或 NOT 显示为可成立的子表达式。 */
    public static boolean readableCondition(ConditionPresentation condition) {
        if (isFidelityUnreadable(condition)) return false;
        return condition.displayChildren().stream().allMatch(AcquisitionPathSimplifier::readableCondition);
    }

    /** 有不可读子项的 AND 可以独立展示其余已知必要条件。 */
    public static List<LootConditionInfo> readableConditions(List<LootConditionInfo> conditions) {
        var visible = new ArrayList<LootConditionInfo>();
        for (var condition : conditions) {
            if (readableCondition(condition)) {
                visible.add(condition);
            } else if (condition.kind() == ConditionTree.Kind.ALL) {
                visible.addAll(readableConditions(condition.logicChildren()));
            }
        }
        return List.copyOf(visible);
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
