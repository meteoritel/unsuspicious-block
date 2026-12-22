package com.meteorite.unsuspiciousblock.client.mixin;

import com.meteorite.unsuspiciousblock.client.render.PurrmintBubble;
import com.meteorite.unsuspiciousblock.client.render.PurrmintMote;
import com.meteorite.unsuspiciousblock.core.entity.ai.aura.PurrmintPose;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.animal.Cat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 每只猫按同步的动作时钟触发粒子，避免毛皮与项圈重复生成。 */
@Mixin(Cat.class)
public abstract class CatRestParticleMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void unsuspiciousblock$restParticles(CallbackInfo ci) {
        Cat cat = (Cat) (Object) this;
        if (!(cat.level() instanceof ClientLevel level)) {
            return;
        }
        var animation = Services.CAT.purrmintAnimation(cat);
        PurrmintPose pose = animation.pose();
        if (pose == PurrmintPose.IDLE || !cat.isAlive() || cat.isInvisible()) {
            return;
        }
        long tick = level.getGameTime() - animation.startedAt();
        if (pose == PurrmintPose.LOAF_NOD) {
            PurrmintBubble.spawn(level, cat, tick);
        } else {
            PurrmintMote.spawn(level, cat, pose, tick);
        }
    }
}
