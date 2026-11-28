package com.meteorite.unsuspiciousblock.core.mixin.aura;

import com.meteorite.unsuspiciousblock.core.entity.ai.aura.AuraFlight;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** 将飞行决策状态附加在幻翼实体上，由控制器及 Goal 共用。 */
@Mixin(Phantom.class)
public abstract class PhantomAuraFlightMixin implements AuraFlight.Access {
    @Shadow Vec3 moveTargetPoint;

    @Unique private final AuraFlight unsuspiciousblock$auraFlight = new AuraFlight();

    @Override
    public AuraFlight unsuspiciousblock$auraFlight() {
        return unsuspiciousblock$auraFlight;
    }

    @Override
    public Vec3 unsuspiciousblock$moveTargetPoint() {
        return moveTargetPoint;
    }
}
