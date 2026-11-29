package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootParseUtil;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

/** 目录代表场景提供的上下文参数，来源由实际宿主抽取入口决定。 */
record LootHost(LootContextParamSet parameters, boolean tool, boolean origin, Actor actor) {
    enum Actor { PLAYER, FISHING_HOOK, OTHER, UNRESOLVED }

    static LootHost representative(ResourceLocation table, String type, LootContextParamSet parameters) {
        String declared = LootParseUtil.normalizeType(type);
        if (parameters == LootContextParamSets.FISHING) return new LootHost(parameters, true, true, Actor.FISHING_HOOK);
        if (declared.equals("archaeology") || table.getPath().startsWith("archaeology/")) {
            // 刷拭用 CHEST 参数集，刷子参与玩家操作但不进入 LootParams。
            return new LootHost(LootContextParamSets.CHEST, false, true, Actor.PLAYER);
        }
        if (table.getPath().startsWith("gameplay/panning/")) return new LootHost(LootContextParamSets.BLOCK, true, true, Actor.PLAYER);
        if (parameters == LootContextParamSets.CHEST) return new LootHost(parameters, false, true, Actor.PLAYER);
        return new LootHost(parameters, parameters.isAllowed(LootContextParams.TOOL), parameters.isAllowed(LootContextParams.ORIGIN),
                parameters.isAllowed(LootContextParams.THIS_ENTITY) ? Actor.UNRESOLVED : Actor.OTHER);
    }

    boolean admits(LootModifierRule.Scope scope) {
        if (scope.requiresPlayer() && (actor == Actor.OTHER || actor == Actor.FISHING_HOOK)) return false;
        return scope.required().stream().allMatch(this::mightProvide)
                && scope.absent().stream().noneMatch(this::provides);
    }

    Gate test(LootModifierRule.ParameterTest test) {
        if (!mightProvide(test.parameter())) return test.matches() ? Gate.NEVER : Gate.ALWAYS;
        if (test.type() == null && provides(test.parameter())) return test.matches() ? Gate.ALWAYS : Gate.NEVER;
        if (test.type() != null && test.parameter() == LootContextParams.THIS_ENTITY) {
            Class<?> type = switch (actor) {
                case PLAYER -> ServerPlayer.class;
                case FISHING_HOOK -> FishingHook.class;
                case OTHER, UNRESOLVED -> null;
            };
            if (type != null && test.type().isAssignableFrom(type)) {
                if (provides(test.parameter())) return test.matches() ? Gate.ALWAYS : Gate.NEVER;
            } else if (type != null && !test.type().isInterface() && !type.isAssignableFrom(test.type())) {
                return test.matches() ? Gate.NEVER : Gate.ALWAYS;
            }
        }
        return new Gate(1, UnknownReason.WORLD_FACT);
    }

    private boolean mightProvide(LootContextParam<?> parameter) {
        if (parameter == LootContextParams.ORIGIN) return origin;
        if (parameter == LootContextParams.TOOL) return tool;
        if (parameter == LootContextParams.THIS_ENTITY) return actor != Actor.OTHER;
        return parameters.isAllowed(parameter);
    }

    private boolean provides(LootContextParam<?> parameter) {
        return parameter == LootContextParams.ORIGIN ? origin : parameters.getRequired().contains(parameter);
    }
}
