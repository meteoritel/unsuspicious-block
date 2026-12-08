package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.EnchantmentComponent;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.ToolPredicate;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;

import net.minecraft.resources.ResourceKey;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.DeclaredChance;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationCompositeConditionAccess;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.advancements.critereon.BlockPredicate;
import net.minecraft.advancements.critereon.DamageSourcePredicate;
import net.minecraft.advancements.critereon.EntityEquipmentPredicate;
import net.minecraft.advancements.critereon.EntityFlagsPredicate;
import net.minecraft.advancements.critereon.EntityPredicate;
import net.minecraft.advancements.critereon.EntitySubPredicate;
import net.minecraft.advancements.critereon.EntityTypePredicate;
import net.minecraft.advancements.critereon.FishingHookPredicate;
import net.minecraft.advancements.critereon.FluidPredicate;
import net.minecraft.advancements.critereon.ItemDamagePredicate;
import net.minecraft.advancements.critereon.ItemPredicate;
import net.minecraft.advancements.critereon.ItemEnchantmentsPredicate;
import net.minecraft.advancements.critereon.EnchantmentPredicate;
import net.minecraft.advancements.critereon.LightPredicate;
import net.minecraft.advancements.critereon.LocationPredicate;
import net.minecraft.advancements.critereon.MinMaxBounds;
import net.minecraft.advancements.critereon.MobEffectsPredicate;
import net.minecraft.advancements.critereon.RaiderPredicate;
import net.minecraft.advancements.critereon.SlimePredicate;
import net.minecraft.advancements.critereon.StatePropertiesPredicate;
import net.minecraft.advancements.critereon.TagPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.LevelBasedValue;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.loot.IntRange;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.BonusLevelTableCondition;
import net.minecraft.world.level.storage.loot.predicates.ConditionReference;
import net.minecraft.world.level.storage.loot.predicates.DamageSourceCondition;
import net.minecraft.world.level.storage.loot.predicates.EntityHasScoreCondition;
import net.minecraft.world.level.storage.loot.predicates.EnchantmentActiveCheck;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemBlockStatePropertyCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemEntityPropertyCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceWithEnchantedBonusCondition;
import net.minecraft.world.level.storage.loot.predicates.MatchTool;
import net.minecraft.world.level.storage.loot.predicates.TimeCheck;
import net.minecraft.world.level.storage.loot.predicates.ValueCheckCondition;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import net.minecraft.world.level.storage.loot.providers.number.NumberProviders;
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator;
import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.LinkedHashSet;

import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

import static com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTypeDescriptor.Capability.*;

/**
 * 战利品条件处理器注册表——管理所有已知 loot condition 的静态分析逻辑。
 * <p>
 * 内建全部原版 1.21.1 的 19 种 loot condition 处理器。
 * 外部模组可通过 {@link #register} 注册自定义条件的处理器。
 * 设计模式与 {@link LootFunctionHandlers} 一致。
 * <p>
 * 每条分析结果还会带上"描述保真度"元数据（{@link #FIDELITY_METADATA_KEY}）：只能给出成立但
 * 有未展示约束的描述时标 {@link #FIDELITY_PARTIAL}，没有解析器或解析失败时标
 * {@link #FIDELITY_UNREADABLE}，描述完整时不写该键。保真度由服务端解析层决定，
 * 客户端只据此映射样式，不自行推断条件语义。
 */
public final class LootConditionHandlers {
    /**
     * 描述保真度元数据键——服务端写入、客户端只读，跨包复用因此公开。
     */
    public static final String FIDELITY_METADATA_KEY = "analysis_fidelity";
    /**
     * 有保留：描述成立，但明知有未展示的约束。
     */
    public static final String FIDELITY_PARTIAL = "partial";
    /**
     * 未读到：没有分析 handler，或 handler 未能产出描述。缺失该键表示描述完整。
     */
    public static final String FIDELITY_UNREADABLE = "unreadable";

    /**
     * 条件展示文案键前缀——自定义条件处理器拼接自己的文案键时复用同一来源，避免字面量重复。
     */
    public static final String I18N_PREFIX = "screen.unsuspiciousblock.archaeology_journal.condition.";

    private static final Map<ResourceLocation, ConditionTypeDescriptor> REGISTRY = new LinkedHashMap<>();

    static {
        // 类别 A：概率型条件
        register("random_chance", descriptor(new RandomChanceHandler(), RANDOM, SECONDARY));
        register("random_chance_with_enchanted_bonus", descriptor(new RandomChanceWithEnchantedBonusHandler(), RANDOM, ENCHANTMENT_LEVEL, SECONDARY));

        // 类别 B：可静态描述，无概率值
        register("survives_explosion", new SurvivesExplosionHandler());
        register("match_tool", descriptor(new MatchToolHandler(), TOOL, SECONDARY));
        register("block_state_property", descriptor(new BlockStatePropertyHandler(), SCENARIO));
        register("location_check", descriptor(new LocationCheckHandler(), SCENARIO));
        register("time_check", descriptor(new TimeCheckHandler(), SCENARIO));
        register("value_check", new ValueCheckHandler());
        register("weather_check", descriptor(new WeatherCheckHandler(), SCENARIO));
        register("table_bonus", descriptor(new TableBonusHandler(), RANDOM, ENCHANTMENT_LEVEL, SECONDARY));
        register("enchantment_active_check", new ConditionTypeDescriptor(new EnchantmentActiveHandler(),
                Set.of(ENCHANTMENT_LEVEL, SECONDARY), Set.of(LootContextParams.ENCHANTMENT_ACTIVE)));

        // 类别 C：纯运行时
        register("entity_properties", descriptor(new EntityPropertiesHandler(), SCENARIO));
        register("killed_by_player", runtimeDesc());
        register("entity_scores", descriptor(new EntityScoresHandler(), SCENARIO));
        register("damage_source_properties", descriptor(new DamageSourcePropertiesHandler(), SCENARIO));

        // 类别 D：组合条件
        register(ConditionTree.NOT, new InvertedHandler());
        register(ConditionTree.ANY, new AnyOfHandler());
        register(ConditionTree.ALL, new AllOfHandler());

        // 类别 E：引用
        register("reference", new ReferenceHandler());
    }

    private LootConditionHandlers() {
    }

    /**
     * 注册自定义条件处理器。若已存在同名 handler 则覆盖。
     *
     * @param conditionPath 条件注册名（如 "random_chance"，不含 "minecraft:" 前缀）
     */
    public static void register(String conditionPath, LootConditionHandler handler) {
        register(ResourceLocation.withDefaultNamespace(conditionPath), handler);
    }

    /**
     * 以完整 ResourceLocation 注册自定义条件处理器。
     */
    public static void register(ResourceLocation conditionId, LootConditionHandler handler) {
        register(conditionId, descriptor(handler));
    }

    /**
     * 用同一份登记提供分析、角色和上下文参数事实。
     */
    public static void register(ResourceLocation type, ConditionTypeDescriptor descriptor) {
        REGISTRY.put(type, descriptor);
    }

    private static void register(String path, ConditionTypeDescriptor descriptor) {
        register(ResourceLocation.withDefaultNamespace(path), descriptor);
    }

    private static ConditionTypeDescriptor descriptor(LootConditionHandler handler,
                                                      ConditionTypeDescriptor.Capability... capabilities) {
        return new ConditionTypeDescriptor(handler, Set.of(capabilities), Set.of());
    }

    /**
     * 查询已登记类型；未知扩展返回 null。
     */
    public static @Nullable ConditionTypeDescriptor descriptor(ResourceLocation type) {
        return REGISTRY.get(type);
    }

    /**
     * 类型能力查询；未知类型没有已确认能力。
     */
    public static boolean supports(ResourceLocation type, ConditionTypeDescriptor.Capability capability) {
        ConditionTypeDescriptor descriptor = REGISTRY.get(type);
        return descriptor != null && descriptor.supports(capability);
    }

    /**
     * 获取指定条件的处理器。
     *
     * @param conditionId 条件的完整注册表 key
     * @return 对应的 handler；未注册时返回 null
     */
    @Nullable
    public static LootConditionHandler get(ResourceLocation conditionId) {
        ConditionTypeDescriptor descriptor = REGISTRY.get(conditionId);
        return descriptor != null ? descriptor.handler() : null;
    }

    /**
     * 获取注册表只读视图。
     */
    public static Map<ResourceLocation, ConditionTypeDescriptor> registry() {
        return Collections.unmodifiableMap(REGISTRY);
    }

    /**
     * 计算条件列表的整体不确定性等级。
     * 取所有条件中最高级别；若 hasUnknownFunction 为 true 则直接返回 RUNTIME。
     *
     * @param conditions         条件信息列表
     * @param hasUnknownFunction 是否有未知 function（无法静态求值）
     * @return 整体不确定性等级
     */
    public static LootConditionHandler.UncertaintyLevel computeUncertaintyLevel(
            List<LootConditionInfo> conditions, boolean hasUnknownFunction) {
        if (hasUnknownFunction) {
            return LootConditionHandler.UncertaintyLevel.RUNTIME;
        }
        LootConditionHandler.UncertaintyLevel maxLevel = LootConditionHandler.UncertaintyLevel.NONE;
        for (LootConditionInfo info : conditions) {
            LootConditionHandler.UncertaintyLevel level = uncertaintyLevelOf(info);
            if (level.ordinal() > maxLevel.ordinal()) {
                maxLevel = level;
            }
        }
        return maxLevel;
    }

    private static LootConditionHandler.UncertaintyLevel uncertaintyLevelOf(LootConditionInfo info) {
        LootConditionHandler handler = get(info.conditionType());
        LootConditionHandler.UncertaintyLevel level = handler != null
                ? handler.uncertaintyLevel()
                : LootConditionHandler.UncertaintyLevel.RUNTIME;
        for (LootConditionInfo child : info.logicChildren()) {
            LootConditionHandler.UncertaintyLevel childLevel = uncertaintyLevelOf(child);
            if (childLevel.ordinal() > level.ordinal()) {
                level = childLevel;
            }
        }
        return level;
    }

    private record Analysis(DynamicOps<JsonElement> ops, LootConditionDescriptions descriptions,
                            Function<LootItemCondition, @Nullable LootConditionSemanticResult> resolver) {}
    private static final ThreadLocal<String> CONDITION_POSITION = new ThreadLocal<>();

    private static final ThreadLocal<Analysis> ANALYSIS = new ThreadLocal<>();
    private static final ThreadLocal<Set<ResourceLocation>> ACTIVE_REFERENCES = ThreadLocal.withInitial(LinkedHashSet::new);
    private static final int MAX_REFERENCE_DEPTH = 4;
    private static final int MAX_ENTITY_PREDICATE_DEPTH = 2;

    /**
     * 同一次递归分析共用解析时的注册表上下文，离开后恢复外层上下文。
     */
    public static List<LootConditionInfo> analyzeAll(List<LootItemCondition> conditions, DynamicOps<JsonElement> ops,
                                                     LootConditionDescriptions descriptions) {
        return analyzeAll(conditions, ops, descriptions, null);
    }

    /** 绑定声明位置，让无法编码的条件也能在重建时复用其出处。 */
    public static List<LootConditionInfo> analyzeAll(List<LootItemCondition> conditions, DynamicOps<JsonElement> ops,
                                                     LootConditionDescriptions descriptions, @Nullable String position) {
        return analyzeAll(conditions, ops, descriptions, position, condition -> resolveSemantic(condition, ops, descriptions));
    }

    /** 使用调用方冻结的条件解析结果，供目录与求值共享同一配置快照。 */
    public static List<LootConditionInfo> analyzeAll(List<LootItemCondition> conditions, DynamicOps<JsonElement> ops,
            LootConditionDescriptions descriptions, @Nullable String position,
            Function<LootItemCondition, @Nullable LootConditionSemanticResult> resolver) {
        Analysis previous = ANALYSIS.get();
        String previousPosition = CONDITION_POSITION.get();
        ANALYSIS.set(new Analysis(ops, descriptions, resolver));
        CONDITION_POSITION.set(position);
        try {
            return analyzeAll(conditions);
        } finally {
            if (previous == null) ANALYSIS.remove();
            else ANALYSIS.set(previous);
            if (previousPosition == null) CONDITION_POSITION.remove();
            else CONDITION_POSITION.set(previousPosition);
        }
    }

    /**
     * 批量分析入口：遍历已通过 Codec 解析的条件列表，对每个条件调用对应 handler 的 analyze。
     *
     * @param conditions 通过 {@link LootItemCondition#DIRECT_CODEC} 解析后的条件列表
     * @return 按声明顺序排列的条件信息，含不可静态解释的占位
     */
    public static List<LootConditionInfo> analyzeAll(List<LootItemCondition> conditions) {
        List<LootConditionInfo> results = new ArrayList<>(conditions.size());
        String parent = CONDITION_POSITION.get();
        try {
            for (int index = 0; index < conditions.size(); index++) {
                if (parent != null) CONDITION_POSITION.set(parent + "/" + index);
                results.add(analyze(conditions.get(index)));
            }
        } finally {
            if (parent == null) CONDITION_POSITION.remove();
            else CONDITION_POSITION.set(parent);
        }
        return results;
    }

    /**
     * 统一读取平台条件与数据包描述。调用方可按资源代次冻结返回的值。
     * 旧平台配置与查询表入口补齐尚未发布统一语义的条件。
     */
    public static @Nullable LootConditionSemanticResult resolveSemantic(LootItemCondition condition,
            DynamicOps<JsonElement> ops, LootConditionDescriptions descriptions) {
        var platform = Services.PLATFORM.resolveLootCondition(condition, ops);
        if (platform != null) return platform;
        var declared = descriptions.resolve(condition, ops);
        if (declared != null) return declared;
        var configured = Services.PLATFORM.lootConfigurationChance(condition);
        var table = Services.PLATFORM.lootSimulationTableCondition(condition);
        if (configured == null && table == null) return null;
        var scope = table == null ? TableScope.Unrestricted.INSTANCE : new TableScope.ExactTables(Set.of(table));
        return new LootConditionSemanticResult(configured == null ? null : new TriggerSpec.ExactChance(configured),
                scope, null, null, true);
    }

    private static LootConditionInfo analyze(LootItemCondition condition) {
        ResourceLocation conditionId = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        Analysis analysis = ANALYSIS.get();
        var semantic = analysis == null ? null : analysis.resolver().apply(condition);
        Double configured = analysis == null ? Services.PLATFORM.lootConfigurationChance(condition) : null;
        if (semantic != null && semantic.trigger() instanceof TriggerSpec.ExactChance(var probability)) {
            configured = probability;
        }
        if (configured != null) {
            var described = semantic == null ? null : semantic.description();
            var info = described == null ? new LootConditionInfo(conditionId, Component.translatable(
                    I18N_PREFIX + "loot_config", ProbabilityFormat.roundedPercent(configured)), configured.floatValue()) : described;
            if (configured > 0.0 && configured < 1.0) {
                String value = Double.toString(configured);
                info = info.withMetadata(DeclaredChance.MIN_KEY, value)
                        .withMetadata(DeclaredChance.MAX_KEY, value);
            }
            return withSimulationMetadata(info, condition).withSemantics(new ConditionSemantics.Chance(configured.floatValue()));
        }
        if (semantic != null && semantic.description() != null) {
            return withSimulationMetadata(semantic.description(), condition);
        }
        LootConditionHandler handler = get(conditionId);
        if (handler != null) {
            LootConditionInfo info;
            try {
                info = handler.analyze(condition);
            } catch (RuntimeException exception) {
                Constants.LOG.warn("{}Failed to analyze loot condition {}", Constants.LOG_TAG, conditionId, exception);
                info = null;
            }
            return withSimulationMetadata(info != null ? info : unreadable(fallbackInfo(conditionId)), condition);
        }
        LootConditionInfo description = analysis == null ? null : analysis.descriptions().describe(condition, analysis.ops());
        return withSimulationMetadata(description != null ? description : unreadable(fallbackInfo(conditionId)), condition);
    }

    // 写入场景规划所需的机器可读元数据：条件指纹，以及该指纹是否可跨解析期/运行时稳定复现
    private static LootConditionInfo withSimulationMetadata(LootConditionInfo info,
                                                            LootItemCondition condition) {
        Analysis analysis = ANALYSIS.get();
        DynamicOps<JsonElement> ops = analysis == null ? null : analysis.ops();
        ConditionSemantics semantics = info.semantics();
        if (semantics instanceof ConditionSemantics.Unknown(String reason) && info.kind() == ConditionTree.Kind.LEAF) {
            if (reason.equals("world_fact")) {
                semantics = new Controlled(Controlled.Control.HYPOTHETICAL);
            } else if (reason.equals("unsupported") && supports(info.conditionType(), SCENARIO)) {
                if (condition instanceof WeatherCheck
                        || condition instanceof LootWorldCondition world && world.predicate() instanceof WeatherCheck) {
                    semantics = new Controlled(Controlled.Control.WORLD);
                } else {
                    semantics = new Controlled(condition instanceof LocationCheck || condition instanceof LootWorldCondition);
                }
            }
        }
        String position = CONDITION_POSITION.get();
        return info.withSource(condition).withSemantics(semantics)
                .withIdentity(ConditionIdentity.ofRaw(condition, ops != null ? ops : JsonOps.INSTANCE,
                        () -> position == null ? info.identity() : ConditionIdentity.controlFlow(position)));
    }

    // ==================== 共享工具方法 ====================

    /**
     * 标记为"有保留"：描述成立，但明知有未展示的约束。
     * <p>
     * 自定义条件处理器给出"只说了一半"的描述时也应调用它，客户端会据此改用斜体。
     */
    public static LootConditionInfo partial(LootConditionInfo info) {
        return info.withMetadata(FIDELITY_METADATA_KEY, FIDELITY_PARTIAL);
    }

    /**
     * 标记为"未读到"：没有分析 handler，或 handler/补丁未能产出有效描述。
     * <p>
     * 客户端会据此应用未读到语义色与斜体。
     */
    public static LootConditionInfo unreadable(LootConditionInfo info) {
        return info.withMetadata(FIDELITY_METADATA_KEY, FIDELITY_UNREADABLE);
    }

    /**
     * 组合条件继承最差子项：任一子项未读到则整体未读到，任一子项有保留则整体有保留。
     * 与 {@link #uncertaintyLevelOf} 的递归口径一致；子项自身的标记在此前已递归算好。
     */
    static LootConditionInfo inheritChildFidelity(LootConditionInfo info) {
        if (info.displayChildren().isEmpty()) {
            return info;
        }
        int worst = fidelityRank(info.metadata().get(FIDELITY_METADATA_KEY));
        for (ConditionPresentation child : info.displayChildren()) {
            worst = Math.max(worst, fidelityRank(child.metadata().get(FIDELITY_METADATA_KEY)));
        }
        return switch (worst) {
            case 2 -> unreadable(info);
            case 1 -> partial(info);
            default -> info;
        };
    }

    // 保真度排序用序号：完整（无标记）< 有保留 < 未读到
    private static int fidelityRank(@Nullable String fidelity) {
        if (FIDELITY_UNREADABLE.equals(fidelity)) {
            return 2;
        }
        return FIDELITY_PARTIAL.equals(fidelity) ? 1 : 0;
    }

    /**
     * 为未识别条件生成玩家友好描述，注册 ID 保留在条件类型上供 F3+H 高级提示读取。
     */
    public static LootConditionInfo fallbackInfo(@Nullable ResourceLocation conditionId) {
        ResourceLocation resolvedId = conditionId != null
                ? conditionId
                : ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "unknown");
        Component description = fallbackDescription(conditionId);
        return new LootConditionInfo(resolvedId, description, null);
    }

    private static Component fallbackDescription(@Nullable ResourceLocation conditionId) {
        if (conditionId != null) {
            String namespace = conditionId.getNamespace();
            if (!"minecraft".equals(namespace) && Services.PLATFORM.isModLoaded(namespace)) {
                return Component.translatable(I18N_PREFIX + "unknown_from_mod",
                        LootReadableFormat.modDisplayName(namespace));
            }
        }
        return Component.translatable(I18N_PREFIX + "unknown");
    }

    /**
     * 根据条件对象推导其注册表 key
     */
    static ResourceLocation keyOf(LootItemCondition condition) {
        return BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
    }

    // 用原版 Codec 提取 IntRange 的常量边界；动态 NumberProvider 转为玩家可读提示，不暴露原始 JSON
    private static RangeDescription describeRange(IntRange range) {
        JsonElement encoded = IntRange.CODEC.encodeStart(JsonOps.INSTANCE, range).result().orElse(null);
        if (encoded == null) {
            return new RangeDescription("?", true, null, null);
        }
        if (encoded.isJsonPrimitive()) {
            Long exact = asLongOrNull(encoded);
            return new RangeDescription(encoded.getAsString(), false, exact, exact);
        }
        if (!encoded.isJsonObject()) {
            return new RangeDescription("?", true, null, null);
        }
        JsonObject object = encoded.getAsJsonObject();
        JsonElement min = object.get("min");
        JsonElement max = object.get("max");
        boolean minDynamic = isDynamicJsonValue(min);
        boolean maxDynamic = isDynamicJsonValue(max);
        String minText = readableBoundValue(min);
        String maxText = readableBoundValue(max);
        Long minVal = asLongOrNull(min);
        Long maxVal = asLongOrNull(max);
        if (min != null && max != null) {
            return new RangeDescription(minText + "–" + maxText, minDynamic || maxDynamic, minVal, maxVal);
        }
        if (min != null) {
            return new RangeDescription("≥ " + minText, minDynamic, minVal, null);
        }
        if (max != null) {
            return new RangeDescription("≤ " + maxText, maxDynamic, null, maxVal);
        }
        // 两端都缺失即无界，描述完整
        return new RangeDescription("*", false, null, null);
    }

    private static boolean isDynamicJsonValue(@Nullable JsonElement element) {
        return element != null && !element.isJsonPrimitive();
    }

    private static @Nullable Long asLongOrNull(@Nullable JsonElement element) {
        if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            return element.getAsLong();
        }
        return null;
    }

    private static String readableBoundValue(@Nullable JsonElement element) {
        if (element == null) {
            return "?";
        }
        if (!element.isJsonPrimitive()) {
            return "?";
        }
        if (element.getAsJsonPrimitive().isNumber()) {
            try {
                return new BigDecimal(element.getAsString()).stripTrailingZeros().toPlainString();
            } catch (NumberFormatException ignored) {
                return element.getAsString();
            }
        }
        return element.getAsString();
    }

    /**
     * IntRange 的文本描述、是否含动态边界，以及可选的常量整数上下界。
     */
    private record RangeDescription(String text, boolean lossy, @Nullable Long min, @Nullable Long max) {
    }

    private static String compactJsonValue(@Nullable JsonElement element) {
        if (element == null) {
            return "?";
        }
        return element.isJsonPrimitive() ? element.getAsString() : "?";
    }

    private static String describeStateProperties(StatePropertiesPredicate properties) {
        JsonElement encoded = StatePropertiesPredicate.CODEC.encodeStart(JsonOps.INSTANCE, properties)
                .result().orElse(null);
        if (encoded == null || !encoded.isJsonObject()) {
            return encoded != null ? encoded.toString() : "?";
        }
        List<String> values = new ArrayList<>();
        for (var entry : encoded.getAsJsonObject().entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
            JsonElement value = entry.getValue();
            if (value.isJsonObject()) {
                JsonObject bounds = value.getAsJsonObject();
                if ((bounds.has("min") || bounds.has("max"))
                        && bounds.entrySet().stream().allMatch(bound ->
                        "min".equals(bound.getKey()) || "max".equals(bound.getKey()))) {
                    String min = bounds.has("min") ? compactJsonValue(bounds.get("min")) : "";
                    String max = bounds.has("max") ? compactJsonValue(bounds.get("max")) : "";
                    values.add(entry.getKey() + "=" + min + ".." + max);
                    continue;
                }
            }
            values.add(entry.getKey() + "=" + compactJsonValue(value));
        }
        return String.join(", ", values);
    }

    private static Component entityTargetName(LootContext.EntityTarget target) {
        return Component.translatable(I18N_PREFIX + "entity_target." + target.getSerializedName());
    }

    /**
     * 读取由窄 Mixin 接口暴露的组合条件子项。
     */
    @Nullable
    @SuppressWarnings("unchecked")
    private static <T> T compositeTerms(Object obj) {
        return obj instanceof SimulationCompositeConditionAccess access
                ? (T) access.unsuspiciousblock$getTerms()
                : null;
    }

    // ==================== 通用简单描述 handler 工厂 ====================

    /**
     * 展示 value_check 的范围和数值提供器类型；动态提供器以友好名称呈现，不暴露内部类型 ID。
     */
    private static final class ValueCheckHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof ValueCheckCondition(NumberProvider provider, IntRange range))) {
                return null;
            }
            RangeDescription describedRange = describeRange(range);
            JsonElement encoded = NumberProviders.CODEC.encodeStart(JsonOps.INSTANCE, provider).result().orElse(null);
            Component providerLabel = provider instanceof ConstantValue(float value)
                    ? Component.literal(new BigDecimal(Float.toString(value)).stripTrailingZeros().toPlainString())
                    : LootReadableFormat.numberProviderLabel(encoded);
            LootConditionInfo info = new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "value_check_detail",
                            describedRange.text(), providerLabel), null);
            return describedRange.lossy() || !(provider instanceof ConstantValue) ? partial(info) : info;
        }

        @Override
        public boolean addsUncertainty() {
            return false;
        }
    }

    /**
     * 按附魔等级顺序展示 table_bonus 的全部概率档位。
     */
    private static final class TableBonusHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof BonusLevelTableCondition(
                    Holder<Enchantment> enchantment,
                    List<Float> values
            ))) {
                return null;
            }
            List<String> chances = new ArrayList<>(values.size());
            for (int level = 0; level < values.size(); level++) {
                chances.add(level + (level == values.size() - 1 ? "+" : "") + ": "
                        + new BigDecimal(Float.toString(values.get(level)))
                        .movePointRight(2).stripTrailingZeros().toPlainString() + "%");
            }
            LootConditionInfo info = new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "table_bonus_detail",
                            enchantment.value().description(), String.join(", ", chances)), null);
            String enchantmentId = enchantment.unwrapKey().map(key -> key.location().toString()).orElse(null);
            if (enchantmentId != null && !values.isEmpty() && values.getFirst() <= 0.0F) {
                int firstNonZero = -1;
                for (int level = 1; level < values.size(); level++) {
                    if (values.get(level) > 0.0F) {
                        firstNonZero = level;
                        break;
                    }
                }
                if (firstNonZero > 0) {
                    info = info.withMetadata(ScenarioConditionEvaluator.METADATA_ENCHANTMENT, enchantmentId)
                            .withMetadata(ScenarioConditionEvaluator.METADATA_MIN_LEVEL,
                                    Integer.toString(firstNonZero));
                }
            }
            return info.withSemantics(enchantmentId == null
                    ? new ConditionSemantics.Unknown("table_bonus:unregistered_enchantment")
                    : new ConditionSemantics.EnchantedChance(ResourceLocation.parse(enchantmentId), values));
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.PROBABILISTIC;
        }
    }

    /**
     * 区分附魔效果处于激活与未激活两种状态。
     */
    private static final class EnchantmentActiveHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof EnchantmentActiveCheck(boolean active))) {
                return null;
            }
            return new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX
                            + (active ? "enchantment_active_check" : "enchantment_inactive_check")), null);
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.PROBABILISTIC;
        }
    }

    private static LootConditionHandler runtimeDesc() {
        return new LootConditionHandler() {
            @Override
            public LootConditionInfo analyze(LootItemCondition condition) {
                return new LootConditionInfo(keyOf(condition),
                        Component.translatable(I18N_PREFIX + "killed_by_player"), null);
            }

            @Override
            public boolean addsUncertainty() {
                return true;
            }

            @Override
            public UncertaintyLevel uncertaintyLevel() {
                return UncertaintyLevel.RUNTIME;
            }
        };
    }

    // ==================== 类别 A：概率型条件 ====================

    /**
     * 处理 random_chance：精确保留声明的小数百分比，其余动态形态明确说明“动态”。
     * <p>
     * uniform 两端都是常量时可以完整给出区间；只有一端是常量时另一端写 {@code ?} 并标记有保留。
     */
    private static final class RandomChanceHandler implements LootConditionHandler {
        private static final String UNIFORM_MIN_REASON = "uniform_min";
        private static final String UNIFORM_MAX_REASON = "uniform_max";
        private static final String UNIFORM_RANGE_REASON = "uniform_range";

        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof LootItemRandomChanceCondition(NumberProvider provider))) return null;
            ResourceLocation id = keyOf(condition);
            if (provider instanceof ConstantValue(float value) && Float.isFinite(value)) {
                return withDeclaredChance(new LootConditionInfo(id,
                        Component.translatable(I18N_PREFIX + "random_chance",
                                LootReadableFormat.exactPercentNumber(value)), value), value, value)
                        .withSemantics(new ConditionSemantics.Chance(value));
            }
            if (provider instanceof UniformGenerator(NumberProvider min, NumberProvider max)) {
                Float first = finiteValue(min);
                Float last = finiteValue(max);
                if (first != null || last != null) {
                    LootConditionInfo info = new LootConditionInfo(id,
                            Component.translatable(I18N_PREFIX + "random_chance_range",
                                    first == null ? "?" : ProbabilityFormat.exactPercent(first),
                                    last == null ? "?" : ProbabilityFormat.exactPercent(last)), null);
                    if (first != null && last != null && (first >= last || Float.isFinite(last - first))) {
                        var fact = new ConditionSemantics.UniformChance(first, last);
                        return withDeclaredChance(info, first, Math.max(first, last)).withSemantics(fact);
                    }
                    String reason = first == null ? UNIFORM_MIN_REASON : last == null ? UNIFORM_MAX_REASON : UNIFORM_RANGE_REASON;
                    return partial(info.withSemantics(new ConditionSemantics.Unknown(reason)));
                }
            }
            ResourceLocation providerId = BuiltInRegistries.LOOT_NUMBER_PROVIDER_TYPE.getKey(provider.getType());
            return partial(new LootConditionInfo(id,
                    Component.translatable(I18N_PREFIX + "random_chance_dynamic"), null)
                    .withSemantics(new ConditionSemantics.Unknown("chance_provider:" + providerId)));
        }

        private static @Nullable Float finiteValue(NumberProvider provider) {
            return provider instanceof ConstantValue(float value) && Float.isFinite(value) ? value : null;
        }

        private static LootConditionInfo withDeclaredChance(LootConditionInfo info, float min, float max) {
            return info.withMetadata(DeclaredChance.MIN_KEY, Float.toString(min))
                    .withMetadata(DeclaredChance.MAX_KEY, Float.toString(max));
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.PROBABILISTIC;
        }
    }

    /**
     * 处理 random_chance_with_enchanted_bonus：精确展示基础概率与按附魔等级变化的概率规则。
     */
    private static final class RandomChanceWithEnchantedBonusHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof LootItemRandomChanceWithEnchantedBonusCondition(
                    float baseChance, LevelBasedValue enchantedChance, Holder<Enchantment> enchantment
            ))) {
                return null;
            }
            LootReadableFormat.FormattedValue formatted = LootReadableFormat.levelBasedChance(enchantedChance);
            LootConditionInfo enchanted = new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "random_chance_with_enchanted_bonus_enchanted",
                            enchantment.value().description(), formatted.text()), null);
            if (formatted.partial()) {
                enchanted = partial(enchanted);
            }
            LootConditionInfo info = new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "random_chance_with_enchanted_bonus",
                            LootReadableFormat.exactPercentNumber(baseChance)),
                    baseChance, List.of(enchanted));
            if (formatted.partial()) {
                info = partial(info);
            }
            return info.withSemantics(new ConditionSemantics.AttackerChance(baseChance));
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.PROBABILISTIC;
        }
    }

    // ==================== 类别 B：可静态描述，无概率值 ====================

    /**
     * 处理 survives_explosion：宿主缺少爆炸半径时直接通过。
     */
    private static final class SurvivesExplosionHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            return new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "survives_explosion"),
                    null).withSemantics(new ConditionSemantics.SurvivesExplosion());
        }

        @Override
        public boolean addsUncertainty() {
            return false;
        }
    }

    /** 谓词展开结果：可读子条件与是否存在未覆盖的高级约束。 */
    private record PredicateDetails(List<LootConditionInfo> children, boolean partial) {
    }

    /**
     * 处理 match_tool：完整展开物品/标签、数量范围、附魔要求与耐久约束；仅存在未覆盖组件或子谓词时标有保留。
     */
    private static final class MatchToolHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof MatchTool(Optional<ItemPredicate> itemPredicate))) return null;
            ResourceLocation id = keyOf(condition);
            if (itemPredicate.isEmpty()) {
                return new LootConditionInfo(id, Component.translatable(I18N_PREFIX + "match_tool"), null)
                        .withSemantics(new ToolPredicate(Set.of(), true, 0, Integer.MAX_VALUE, List.of(), Set.of()));
            }
            ItemPredicate predicate = itemPredicate.get();
            Set<ResourceLocation> items = new LinkedHashSet<>();
            predicate.items().ifPresent(holders -> holders.forEach(holder ->
                    items.add(BuiltInRegistries.ITEM.getKey(holder.value()))));
            var details = describeItemSubConstraints(id, predicate);
            var fact = new ToolPredicate(items, predicate.items().isEmpty(),
                    predicate.count().min().orElse(0), predicate.count().max().orElse(Integer.MAX_VALUE),
                    details.enchantments(), details.unboundConstraints());
            var info = new LootConditionInfo(id, describeItemTitle(predicate), null, details.children())
                    .withSemantics(fact);
            return details.partial() ? partial(info) : info;
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }

    private static Component describeItemTitle(ItemPredicate predicate) {
        return predicate.items()
                .map(items -> Component.translatable(I18N_PREFIX + "match_tool_items", describeItemNames(items)))
                .orElseGet(() -> Component.translatable(I18N_PREFIX + "match_tool"));
    }

    private static Component describeItemNames(HolderSet<Item> items) {
        List<Component> names = new ArrayList<>();
        items.unwrap().ifLeft(tag -> names.add(LootReadableFormat.tagDisplay("item", tag.location())));
        items.unwrap().ifRight(holders -> holders.forEach(holder ->
                names.add(Component.translatable(holder.value().getDescriptionId()))));
        return LootReadableFormat.joinList(names);
    }

    private record ItemPredicateDetails(List<LootConditionInfo> children, boolean partial,
                                        List<ConditionSemantics.EnchantmentPredicate> enchantments,
                                        Set<String> unboundConstraints) {
    }

    private static ItemPredicateDetails describeItemSubConstraints(ResourceLocation ownerId, ItemPredicate predicate) {
        List<LootConditionInfo> children = new ArrayList<>();
        List<ConditionSemantics.EnchantmentPredicate> enchantmentFacts = new ArrayList<>();
        Set<String> unbound = new LinkedHashSet<>();
        if (!predicate.components().alwaysMatches()) unbound.add("item_components");
        String countText = LootReadableFormat.intBounds(predicate.count());
        if (countText != null) {
            children.add(new LootConditionInfo(ownerId,
                    Component.translatable(I18N_PREFIX + "match_tool_count", countText), null));
        }
        Analysis analysis = ANALYSIS.get();
        DynamicOps<JsonElement> ops = analysis == null ? JsonOps.INSTANCE : analysis.ops();
        boolean hasDurability = false;
        var subPredicates = predicate.subPredicates().entrySet().stream()
                .sorted(Comparator.comparing(entry ->
                        Objects.requireNonNull(BuiltInRegistries.ITEM_SUB_PREDICATE_TYPE.getKey(entry.getKey()))))
                .toList();
        for (var entry : subPredicates) {
            switch (entry.getValue()) {
                case ItemEnchantmentsPredicate.Enchantments enchantments ->
                        addEnchantmentPredicate(ownerId, children, enchantmentFacts, unbound, EnchantmentComponent.APPLIED,
                        ItemEnchantmentsPredicate.Enchantments.CODEC.encodeStart(ops, enchantments).result().orElse(null), ops);
                case ItemEnchantmentsPredicate.StoredEnchantments stored ->
                        addEnchantmentPredicate(ownerId, children, enchantmentFacts, unbound, EnchantmentComponent.STORED,
                        ItemEnchantmentsPredicate.StoredEnchantments.CODEC.encodeStart(ops, stored).result().orElse(null), ops);
                case ItemDamagePredicate(var durability, var damage) -> {
                    hasDurability = true;
                    String durabilityText = LootReadableFormat.intBounds(durability);
                    if (durabilityText != null) {
                        children.add(new LootConditionInfo(ownerId,
                                Component.translatable(I18N_PREFIX + "match_tool_durability", durabilityText), null));
                    }
                    String damageText = LootReadableFormat.intBounds(damage);
                    if (damageText != null) {
                        children.add(new LootConditionInfo(ownerId,
                                Component.translatable(I18N_PREFIX + "match_tool_damage", damageText), null));
                    }
                }
                default -> unbound.add("item_sub_predicate:" + BuiltInRegistries.ITEM_SUB_PREDICATE_TYPE.getKey(entry.getKey()));
            }
        }
        boolean partialDescription = !unbound.isEmpty();
        if (hasDurability) unbound.add("item_durability");
        return new ItemPredicateDetails(children, partialDescription, enchantmentFacts, unbound);
    }

    private static void addEnchantmentPredicate(ResourceLocation ownerId, List<LootConditionInfo> children,
                                                 List<ConditionSemantics.EnchantmentPredicate> facts,
                                                 Set<String> unbound, EnchantmentComponent component,
                                                 @Nullable JsonElement encoded, DynamicOps<JsonElement> ops) {
        String key = component == EnchantmentComponent.STORED
                ? "match_tool_stored_enchantment" : "match_tool_enchantment";
        String decodeReason = key + ":decode";
        List<ConditionSemantics.EnchantmentRequirement> requirements = new ArrayList<>();
        if (encoded == null || !encoded.isJsonArray()) {
            unbound.add(decodeReason);
        } else {
            for (JsonElement element : encoded.getAsJsonArray()) {
                EnchantmentPredicate requirement = EnchantmentPredicate.CODEC.parse(ops, element).result().orElse(null);
                if (requirement == null) {
                    unbound.add(decodeReason);
                    continue;
                }
                Component enchantText = Component.translatable(I18N_PREFIX + "match_tool_any_enchantment");
                Set<ResourceLocation> ids = new LinkedHashSet<>();
                if (requirement.enchantments().isPresent()) {
                    HolderSet<Enchantment> holders = requirement.enchantments().get();
                    List<Component> names = new ArrayList<>();
                    holders.unwrap().ifLeft(tag -> names.add(LootReadableFormat.tagDisplay("enchantment", tag.location())))
                            .ifRight(entries -> entries.forEach(holder -> names.add(holder.value().description())));
                    enchantText = LootReadableFormat.joinList(names);
                    holders.forEach(holder -> holder.unwrapKey().ifPresent(id -> ids.add(id.location())));
                }
                Component levelPart = formatEnchantmentBounds(requirement.level());
                Component full = levelPart != null
                        ? Component.empty().append(enchantText).append(" ").append(levelPart) : enchantText;
                children.add(new LootConditionInfo(ownerId,
                        Component.translatable(I18N_PREFIX + key, full), null));
                if (requirement.enchantments().stream().flatMap(HolderSet::stream).anyMatch(holder -> !holder.isBound()
                        || holder.unwrapKey().isEmpty())) {
                    unbound.add(key + ":unregistered_enchantment");
                    continue;
                }
                requirements.add(new ConditionSemantics.EnchantmentRequirement(ids, requirement.enchantments().isEmpty(),
                        requirement.level().min().orElse(Integer.MIN_VALUE),
                        requirement.level().max().orElse(Integer.MAX_VALUE)));
            }
        }
        facts.add(new ConditionSemantics.EnchantmentPredicate(component, requirements));
    }

    private static @Nullable Component formatEnchantmentBounds(MinMaxBounds.Ints bounds) {
        if (bounds.isAny()) {
            return null;
        }
        Optional<Integer> min = bounds.min();
        Optional<Integer> max = bounds.max();
        if (min.isPresent() && max.isPresent()) {
            if (min.get().equals(max.get())) {
                return LootReadableFormat.levelDisplay(min.get());
            }
            return Component.empty().append(LootReadableFormat.levelDisplay(min.get()))
                    .append("–").append(LootReadableFormat.levelDisplay(max.get()));
        }
        if (min.isPresent()) {
            if (min.get() <= 1) {
                return null;
            }
            return Component.literal("≥ ").append(LootReadableFormat.levelDisplay(min.get()));
        }
        return Component.literal("≤ ").append(LootReadableFormat.levelDisplay(max.orElse(1)));
    }

    /**
     * 处理 block_state_property：展示方块名及状态属性。
     */
    private static final class BlockStatePropertyHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof LootItemBlockStatePropertyCondition(
                    Holder<Block> block,
                    Optional<StatePropertiesPredicate> properties
            ))) {
                return null;
            }
            List<LootConditionInfo> children = new ArrayList<>();
            properties.ifPresent(stateProperties -> children.add(new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "block_state_properties",
                            describeStateProperties(stateProperties)), null)));
            return new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "block_state_property_value",
                            block.value().getName()), null, children);
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }

    /**
     * 处理 location_check：展开群系、维度、结构、坐标范围、光照、方块、流体、天空与烟雾约束。
     */
    private static final class LocationCheckHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof LocationCheck(Optional<LocationPredicate> predicate, BlockPos offset))) {
                return null;
            }
            ResourceLocation id = keyOf(condition);
            if (predicate.isEmpty()) {
                return new LootConditionInfo(id,
                        Component.translatable(I18N_PREFIX + "location_check"), null);
            }
            PredicateDetails details = describeLocationPredicate(id, predicate.get(), offset);
            LootConditionInfo info = new LootConditionInfo(id,
                    Component.translatable(I18N_PREFIX + "location_check"), null, details.children());
            return details.partial() ? partial(info) : info;
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }

    private static PredicateDetails describeLocationPredicate(ResourceLocation ownerId,
                                                              LocationPredicate locPred,
                                                              @Nullable BlockPos offset) {
        List<LootConditionInfo> children = new ArrayList<>();
        boolean hasPartial = false;
        locPred.biomes().ifPresent(biomes -> {
            List<Component> biomeNames = LootReadableFormat.biomeNames(biomes);
            if (!biomeNames.isEmpty()) {
                children.add(new LootConditionInfo(ownerId,
                        Component.translatable(I18N_PREFIX + "location_check_biomes",
                                LootReadableFormat.joinList(biomeNames)), null));
            }
        });
        locPred.dimension().ifPresent(dimension -> children.add(new LootConditionInfo(ownerId,
                Component.translatable(I18N_PREFIX + "location_check_dimension",
                        Component.translatableWithFallback(
                                "dimension." + dimension.location().getNamespace() + "." + dimension.location().getPath(),
                                LootReadableFormat.humanizePath(dimension.location().getPath()))), null)));
        locPred.structures().ifPresent(structures -> {
            List<Component> structureNames = LootReadableFormat.structureNames(structures);
            if (!structureNames.isEmpty()) {
                children.add(new LootConditionInfo(ownerId,
                        Component.translatable(I18N_PREFIX + "location_check_structures",
                                LootReadableFormat.joinList(structureNames)), null));
            }
        });
        if (locPred.position().isPresent()) {
            hasPartial |= appendPositionConstraints(ownerId, children, locPred);
        }
        if (offset != null && !offset.equals(BlockPos.ZERO)) {
            children.add(new LootConditionInfo(ownerId,
                    LootReadableFormat.offsetDescription(offset), null));
        }
        locPred.smokey().ifPresent(value -> children.add(simpleChild(ownerId,
                value ? "location_check_smokey" : "location_check_not_smokey")));
        locPred.canSeeSky().ifPresent(value -> children.add(simpleChild(ownerId,
                value ? "location_check_can_see_sky" : "location_check_cannot_see_sky")));
        if (locPred.light().isPresent()) {
            LightPredicate light = locPred.light().get();
            String lightRange = LootReadableFormat.intBounds(light.composite());
            if (lightRange != null) {
                children.add(new LootConditionInfo(ownerId,
                        Component.translatable(I18N_PREFIX + "location_check_light_value", lightRange), null));
            } else {
                children.add(simpleChild(ownerId, "location_check_light"));
            }
        }
        if (locPred.block().isPresent()) {
            hasPartial |= appendBlockConstraints(ownerId, children, locPred.block().get());
        }
        if (locPred.fluid().isPresent()) {
            appendFluidConstraints(ownerId, children, locPred.fluid().get());
        }
        return new PredicateDetails(children, hasPartial);
    }

    private static boolean appendPositionConstraints(ResourceLocation ownerId, List<LootConditionInfo> children,
                                                     LocationPredicate locPred) {
        Analysis analysis = ANALYSIS.get();
        DynamicOps<JsonElement> ops = analysis == null ? null : analysis.ops();
        JsonElement encoded = LocationPredicate.CODEC.encodeStart(ops != null ? ops : JsonOps.INSTANCE, locPred)
                .result().orElse(null);
        JsonObject posObj = encoded != null && encoded.isJsonObject() && encoded.getAsJsonObject().has("position")
                && encoded.getAsJsonObject().get("position").isJsonObject()
                ? encoded.getAsJsonObject().getAsJsonObject("position") : null;
        if (posObj == null) {
            children.add(partial(simpleChild(ownerId, "location_check_position")));
            return true;
        }
        List<String> axes = new ArrayList<>();
        appendAxisRange(axes, "X", posObj.get("x"));
        appendAxisRange(axes, "Y", posObj.get("y"));
        appendAxisRange(axes, "Z", posObj.get("z"));
        if (axes.isEmpty()) {
            children.add(partial(simpleChild(ownerId, "location_check_position")));
            return true;
        }
        if (axes.size() == 1 && axes.getFirst().startsWith("Y ")) {
            children.add(new LootConditionInfo(ownerId,
                    Component.translatable(I18N_PREFIX + "location_check_altitude",
                            axes.getFirst().substring(2)), null));
        } else {
            children.add(new LootConditionInfo(ownerId,
                    Component.translatable(I18N_PREFIX + "location_check_position_value",
                            String.join(", ", axes)), null));
        }
        return false;
    }

    private static void appendAxisRange(List<String> target, String axis, @Nullable JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        MinMaxBounds.Doubles bounds = MinMaxBounds.Doubles.CODEC.parse(JsonOps.INSTANCE, element).result().orElse(null);
        String formatted = bounds != null ? LootReadableFormat.doubleBounds(bounds) : null;
        if (formatted != null) {
            target.add(axis + " " + formatted);
        }
    }

    private static boolean appendBlockConstraints(ResourceLocation ownerId, List<LootConditionInfo> children,
                                                  BlockPredicate blockPred) {
        List<Component> names = blockPred.blocks().map(LootReadableFormat::blockNames).orElse(List.of());
        String props = blockPred.properties().map(LootConditionHandlers::describeStateProperties).orElse("");
        boolean hasNbt = blockPred.nbt().isPresent();
        if (!names.isEmpty()) {
            Component text = props.isEmpty()
                    ? Component.translatable(I18N_PREFIX + "location_check_block_value", LootReadableFormat.joinList(names))
                    : Component.translatable(I18N_PREFIX + "location_check_block_state_value",
                    LootReadableFormat.joinList(names), props);
            LootConditionInfo info = new LootConditionInfo(ownerId, text, null);
            children.add(hasNbt ? partial(info) : info);
        } else if (!props.isEmpty()) {
            LootConditionInfo info = new LootConditionInfo(ownerId,
                    Component.translatable(I18N_PREFIX + "block_state_properties", props), null);
            children.add(hasNbt ? partial(info) : info);
        } else {
            children.add(partial(simpleChild(ownerId, "location_check_block")));
            return true;
        }
        return hasNbt;
    }

    private static void appendFluidConstraints(ResourceLocation ownerId, List<LootConditionInfo> children,
                                               FluidPredicate fluidPred) {
        List<Component> names = fluidPred.fluids().map(LootReadableFormat::fluidNames).orElse(List.of());
        if (!names.isEmpty()) {
            children.add(new LootConditionInfo(ownerId,
                    Component.translatable(I18N_PREFIX + "location_check_fluid_value",
                            LootReadableFormat.joinList(names)), null));
        } else {
            children.add(simpleChild(ownerId, "location_check_fluid"));
        }
    }

    private static LootConditionInfo simpleChild(ResourceLocation ownerId, String key) {
        return new LootConditionInfo(ownerId, Component.translatable(I18N_PREFIX + key), null);
    }

    /**
     * 处理 time_check：对 24000 刻日循环转换为直观的游戏时段或时钟表达，其余展示时间范围与周期。
     */
    private static final class TimeCheckHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof TimeCheck(Optional<Long> periodOption, IntRange value))) {
                return null;
            }
            RangeDescription range = describeRange(value);
            Component dayTime = LootReadableFormat.formatDayTimeRange(
                    periodOption.orElse(null), range.min(), range.max());
            if (dayTime != null) {
                return new LootConditionInfo(keyOf(condition),
                        Component.translatable(I18N_PREFIX + "time_check_day_period", dayTime), null);
            }
            List<LootConditionInfo> children = periodOption
                    .map(period -> List.of(new LootConditionInfo(keyOf(condition),
                            Component.translatable(I18N_PREFIX + "time_check_period", period), null)))
                    .orElseGet(List::of);
            LootConditionInfo info = new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "time_check_range", range.text()),
                    null, children);
            return range.lossy() ? partial(info) : info;
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }

    /**
     * 处理 weather_check：分别展示降雨与雷暴要求。
     */
    private static final class WeatherCheckHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof WeatherCheck(
                    Optional<Boolean> isRaining,
                    Optional<Boolean> isThundering
            ))) {
                return null;
            }
            List<LootConditionInfo> children = new ArrayList<>();
            isRaining.ifPresent(required -> children.add(new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX
                            + (required ? "weather_check_raining" : "weather_check_not_raining")), null)));
            isThundering.ifPresent(required -> children.add(new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX
                            + (required ? "weather_check_thundering" : "weather_check_not_thundering")), null)));
            return new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "weather_check"), null, children);
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }

    // ==================== 类别 C：纯运行时 ====================

    /**
     * 处理 entity_properties：展开实体类型、状态标志、所在位置、药水效果、装备与常见子谓词；
     * 仅存在未覆盖的 NBT/运动/自定义子谓词时才标记有保留。
     */
    private static final class EntityPropertiesHandler implements LootConditionHandler {
        @Override
        @Nullable
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof LootItemEntityPropertyCondition(
                    Optional<EntityPredicate> predicate, LootContext.EntityTarget entityTarget
            ))) {
                return null;
            }
            ResourceLocation id = keyOf(condition);
            if (predicate.isEmpty()) {
                return new LootConditionInfo(id,
                        Component.translatable(I18N_PREFIX + "entity_properties_target",
                                entityTargetName(entityTarget)), null);
            }
            Component targetName = entityTargetName(entityTarget);
            PredicateDetails details = describeEntityPredicate(id, predicate.get(), targetName, 0);
            LootConditionInfo info = new LootConditionInfo(id,
                    Component.translatable(I18N_PREFIX + "entity_properties_target", targetName),
                    null, details.children());
            return details.partial() ? partial(info) : info;
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }

    private static PredicateDetails describeEntityPredicate(ResourceLocation ownerId, EntityPredicate entityPred,
                                                            Component targetName, int depth) {
        List<LootConditionInfo> children = new ArrayList<>();
        boolean hasPartial = entityPred.distanceToPlayer().isPresent()
                || entityPred.movement().isPresent()
                || entityPred.nbt().isPresent()
                || entityPred.periodicTick().isPresent()
                || entityPred.slots().isPresent()
                || entityPred.targetedEntity().isPresent();

        Optional<EntityTypePredicate> entityType = entityPred.entityType();
        if (entityType.isPresent()) {
            List<Component> typeNames = new ArrayList<>();
            entityType.get().types().unwrap()
                    .ifLeft(tag -> typeNames.add(LootReadableFormat.tagDisplay("entity_type", tag.location())))
                    .ifRight(holders -> holders.forEach(holder -> typeNames.add(holder.value().getDescription())));
            if (!typeNames.isEmpty()) {
                children.add(new LootConditionInfo(ownerId,
                        Component.translatable(I18N_PREFIX + "entity_properties_types",
                                targetName, LootReadableFormat.joinList(typeNames)), null));
            }
        }
        entityPred.flags().ifPresent(flags -> appendEntityFlags(ownerId, children, flags));
        entityPred.location().located().ifPresent(loc -> {
            PredicateDetails locDetails = describeLocationPredicate(ownerId, loc, null);
            children.addAll(locDetails.children());
            if (locDetails.partial()) {
                children.add(partial(simpleChild(ownerId, "location_check")));
            }
        });
        entityPred.location().steppingOn().ifPresent(stepping -> {
            PredicateDetails stepDetails = describeLocationPredicate(ownerId, stepping, null);
            if (!stepDetails.children().isEmpty()) {
                LootConditionInfo wrapper = new LootConditionInfo(ownerId,
                        Component.translatable(I18N_PREFIX + "entity_properties_stepping_on"),
                        null, stepDetails.children());
                children.add(stepDetails.partial() ? partial(wrapper) : wrapper);
            }
        });
        if (entityPred.location().affectsMovement().isPresent()) {
            hasPartial = true;
        }
        entityPred.effects().ifPresent(effects -> appendMobEffects(ownerId, children, effects));
        entityPred.equipment().ifPresent(equipment -> appendEntityEquipment(ownerId, children, equipment));
        entityPred.team().ifPresent(team -> children.add(new LootConditionInfo(ownerId,
                Component.translatable(I18N_PREFIX + "entity_properties_team", team), null)));

        Optional<EntitySubPredicate> subPredicate = entityPred.subPredicate();
        if (subPredicate.isPresent()) {
            switch (subPredicate.get()) {
                case FishingHookPredicate(var inOpenWater) -> {
                    String key = inOpenWater.map(openWater -> openWater
                                ? "entity_properties_fishing_open_water"
                                : "entity_properties_fishing_not_open_water")
                            .orElse("entity_properties_fishing");
                    children.add(new LootConditionInfo(ownerId, Component.translatable(I18N_PREFIX + key), null));
                }
                case SlimePredicate(var size) -> {
                    String sizeText = LootReadableFormat.intBounds(size);
                    if (sizeText != null) {
                        children.add(new LootConditionInfo(ownerId,
                                Component.translatable(I18N_PREFIX + "entity_properties_slime_size", sizeText), null));
                    }
                }
                case RaiderPredicate(var hasRaid, var isCaptain) -> {
                    if (isCaptain) children.add(simpleChild(ownerId, "entity_properties_raider_captain"));
                    if (hasRaid) children.add(simpleChild(ownerId, "entity_properties_raider_in_raid"));
                }
                default -> hasPartial = true;
            }
        }
        if (entityPred.vehicle().isPresent()) {
            if (depth < MAX_ENTITY_PREDICATE_DEPTH) {
                Component vehicleLabel = Component.translatable(I18N_PREFIX + "entity_properties_vehicle");
                PredicateDetails vehicleDetails = describeEntityPredicate(ownerId, entityPred.vehicle().get(),
                        vehicleLabel, depth + 1);
                LootConditionInfo vehicleNode = new LootConditionInfo(ownerId, vehicleLabel, null, vehicleDetails.children());
                children.add(vehicleDetails.partial() ? partial(vehicleNode) : vehicleNode);
            } else {
                hasPartial = true;
            }
        }
        if (entityPred.passenger().isPresent()) {
            if (depth < MAX_ENTITY_PREDICATE_DEPTH) {
                Component passengerLabel = Component.translatable(I18N_PREFIX + "entity_properties_passenger");
                PredicateDetails passengerDetails = describeEntityPredicate(ownerId, entityPred.passenger().get(),
                        passengerLabel, depth + 1);
                LootConditionInfo passengerNode = new LootConditionInfo(ownerId, passengerLabel, null, passengerDetails.children());
                children.add(passengerDetails.partial() ? partial(passengerNode) : passengerNode);
            } else {
                hasPartial = true;
            }
        }
        return new PredicateDetails(children, hasPartial);
    }

    private static void appendEntityFlags(ResourceLocation ownerId, List<LootConditionInfo> children,
                                          EntityFlagsPredicate flags) {
        flags.isOnFire().ifPresent(v -> children.add(simpleChild(ownerId,
                v ? "entity_flag.on_fire" : "entity_flag.not_on_fire")));
        flags.isCrouching().ifPresent(v -> children.add(simpleChild(ownerId,
                v ? "entity_flag.sneaking" : "entity_flag.not_sneaking")));
        flags.isSprinting().ifPresent(v -> children.add(simpleChild(ownerId,
                v ? "entity_flag.sprinting" : "entity_flag.not_sprinting")));
        flags.isSwimming().ifPresent(v -> children.add(simpleChild(ownerId,
                v ? "entity_flag.swimming" : "entity_flag.not_swimming")));
        flags.isBaby().ifPresent(v -> children.add(simpleChild(ownerId,
                v ? "entity_flag.baby" : "entity_flag.adult")));
        flags.isOnGround().ifPresent(v -> children.add(simpleChild(ownerId,
                v ? "entity_flag.on_ground" : "entity_flag.airborne")));
        flags.isFlying().ifPresent(v -> children.add(simpleChild(ownerId,
                v ? "entity_flag.flying" : "entity_flag.not_flying")));
    }

    private static void appendMobEffects(ResourceLocation ownerId, List<LootConditionInfo> children,
                                         MobEffectsPredicate effects) {
        var ordered = effects.effectMap().entrySet().stream()
                .sorted(Comparator.comparing(entry ->
                        Objects.requireNonNull(BuiltInRegistries.MOB_EFFECT.getKey(entry.getKey().value()))))
                .toList();
        for (var entry : ordered) {
            Component name = entry.getKey().value().getDisplayName();
            MinMaxBounds.Ints amp = entry.getValue().amplifier();
            if (amp.min().isPresent() && amp.min().get() > 0) {
                name = Component.empty().append(name).append(" ≥ ")
                        .append(LootReadableFormat.levelDisplay(amp.min().get() + 1));
            }
            children.add(new LootConditionInfo(ownerId,
                    Component.translatable(I18N_PREFIX + "entity_properties_effect", name), null));
        }
    }

    private static void appendEntityEquipment(ResourceLocation ownerId, List<LootConditionInfo> children,
                                              EntityEquipmentPredicate equipment) {
        appendEquipmentSlot(ownerId, children, "head", equipment.head().orElse(null));
        appendEquipmentSlot(ownerId, children, "chest", equipment.chest().orElse(null));
        appendEquipmentSlot(ownerId, children, "legs", equipment.legs().orElse(null));
        appendEquipmentSlot(ownerId, children, "feet", equipment.feet().orElse(null));
        appendEquipmentSlot(ownerId, children, "body", equipment.body().orElse(null));
        appendEquipmentSlot(ownerId, children, "mainhand", equipment.mainhand().orElse(null));
        appendEquipmentSlot(ownerId, children, "offhand", equipment.offhand().orElse(null));
    }

    private static void appendEquipmentSlot(ResourceLocation ownerId, List<LootConditionInfo> children,
                                            String slotKey, @Nullable ItemPredicate predicate) {
        if (predicate == null) {
            return;
        }
        Component slotName = Component.translatable(
                "screen.unsuspiciousblock.archaeology_journal.function.param.slot." + slotKey);
        Component itemText = predicate.items().isPresent()
                ? describeItemNames(predicate.items().get())
                : Component.translatable(I18N_PREFIX + "match_tool");
        ItemPredicateDetails sub = describeItemSubConstraints(ownerId, predicate);
        LootConditionInfo info = new LootConditionInfo(ownerId,
                Component.translatable(I18N_PREFIX + "entity_properties_equipment", slotName, itemText),
                null, sub.children());
        children.add(sub.partial() ? partial(info) : info);
    }

    /**
     * 处理 entity_scores：展示目标实体、objective 名称和分数范围；范围回落到 JSON 时该行标记有保留。
     */
    private static final class EntityScoresHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof EntityHasScoreCondition(
                    Map<String, IntRange> scores,
                    LootContext.EntityTarget entityTarget
            ))) {
                return null;
            }
            List<LootConditionInfo> children = scores.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(score -> scoreInfo(condition, score))
                    .toList();
            return new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "entity_scores_target",
                            entityTargetName(entityTarget)), null, children);
        }

        private LootConditionInfo scoreInfo(LootItemCondition condition, Map.Entry<String, IntRange> score) {
            RangeDescription range = describeRange(score.getValue());
            LootConditionInfo info = new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "entity_scores_value",
                            score.getKey(), range.text()), null);
            return range.lossy() ? partial(info) : info;
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }

    /**
     * 处理 damage_source_properties：展示本地化伤害类型标签、直接/间接伤害与伤害实体摘要。
     */
    private static final class DamageSourcePropertiesHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            ResourceLocation id = keyOf(condition);
            if (!(condition instanceof DamageSourceCondition(Optional<DamageSourcePredicate> predicateOptional))
                    || predicateOptional.isEmpty()) {
                return new LootConditionInfo(id,
                        Component.translatable(I18N_PREFIX + "damage_source_properties"), null);
            }
            DamageSourcePredicate predicate = predicateOptional.get();
            List<LootConditionInfo> children = new ArrayList<>();
            boolean hasPartial = false;
            for (TagPredicate<DamageType> tag : predicate.tags()) {
                children.add(new LootConditionInfo(id,
                        Component.translatable(I18N_PREFIX
                                        + (tag.expected() ? "damage_source_tag" : "damage_source_not_tag"),
                                LootReadableFormat.tagDisplay("damage_type", tag.tag().location())), null));
            }
            predicate.isDirect().ifPresent(direct -> children.add(new LootConditionInfo(id,
                    Component.translatable(I18N_PREFIX
                            + (direct ? "damage_source_direct" : "damage_source_indirect")), null)));
            if (predicate.directEntity().isPresent()) {
                Component label = Component.translatable(I18N_PREFIX + "damage_source_direct_entity");
                PredicateDetails entityDetails = describeEntityPredicate(id, predicate.directEntity().get(), label, 0);
                LootConditionInfo node = new LootConditionInfo(id, label, null, entityDetails.children());
                if (entityDetails.partial() || entityDetails.children().isEmpty()) {
                    node = partial(node);
                    hasPartial = true;
                }
                children.add(node);
            }
            if (predicate.sourceEntity().isPresent()) {
                Component label = Component.translatable(I18N_PREFIX + "damage_source_source_entity");
                PredicateDetails entityDetails = describeEntityPredicate(id, predicate.sourceEntity().get(), label, 0);
                LootConditionInfo node = new LootConditionInfo(id, label, null, entityDetails.children());
                if (entityDetails.partial() || entityDetails.children().isEmpty()) {
                    node = partial(node);
                    hasPartial = true;
                }
                children.add(node);
            }
            LootConditionInfo info = new LootConditionInfo(id,
                    Component.translatable(I18N_PREFIX + "damage_source_properties"), null, children);
            return hasPartial ? partial(info) : info;
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }

    // ==================== 类别 D：组合条件 ====================

    /**
     * 处理 inverted：递归分析 term 子条件
     */
    private static final class InvertedHandler implements LootConditionHandler {
        @Override
        @Nullable
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof InvertedLootItemCondition(LootItemCondition term))) {
                return null;
            }
            List<LootConditionInfo> analyzed = analyzeAll(List.of(term));
            LootConditionInfo childInfo = analyzed.isEmpty()
                    ? fallbackInfo(BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(term.getType()))
                    : analyzed.getFirst();
            return inheritChildFidelity(LootConditionInfo.branch(ConditionTree.Kind.NOT, keyOf(condition),
                    Component.translatable(I18N_PREFIX + "inverted", childInfo.description()), List.of(childInfo)));
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.PROBABILISTIC;
        }
    }

    /**
     * 处理 any_of：递归分析 terms 数组，OR 语义
     */
    private static final class AnyOfHandler implements LootConditionHandler {
        @Override
        @Nullable
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof AnyOfCondition anyOf)) {
                return null;
            }
            List<LootItemCondition> terms = compositeTerms(anyOf);
            if (terms == null) return null;
            List<LootConditionInfo> children = analyzeAll(terms);
            return inheritChildFidelity(LootConditionInfo.branch(ConditionTree.Kind.ANY, keyOf(condition),
                    Component.translatable(I18N_PREFIX + "any_of"), children));
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.PROBABILISTIC;
        }
    }

    /**
     * 处理 all_of：递归分析 terms 数组，AND 语义
     */
    private static final class AllOfHandler implements LootConditionHandler {
        @Override
        @Nullable
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof AllOfCondition allOf)) {
                return null;
            }
            List<LootItemCondition> terms = compositeTerms(allOf);
            if (terms == null) return null;
            List<LootConditionInfo> children = analyzeAll(terms);
            return inheritChildFidelity(LootConditionInfo.branch(ConditionTree.Kind.ALL, keyOf(condition),
                    Component.translatable(I18N_PREFIX + "all_of"), children));
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.PROBABILISTIC;
        }
    }

    // ==================== 类别 E：引用 ====================

    /**
     * 处理 reference：若当前存在只读预览上下文，则安全展开被引用的数据包条件（限深防环）；
     * 无法解析或发生循环引用时退回可读占位提示并标记有保留。
     */
    private static final class ReferenceHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            ResourceLocation refId = condition instanceof ConditionReference(ResourceKey<LootItemCondition> key)
                    ? key.location() : null;
            LootFunctionPreviewContext previewContext = LootFunctionDescriptions.previewContext();
            if (refId != null && previewContext != null) {
                Set<ResourceLocation> active = ACTIVE_REFERENCES.get();
                if (active.size() < MAX_REFERENCE_DEPTH && active.add(refId)) {
                    try {
                        LootItemCondition target = previewContext.predicate(refId);
                        if (target != null) {
                            List<LootConditionInfo> expanded = analyzeAll(List.of(target));
                            if (!expanded.isEmpty()) {
                                LootConditionInfo resolved = expanded.getFirst();
                                // 保留 reference 条件类型与原始身份，只借用展开后的可读描述与子行，避免破坏场景求解器语义
                                LootConditionInfo display = LootConditionInfo.withDisplayOf(keyOf(condition), resolved);
                                String fidelity = resolved.metadata().get(FIDELITY_METADATA_KEY);
                                if (FIDELITY_UNREADABLE.equals(fidelity)) {
                                    return unreadable(display);
                                }
                                return FIDELITY_PARTIAL.equals(fidelity) ? partial(display) : display;
                            }
                        }
                    } finally {
                        active.remove(refId);
                        if (active.isEmpty()) {
                            ACTIVE_REFERENCES.remove();
                        }
                    }
                }
            }
            String display = refId != null ? LootReadableFormat.humanizePath(refId.getPath()) : "?";
            return partial(new LootConditionInfo(keyOf(condition),
                    Component.translatable(I18N_PREFIX + "reference", display), null)
                    .withSemantics(new ConditionSemantics.Unknown("condition_reference")));
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public UncertaintyLevel uncertaintyLevel() {
            return UncertaintyLevel.RUNTIME;
        }
    }
}
