package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable.Event;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable.EventContext;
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
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionBudget.Stage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ProjectionCoverage.Gap;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 沿生效原生引用链接局部编译产物，并在预算内生成目录候选与获取路径。
 * 首个保留子表确定路径归属。条件与幸运参数从外向内累积，函数从叶子开始向外执行。
 */
public final class LootTableProjector {
    private static final String ENCHANTED_HINT_KEY = "screen.unsuspiciousblock.archaeology_journal.item_hint.enchanted";
    private static final String APPROXIMATE_HINT_KEY = "screen.unsuspiciousblock.archaeology_journal.item_hint.approximate";

    private final Map<ResourceLocation, CompiledLootTable> compiledTables;
    private final Map<LootCallSite, CompiledLootTable> referenceTargets = new HashMap<>();
    private final Map<JsonElement, FunctionMetadata> functionMetadata = new IdentityHashMap<>();
    private final LootTableSourceSnapshot sources;
    private final Set<ResourceLocation> excludedReferences;
    private final Map<ResourceLocation, ProjectionCoverage> inputCoverage;
    private final CatalogTopology topology;
    private final DynamicOps<JsonElement> lootOps;
    private final LootConditionDescriptions conditionDescriptions;
    private final LootSignaturePolicy signatureExclusions;
    @Nullable
    private final LootFunctionPreviewContext previewContext;

    /** 将当代的具名调用位点与可投影的目标表链接一次。 */
    public LootTableProjector(LootTableSourceSnapshot sources,
                              Map<ResourceLocation, CompiledLootTable> compiledTables,
                              Set<ResourceLocation> excludedReferences,
                              Map<ResourceLocation, ProjectionCoverage> inputCoverage,
                              CatalogTopology topology,
                              HolderLookup.Provider registries,
                              @Nullable LootFunctionPreviewContext previewContext,
                              LootSignaturePolicy signatureExclusions, LootConditionDescriptions conditionDescriptions) {
        this.sources = sources;
        this.compiledTables = Map.copyOf(compiledTables);
        this.excludedReferences = Set.copyOf(excludedReferences);
        this.inputCoverage = Map.copyOf(inputCoverage);
        this.topology = topology;
        this.lootOps = RegistryOps.create(JsonOps.INSTANCE, registries);
        this.previewContext = previewContext;
        this.signatureExclusions = signatureExclusions;
        this.conditionDescriptions = conditionDescriptions;
        for (CompiledLootTable table : this.compiledTables.values()) {
            for (Event event : table.events()) {
                if (event instanceof CompiledLootTable.ReferenceSite site) {
                    LootCallSite call = site.call();
                    CompiledLootTable child = this.compiledTables.get(call.target());
                    if (child != null && !this.excludedReferences.contains(call.target())) {
                        this.referenceTargets.put(call, child);
                    }
                }
            }
        }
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
                    expand(compiled, walk);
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

    private void expand(CompiledLootTable table, ProjectionWalk walk) {
        ArrayDeque<Frame> frames = new ArrayDeque<>();
        frames.push(new Frame(table.id(), table.events().iterator(), null, Route.begin(null), 0));
        while (!frames.isEmpty() && !walk.budget.stopped()) {
            Frame frame = frames.peek();
            if (!frame.events().hasNext()) {
                walk.active.remove(frames.pop().table());
                continue;
            }
            if (!walk.budget.spend(Stage.VISIT, 1)) return;
            Event event = frame.events().next();
            PathContext path = new PathContext(frame.context(), event.context());
            switch (event) {
                case CompiledLootTable.ItemPath item ->
                        projectItem(item.itemId(), null, path, frame.route(), walk);
                case CompiledLootTable.TagPath tag -> {
                    var members = this.sources.tagMembers(tag.tag()).iterator();
                    while (members.hasNext()) {
                        if (!walk.budget.spend(Stage.VISIT, 1)) return;
                        var item = members.next().value();
                        if (item != Items.AIR) {
                            projectItem(BuiltInRegistries.ITEM.getKey(item), tag.tag().location(), path, frame.route(), walk);
                        }
                    }
                }
                case CompiledLootTable.ReferenceSite site -> {
                    Frame child = follow(site.call(), path, frame, walk);
                    if (child != null) frames.push(child);
                }
            }
        }
    }

    private @Nullable Frame follow(LootCallSite call, PathContext path, Frame frame, ProjectionWalk walk) {
        ResourceLocation target = call.target();
        if (this.excludedReferences.contains(target)) return null;
        if (walk.active.contains(target)) {
            walk.gaps.add(Gap.CYCLIC_REFERENCE);
            return null;
        }
        CompiledLootTable child = this.referenceTargets.get(call);
        if (child == null) {
            ProjectionCoverage known = this.inputCoverage.get(target);
            if (known == null) {
                walk.gaps.add(Gap.MISSING_REFERENCE);
            } else {
                walk.gaps.addAll(known.gaps());
            }
            return null;
        }

        Route<ResourceLocation> route = this.topology.followNative(frame.route(), call.source(), target);
        int depth = frame.depth() + 1;
        boolean withinDepth = walk.budget.enterReference(depth);
        if (frame.route().open() && route.child() != null) {
            long size = 1L + path.conditionCount + path.luckCount;
            boolean keep = walk.entranceTargets.add(target) || walk.budget.spendExtraPath(size);
            if (keep && walk.budget.spend(Stage.COPY, size) && walk.budget.spend(Stage.OUTPUT, 1)) {
                List<LuckSpec> luckSpecs = path.luckSpecs();
                walk.entrances.add(new StaticTableProjection.ChildEntrance(target,
                        path.conditions(path.local.conditions()), LuckGateAnalysis.analyzePath(luckSpecs),
                        path.luckAffected || luckSpecs.stream().anyMatch(spec -> !spec.luckNeutral())));
            }
        }
        if (!withinDepth || walk.budget.stopped()) return null;

        walk.active.add(target);
        return new Frame(target, child.events().iterator(), path, route, depth);
    }

    private record Frame(ResourceLocation table, Iterator<Event> events, @Nullable PathContext context,
                         Route<ResourceLocation> route, int depth) {}

    // 引用只保留本地片段和父路径，预算获准后再拼接输出所需的序列。
    private static final class PathContext {
        private final @Nullable PathContext parent;
        private final EventContext local;
        private final int conditionCount;
        private final int functionCount;
        private final int luckCount;
        private final boolean luckAffected;

        private PathContext(@Nullable PathContext parent, EventContext local) {
            this.parent = parent;
            this.local = local;
            this.conditionCount = local.inheritedConditions().size() + local.conditions().size()
                    + (parent == null ? 0 : parent.conditionCount);
            this.functionCount = local.functions().size() + local.inheritedFunctions().size()
                    + (parent == null ? 0 : parent.functionCount);
            this.luckCount = local.inheritedLuckSpecs().size() + 1 + (parent == null ? 0 : parent.luckCount);
            this.luckAffected = local.luckAffected() || parent != null && parent.luckAffected;
        }

        private List<LootConditionInfo> conditions(List<LootConditionInfo> own) {
            List<LootConditionInfo> conditions = new ArrayList<>(this.conditionCount);
            conditions.addAll(own.reversed());
            conditions.addAll(this.local.inheritedConditions().reversed());
            for (PathContext path = this.parent; path != null; path = path.parent) {
                conditions.addAll(path.local.conditions().reversed());
                conditions.addAll(path.local.inheritedConditions().reversed());
            }
            Collections.reverse(conditions);
            return conditions;
        }

        private List<JsonElement> functions() {
            if (this.functionCount == 0) return List.of();
            List<JsonElement> functions = new ArrayList<>(this.functionCount);
            for (PathContext path = this; path != null; path = path.parent) {
                functions.addAll(path.local.functions());
                functions.addAll(path.local.inheritedFunctions());
            }
            return functions;
        }

        private List<LuckSpec> luckSpecs() {
            List<LuckSpec> specs = new ArrayList<>(this.luckCount);
            for (PathContext path = this; path != null; path = path.parent) {
                specs.add(path.local.luckSpec());
                specs.addAll(path.local.inheritedLuckSpecs().reversed());
            }
            Collections.reverse(specs);
            return specs;
        }
    }

    private static final class ProjectionWalk {
        private final Set<ResourceLocation> active = new HashSet<>();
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

    private void projectItem(ResourceLocation itemId, @Nullable ResourceLocation itemTag, PathContext path,
                             Route<ResourceLocation> route, ProjectionWalk walk) {
        if (!walk.budget.spend(Stage.COPY, 1L + path.functionCount + path.luckCount)) return;
        if (!walk.budget.spend(Stage.OUTPUT, 2L + path.functionCount)) return;

        ItemStack previewStack = new ItemStack(BuiltInRegistries.ITEM.get(itemId));
        LootResultSignature signature = LootResultSignature.plain(itemId);
        // 掉落条件和数量变化不改变结果身份；未能预览的组件或身份变化才需要近似签名。
        boolean signatureUncertain = false;
        UncertaintyLevel functionUncertainty = UncertaintyLevel.NONE;
        // 描述与预览解耦：只要解码成功就保留结构化描述，预览失败只额外提升不确定性（F02）
        List<LootFunctionInfo> resolvedFunctions = new ArrayList<>();
        List<Component> functionHints = new ArrayList<>();

        for (JsonElement rawFunction : path.functions()) {
            FunctionMetadata meta = this.functionMetadata.computeIfAbsent(rawFunction, this::describeFunction);
            LootItemFunction function = meta.function();
            ResourceLocation functionId = meta.id();
            LootFunctionInfo described = meta.description();
            if (function == null) {
                signatureUncertain = true;
                functionUncertainty = UncertaintyLevel.RUNTIME;
                resolvedFunctions.add(described);
                functionHints.add(unknownFunctionHint(functionId));
                continue;
            }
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
                if (meta.conditional()) {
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
            signature = LootResultSignature.componentExact(previewStack, this.signatureExclusions, this.lootOps);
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
        long pathSize = 1L + path.conditionCount + resolvedFunctions.size() + path.luckCount;
        if (existing != null && existing.hasPathFrom(route.child(), route.inlineSource())
                && !walk.budget.spendExtraPath(pathSize)) return;
        if (!walk.budget.spend(Stage.COPY, path.conditionCount)) return;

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

        ResourceLocation resolvedItemId = currentItemId(previewStack);
        List<LuckSpec> luckSpecs = path.luckSpecs();
        LootResultSignature resolvedSignature = signature;
        ItemDefinitionAccumulator accumulator = walk.items.computeIfAbsent(signatureKey,
                ignored -> new ItemDefinitionAccumulator(resolvedItemId, displayName, tooltipHint, resolvedSignature));
        accumulator.merge(displayName, tooltipHint, new LootAcquisitionPath(
                route.child(), itemTag, path.local.conditions(), path.conditions(List.of()),
                functionUncertainty, path.luckAffected, luckGate(path.local.luckSpec(), luckSpecs),
                luckSpecs, resolvedFunctions, route.inlineSource(), true, null), this.lootOps);
    }

    // 描述依赖本次构建的注册表与条件处理器。无效果证明与预览仍读取每条路径的当前栈。
    private FunctionMetadata describeFunction(JsonElement raw) {
        JsonObject source = LootFunctionDescriptions.normalizeSource(raw);
        if (source == null) {
            return new FunctionMetadata(null, null, LootFunctionDescriptions.unresolved(null, null), false);
        }
        List<LootConditionInfo> conditions = LootParseUtil.parseConditions(source, this.lootOps, this.conditionDescriptions);
        var decoded = LootItemFunctions.TYPED_CODEC.parse(this.lootOps, source);
        LootItemFunction function = decoded.result().orElse(null);
        if (function == null) {
            ResourceLocation id = LootParseUtil.extractTypeId(source, "function");
            Constants.LOG.warn(Constants.LOG_TAG + "Failed to decode loot function: function={}, error={}",
                    id, decoded.error().map(Object::toString).orElse("unknown"));
            return new FunctionMetadata(null, id,
                    withFunctionConditions(LootFunctionDescriptions.unresolved(id, null), conditions), !conditions.isEmpty());
        }

        ResourceLocation id = BuiltInRegistries.LOOT_FUNCTION_TYPE.getKey(function.getType());
        LootFunctionInfo description = withFunctionConditions(
                LootFunctionDescriptions.describe(id, function, source), conditions);
        return new FunctionMetadata(function, id, description, !conditions.isEmpty());
    }

    private record FunctionMetadata(@Nullable LootItemFunction function, @Nullable ResourceLocation id,
                                    LootFunctionInfo description, boolean conditional) {}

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

    private static @Nullable LuckGate luckGate(LuckSpec local, List<LuckSpec> luckSpecs) {
        LuckGate gate = LuckGateAnalysis.analyzeMergedPath(local, luckSpecs);
        return gate.isEmpty() ? null : gate;
    }

    // 多个函数取最保守等级，不能让后续的纯数量函数覆盖前面的未知效果。
    private static UncertaintyLevel stronger(UncertaintyLevel first, UncertaintyLevel second) {
        return first.ordinal() >= second.ordinal() ? first : second;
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
