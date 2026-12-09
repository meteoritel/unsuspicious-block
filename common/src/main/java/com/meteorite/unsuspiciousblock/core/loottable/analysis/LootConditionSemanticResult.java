package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/** 冻结条件解析结果，供表域筛选、概率门控、玩家说明和测量指纹共享。 */
public record LootConditionSemanticResult(@Nullable TriggerSpec trigger, TableScope scope,
                                          @Nullable LootConditionInfo description,
                                          @Nullable DynamicStateToken stateToken, boolean cacheable) {
    public LootConditionSemanticResult {
        Objects.requireNonNull(scope);
        if (trigger == null && scope instanceof TableScope.Unrestricted && toolAbility(description) == null) {
            throw new IllegalArgumentException("A condition result requires a trigger, table restriction or tool ability");
        }
    }

    /** 读取同时用于条件展示与场景绑定的工具能力。 */
    public @Nullable ConditionSemantics.ToolAbility toolAbility() {
        return toolAbility(description);
    }

    private static @Nullable ConditionSemantics.ToolAbility toolAbility(@Nullable LootConditionInfo description) {
        return description != null && description.semantics() instanceof ConditionSemantics.ToolAbility ability
                ? ability : null;
    }
}
