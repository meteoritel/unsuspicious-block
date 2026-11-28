package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraMovement;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 跳跃同样是 AI 推进；逐次核对竖直与冲刺贡献，保留写入前已有的外力。 */
@Mixin(LivingEntity.class)
public abstract class GroundJumpAuraMixin {
    @WrapOperation(method = "jumpFromGround", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;setDeltaMovement(DDD)V"))
    private void unsuspiciousblock$selectJumpVelocity(LivingEntity entity, double x, double y, double z,
                                                     Operation<Void> original) {
        if (!AuraRepulsion.governsGroundMovement(entity)) {
            original.call(entity, x, y, z);
            return;
        }
        Vec3 accepted = AuraMovement.selectGroundVelocity(entity, entity.getDeltaMovement(), new Vec3(x, y, z));
        original.call(entity, accepted.x, accepted.y, accepted.z);
    }

    @WrapOperation(method = "jumpFromGround", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;addDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V"))
    private void unsuspiciousblock$selectSprintJumpVelocity(LivingEntity entity, Vec3 contribution,
                                                           Operation<Void> original) {
        if (AuraRepulsion.governsGroundMovement(entity)) {
            Vec3 carried = entity.getDeltaMovement();
            Vec3 proposed = carried.add(contribution);
            if (AuraMovement.selectGroundVelocity(entity, carried, proposed) != proposed) {
                return;
            }
        }
        original.call(entity, contribution);
    }

    @WrapOperation(method = "jumpInLiquid", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/LivingEntity;setDeltaMovement(Lnet/minecraft/world/phys/Vec3;)V"))
    private void unsuspiciousblock$selectLiquidJumpVelocity(LivingEntity entity, Vec3 proposed,
                                                           Operation<Void> original) {
        Vec3 accepted = AuraRepulsion.governsGroundMovement(entity)
                ? AuraMovement.selectGroundVelocity(entity, entity.getDeltaMovement(), proposed) : proposed;
        original.call(entity, accepted);
    }
}
