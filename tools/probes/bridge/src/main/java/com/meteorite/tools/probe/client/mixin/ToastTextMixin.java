package com.meteorite.tools.probe.client.mixin;

import com.meteorite.tools.probe.client.NotificationProbe;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GuiGraphics.class)
abstract class ToastTextMixin {
    @Inject(method = "drawString(Lnet/minecraft/client/gui/Font;Ljava/lang/String;FFIZ)I", at = @At("HEAD"))
    private void usbProbe$text(Font font, String text, float x, float y, int color, boolean shadow,
                               CallbackInfoReturnable<Integer> cir) {
        NotificationProbe.drawText(text);
    }

    @Inject(method = "drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/util/FormattedCharSequence;FFIZ)I", at = @At("HEAD"))
    private void usbProbe$formatted(Font font, FormattedCharSequence text, float x, float y, int color, boolean shadow,
                                    CallbackInfoReturnable<Integer> cir) {
        NotificationProbe.drawText(text);
    }
}
