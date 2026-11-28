package com.meteorite.unsuspiciousblock.platform.mixin.aura;

import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraRepulsion;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Fabric 目标写入采用公共光环许可。 */
@Mixin(Mob.class)
public abstract class MobTargetAuraMixin {
    @ModifyVariable(method = "setTarget", at = @At("HEAD"), argsOnly = true)
    private @Nullable LivingEntity unsuspiciousblock$filterAuraTarget(@Nullable LivingEntity target) {
        return AuraRepulsion.selectTarget((Mob) (Object) this, target);
    }
}
