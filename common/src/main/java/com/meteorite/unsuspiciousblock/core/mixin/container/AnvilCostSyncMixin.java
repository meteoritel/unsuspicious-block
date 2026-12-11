package com.meteorite.unsuspiciousblock.core.mixin.container;

import com.meteorite.unsuspiciousblock.core.inventory.anvil.AnvilCostAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AnvilMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在原版容器同步之后发布当前铁砧费用。 */
@Mixin(ServerPlayer.class)
public abstract class AnvilCostSyncMixin {
    @Inject(method = "tick", at = @At("TAIL"))
    private void unsuspiciousblock$syncAnvilCosts(CallbackInfo ci) {
        var player = (ServerPlayer) (Object) this;
        if (player.containerMenu instanceof AnvilMenu menu) {
            ((AnvilCostAccess) menu).unsuspiciousblock$anvilCosts().sync(player, menu);
        }
    }
}
