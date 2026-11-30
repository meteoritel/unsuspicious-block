package com.meteorite.unsuspiciousblock.core.loottable.injection;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import java.util.List;

/** 平台适配器明确声明的注入规则；来源是实现者，不由物品 namespace 猜测。 */
public record DeclaredLootInjection(LootResultSignature signature, String source, String mode, float chance,
                                    List<LootConditionInfo> conditions, boolean countsForCompletion) {
    public DeclaredLootInjection { conditions = List.copyOf(conditions); }
}
