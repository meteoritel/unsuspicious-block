package com.meteorite.tools.probe.client.mixin;

import com.meteorite.tools.probe.client.NotificationProbe;
import net.minecraft.client.gui.Gui;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
abstract class OverlayMixin {
    @Inject(method = "setOverlayMessage", at = @At("RETURN"))
    private void usbProbe$overlay(Component message, boolean animate, CallbackInfo ci) {
        NotificationProbe.overlay(message.getString());
    }
}
