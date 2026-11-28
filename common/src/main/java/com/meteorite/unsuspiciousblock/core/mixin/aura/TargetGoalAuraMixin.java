package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.target.TargetGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 将区域许可应用于索敌 Goal 的反击候选和持续追踪。 */
@Mixin(TargetGoal.class)
public abstract class TargetGoalAuraMixin {
    @WrapOperation(method = "canAttack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;test(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/LivingEntity;)Z"))
    private boolean unsuspiciousblock$checkCandidate(TargetingConditions conditions, LivingEntity mob,
                                                    LivingEntity target, Operation<Boolean> original) {
        return original.call(conditions, mob, target) && !AuraRepulsion.isProtectedTarget(mob, target);
    }

    @WrapOperation(method = "canContinueToUse", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Mob;canAttack(Lnet/minecraft/world/entity/LivingEntity;)Z"))
    private boolean unsuspiciousblock$checkTrackedTarget(Mob mob, LivingEntity target, Operation<Boolean> original) {
        return original.call(mob, target) && !AuraRepulsion.isProtectedTarget(mob, target);
    }
}
