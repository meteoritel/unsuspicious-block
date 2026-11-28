package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraMovement;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 在活体的行走和游泳入口核对相对推进，保留原版地形与液体处理。 */
@Mixin(LivingEntity.class)
public abstract class GroundMovementAuraMixin {
    @WrapOperation(method = {"travel", "handleRelativeFrictionAndCalculateMovement"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;moveRelative(FLnet/minecraft/world/phys/Vec3;)V"))
    private void unsuspiciousblock$checkTravelVelocity(LivingEntity entity, float speed, Vec3 input,
                                                       Operation<Void> original) {
        if (!AuraRepulsion.governsGroundMovement(entity)) {
            original.call(entity, speed, input);
            return;
        }
        Vec3 carried = entity.getDeltaMovement();
        original.call(entity, speed, input);
        Vec3 proposed = entity.getDeltaMovement();
        if (AuraMovement.selectGroundVelocity(entity, carried, proposed) != proposed) {
            entity.setDeltaMovement(carried);
        }
    }
}
