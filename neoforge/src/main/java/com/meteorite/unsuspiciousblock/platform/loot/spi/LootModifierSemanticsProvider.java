package com.meteorite.unsuspiciousblock.platform.loot.spi;

import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

/** 通过公开能力为一个 NeoForge Codec 类型提供列表语义。 */
public interface LootModifierSemanticsProvider extends LootSemanticsRegistry.StateUsage {
    /** 返回匹配的 Codec 类型、提供方标识和语义版本，用于诊断与缓存。 */
    LootSemanticsRegistry.Target target();

    /** 公开能力不足时返回原因，该实例不参与同层裁决。 */
    @SuppressWarnings("unused") // 由需要核对公开能力的提供方消费。
    default @Nullable String unsupportedReason(IGlobalLootModifier modifier, LootSemanticsRegistry.AnalysisContext context) {
        return null;
    }

    /**
     * 返回内部操作语义，基类外层条件由管线统一应用。
     * 调用 JSON supplier 才会编码，且每次得到隔离副本。编码失败会抛出异常。
     */
    Resolution resolve(ResourceLocation ruleId, IGlobalLootModifier modifier, Supplier<JsonObject> lazyCodecJson,
                       LootSemanticsRegistry.AnalysisContext context);

    /** 核对显式动态依赖。返回空值表示依赖已消失，新令牌使用相同的 namespace 和 key。 */
    default @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
        return captured;
    }

    /** 空 domain 表示提供方主动放弃绑定，诊断可填写原因。 */
    record Resolution(@Nullable LootModifierRule.Domain domain, List<DynamicStateToken> stateTokens,
                      @Nullable String diagnostic) {
        public Resolution {
            stateTokens = List.copyOf(stateTokens);
        }
    }
}
