package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Set;

/**
 * 一组自洽条件下的战利品模拟输入，以及该场景适用的解析期物品签名。
 *
 * @param key 由有效输入条件和环境口径派生的场景身份
 * @param profile 已绑定条件的基座 profile
 * @param assumptions 签发的场景假设
 * @param applicableSignatures 场景下静态判定可达的物品签名存储键
 * @param applicableChildTables 场景下静态判定可达的直接子表
 * @param baseline 无条件覆盖且模组全开的全部环境汇总
 */
public record SimulationScenario(String key, SimulationProfile profile,
                                 List<LootConditionInfo> assumptions,
                                 Set<String> applicableSignatures,
                                 Set<ResourceLocation> applicableChildTables,
                                 boolean baseline) {
    public SimulationScenario {
        assumptions = List.copyOf(assumptions);
        applicableSignatures = Set.copyOf(applicableSignatures);
        applicableChildTables = Set.copyOf(applicableChildTables);
    }

    /** 非基准、且工具由参数决定（绝大多数场景）的便利构造。 */
    public SimulationScenario(String key, SimulationProfile profile,
                              List<LootConditionInfo> assumptions,
                              Set<String> applicableSignatures,
                              Set<ResourceLocation> applicableChildTables) {
        this(key, profile, assumptions, applicableSignatures, applicableChildTables, false);
    }

}
