package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.meteosuikit.api.control.UiLightbox;
import net.minecraft.network.chat.Component;

/** 宿主灯箱的本地化文案，专用视图可覆盖有独立含义的动作。 */
public class LightboxLabels implements UiLightbox.Labels {
    /** 通用预览使用无状态的共享实例。 */
    public static final UiLightbox.Labels DEFAULT = new LightboxLabels();

    protected LightboxLabels() {
    }

    @Override
    public Component close() {
        return lightboxText("close");
    }

    @Override
    public Component zoomIn() {
        return lightboxText("zoom_in");
    }

    @Override
    public Component zoomOut() {
        return lightboxText("zoom_out");
    }

    @Override
    public Component fit() {
        return lightboxText("fit");
    }

    @Override
    public Component panLock() {
        return lightboxText("pan_lock");
    }

    @Override
    public Component panUnlock() {
        return lightboxText("pan_unlock");
    }

    @Override
    public Component previous() {
        return lightboxText("previous");
    }

    @Override
    public Component next() {
        return lightboxText("next");
    }

    @Override
    public Component position(int index, int total) {
        return lightboxText("position", index, total);
    }

    private static Component lightboxText(String key, Object... args) {
        return Component.translatable("screen.unsuspiciousblock.lightbox." + key, args);
    }
}
