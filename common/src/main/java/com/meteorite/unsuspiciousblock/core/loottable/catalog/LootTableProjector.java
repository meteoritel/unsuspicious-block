package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionBudget.Stage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage.Gap;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionFidelity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler.UncertaintyLevel;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionHandler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionPreviewResult;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionPreviewContext;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootParseUtil;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckSpec;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGateAnalysis;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 战利品表投影器——把引用图与 {@link CompiledLootTable} 链接成 {@link StaticTableProjection}。
 * <p>
 * 链接期必须复现三条既有语义（见规划 §3.8 不变量）：
 * <ol>
 *   <li><b>首跳子表归属</b>：{@code sourceChildTable} 只在第一层引用位置设置，
 *       孙表条件因此汇总回直接子表，父表页签的归属不会错位；</li>
 *   <li><b>条件继承顺序</b>：继承条件链自外向内追加为
 *       {@code 上层传入 ++ 本表内已继承 ++ 本事件自身条件}，{@code allConditions()} 的展示顺序依赖它；</li>
 *   <li><b>函数继承与降级</b>：函数链为 {@code 本事件自身 ++ 本表内已继承 ++ 上层传入}，
 *       未能预览的组件/身份变化降级为近似签名，数量变化保持结果身份。</li>
 * </ol>
 * 函数相关语义（规划 F02/F04/F05）：
 * <ul>
 *   <li>函数自身的 conditions 原位保存到对应函数的结构化描述，<b>不并入</b>物品生成条件——
 *       函数不执行通常不代表原物品不掉落（有条件 {@code set_count} 是直接反例）；</li>
 *   <li>描述与预览解耦：解码成功即保留 {@code LootFunctionInfo}，预览失败只额外提升不确定性；</li>
 *   <li>JSON 中的 functions 为数组时按 {@code ROOT_CODEC} 的内联 sequence 语义规范化后走同一条通道；</li>
 *   <li>每条路径保留有序函数树，供目录派生与展示使用。</li>
 * </ul>
 * 引用位置按编译产物的出现顺序逐个进入，不去重也不合并——同一子表在两处被引用且条件不同时，
 * 两条获取路径都要保留。运行时注入边不参与静态链接，因此本类不消费它。
 */
public final class LootTableProjector {
    private static final String ENCHANTED_HINT_KEY = "screen.unsuspiciousblock.archaeology_journal.item_hint.enchanted";
    private static final String APPROXIMATE_HINT_KEY = "screen.unsuspiciousblock.archaeology_journal.item_hint.approximate";


    private final Map<ResourceLocation, CompiledLootTable> compiledTables;
    private final Set<ResourceLocation> excludedReferences;
    private final Map<ResourceLocation, ProjectionCoverage> inputCoverage;
    private final CatalogTopology topology;
    private final DynamicOps<JsonElement> lootOps;
    private final LootConditionDescriptions conditionDescriptions;
    private final LootSignaturePolicy signatureExclusions;
    @Nullable
    private final LootFunctionPreviewContext previewContext;

    // 当前服务器视图只用于预览，不参与实际掉落执行。
    public LootTableProjector(Map<ResourceLocation, CompiledLootTable> compiledTables,
                              Set<ResourceLocation> excludedReferences,
                              Map<ResourceLocation, ProjectionCoverage> inputCoverage,
                              CatalogTopology topology,
                              HolderLookup.Provider registries,
                              @Nullable LootFunctionPreviewContext previewContext,
                              LootSignaturePolicy signatureExclusions, LootConditionDescriptions conditionDescriptions) {
        this.compiledTables = Map.copyOf(compiledTables);
        this.excludedReferences = Set.copyOf(excludedReferences);
        this.inputCoverage = Map.copyOf(inputCoverage);
        this.topology = topology;
        this.lootOps = RegistryOps.create(JsonOps.INSTANCE, registries);
        this.previewContext = previewContext;
        this.signatureExclusions = signatureExclusions;
        this.conditionDescriptions = conditionDescriptions;
    }

    /** 取该表的静态投影；表不在编译产物中时返回 {@code null}。 */
    @Nullable
    public StaticTableProjection project(ResourceLocation tableId, ProjectionBudget.Table budget) {
        CompiledLootTable compiled = this.compiledTables.get(tableId);
        if (compiled == null) {
            return null;
        }
        return project(compiled, budget);
    }

    private StaticTableProjection project(CompiledLootTable compiled, ProjectionBudget.Table budget) {
        ProjectionWalk walk = new ProjectionWalk(compiled.id(), budget);
        LootFunctionDescriptions.withPreviewContext(this.previewContext,
                () -> LootFunctionDescriptions.withConditionOps(this.lootOps, this.conditionDescriptions, () -> {
                    expand(compiled, List.of(), List.of(), Route.begin(null), false, List.of(), 0, walk);
                    return null;
                }));
        List<ItemDefinition> definitions = walk.items.values().stream()
                .map(ItemDefinitionAccumulator::build)
                .sorted(Comparator.comparing((ItemDefinition definition) -> definition.id().toString())
                        .thenComparing(definition -> definition.signature().toStoredKey()))
                .toList();
        ProjectionCoverage coverage = this.inputCoverage.getOrDefault(compiled.id(), ProjectionCoverage.COMPLETE)
                .merge(new ProjectionCoverage(walk.gaps)).merge(budget.coverage());
        return new StaticTableProjection(compiled.declaredType(), definitions, walk.foldedItems, walk.entrances, coverage);
    }

    // 先为本事件的继承链计费，再按编译产物的出现顺序处理。
    private void expand(CompiledLootTable table, List<LootConditionInfo> incomingConditions,
                        List<JsonElement> incomingFunctions, Route<ResourceLocation> route,
                        boolean incomingLuckAffected, List<LuckSpec> incomingLuckSpecs, int depth,
                        ProjectionWalk walk) {
        for (CompiledLootTable.Event event : table.events()) {
            if (!walk.budget.spend(Stage.VISIT, 1)) return;
            long inherited = (long) incomingConditions.size() + incomingFunctions.size() + incomingLuckSpecs.size()
                    + event.inheritedConditions().size() + event.inheritedFunctions().size()
                    + event.inheritedLuckSpecs().size() + 1;
            boolean luckAffected = incomingLuckAffected || event.luckAffected();
            switch (event) {
                case CompiledLootTable.ItemPath itemPath -> {
                    if (!walk.budget.spend(Stage.COPY, inherited + itemPath.entryFunctions().size()
                            + itemPath.entryConditions().size())) return;
                    if (!walk.budget.spend(Stage.OUTPUT, 2L + incomingFunctions.size()
                            + itemPath.entryFunctions().size() + itemPath.inheritedFunctions().size())) return;
                    resolveItem(itemPath, incomingConditions, incomingFunctions, route, luckAffected,
                            appendLuck(incomingLuckSpecs, itemPath), walk);
                }
                case CompiledLootTable.ReferenceSite site -> expandReferenceSite(table.id(), site, incomingConditions,
                        incomingFunctions, route, luckAffected, incomingLuckSpecs, depth + 1, inherited, walk);
            }
        }
    }

    private void expandReferenceSite(ResourceLocation source, CompiledLootTable.ReferenceSite site,
                                     List<LootConditionInfo> incomingConditions,
                                     List<JsonElement> incomingFunctions,
                                     Route<ResourceLocation> route,
                                     boolean luckAffected, List<LuckSpec> incomingLuckSpecs,
                                     int depth, long inherited, ProjectionWalk walk) {
        ResourceLocation target = site.target();
        if (this.excludedReferences.contains(target)) return;
        if (walk.active.contains(target)) {
            walk.gaps.add(Gap.CYCLIC_REFERENCE);
            return;
        }
        CompiledLootTable child = this.compiledTables.get(target);
        if (child == null) {
            ProjectionCoverage known = inputCoverage.get(target);
            if (known == null) {
                walk.gaps.add(Gap.MISSING_REFERENCE);
            } else {
                walk.gaps.addAll(known.gaps());
            }
            return;
        }

        var next = this.topology.followNative(route, source, target);
        boolean reachesChild = route.open() && next.child() != null;
        boolean withinDepth = walk.budget.enterReference(depth);
        if (!withinDepth && !reachesChild) return;
        if (!walk.budget.spend(Stage.COPY, inherited + site.siteConditions().size() + site.siteFunctions().size())) return;
        List<LootConditionInfo> conditions = LootParseUtil.appendConditions(
                LootParseUtil.appendConditions(incomingConditions, site.inheritedConditions()), site.siteConditions());
        var luckSpecs = appendLuck(incomingLuckSpecs, site);
        if (reachesChild && (walk.entranceTargets.add(target)
                || walk.budget.spendExtraPath(1L + conditions.size() + luckSpecs.size()))) {
            if (!walk.budget.spend(Stage.OUTPUT, 1)) return;
            walk.entrances.add(new StaticTableProjection.ChildEntrance(target, conditions,
                    LuckGateAnalysis.analyzePath(luckSpecs),
                    luckAffected || luckSpecs.stream().anyMatch(spec -> !spec.luckNeutral())));
        }
        if (!withinDepth) return;

        ReferencePath path = new ReferencePath(target, next, conditions,
                concatFunctions(site.siteFunctions(), site.inheritedFunctions(), incomingFunctions),
                luckAffected, luckSpecs);
        if (!walk.expanded.add(path)) return;
        walk.active.add(target);
        try {
            expand(child, path.conditions(), path.functions(), path.route(),
                    path.luckAffected(), path.luckSpecs(), depth, walk);
        } finally {
            walk.active.remove(target);
        }
    }

    // 共享子表仅在第一跳及全部继承上下文相同时复用一次展开。
    private record ReferencePath(ResourceLocation table, Route<ResourceLocation> route,
                                 List<LootConditionInfo> conditions, List<JsonElement> functions,
                                 boolean luckAffected, List<LuckSpec> luckSpecs) {}

    private static final class ProjectionWalk {
        private final Set<ResourceLocation> active = new HashSet<>();
        private final Set<ReferencePath> expanded = new HashSet<>();
        private final Map<String, ItemDefinitionAccumulator> items = new LinkedHashMap<>();
        private final Set<ResourceLocation> foldedItems = new HashSet<>();
        private final List<StaticTableProjection.ChildEntrance> entrances = new ArrayList<>();

        private final Set<ResourceLocation> entranceTargets = new HashSet<>();
        private final EnumSet<Gap> gaps = EnumSet.noneOf(Gap.class);
        private final ProjectionBudget.Table budget;

        private ProjectionWalk(ResourceLocation root, ProjectionBudget.Table budget) {
            this.active.add(root);
            this.budget = budget;
        }
    }

    // ==================== 单条物品路径的解析 ====================

    // 函数链拼接顺序与条件继承顺序是签名兼容的组成部分，本方法的求值次序需与解析路径逐条一致
    private void resolveItem(CompiledLootTable.ItemPath path, List<LootConditionInfo> incomingConditions,
                             List<JsonElement> incomingFunctions, Route<ResourceLocation> route,
                             boolean luckAffected, List<LuckSpec> luckSpecs,
                             ProjectionWalk walk) {
        List<LootConditionInfo> entryConditions = path.entryConditions();
        List<JsonElement> functions = concatFunctions(path.entryFunctions(), path.inheritedFunctions(),
                incomingFunctions);

        ItemStack previewStack = new ItemStack(BuiltInRegistries.ITEM.get(path.itemId()));
        LootResultSignature signature = LootResultSignature.plain(path.itemId());
        // 掉落条件和数量变化不改变结果身份；未能预览的组件或身份变化才需要近似签名。
        boolean signatureUncertain = false;
        UncertaintyLevel functionUncertainty = UncertaintyLevel.NONE;
        // 描述与预览解耦：只要解码成功就保留结构化描述，预览失败只额外提升不确定性（F02）
        List<LootFunctionInfo> resolvedFunctions = new ArrayList<>();
        List<Component> functionHints = new ArrayList<>();

        for (JsonElement rawFunction : functions) {
            JsonObject functionObject = LootFunctionDescriptions.normalizeSource(rawFunction);
            if (functionObject == null) {
                // 既不是对象也不是数组：连类型都取不到，按未知函数降级
                signatureUncertain = true;
                functionUncertainty = UncertaintyLevel.RUNTIME;
                resolvedFunctions.add(LootFunctionDescriptions.unresolved(null, null));
                functionHints.add(unknownFunctionHint(null));
                continue;
            }

            // 函数自身的条件原位保存到对应函数节点，绝不并入物品生成条件（F04）
            List<LootConditionInfo> functionConditions =
                    LootParseUtil.parseConditions(functionObject, this.lootOps, this.conditionDescriptions);

            // 使用原版 Codec 解析 function
            var decodeResult = LootItemFunctions.TYPED_CODEC.parse(this.lootOps, functionObject);
            LootItemFunction function = decodeResult.result().orElse(null);
            if (function == null) {
                signatureUncertain = true;
                functionUncertainty = UncertaintyLevel.RUNTIME;
                ResourceLocation failedId = LootParseUtil.extractTypeId(functionObject, "function");
                resolvedFunctions.add(withFunctionConditions(
                        LootFunctionDescriptions.unresolved(failedId, null), functionConditions));
                functionHints.add(unknownFunctionHint(failedId));
                Constants.LOG.warn(Constants.LOG_TAG + "Failed to decode loot function: function={}, error={}",
                        failedId, decodeResult.error().map(Object::toString).orElse("unknown"));
                continue;
            }

            ResourceLocation functionId = BuiltInRegistries.LOOT_FUNCTION_TYPE.getKey(function.getType());
            // 描述走统一入口，替代各 handler 直接给摘要；预览成功与否都保留描述
            LootFunctionInfo described = withFunctionConditions(
                    LootFunctionDescriptions.describe(functionId, function, functionObject), functionConditions);
            described = described.semantics().proveNoOp(described, previewStack, resolvedFunctions);
            if (described.semantics().displayNoOp()) {
                resolvedFunctions.add(described);
                continue;
            }
            resolvedFunctions.add(described);
            // 描述与预览解耦：预览成功也保留描述，提示因此不再只覆盖"求值失败"的那些函数（F02）
            addDescriptionHint(functionHints, described);

            LootFunctionHandler handler = LootFunctionHandlers.get(functionId);

            if (handler == null) {
                // 未知 function：标记为条件 + 近似签名
                signatureUncertain = true;
                functionUncertainty = UncertaintyLevel.RUNTIME;
                functionHints.add(unknownFunctionHint(functionId));
                if (signature.type() == LootResultSignature.SignatureType.PLAIN) {
                    String functionName = functionId != null ? functionId.toString() : "unknown";
                    signature = LootResultSignature.approximateItemOnly(
                            currentItemId(previewStack), "unknown_function:" + functionName);
                }
                continue;
            }

            try {
                if (!functionConditions.isEmpty()) {
                    // 函数条件无法在静态层证明：不预览，但描述与不确定性都要保留。
                    // 可选数量变化沿用结果身份；可选组件和变换则保守使用近似签名。
                    functionUncertainty = stronger(functionUncertainty, described.semantics().failureUncertainty());
                    if (described.semantics().affectsIdentity()) {
                        signatureUncertain = true;
                    }
                    continue;
                }
                var preview = handler.preview();
                FunctionPreviewResult result = preview == null ? FunctionPreviewResult.Unsupported.INSTANCE
                        : preview.apply(previewStack.copy(), function, described);
                switch (result) {
                    case FunctionPreviewResult.Applied(var stack) -> previewStack = stack;
                    case FunctionPreviewResult.NeedsContext(var uncertainty) -> {
                        signatureUncertain |= described.semantics().affectsIdentity();
                        functionUncertainty = stronger(functionUncertainty, uncertainty);
                    }
                    case FunctionPreviewResult.Unsupported ignored -> {
                        signatureUncertain |= described.semantics().affectsIdentity();
                        functionUncertainty = stronger(functionUncertainty, described.semantics().failureUncertainty());
                    }
                }
                if (preview != null) {
                    LootResultSignature derived = preview.deriveSignature(previewStack, currentItemId(previewStack));
                    if (derived != null) signature = derived;
                }
                if (described.semantics().uncertainty() != UncertaintyLevel.NONE) {
                    signatureUncertain |= described.semantics().affectsIdentity();
                    functionUncertainty = stronger(functionUncertainty, described.semantics().failureUncertainty());
                }
            } catch (RuntimeException exception) {
                signatureUncertain = true;
                functionUncertainty = UncertaintyLevel.RUNTIME;
                functionHints.add(unknownFunctionHint(functionId));
                if (signature.type() == LootResultSignature.SignatureType.PLAIN) {
                    String functionName = functionId != null ? functionId.toString() : "unknown";
                    signature = LootResultSignature.approximateItemOnly(
                            currentItemId(previewStack), "handler_error:" + functionName);
                }
                Constants.LOG.warn(Constants.LOG_TAG + "Failed to apply loot function handler: function={}", functionId, exception);
            }
        }

        if (!signatureUncertain && signature.type() == LootResultSignature.SignatureType.PLAIN
                && !previewStack.getComponentsPatch().isEmpty()) {
            signature = LootResultSignature.componentExact(previewStack, this.signatureExclusions);
            if (signature.type() == LootResultSignature.SignatureType.PLAIN) {
                walk.foldedItems.add(signature.itemId());
            }
        } else if (signatureUncertain && signature.type() == LootResultSignature.SignatureType.PLAIN) {
            signature = LootResultSignature.approximateItemOnly(currentItemId(previewStack), "function");
        }
        signature = this.signatureExclusions.normalize(signature);

        // 未知处理器的回退仍保持运行时不确定性。
        if (signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY
                && !"function".equals(signature.data())) {
            functionUncertainty = UncertaintyLevel.RUNTIME;
        }
        String signatureKey = signature.toStoredKey();
        ItemDefinitionAccumulator existing = walk.items.get(signatureKey);
        if (existing != null && existing.hasPathFrom(route.child(), route.inlineSource())
                && !walk.budget.spendExtraPath(1L + entryConditions.size() + incomingConditions.size()
                        + path.inheritedConditions().size() + resolvedFunctions.size() + luckSpecs.size())) return;

        Component displayName = this.signatureExclusions.itemIds().contains(signature.itemId())
                ? previewStack.getItem().getDescription() : resolveItemDisplayName(previewStack);
        // 提示由结构化描述派生：附魔通用摘要保留为前置摘要，但**不再覆盖**参数描述（F02/D15）
        Component tooltipHint;
        if (signature.isEnchantedVariant() || !functionHints.isEmpty()) {
            List<Component> hints = new ArrayList<>(functionHints.size() + 1);
            if (signature.isEnchantedVariant()) {
                hints.add(Component.translatable(ENCHANTED_HINT_KEY));
            }
            hints.addAll(functionHints);
            tooltipHint = joinFunctionHints(hints);
        } else {
            tooltipHint = resolveItemTooltipHint(signatureUncertain);
        }

        List<LootConditionInfo> inheritedConditions =
                LootParseUtil.appendConditions(incomingConditions, path.inheritedConditions());
        ResolvedEntry resolved = new ResolvedEntry(currentItemId(previewStack), displayName, tooltipHint,
                signature, List.copyOf(entryConditions), List.copyOf(resolvedFunctions));
        ItemDefinitionAccumulator accumulator = walk.items.computeIfAbsent(signatureKey,
                ignored -> new ItemDefinitionAccumulator(resolved.itemId(), resolved.displayName(),
                        resolved.tooltipHint(), resolved.signature()));
        accumulator.merge(resolved.displayName(), resolved.tooltipHint(), new LootAcquisitionPath(
                route.child(), path.sourceItemTag(), resolved.conditions(), inheritedConditions,
                functionUncertainty, luckAffected, luckGate(path, luckSpecs), luckSpecs, resolved.functions(), route.inlineSource(), true, null));
    }

    // 函数自身条件原位保存到对应函数节点；描述通道已给出条件时以它为准，避免出现两份条件来源
    private static LootFunctionInfo withFunctionConditions(LootFunctionInfo info,
                                                          List<LootConditionInfo> conditions) {
        if (conditions.isEmpty() || !info.conditions().isEmpty()) {
            return info;
        }
        return info.withConditions(conditions);
    }

    // 展示提示只由结构化描述派生，未解析规则使用统一提示。
    private static void addDescriptionHint(List<Component> hints, LootFunctionInfo info) {
        if (info.fidelity() != FunctionFidelity.UNRESOLVED) {
            hints.add(info.description());
        }
    }

    // 每一层引用的权重和抽取次数都影响整条路径；联合推荐不能只检查叶子。
    private static List<LuckSpec> appendLuck(List<LuckSpec> parents, CompiledLootTable.Event event) {
        List<LuckSpec> result = new ArrayList<>(parents);
        result.addAll(event.inheritedLuckSpecs());
        result.add(event.luckSpec());
        return List.copyOf(result);
    }

    // 逐路径最小幸运门槛（决策 34）。合并整条引用链上所有祖先池与父级引用位置的 LuckSpec：
    // 若任意父级池权重需幸运解锁或依赖 rolls == 0 的 bonus_rolls 才能运行，整条路径均受其限制，
    // 同时保留叶子条目自身的 bonusRollsGate。
    private static LuckGate luckGate(CompiledLootTable.ItemPath path, List<LuckSpec> luckSpecs) {
        LuckGate gate = LuckGateAnalysis.analyzeMergedPath(path.luckSpec(), luckSpecs);
        return gate.isEmpty() ? null : gate;
    }

    // 多个函数取最保守等级，不能让后续的纯数量函数覆盖前面的未知效果。
    private static UncertaintyLevel stronger(UncertaintyLevel first, UncertaintyLevel second) {
        return first.ordinal() >= second.ordinal() ? first : second;
    }

    /**
     * 单条物品路径的静态求值结果——打包成不可变记录，便于在累加器 lambda 中安全引用。
     * <p>
     * {@code conditions} 只含**物品条目自身**的条件（F04）；函数自身的条件在
     * {@code functions} 各自的节点上。{@code functions} 是这条路径声明的有序函数树，
     * 随获取路径进入目录，供展示"生成规则"。
     */
    private record ResolvedEntry(ResourceLocation itemId, Component displayName,
                                 @Nullable Component tooltipHint, LootResultSignature signature,
                                 List<LootConditionInfo> conditions,
                                 List<LootFunctionInfo> functions) {
        private ResolvedEntry {
            conditions = List.copyOf(conditions);
            functions = List.copyOf(functions);
        }
    }

    // ==================== 工具方法 ====================

    // 按"本事件自身 → 本表内已继承 → 上层传入"的顺序拼接函数链；全空时直接返回上层列表
    private static List<JsonElement> concatFunctions(List<JsonElement> own, List<JsonElement> localInherited,
                                                     List<JsonElement> incoming) {
        if (own.isEmpty() && localInherited.isEmpty()) {
            return incoming;
        }
        if (incoming.isEmpty() && localInherited.isEmpty()) {
            return own;
        }
        if (incoming.isEmpty() && own.isEmpty()) {
            return localInherited;
        }
        List<JsonElement> functions = new ArrayList<>(own.size() + localInherited.size() + incoming.size());
        functions.addAll(own);
        functions.addAll(localInherited);
        functions.addAll(incoming);
        return List.copyOf(functions);
    }

    private static ResourceLocation currentItemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem());
    }

    private static Component resolveItemDisplayName(ItemStack previewStack) {
        return previewStack.isEmpty()
                ? Component.translatable("screen.unsuspiciousblock.archaeology_journal.unknown_entry")
                : previewStack.getHoverName().copy();
    }

    @Nullable
    private static Component resolveItemTooltipHint(boolean showApproximate) {
        return showApproximate ? Component.translatable(APPROXIMATE_HINT_KEY) : null;
    }

    // 将多个 function hint 拼接为单个 Component，用中文逗号分隔
    private static Component joinFunctionHints(List<Component> hints) {
        if (hints.isEmpty()) return Component.empty();
        var result = Component.empty().append(hints.getFirst());
        for (int i = 1; i < hints.size(); i++) {
            result.append(Component.translatable("screen.unsuspiciousblock.archaeology_journal.item_hint.separator"))
                    .append(hints.get(i));
        }
        return result;
    }

    private static Component unknownFunctionHint(@Nullable ResourceLocation functionId) {
        return Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.item_hint.unknown_function",
                functionId != null ? functionId.toString() : "?");
    }
}
