package com.meteorite.tools.probe.client.mixin;

import com.meteorite.tools.probe.client.NotificationProbe;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.gui.components.ChatComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChatComponent.class)
abstract class ChatMixin {
    @Inject(method = "addMessageToQueue", at = @At("RETURN"))
    private void usbProbe$chat(GuiMessage message, CallbackInfo ci) {
        NotificationProbe.chat(message);
    }
}
