package com.meteorite.unsuspiciousblock.client.mixin;

import com.meteorite.unsuspiciousblock.client.render.PurrmintBubble;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.animal.Cat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 客户端按同步的打盹动作生成睡泡。 */
@Mixin(Cat.class)
public abstract class CatBubbleMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void unsuspiciousblock$spawnBubble(CallbackInfo ci) {
        Cat cat = (Cat) (Object) this;
        if (cat.level() instanceof ClientLevel level) {
            PurrmintBubble.spawn(level, cat);
        }
    }
}
