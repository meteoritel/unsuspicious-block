package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import java.util.Objects;
import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionEffectKind;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionFidelity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootPathQuantity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckSpec;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 战利品表目录数据记录——TableDefinition 与 ItemDefinition 为跨模块共享的基础类型，
 * 供 journal、network、client、command 等包统一引用。
 */
public final class LootTableCatalog {

    private LootTableCatalog() {
    }

    /** 战利品表定义 */
    public record TableDefinition(ResourceLocation id, Component displayName, String type,
                                  List<ItemDefinition> items, EvaluationStatus evaluationStatus,
                                  List<ResourceLocation> childTables,
                                  List<ChildTableProbability> childTableProbabilities, ProjectionCoverage projectionCoverage,
                                  boolean possibleUnlisted,
                                  Map<String, Probability> sourceGroups, ModifierNotice.Summary modifierNotices) {
        public TableDefinition {
            items = List.copyOf(items);
            childTables = List.copyOf(childTables);
            childTableProbabilities = List.copyOf(childTableProbabilities);
            sourceGroups = Map.copyOf(sourceGroups);
        }


        /**
         * 保留静态候选、路径和条件，使用指定原因表达缺少测量的条目。
         */
        public TableDefinition withEvaluationStatus(EvaluationStatus status, UnknownReason reason) {
            Probability unknown = Probability.unknown(reason);
            List<ItemDefinition> items = this.items.stream()
                    .map(item -> new ItemDefinition(item.id(), item.displayName(), item.tooltipHint(),
                            unknown, item.signature(), item.acquisitionPaths(), item.origins()))
                    .toList();
            List<ChildTableProbability> children = this.childTableProbabilities.stream()
                    .map(child -> new ChildTableProbability(child.tableId(), unknown, child.conditions(), List.of()))
                    .toList();
            Map<String, Probability> groups = new LinkedHashMap<>();
            this.sourceGroups.keySet().forEach(source -> groups.put(source, unknown));
            return new TableDefinition(this.id, this.displayName, this.type, items, status, this.childTables, children,
                    this.projectionCoverage, this.possibleUnlisted, groups, this.modifierNotices);
        }
    }

    /** 目录分类定义——由服务端 Data Pack 加载并同步给客户端。 */
    public record CatalogCategoryDefinition(ResourceLocation id, String translationKey, String fallbackName,
                                            String descriptionKey, String descriptionFallback,
                                            ResourceLocation iconItem, int order) {
    }

    /** 目录层级与分类元数据。 */
    public record CatalogStructure(List<CatalogCategoryDefinition> categories,
                                   Map<ResourceLocation, ResourceLocation> rootCategories) {
        public CatalogStructure {
            categories = List.copyOf(categories);
            rootCategories = Map.copyOf(rootCategories);
        }

        public static CatalogStructure empty() {
            return new CatalogStructure(List.of(), Map.of());
        }
    }

    /**
     * 单个物品结果的获取路径。
     * sourceItemTag 标识该路径是否由物品 tag 展开，entryConditions 属于物品条目本身，
     * inheritedConditions 来自 pool、组合 entry 或战利品表引用；functionUncertainty 单独描述函数求值的不确定性。
     * <p>
     * luckGate 是这条路径的**逐路径最小幸运门槛**（由 {@code LuckGateAnalysis} 在投影期从条目与池的
     * weight/quality/rolls/bonus_rolls 推出）。它按路径分别保留而不是取多路径的最小值：合并后的数字
     * 无法指回是哪条路径需要它（决策 34）。为 {@code null} 表示该路径与幸运无关。
     * <p>
     * functions 是这条路径**声明**的有序函数树（规划 §4.2）。它是规则描述，不是执行次数；
     * 函数自身的条件保存在各自节点内，绝不并入 entryConditions（F04：函数不执行通常不代表原物品不掉落）。
     * 它参与路径相等性——条件相同、函数不同的两条路径必须分别保留。
     */
    public record LootAcquisitionPath(@Nullable ResourceLocation sourceChildTable,
                                      @Nullable ResourceLocation sourceItemTag,
                                      List<LootConditionInfo> entryConditions,
                                      List<LootConditionInfo> inheritedConditions,
                                      LootConditionHandler.UncertaintyLevel functionUncertainty,
                                      boolean luckAffected,
                                      @Nullable LuckGate luckGate, List<LuckSpec> luckRequirements,
                                      List<LootFunctionInfo> functions, @Nullable String inlineSource,
                                      boolean countsForCompletion, @Nullable String modifierSource,
                                      @Nullable LootPathQuantity quantity) {
        public LootAcquisitionPath {
            entryConditions = NormalizedRulePool.freeze(entryConditions);
            inheritedConditions = NormalizedRulePool.freeze(inheritedConditions);
            luckRequirements = List.copyOf(luckRequirements);
            // 函数树纳入相等性与去重：条件相同、函数不同的路径不得被合并
            functions = NormalizedRulePool.freeze(functions);
        }

        /** 获取路径的保序去重键，条件按语义或有效出处比较。 */
        public Identity identity() {
            return new Identity(sourceChildTable, sourceItemTag, inlineSource, modifierSource, countsForCompletion,
                    identities(entryConditions), identities(inheritedConditions), functionUncertainty,
                    luckAffected, luckGate, luckRequirements, functions.stream().map(FunctionIdentity::of).toList(), quantity);
        }

        private static List<ConditionIdentity> identities(List<LootConditionInfo> conditions) {
            return conditions.stream().map(LootConditionInfo::identity).toList();
        }

        /** 静态投影和注入展开共用的路径等价性。 */
        public record Identity(@Nullable ResourceLocation child, @Nullable ResourceLocation tag, @Nullable String origin,
                               @Nullable String modifierSource,
                               boolean countsForCompletion, List<ConditionIdentity> entry, List<ConditionIdentity> inherited,
                               LootConditionHandler.UncertaintyLevel uncertainty, boolean luckAffected,
                               @Nullable LuckGate gate, List<LuckSpec> luck, List<FunctionIdentity> functions,
                               @Nullable LootPathQuantity quantity) {}

        private record FunctionIdentity(ResourceLocation type, Component description, FunctionEffectKind effect,
                                        FunctionFidelity fidelity, List<ConditionIdentity> conditions,
                                        List<FunctionIdentity> children, Map<String, String> metadata,
                                        @Nullable LootFunctionInfo.StaticCount count) {
            private static FunctionIdentity of(LootFunctionInfo function) {
                return new FunctionIdentity(function.functionType(), function.description(), function.effect(),
                        function.fidelity(), identities(function.conditions()),
                        function.children().stream().map(FunctionIdentity::of).toList(), function.metadata(), function.staticCount());
            }
        }

        // 兼容既有调用方：不带函数树（该路径没有声明函数）
        public LootAcquisitionPath(@Nullable ResourceLocation sourceChildTable,
                                   @Nullable ResourceLocation sourceItemTag,
                                   List<LootConditionInfo> entryConditions,
                                   List<LootConditionInfo> inheritedConditions,
                                   LootConditionHandler.UncertaintyLevel functionUncertainty,
                                   boolean luckAffected, @Nullable LuckGate luckGate,
                                   List<LuckSpec> luckRequirements) {
            this(sourceChildTable, sourceItemTag, entryConditions, inheritedConditions,
                    functionUncertainty, luckAffected, luckGate, luckRequirements, List.of(), null, true, null, null);
        }

        // 完整数值约束只在服务端保留；网络读模型不参与证明。
        public LootAcquisitionPath(@Nullable ResourceLocation sourceChildTable,
                                   @Nullable ResourceLocation sourceItemTag,
                                   List<LootConditionInfo> entryConditions,
                                   List<LootConditionInfo> inheritedConditions,
                                   LootConditionHandler.UncertaintyLevel functionUncertainty,
                                   boolean luckAffected, @Nullable LuckGate luckGate) {
            this(sourceChildTable, sourceItemTag, entryConditions, inheritedConditions,
                    functionUncertainty, luckAffected, luckGate, List.of(), List.of(), null, true, null, null);
        }

        /** 未经投影器分析的路径保守标记；仅在条目签名近似时使用该兜底。 */
        public LootAcquisitionPath(@Nullable ResourceLocation sourceChildTable,
                                   @Nullable ResourceLocation sourceItemTag,
                                   List<LootConditionInfo> entryConditions,
                                   List<LootConditionInfo> inheritedConditions,
                                   LootConditionHandler.UncertaintyLevel functionUncertainty,
                                   boolean luckAffected) {
            this(sourceChildTable, sourceItemTag, entryConditions, inheritedConditions,
                    functionUncertainty, luckAffected, null);
        }

        public LootAcquisitionPath(@Nullable ResourceLocation sourceChildTable,
                                   @Nullable ResourceLocation sourceItemTag,
                                   List<LootConditionInfo> entryConditions,
                                   List<LootConditionInfo> inheritedConditions) {
            this(sourceChildTable, sourceItemTag, entryConditions, inheritedConditions,
                    LootConditionHandler.UncertaintyLevel.RUNTIME, false);
        }

        public LootAcquisitionPath(@Nullable ResourceLocation sourceChildTable,
                                   List<LootConditionInfo> entryConditions,
                                   List<LootConditionInfo> inheritedConditions) {
            this(sourceChildTable, null, entryConditions, inheritedConditions);
        }

        public boolean hasConditions() {
            return !this.entryConditions.isEmpty() || !this.inheritedConditions.isEmpty();
        }

        /** 玩家从父入口读取这条路径时，可直接定位父表里的产物。 */
        public LootAcquisitionPath atParent() {
            return new LootAcquisitionPath(null, sourceItemTag, entryConditions, inheritedConditions,
                    functionUncertainty, luckAffected, luckGate, luckRequirements, functions, inlineSource,
                    countsForCompletion, modifierSource, quantity);
        }

        /** 绑定控制此路径的修改器命名空间，保留原有展示位置。 */
        public LootAcquisitionPath withModifierSource(@Nullable String source) {
            return new LootAcquisitionPath(sourceChildTable, sourceItemTag, entryConditions, inheritedConditions,
                    functionUncertainty, luckAffected, luckGate, luckRequirements, functions, inlineSource,
                    countsForCompletion, source, quantity);
        }

        /** 返回平铺到当前表展示时应呈现的注入模组命名空间；仍在独立子表入口内时不返回来源标签。 */
        public @Nullable String flattenedModSource() {
            if (this.inlineSource != null) {
                return this.inlineSource;
            }
            return this.sourceChildTable == null ? this.modifierSource : null;
        }

        /** 当前输入是否保留这条获取路径。 */
        public boolean active(Collection<String> disabledMods) {
            return modifierSource == null || !disabledMods.contains(modifierSource);
        }

        /** 该路径是否被静态证明在任何可表示的幸运下都拿不到。 */
        public boolean luckImpossible() {
            return this.luckGate != null && this.luckGate.impossible();
        }

        public List<LootConditionInfo> allConditions() {
            if (this.entryConditions.isEmpty()) {
                return this.inheritedConditions;
            }
            if (this.inheritedConditions.isEmpty()) {
                return this.entryConditions;
            }
            List<LootConditionInfo> result = new ArrayList<>(
                    this.entryConditions.size() + this.inheritedConditions.size());
            result.addAll(this.inheritedConditions);
            result.addAll(this.entryConditions);
            return List.copyOf(result);
        }
    }

    /** 父表一次抽取中，直接子表至少产出一个物品的结果与入口条件。 */
    public record ChildTableProbability(ResourceLocation tableId, Probability probability,
                                        List<LootConditionInfo> conditions, List<PathHint> adjustmentHints) {
        public ChildTableProbability {
            conditions = NormalizedRulePool.freeze(conditions);
            adjustmentHints = List.copyOf(adjustmentHints);
        }

        public static ChildTableProbability pending(ResourceLocation tableId) {
            return new ChildTableProbability(tableId,
                    Probability.unknown(UnknownReason.NOT_SIMULATED), List.of(), List.of());
        }
    }

    /** 目录中的产物身份、来源、当前概率与获取规则。 */
    public record ItemDefinition(ResourceLocation id, Component displayName, @Nullable Component tooltipHint,
                                 Probability probability, LootResultSignature signature,
                                 List<LootAcquisitionPath> acquisitionPaths, Set<LootOriginKind> origins,
                                 List<PathHint> adjustmentHints) {
        public ItemDefinition {
            acquisitionPaths = List.copyOf(acquisitionPaths);
            origins = LootOriginKind.normalize(origins, false);
            adjustmentHints = List.copyOf(adjustmentHints);
        }

        public ItemDefinition(ResourceLocation id, Component displayName, @Nullable Component tooltipHint,
                              Probability probability, LootResultSignature signature,
                              List<LootAcquisitionPath> acquisitionPaths, Set<LootOriginKind> origins) {
            this(id, displayName, tooltipHint, probability, signature, acquisitionPaths, origins, List.of());
        }

        /** 是否含有已知的模组注入来源。 */
        public boolean injected() {
            return this.origins.contains(LootOriginKind.MOD_INTEGRATION);
        }

        @Nullable
        public ResourceLocation sourceChildTable() {
            if (this.acquisitionPaths.isEmpty()) {
                return null;
            }
            ResourceLocation source = this.acquisitionPaths.getFirst().sourceChildTable();
            for (LootAcquisitionPath path : this.acquisitionPaths) {
                if (!Objects.equals(source, path.sourceChildTable())) {
                    return null;
                }
            }
            return source;
        }

        public List<LootConditionInfo> conditions() {
            return this.acquisitionPaths.stream()
                    .flatMap(path -> path.entryConditions().stream())
                    .distinct()
                    .toList();
        }

        public List<LootConditionInfo> parentTableConditions() {
            return this.acquisitionPaths.stream()
                    .flatMap(path -> path.inheritedConditions().stream())
                    .distinct()
                    .toList();
        }

        /**
         * 判断该条目是否附带条件（含近似签名兜底）。
         * <p>
         * 注意它**不再**决定零命中的显示口径：抽样零命中一律是 {@code Measured(0.0)}（展示为
         * 「未命中」），因为条目在当前输入下已被静态判定可达，剩下的零出现就是真实的抽样事实
         * （决策 40）。展示状态本身由服务端按"可适用性 × 计算状态"两轴派生，见
         * {@code Probability} 与 {@code PathHintAnalyzer}。
         * 不依赖 tooltipHint 文本比较，避免服务端/客户端语言差异导致行为不一致。
         */
        public boolean hasConditions() {
            for (LootAcquisitionPath path : this.acquisitionPaths) {
                if (path.hasConditions()) {
                    return true;
                }
            }
            return this.signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY;
        }

        /**
         * 该条目的不确定性等级——与 {@link #hasConditions()} **同源同数据**（全部获取路径的条件树 +
         * 近似签名及各路径的函数分级），供 UI 着色与文本使用。近似签名不再直接等同于运行时条件。
         * <p>
         * 两者共用一份判定是刻意的：过去 UI 在客户端另起一套规则（只看直接路径、并用 tooltip 文案
         * 比较来识别近似条目），会出现"颜色说不确定、概率却从不显示 {@code ?}"或反过来的错配。
         * 关系是单向蕴含——等级非 {@code NONE} 必然说明条目带条件或签名近似（即可显示 {@code ?}），
         * 但只有可静态求值的条件（如 {@code match_tool}）时等级为 {@code NONE} 而概率仍可能为 {@code ?}，
         * 此时 UI 按"未知"着色而不是按等级着色。
         */
        public LootConditionHandler.UncertaintyLevel uncertaintyLevel() {
            if (this.signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY
                    && this.acquisitionPaths.isEmpty()) {
                return LootConditionHandler.UncertaintyLevel.RUNTIME;
            }
            LootConditionHandler.UncertaintyLevel level = LootConditionHandler.UncertaintyLevel.NONE;
            for (LootAcquisitionPath path : this.acquisitionPaths) {
                LootConditionHandler.UncertaintyLevel candidate =
                        LootConditionHandlers.computeUncertaintyLevel(path.allConditions(), false);
                if (candidate.ordinal() > level.ordinal()) {
                    level = candidate;
                }
                if (this.signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY
                        && path.functionUncertainty().ordinal() > level.ordinal()) {
                    level = path.functionUncertainty();
                }
            }
            return level;
        }
    }

    // ==================== 工具方法 ====================


    private static final String ENCHANTED_HINT_KEY = "screen.unsuspiciousblock.archaeology_journal.item_hint.enchanted";
    private static final String APPROXIMATE_HINT_KEY = "screen.unsuspiciousblock.archaeology_journal.item_hint.approximate";
    private static final String SIMILAR_ITEM_KEY = "screen.unsuspiciousblock.archaeology_journal.item_hint.similar_injection";

    /** 为已取得签名的新增产物构建目录条目。 */
    public static ItemDefinition buildDiscoveredDefinition(LootResultSignature signature, Probability probability,
                                                            Set<LootOriginKind> origins, DynamicOps<JsonElement> ops) {
        ResourceLocation itemId = signature.itemId();
        var item = BuiltInRegistries.ITEM.getOptional(itemId);
        Component name = signature.type() == LootResultSignature.SignatureType.PLAIN && item.isPresent()
                ? item.get().getDescription() : resolveMergedDisplayName(itemId, signature, ops);
        return new ItemDefinition(itemId, name,
                resolveMergedTooltipHint(signature), probability, signature, List.of(), origins);
    }

    /** 根据签名预览的稳定组件选择展示名称。 */
    public static Component resolveMergedDisplayName(ResourceLocation itemId, LootResultSignature signature,
                                                      DynamicOps<JsonElement> ops) {
        String source = signature.similarInjectionSource();
        if (source != null) {
            return Component.translatable(SIMILAR_ITEM_KEY, itemId.toString(), LootReadableFormat.modDisplayName(source));
        }
        ItemStack previewStack = signature.createPreviewStack(ops);
        if (previewStack.isEmpty()) {
            previewStack = new ItemStack(BuiltInRegistries.ITEM.get(itemId));
        }
        return previewStack.isEmpty()
                ? Component.translatable("screen.unsuspiciousblock.archaeology_journal.unknown_entry")
                : previewStack.getHoverName().copy();
    }

    /**
     * 根据签名解析 tooltip 提示文本。
     */
    @Nullable
    public static Component resolveMergedTooltipHint(LootResultSignature signature) {
        if (signature.isEnchantedVariant()) {
            return Component.translatable(ENCHANTED_HINT_KEY);
        }
        if (signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY) {
            return Component.translatable(APPROXIMATE_HINT_KEY);
        }
        return null;
    }
}
