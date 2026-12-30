package com.meteorite.tools.probe.client.mixin;

import com.meteorite.tools.probe.client.NotificationProbe;
import com.meteorite.unsuspiciousblock.client.ui.toast.JournalUnlockToast;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = JournalUnlockToast.class, remap = false)
abstract class JournalToastMixin {
    @Shadow @Final private Component title;

    @Inject(method = "refreshContent", at = @At("HEAD"))
    private void usbProbe$entry(JournalUnlockToast.Entry entry, CallbackInfo ci) {
        NotificationProbe.journalText(title.getString(), entry.description().getString());
    }
}
