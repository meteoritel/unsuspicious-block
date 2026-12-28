package com.meteorite.unsuspiciousblock.platform.plugin.lootr;

import com.meteorite.unsuspiciousblock.core.plugin.lootr.LootrCompat;

/**
 * NeoForge 端 Lootr 联动装配入口：仅当版本门禁放行 Mixin 后才注册公开 API 适配器。
 */
public final class NeoForgeLootrCompat implements Runnable {
    @Override
    public void run() {
        if (LootrMixinPlugin.isCompatActive()) {
            LootrCompat.register();
        }
    }
}
