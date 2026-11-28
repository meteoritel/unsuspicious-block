package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 自然引信在原版 AI tick 之前推进，因此在引信读取方向之前复核目标。 */
@Mixin(Creeper.class)
public abstract class CreeperFuseAuraMixin extends Monster {
    protected CreeperFuseAuraMixin(EntityType<? extends Monster> type, Level level) {
        super(type, level);
    }

    @ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Creeper;getSwellDir()I"))
    private int unsuspiciousblock$filterNaturalFuse(int direction) {
        Creeper creeper = (Creeper) (Object) this;
        if (direction <= 0 || creeper.isIgnited() || !AuraRepulsion.isActive(creeper)) {
            return direction;
        }
        if (AuraRepulsion.isProtectedTarget(creeper, creeper.getTarget())) {
            return -1;
        }
        // 目标可以先于运行中的 Goal 切换，故正向引信仍需复核缓存。
        for (WrappedGoal goal : goalSelector.getAvailableGoals()) {
            if (goal.isRunning() && goal.getGoal() instanceof SwellGoalAuraAccessor swell
                    && AuraRepulsion.isProtectedTarget(creeper, swell.unsuspiciousblock$getSwellTarget())) {
                return -1;
            }
        }
        return direction;
    }
}
