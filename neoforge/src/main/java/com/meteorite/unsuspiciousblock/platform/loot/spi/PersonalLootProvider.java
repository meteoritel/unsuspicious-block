package com.meteorite.unsuspiciousblock.platform.loot.spi;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

/** 按 GLM Codec 类型注册的个人态适配器。可显式注册或经 ServiceLoader 发现。 */
public interface PersonalLootProvider {
    /** 声明类型、来源、语义版本与适用模组版本。 */
    LootSemanticsRegistry.Target target();

    /** 实例缺少所需只读能力时返回原因，返回空值表示参与同层裁决。 */
    @SuppressWarnings("unused") // 外部实现按需检查实例及上下文。
    default @Nullable String personalUnsupportedReason(IGlobalLootModifier modifier, AnalysisContext context) {
        return null;
    }

    /** 仅对唯一适用的候选调用。可读取实际修改器，返回空值让下一允许层接手。 */
    @SuppressWarnings("unused") // 兼容只实现单参数绑定的提供方。
    default @Nullable PersonalLootRule bindPersonal(ResourceLocation modifierId, IGlobalLootModifier modifier,
                                                    AnalysisContext context) {
        return bind(modifierId);
    }

    /** 按活跃实例 ID 绑定只读规则，无关实例返回空。禁止执行修改器或初始化游戏状态。 */
    @Nullable PersonalLootRule bind(ResourceLocation modifierId);
}
