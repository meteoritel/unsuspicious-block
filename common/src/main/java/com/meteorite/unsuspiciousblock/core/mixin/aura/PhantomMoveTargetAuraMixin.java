package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraFlight;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.phys.Vec3;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 让受阻的盘旋点通过原版靠近目标条件参与重选。 */
@Mixin(targets = "net.minecraft.world.entity.monster.Phantom$PhantomMoveTargetGoal")
public abstract class PhantomMoveTargetAuraMixin {
    @WrapOperation(method = "touchingTarget", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/entity/monster/Phantom;moveTargetPoint:Lnet/minecraft/world/phys/Vec3;",
            opcode = Opcodes.GETFIELD))
    private Vec3 unsuspiciousblock$readCircleTarget(Phantom phantom, Operation<Vec3> original,
                                                   @Share("retryCircleTarget") LocalBooleanRef retry) {
        Vec3 target = original.call(phantom);
        AuraFlight flight = AuraFlight.active(phantom);
        retry.set(flight != null && flight.needsCircleSelection(phantom));
        return target;
    }

    @ModifyReturnValue(method = "touchingTarget", at = @At("RETURN"))
    private boolean unsuspiciousblock$retryBlockedFlight(boolean reached,
                                                         @Share("retryCircleTarget") LocalBooleanRef retry) {
        return reached || retry.get();
    }
}
