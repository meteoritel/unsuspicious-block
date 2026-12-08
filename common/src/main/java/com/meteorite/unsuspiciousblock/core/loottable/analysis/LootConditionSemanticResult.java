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
        if (trigger == null && scope instanceof TableScope.Unrestricted) {
            throw new IllegalArgumentException("A condition result requires a trigger or table restriction");
        }
    }
}
