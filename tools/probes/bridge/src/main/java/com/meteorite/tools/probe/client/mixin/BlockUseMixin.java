package com.meteorite.tools.probe.client.mixin;

import com.meteorite.tools.probe.client.UseClientProbe;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MultiPlayerGameMode.class)
abstract class BlockUseMixin {
    @Inject(method = "useItemOn", at = @At("RETURN"))
    private void usbProbe$blockResult(LocalPlayer player, InteractionHand hand, BlockHitResult hit,
                                      CallbackInfoReturnable<InteractionResult> cir) {
        UseClientProbe.onBlockUse(hand, hit, cir.getReturnValue());
    }
}
