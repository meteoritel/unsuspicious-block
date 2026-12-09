package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.world.level.storage.loot.parameters.LootContextParam;

import java.util.Set;

/**
 * 准入一次原生条件调用。提供方确认条件只读声明的参数、幸运、查询 ID 和试验随机流。
 * 整个条件须有界且无副作用。试验之间以及与其余规则之间的随机事件独立。
 *
 * @param additionalParams 条件及子项未通过原版参数接口声明的读取
 * @param readsQuery 是否依赖平台查询表 ID
 * @param readsLuck 是否依赖上下文幸运
 */
public record ConditionSampling(Set<LootContextParam<?>> additionalParams, boolean readsQuery, boolean readsLuck) {
    public ConditionSampling {
        additionalParams = Set.copyOf(additionalParams);
    }
}
