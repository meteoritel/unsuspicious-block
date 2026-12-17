package com.meteorite.unsuspiciousblock.core.loottable.graph;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.enchantment.ModEnchantments;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootParseUtil;
import com.meteorite.unsuspiciousblock.core.loottable.condition.ToolEnchantmentCondition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.MergeMode;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.LevelBasedValue;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 钓鱼表身份、Fabric 注入门槛与模拟上下文类型的声明。
 * <p>
 * 引用图从生效规则读取平台注入位置与外层条件，供目录展示和执行遍历共用。
 */
public final class RuntimeLootLinks {
    /** 原版钓鱼表——Fabric 加载期注入池与 NeoForge GLM 的挂载点。 */
    public static final ResourceLocation FISHING_TABLE =
            ResourceLocation.withDefaultNamespace("gameplay/fishing");

    /** 泥底打捞子表，由平台机制挂到钓鱼表。 */
    public static final ResourceLocation MUD_DREDGING_TABLE =
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "gameplay/fishing/mud_dredging");

    /** 泥底打捞子表的 {@link ResourceKey}，供 Fabric 注入具名引用。 */
    public static final ResourceKey<LootTable> MUD_DREDGING_TABLE_KEY =
            ResourceKey.create(Registries.LOOT_TABLE, MUD_DREDGING_TABLE);

    /** 原版与模组钓鱼表声明的战利品表类型，表示模拟需要钓鱼上下文（默认钓竿、假浮标）。 */
    private static final String FISHING_DECLARED_TYPE = "fishing";

    /** Fabric 泥底打捞门槛的概率曲线，基础 20%，每高一级加 10 个百分点。 */
    private static final LevelBasedValue MUD_DREDGING_CHANCE = new LevelBasedValue.Linear(0.2F, 0.1F);

    /** Fabric 父表注入池使用的附魔门槛，与 NeoForge 修改器 JSON 由接线检查核对。 */
    public static final InjectionGate MUD_DREDGING_GATE = new InjectionGate(
            ModEnchantments.MUD_DREDGING.location(), ToolEnchantmentCondition.DEFAULT_MIN_LEVEL,
            Optional.of(MUD_DREDGING_CHANCE));

    private RuntimeLootLinks() {
    }

    /**
     * 平台在源表中注入目标表的调用，保留生效规则的条件供目录与场景分析读取。
     */
    public record InjectionEdge(LootCallSite call, ResourceLocation modifier, String owner,
                                MergeMode mode, List<TriggerSpec> triggers, boolean countsForCompletion,
                                List<LootConditionInfo> conditions, @Nullable String unreadableSource) {
        public InjectionEdge {
            triggers = List.copyOf(triggers);
            conditions = List.copyOf(conditions);
        }

        public ResourceLocation source() { return call.source(); }

        public ResourceLocation target() { return call.target(); }

    }

    /**
     * 注入时按工具附魔、最低等级与概率曲线构造条件，供 Fabric 父表注入池使用。
     */
    public record InjectionGate(ResourceLocation enchantmentId, int minLevel,
                                Optional<LevelBasedValue> chance) {
        public InjectionGate {
            Objects.requireNonNull(enchantmentId, "enchantmentId");
            Objects.requireNonNull(chance, "chance");
            if (minLevel < ToolEnchantmentCondition.DEFAULT_MIN_LEVEL) {
                throw new IllegalArgumentException("The minimum injection level must be at least "
                        + ToolEnchantmentCondition.DEFAULT_MIN_LEVEL);
            }
            chance = chance.map(Objects::requireNonNull);
        }

        /** 构造该门槛实际使用的条件；注册表里缺这个附魔时抛错（与数据包改坏表层同型）。 */
        public ToolEnchantmentCondition condition(HolderLookup.Provider registries) {
            Holder<Enchantment> holder = registries.lookupOrThrow(Registries.ENCHANTMENT)
                    .getOrThrow(ResourceKey.create(Registries.ENCHANTMENT, this.enchantmentId));
            return new ToolEnchantmentCondition(holder, this.minLevel, this.chance);
        }
    }

    /** 模拟上下文——决定默认工具与 THIS_ENTITY 的填充方式。 */
    public enum SimulationContext {
        /** 钓鱼上下文：默认钓竿，THIS_ENTITY 填假浮标。 */
        FISHING,
        /** 通用上下文：默认钻石镐，THIS_ENTITY 填假玩家。 */
        GENERIC
    }

    /**
     * 按战利品表自己声明的 {@code type} 判定模拟上下文。
     * <p>
     * 原版与模组的钓鱼族战利品表均在 JSON 顶层声明 {@code "type": "minecraft:fishing"}，
     * 因此读声明类型比按表 id 的 path 猜测更准确：命名里带 fishing 的非钓鱼表不再被误判。
     * 归一化复用 {@link LootParseUtil#normalizeType}，`minecraft:fishing` 与 `fishing` 等价；
     * 缺失或无法识别的声明退回通用上下文。
     */
    public static SimulationContext contextKind(@Nullable String declaredType) {
        return FISHING_DECLARED_TYPE.equals(LootParseUtil.normalizeType(declaredType))
                ? SimulationContext.FISHING
                : SimulationContext.GENERIC;
    }
}
