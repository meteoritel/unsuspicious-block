package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.SwellGoal;
import net.minecraft.world.entity.monster.Creeper;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** 缓存失效时让原版 Goal 结束，释放移动标志并允许重新蓄爆。 */
@Mixin(SwellGoal.class)
public abstract class SwellGoalAuraMixin {
    @Shadow @Final private Creeper creeper;
    @Shadow private LivingEntity target;

    @WrapOperation(method = "canUse", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Creeper;getTarget()Lnet/minecraft/world/entity/LivingEntity;"))
    private LivingEntity unsuspiciousblock$readCandidate(Creeper mob, Operation<LivingEntity> original,
                                                       @Share("swellCandidate") LocalRef<LivingEntity> candidate) {
        LivingEntity selected = original.call(mob);
        candidate.set(selected);
        return selected;
    }

    @ModifyReturnValue(method = "canUse", at = @At("RETURN"))
    private boolean unsuspiciousblock$continueSwell(boolean allowed,
                                                   @Share("swellCandidate") LocalRef<LivingEntity> candidate) {
        return allowed && (creeper.isIgnited() || !AuraRepulsion.isProtectedTarget(creeper, target)
                && !AuraRepulsion.isProtectedTarget(creeper, candidate.get()));
    }

    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/monster/Creeper;setSwellDir(I)V"))
    private void unsuspiciousblock$filterSwellDirection(Creeper mob, int direction, Operation<Void> original) {
        if (direction > 0 && !mob.isIgnited() && AuraRepulsion.isProtectedTarget(mob, target)) {
            direction = -1;
        }
        original.call(mob, direction);
    }
}
