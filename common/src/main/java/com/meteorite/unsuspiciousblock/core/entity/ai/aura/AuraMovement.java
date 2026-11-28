package com.meteorite.unsuspiciousblock.core.entity.ai.aura;

import com.meteorite.unsuspiciousblock.core.world.aura.BlockAuras;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/** 地面主动推进的区域决策。 */
public final class AuraMovement {
    private AuraMovement() {
    }

    /** 供已启用地面驱避的实体使用，入区时保留携带速度，否则返回原拟写入值。 */
    public static Vec3 selectGroundVelocity(LivingEntity entity, Vec3 carried, Vec3 proposed) {
        Vec3 origin = entity.position();
        if (!proposed.equals(carried) && BlockAuras.blocksEntry(entity.level(), origin, origin.add(proposed))) {
            return carried;
        }
        return proposed;
    }
}
