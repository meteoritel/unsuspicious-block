package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.Predicate;

/** 在战斗候选排序前排除受保护目标，保留躲猫等原版谓词。 */
@Mixin(NearestAttackableTargetGoal.class)
public abstract class NearestTargetAuraMixin {
    @WrapOperation(method = "<init>(Lnet/minecraft/world/entity/Mob;Ljava/lang/Class;IZZLjava/util/function/Predicate;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;selector(Ljava/util/function/Predicate;)Lnet/minecraft/world/entity/ai/targeting/TargetingConditions;"))
    private TargetingConditions unsuspiciousblock$composeTargetSelector(
            TargetingConditions conditions, Predicate<LivingEntity> selector, Operation<TargetingConditions> original,
            @Local(argsOnly = true) Mob mob) {
        if (mob.getType() != EntityType.CREEPER) {
            return original.call(conditions, selector);
        }
        return original.call(conditions, (Predicate<LivingEntity>) target ->
                (selector == null || selector.test(target)) && !AuraRepulsion.isProtectedTarget(mob, target));
    }
}
