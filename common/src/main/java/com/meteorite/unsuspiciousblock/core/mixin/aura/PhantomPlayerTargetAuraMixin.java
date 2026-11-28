package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.monster.Phantom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 在原版扫描顺序中筛选幻翼的战斗目标。 */
@Mixin(targets = "net.minecraft.world.entity.monster.Phantom$PhantomAttackPlayerTargetGoal")
public abstract class PhantomPlayerTargetAuraMixin {
    @WrapOperation(method = {"canUse", "canContinueToUse"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Phantom;canAttack(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;)Z"))
    private boolean unsuspiciousblock$checkTarget(Phantom phantom, LivingEntity target, TargetingConditions conditions,
                                                 Operation<Boolean> original) {
        return original.call(phantom, target, conditions) && !AuraRepulsion.isProtectedTarget(phantom, target);
    }
}
