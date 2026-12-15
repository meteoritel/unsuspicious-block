package com.meteorite.unsuspiciousblock.platform.loot.spi;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.PersonalLootRule;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/** 按 GLM Codec 类型注册的个人态适配器。可显式注册或经 ServiceLoader 发现。 */
public interface PersonalLootProvider {
    /** 声明类型、来源、语义版本与适用模组版本。 */
    LootSemanticsRegistry.Target target();

    /** 按活跃实例 ID 绑定只读规则，无关实例返回空。禁止执行修改器或初始化游戏状态。 */
    @Nullable PersonalLootRule bind(ResourceLocation modifierId);
}
