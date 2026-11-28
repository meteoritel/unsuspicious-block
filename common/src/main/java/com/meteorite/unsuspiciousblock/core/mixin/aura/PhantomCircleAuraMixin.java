package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraFlight;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.phys.Vec3;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 在原版盘旋目标写入时选择光环外可执行的飞行点。 */
@Mixin(targets = "net.minecraft.world.entity.monster.Phantom$PhantomCircleAroundAnchorGoal")
public abstract class PhantomCircleAuraMixin {
    @WrapOperation(method = "canUse", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Phantom;getTarget()Lnet/minecraft/world/entity/LivingEntity;"))
    private LivingEntity unsuspiciousblock$readAttackTarget(Phantom phantom, Operation<LivingEntity> original) {
        return AuraRepulsion.attackTarget(phantom, original.call(phantom));
    }

    @WrapOperation(method = "selectNext", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/entity/monster/Phantom;moveTargetPoint:Lnet/minecraft/world/phys/Vec3;",
            opcode = Opcodes.PUTFIELD))
    private void unsuspiciousblock$selectAuraFlightTarget(Phantom phantom, Vec3 target, Operation<Void> original) {
        AuraFlight flight = AuraFlight.active(phantom);
        original.call(phantom, flight == null ? target : flight.selectCircleTarget(phantom, target));
    }

}
