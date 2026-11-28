package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraFlight;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Phantom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** 受保护目标或持续受阻使俯冲结束，由原版 stop 恢复盘旋阶段。 */
@Mixin(targets = "net.minecraft.world.entity.monster.Phantom$PhantomSweepAttackGoal")
public abstract class PhantomSweepAuraMixin {
    @Unique private LivingEntity unsuspiciousblock$protectedSweepTarget;
    @Unique private boolean unsuspiciousblock$flightBlocked;

    @WrapOperation(method = "canUse", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Phantom;getTarget()Lnet/minecraft/world/entity/LivingEntity;"))
    private LivingEntity unsuspiciousblock$filterAuraSweepTarget(Phantom phantom, Operation<LivingEntity> original) {
        return AuraRepulsion.attackTarget(phantom, original.call(phantom));
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Phantom;getTarget()Lnet/minecraft/world/entity/LivingEntity;"))
    private LivingEntity unsuspiciousblock$trackSweepTarget(Phantom phantom, Operation<LivingEntity> original) {
        LivingEntity target = AuraRepulsion.attackTarget(phantom, original.call(phantom));
        AuraFlight flight = AuraFlight.active(phantom);
        if (flight != null) {
            flight.trackSweep(target);
        }
        return target;
    }

    @WrapOperation(method = "canContinueToUse", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Phantom;getTarget()Lnet/minecraft/world/entity/LivingEntity;"))
    private LivingEntity unsuspiciousblock$findInvalidSweepTarget(Phantom phantom, Operation<LivingEntity> original,
                                                                @Share("blockedSweep") LocalBooleanRef blocked) {
        LivingEntity target = original.call(phantom);
        LivingEntity allowed = AuraRepulsion.attackTarget(phantom, target);
        unsuspiciousblock$protectedSweepTarget = allowed == null ? target : null;
        AuraFlight flight = AuraFlight.active(phantom);
        if (flight != null) {
            flight.trackSweep(allowed);
            blocked.set(flight.hasBlockedSweep(phantom));
        }
        return allowed;
    }

    @ModifyReturnValue(method = "canContinueToUse", at = @At("RETURN"))
    private boolean unsuspiciousblock$endBlockedSweep(boolean allowed, @Share("blockedSweep") LocalBooleanRef blocked) {
        unsuspiciousblock$flightBlocked = allowed && blocked.get();
        return allowed && !unsuspiciousblock$flightBlocked;
    }

    @WrapWithCondition(method = "stop", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Phantom;setTarget(Lnet/minecraft/world/entity/LivingEntity;)V"))
    private boolean unsuspiciousblock$shouldClearSweepTarget(Phantom phantom, LivingEntity target) {
        LivingEntity rejected = unsuspiciousblock$protectedSweepTarget;
        unsuspiciousblock$protectedSweepTarget = null;
        boolean flightBlocked = unsuspiciousblock$flightBlocked;
        unsuspiciousblock$flightBlocked = false;
        ((AuraFlight.Access) phantom).unsuspiciousblock$auraFlight().trackSweep(null);
        if (rejected != null || flightBlocked) {
            LivingEntity current = phantom.getTarget();
            if (current != rejected && current != null && current.isAlive()
                    && current.level() == phantom.level()
                    && !AuraRepulsion.isProtectedTarget(phantom, current)) {
                return false;
            }
        }
        return true;
    }
}
