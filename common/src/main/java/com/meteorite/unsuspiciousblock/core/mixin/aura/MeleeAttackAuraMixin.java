package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 目标写入被其他模组接管时，近战 Goal 仍按区域许可消费目标。 */
@Mixin(MeleeAttackGoal.class)
public abstract class MeleeAttackAuraMixin {
    @WrapOperation(method = {"canUse", "canContinueToUse", "tick"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/PathfinderMob;getTarget()Lnet/minecraft/world/entity/LivingEntity;"))
    private LivingEntity unsuspiciousblock$readAttackTarget(PathfinderMob mob, Operation<LivingEntity> original) {
        return AuraRepulsion.attackTarget(mob, original.call(mob));
    }
}
