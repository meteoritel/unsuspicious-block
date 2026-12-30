package com.meteorite.tools.probe.client.mixin;

import com.meteorite.tools.probe.client.NotificationProbe;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "net.minecraft.client.gui.components.toasts.ToastComponent$ToastInstance", remap = false)
abstract class ToastMixin {
    @Unique
    private String usbProbe$previousText;

    @Inject(method = "render", at = @At("HEAD"))
    private void usbProbe$begin(CallbackInfoReturnable<Boolean> cir) {
        NotificationProbe.beginToast();
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void usbProbe$end(CallbackInfoReturnable<Boolean> cir) {
        usbProbe$previousText = NotificationProbe.endToast(usbProbe$previousText);
    }
}
