package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.IntRange;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.TimeCheck;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.NavigableSet;

/** 静态时间条件只需读取区间断点即可区分不同真值。 */
record ScenarioTime(long period, int min, int max) {
    static @Nullable ScenarioTime read(LootItemCondition condition) {
        if (condition instanceof LootWorldCondition world) condition = world.predicate();
        if (!(condition instanceof TimeCheck(var cycle, var range))) return null;
        long period = cycle.orElse(0L);
        if (cycle.isPresent() && (period <= 0 || period > Integer.MAX_VALUE)) return null;

        var encoded = IntRange.CODEC.encodeStart(JsonOps.INSTANCE, range).result().orElse(null);
        if (encoded == null) return null;
        if (encoded.isJsonPrimitive()) {
            var exact = bound(encoded, 0);
            return exact == null ? null : new ScenarioTime(period, exact, exact);
        }
        var bounds = encoded.getAsJsonObject();
        Integer min = bound(bounds.get("min"), Integer.MIN_VALUE);
        Integer max = bound(bounds.get("max"), Integer.MAX_VALUE);
        return min == null || max == null ? null : new ScenarioTime(period, min, max);
    }

    private static @Nullable Integer bound(@Nullable JsonElement value, int unbounded) {
        if (value == null) return unbounded;
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() ? value.getAsInt() : null;
    }

    static long commonPeriod(Collection<ScenarioTime> conditions) {
        long common = conditions.iterator().next().period();
        for (var condition : conditions) {
            long cycle = condition.period();
            if (common == cycle) continue;
            if (common == 0 || cycle == 0) return -1;
            long a = common;
            long b = cycle;
            while (b != 0) {
                long rest = a % b;
                a = b;
                b = rest;
            }
            common = common / a * cycle;
            if (common > Integer.MAX_VALUE) return -1;
        }
        return common;
    }

    void addBoundaries(NavigableSet<Long> points) {
        if (period == 0) {
            points.add(Integer.toUnsignedLong(Integer.MIN_VALUE));
            points.add(Integer.toUnsignedLong(min));
            if (max < Integer.MAX_VALUE) points.add(Integer.toUnsignedLong(max + 1));
            return;
        }
        if (min >= 0 && min < period) points.add((long) min);
        long after = (long) max + 1;
        if (after >= 0 && after < period) points.add(after);
    }

    boolean matches(long dayTime) {
        int tick = (int) (period == 0 ? dayTime : dayTime % period);
        return tick >= min && tick <= max;
    }

    static ResourceLocation id(long tick) {
        return ResourceLocation.withDefaultNamespace(Long.toString(tick));
    }

    static long tick(ResourceLocation id) {
        return Long.parseLong(id.getPath());
    }
}
