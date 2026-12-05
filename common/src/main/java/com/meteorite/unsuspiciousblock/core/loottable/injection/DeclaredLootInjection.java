package com.meteorite.unsuspiciousblock.core.loottable.injection;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootPathQuantity;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 平台规则的物品投影，保留来源和产物或触发仍待运行时确定的状态。 */
public record DeclaredLootInjection(LootResultSignature signature, String source, String mode, float chance,
                                    List<LootConditionInfo> conditions, boolean countsForCompletion, boolean unresolved,
                                    @Nullable LootPathQuantity quantity) {
    public DeclaredLootInjection { conditions = List.copyOf(conditions); }
}
