package com.meteorite.unsuspiciousblock.core.loottable.condition;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LoadedLootLocation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootContextParamFiller;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemConditionType;
import net.minecraft.world.level.storage.loot.predicates.TimeCheck;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/** 在指定世界读取原版谓词，保留原点坐标的取整方式。 */
public record LootWorldCondition(Optional<EntityTarget> entity, boolean truncateOrigin,
                                 LootItemCondition predicate) implements LootItemCondition {
    private static final Codec<LootItemCondition> WORLD_PREDICATE = LootItemCondition.DIRECT_CODEC.validate(condition ->
            condition instanceof LocationCheck || condition instanceof WeatherCheck || condition instanceof TimeCheck
                    ? DataResult.success(condition) : DataResult.error(() -> "Expected a location, weather or time condition"));

    public static final MapCodec<LootWorldCondition> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            EntityTarget.CODEC.optionalFieldOf("entity").forGetter(LootWorldCondition::entity),
            Codec.BOOL.optionalFieldOf("truncate_origin", false).forGetter(LootWorldCondition::truncateOrigin),
            WORLD_PREDICATE.fieldOf("predicate").forGetter(LootWorldCondition::predicate)
    ).apply(instance, LootWorldCondition::new));

    @Override
    public @NotNull LootItemConditionType getType() {
        return ModLootConditions.lootWorld();
    }

    @Override
    public @NotNull Set<LootContextParam<?>> getReferencedContextParams() {
        var params = new LinkedHashSet<>(predicate.getReferencedContextParams());
        entity.ifPresent(target -> params.add(target.getParam()));
        return Set.copyOf(params);
    }

    @Override
    public boolean test(LootContext context) {
        return Boolean.TRUE.equals(read(context));
    }

    /** 只读取已加载的地点，缺失来源或地点时保留未知。 */
    public @Nullable Boolean read(LootContext context) {
        ServerLevel world = context.getLevel();
        if (entity.isPresent()) {
            var actor = context.getParamOrNull(entity.get().getParam());
            if (actor == null || !(actor.level() instanceof ServerLevel level)) return null;
            world = level;
        }
        if (predicate instanceof LocationCheck check) {
            var origin = context.getParamOrNull(LootContextParams.ORIGIN);
            if (origin == null) return null;
            if (truncateOrigin) origin = new Vec3((int) origin.x, (int) origin.y, (int) origin.z);
            return LoadedLootLocation.test(world, origin, check);
        }
        if (world == context.getLevel()) return predicate.test(context);
        return predicate.test(LootContextParamFiller.createConditionTestContext(world, Vec3.ZERO, ItemStack.EMPTY, null, 0));
    }
}
