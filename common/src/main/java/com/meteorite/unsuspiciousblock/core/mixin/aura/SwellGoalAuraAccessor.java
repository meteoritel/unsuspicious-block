package com.meteorite.unsuspiciousblock.core.mixin.aura;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.SwellGoal;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 引信在 Goal 调度前推进，因此需要读取正在运行的蓄爆缓存。 */
@Mixin(SwellGoal.class)
public interface SwellGoalAuraAccessor {
    /** 返回该次蓄爆已缓存的攻击目标。 */
    @Accessor("target")
    @Nullable LivingEntity unsuspiciousblock$getSwellTarget();
}
