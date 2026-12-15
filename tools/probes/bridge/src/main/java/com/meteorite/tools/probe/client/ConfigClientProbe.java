package com.meteorite.tools.probe.client;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.meteorite.tools.probe.journal.JournalSnapshot;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.config.ModConfigs;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.ModConfigSpec;

import java.util.LinkedHashMap;
import java.util.Map;

/** 通过 NeoForge 已注册的 IConfigScreenFactory 正式入口打开配置界面并读回配置状态。 */
public final class ConfigClientProbe {
    private static final String MOD_ID = "unsuspiciousblock";

    private ConfigClientProbe() {}

    /** 通过模组注册的 IConfigScreenFactory 扩展点打开配置入口 Screen，并返回当前 COMMON 配置与默认值元数据。 */
    public static String open(Minecraft client) {
        var container = ModList.get().getModContainerById(MOD_ID)
                .orElseThrow(() -> new IllegalStateException("Missing mod container: " + MOD_ID));
        var factory = container.getCustomExtension(IConfigScreenFactory.class)
                .orElseThrow(() -> new IllegalStateException("Missing registered IConfigScreenFactory for " + MOD_ID));
        var config = commonConfig();
        client.setScreen(factory.createScreen(container, client.screen));
        var payload = new LinkedHashMap<String, Object>();
        payload.put("fileName", config.getFileName());
        payload.put("values", readValues(config));
        payload.put("defaults", readDefaults(config));
        payload.put("labels", readLabels(config));
        return JournalSnapshot.json(payload);
    }

    /** 读取当前已注册的 COMMON 配置值。 */
    public static String values() {
        return JournalSnapshot.json(readValues(commonConfig()));
    }

    private static ModConfig commonConfig() {
        return ModConfigs.getConfigSet(ModConfig.Type.COMMON).stream()
                .filter(config -> config.getModId().equals(MOD_ID))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing Unsuspicious Block COMMON configuration"));
    }

    private static Map<String, String> readValues(ModConfig config) {
        var result = new LinkedHashMap<String, String>();
        collectValues(((ModConfigSpec) config.getSpec()).getValues(), result);
        return result;
    }

    private static Map<String, String> readDefaults(ModConfig config) {
        var result = new LinkedHashMap<String, String>();
        collectDefaults(((ModConfigSpec) config.getSpec()).getValues(), result);
        return result;
    }

    private static Map<String, String> readLabels(ModConfig config) {
        var result = new LinkedHashMap<String, String>();
        collectLabels(((ModConfigSpec) config.getSpec()).getValues(), result);
        return result;
    }

    private static void collectValues(UnmodifiableConfig config, Map<String, String> result) {
        for (var entry : config.entrySet()) {
            Object value = entry.getRawValue();
            if (value instanceof ModConfigSpec.ConfigValue<?> setting) {
                result.put(String.join(".", setting.getPath()), String.valueOf(setting.get()));
            } else if (value instanceof UnmodifiableConfig nested) {
                collectValues(nested, result);
            }
        }
    }

    private static void collectDefaults(UnmodifiableConfig config, Map<String, String> result) {
        for (var entry : config.entrySet()) {
            Object value = entry.getRawValue();
            if (value instanceof ModConfigSpec.ConfigValue<?> setting) {
                result.put(String.join(".", setting.getPath()), String.valueOf(setting.getDefault()));
            } else if (value instanceof UnmodifiableConfig nested) {
                collectDefaults(nested, result);
            }
        }
    }

    private static void collectLabels(UnmodifiableConfig config, Map<String, String> result) {
        for (var entry : config.entrySet()) {
            Object value = entry.getRawValue();
            if (value instanceof ModConfigSpec.ConfigValue<?> setting) {
                String path = String.join(".", setting.getPath());
                String key = setting.getSpec().getTranslationKey();
                String resolved = key == null ? MOD_ID + ".configuration." + path : key;
                result.put(path, Component.translatable(resolved).getString());
            } else if (value instanceof UnmodifiableConfig nested) {
                collectLabels(nested, result);
            }
        }
    }
}
