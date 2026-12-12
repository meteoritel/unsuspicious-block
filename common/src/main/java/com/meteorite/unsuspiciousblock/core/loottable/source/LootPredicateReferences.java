package com.meteorite.unsuspiciousblock.core.loottable.source;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/** 在同一重载资源视图中展开具名谓词，用当前路径限制递归。 */
public final class LootPredicateReferences {
    private static final int MAX_REFERENCE_DEPTH = 4;

    private final Function<ResourceLocation, LootItemCondition> lookup;
    private final Set<ResourceLocation> active = new HashSet<>();

    public LootPredicateReferences(Function<ResourceLocation, LootItemCondition> lookup) {
        this.lookup = lookup;
    }

    /** 在引用处绑定求值或描述。缺失、循环或达到深度限制时交还调用方的缺口结果。 */
    public <T> T expand(ResourceLocation id, Function<LootItemCondition, T> bind, T unresolved) {
        if (active.size() == MAX_REFERENCE_DEPTH || !active.add(id)) {
            return unresolved;
        }
        try {
            LootItemCondition target = lookup.apply(id);
            return target == null ? unresolved : bind.apply(target);
        } finally {
            active.remove(id);
        }
    }

    /** 诊断遍历保留当前路径上的失败原因，菱形引用的兄弟路径独立。 */
    public String inspect(ResourceLocation id, Consumer<LootItemCondition> visitor) {
        if (active.contains(id)) {
            return "cycle";
        }
        if (active.size() == MAX_REFERENCE_DEPTH) {
            return "depth_limit";
        }
        return visit(id, visitor) ? "resolved" : "missing";
    }

    /** 在当前引用路径中遍历目标，返回引用是否可达。 */
    public boolean visit(ResourceLocation id, Consumer<LootItemCondition> visit) {
        return expand(id, target -> {
            visit.accept(target);
            return true;
        }, false);
    }
}
