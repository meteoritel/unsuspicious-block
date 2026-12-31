package com.meteorite.tools.probe.client;

import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/** 通过 NeoForge 已注册的 IConfigScreenFactory 正式入口打开配置界面并读回配置状态。 */
public final class ConfigClientProbe {
    private static final String MOD_ID = "unsuspiciousblock";

    private ConfigClientProbe() {}

    /** 通过模组注册的配置界面工厂打开入口页。 */
    public static void open(Minecraft client) {
        var container = ModList.get().getModContainerById(MOD_ID)
                .orElseThrow(() -> new IllegalStateException("Missing mod container: " + MOD_ID));
        var factory = container.getCustomExtension(IConfigScreenFactory.class)
                .orElseThrow(() -> new IllegalStateException("Missing registered IConfigScreenFactory for " + MOD_ID));
        client.setScreen(factory.createScreen(container, client.screen));
    }
}
