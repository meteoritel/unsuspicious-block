package com.meteorite.tools.lootprobe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemConditionType;

/** 无 SPI 的试探夹具。隐式依赖走默认的空参数声明。 */
record GuardedTrialCondition(String mode) implements LootItemCondition {
    private static final MapCodec<GuardedTrialCondition> CODEC = Codec.STRING.fieldOf("mode")
            .xmap(GuardedTrialCondition::new, GuardedTrialCondition::mode);
    static final LootItemConditionType TYPE = new LootItemConditionType(CODEC);

    @Override
    public LootItemConditionType getType() {
        return TYPE;
    }

    @Override
    public boolean test(LootContext context) {
        return switch (mode) {
            case "on" -> true;
            case "off" -> false;
            case "random" -> context.getRandom().nextInt(4) == 0;
            case "entity" -> context.getParamOrNull(LootContextParams.THIS_ENTITY) != null;
            case "origin" -> context.hasParam(LootContextParams.ORIGIN);
            default -> throw new IllegalStateException(mode);
        };
    }
}
