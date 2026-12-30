package com.meteorite.tools.probe.client.mixin;

import com.meteorite.tools.probe.client.UseClientProbe;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class UseKeyMixin {
    // 首个调用来自 consumeClick，第二个调用来自 isDown。
    @Inject(method = "handleKeybinds", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;startUseItem()V", ordinal = 0))
    private void usbProbe$beforeClick(CallbackInfo ci) {
        UseClientProbe.beginClick();
    }

    @Inject(method = "handleKeybinds", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;startUseItem()V", ordinal = 0, shift = At.Shift.AFTER))
    private void usbProbe$afterClick(CallbackInfo ci) {
        UseClientProbe.endClick();
    }
}
