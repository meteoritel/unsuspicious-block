package com.meteorite.unsuspiciousblock.platform.loot.spi;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionSampling;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

/** 为已注册的战利品条件类型声明概率、表域与玩家说明。 */
public interface LootConditionSemanticsProvider extends LootSemanticsRegistry.StateUsage {
    /** 返回匹配的 LootItemConditionType 注册 ID 及提供方版本信息。 */
    LootSemanticsRegistry.Target target();

    /** 公开能力不足时返回原因，该实例不参与同层裁决。 */
    @SuppressWarnings("unused") // 由需要核对公开能力的提供方消费。
    default @Nullable String unsupportedReason(LootItemCondition condition, LootSemanticsRegistry.AnalysisContext context) {
        return null;
    }

    /** 只读取公开数据。返回空值时由数据包和公共条件层继续处理。 */
    @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, LootSemanticsRegistry.AnalysisContext context);

    /** 显式拒绝本实例的额外调用。拒绝优先于试验契约。 */
    @SuppressWarnings("unused") // 由提供方按实例决定。
    default boolean deniesSampling(LootItemCondition condition, LootSemanticsRegistry.AnalysisContext context) {
        return false;
    }

    /** 静态解析缺失时，可为已确认独立、有界的条件绑定试验契约。 */
    @SuppressWarnings("unused")
    default @Nullable ConditionSampling sampling(LootItemCondition condition, LootSemanticsRegistry.AnalysisContext context) {
        return null;
    }

    /** 核对显式动态依赖。返回空值表示依赖已消失，新令牌使用相同的 namespace 和 key。 */
    default @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
        return captured;
    }
}
