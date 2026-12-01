package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import org.jetbrains.annotations.Nullable;

/** 绑定探险地图查找前提，身份与原版搜索条件一致。 */
public final class ExplorationMapAssumption {
    public static final String METADATA_KEY = "exploration_map_assumption";

    private ExplorationMapAssumption() {}

    /** 原点取自本表宿主，目标、范围与是否跳过已知结构取自函数。 */
    public static ConditionIdentity identity(ExplorationMapFunction function, JsonObject source) {
        int radius = source.has("search_radius") ? source.get("search_radius").getAsInt()
                : ExplorationMapFunction.DEFAULT_SEARCH_RADIUS;
        boolean skipKnown = source.has("skip_existing_chunks") ? source.get("skip_existing_chunks").getAsBoolean()
                : ExplorationMapFunction.DEFAULT_SKIP_EXISTING;
        return new ConditionIdentity("exploration_map:" + function.destination.location() + ':'
                + radius + ':' + skipKnown, true);
    }

    /** 由静态函数描述派生同一前提的可勾选选项。 */
    public static @Nullable LootConditionInfo condition(LootFunctionInfo function) {
        String key = function.metadata().get(METADATA_KEY);
        if (key == null) return null;
        var label = Component.translatable("screen.unsuspiciousblock.archaeology_journal.condition.exploration_map_found",
                function.description());
        return new LootConditionInfo(function.functionType(), label, null)
                .withIdentity(new ConditionIdentity(key, true))
                .withSemantics(new Controlled(Controlled.Control.HYPOTHETICAL));
    }
}
