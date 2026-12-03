package com.meteorite.unsuspiciousblock.core.loottable.condition;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTypeDescriptor;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;

import java.util.Set;

import com.mojang.serialization.MapCodec;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.enchantment.LevelBasedValue;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemConditionType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 模组战利品条件类型注册中心——暴露 codec 并持有平台注册后的 {@link LootItemConditionType}。
 * <p>
 * 实际注册由平台代码完成：NeoForge 使用 {@code DeferredRegister}，
 * Fabric 使用 {@code Registry.register()}。
 */
public final class ModLootConditions {

    /**
     * 规范条件名——"工具附魔门槛 + 可选按等级变化的概率"。
     */
    public static final ResourceLocation TOOL_ENCHANTMENT =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "tool_enchantment");

    public static final MapCodec<ToolEnchantmentCondition> TOOL_ENCHANTMENT_CODEC =
            ToolEnchantmentCondition.CODEC;
    /** 捕获的世界来源和原版谓词。 */
    public static final ResourceLocation LOOT_WORLD = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_world");

    private static Supplier<LootItemConditionType> toolEnchantmentType;
    private static Supplier<LootItemConditionType> lootWorldType;

    private ModLootConditions() {
    }

    /**
     * 使用时读取平台注册类型，绑定本身不求值 DeferredHolder。
     */
    public static LootItemConditionType toolEnchantment() {
        if (toolEnchantmentType == null) {
            throw new IllegalStateException("The tool_enchantment condition type has not been bound during common initialization");
        }
        return toolEnchantmentType.get();
    }

    /** 使用时解析已注册的世界条件类型。 */
    public static LootItemConditionType lootWorld() {
        return lootWorldType.get();
    }

    /**
     * 注册该条件的静态描述。
     * <p>
     * 父行是附魔的展示名（取自附魔自带的 description 组件，无需手工拼 key）；
     * 等级门槛仅在 {@code min_level > 1} 时出子行，概率子行仅在给出 {@code chance} 时出现，
     * 避免"需要等级 ≥ 1"与"无额外概率"这类噪音行。
     */
    public static void registerAnalysisHandlers(Supplier<LootItemConditionType> type,
                                                Supplier<LootItemConditionType> worldType) {
        if (toolEnchantmentType != null) {
            throw new IllegalStateException("The tool_enchantment condition type is already bound");
        }
        toolEnchantmentType = Objects.requireNonNull(type, "tool_enchantment type supplier");
        lootWorldType = worldType;
        LootConditionHandlers.register(LOOT_WORLD, new ConditionTypeDescriptor(
                new WorldConditionDescription(), Set.of(ConditionTypeDescriptor.Capability.SCENARIO), Set.of()));
        LootConditionHandlers.register(TOOL_ENCHANTMENT, new ConditionTypeDescriptor(
                new ToolEnchantmentDescriptionHandler(), Set.of(ConditionTypeDescriptor.Capability.TOOL,
                ConditionTypeDescriptor.Capability.ENCHANTMENT_LEVEL, ConditionTypeDescriptor.Capability.RANDOM,
                ConditionTypeDescriptor.Capability.SECONDARY), Set.of()));
    }

    private static final class WorldConditionDescription implements LootConditionHandler {
        private static final String METADATA_TRUNCATE_ORIGIN = "world_origin_truncated";

        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            var world = (LootWorldCondition) condition;
            var delegate = LootConditionHandlers.analyzeAll(List.of(world.predicate())).getFirst();
            // 默认上下文与战利品自身实体对玩家无额外区分价值，直接透传内部谓词文案；仅非默认主体保留简短主语。
            Component text = world.entity()
                    .filter(entity -> entity != EntityTarget.THIS)
                    .<Component>map(entity -> Component.translatable(
                            LootConditionHandlers.I18N_PREFIX + "world_source." + entity.getSerializedName(),
                            delegate.description()))
                    .orElseGet(delegate::description);
            var metadata = delegate.metadata();
            if (world.truncateOrigin()) {
                var enriched = new LinkedHashMap<>(metadata);
                enriched.put(METADATA_TRUNCATE_ORIGIN, "true");
                metadata = Map.copyOf(enriched);
            }
            return new LootConditionInfo(LOOT_WORLD, text, null, ConditionTree.Kind.LEAF, List.of(),
                    delegate.displayRows(), metadata, null);
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }
    }

    /**
     * 工具附魔条件的展示处理器。
     * <p>
     * {@code Constant} 与 {@code Linear} 的取值能在一行内准确表达；其余 {@link LevelBasedValue}
     * 变体不保证单调递增，因此用中性文案并标记 {@code partial}，不声称概率随等级提升。
     */
    private static final class ToolEnchantmentDescriptionHandler implements LootConditionHandler {
        @Override
        public LootConditionInfo analyze(LootItemCondition condition) {
            if (!(condition instanceof ToolEnchantmentCondition(var enchantment, int minLevel, var chance))) {
                return null;
            }
            List<LootConditionInfo> children = new ArrayList<>();
            if (minLevel > ToolEnchantmentCondition.DEFAULT_MIN_LEVEL) {
                children.add(row("tool_enchantment_min_level", minLevel));
            }
            chance.ifPresent(value -> children.add(chanceRow(value)));
            LootConditionInfo info = new LootConditionInfo(TOOL_ENCHANTMENT,
                    enchantment.value().description(), null, children);
            String enchantmentId = enchantment.unwrapKey()
                    .map(key -> key.location().toString())
                    .orElse(null);
            if (enchantmentId != null) {
                info = info.withMetadata(ScenarioConditionEvaluator.METADATA_ENCHANTMENT, enchantmentId)
                        .withMetadata(ScenarioConditionEvaluator.METADATA_MIN_LEVEL,
                                Integer.toString(minLevel));
            }
            List<Float> probabilities = new ArrayList<>();
            for (int level = 0; level <= ScenarioParams.MAX_ENCHANTMENT_LEVEL; level++) {
                probabilities.add(level < minLevel ? 0F
                        : chance.isPresent() ? chance.get().calculate(level) : 1F);
            }
            return enchantmentId == null ? info : info.withSemantics(new ConditionSemantics.EnchantedChance(
                    ResourceLocation.parse(enchantmentId), probabilities));
        }

        private LootConditionInfo chanceRow(LevelBasedValue chance) {
            LootReadableFormat.FormattedValue formatted = LootReadableFormat.levelBasedChance(chance);
            LootConditionInfo info = row("tool_enchantment_chance_value", formatted.text());
            return formatted.partial() ? LootConditionHandlers.partial(info) : info;
        }

        private LootConditionInfo row(String key, Object... args) {
            return new LootConditionInfo(TOOL_ENCHANTMENT,
                    Component.translatable(LootConditionHandlers.I18N_PREFIX + key, args), null);
        }

        @Override
        public boolean addsUncertainty() {
            return true;
        }

        @Override
        public LootConditionHandler.UncertaintyLevel uncertaintyLevel() {
            // 资格的成立依赖工具运行时状态（附魔等级），概率也只在场景假定的等级下成立
            return LootConditionHandler.UncertaintyLevel.RUNTIME;
        }
    }
}
