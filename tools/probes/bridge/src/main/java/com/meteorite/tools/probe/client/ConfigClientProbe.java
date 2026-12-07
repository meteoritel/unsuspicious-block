package com.meteorite.tools.probe.client;

import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.client.config.NeoForgeConfigEditor;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.config.ModConfigs;
import net.neoforged.neoforge.common.ModConfigSpec;

import java.util.LinkedHashMap;
import java.util.Map;

/** NeoForge 配置界面的场景装配和读回。 */
public final class ConfigClientProbe {
    private ConfigClientProbe() {}

    /** 打开正式配置 Screen 并读取已注册的 COMMON 配置。 */
    public static String open(Minecraft client) {
        var config = config();
        client.setScreen(new NeoForgeConfigEditor(client.screen, config));
        return values(config);
    }

    /** 读取当前已注册的 COMMON 配置。 */
    public static String values() {
        return values(config());
    }

    private static ModConfig config() {
        return ModConfigs.getConfigSet(ModConfig.Type.COMMON).stream()
                .filter(config -> config.getModId().equals("unsuspiciousblock"))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing Unsuspicious Block COMMON configuration"));
    }

    private static String values(ModConfig config) {
        var result = new LinkedHashMap<String, String>();
        collectValues(((ModConfigSpec) config.getSpec()).getValues(), result);
        return JournalSnapshot.json(result);
    }

    private static void collectValues(UnmodifiableConfig config, Map<String, String> result) {
        for (var entry : config.entrySet()) {
            Object value = entry.getRawValue();
            if (value instanceof ModConfigSpec.ConfigValue<?> setting) {
                result.put(setting.getPath().toString(), String.valueOf(setting.get()));
            } else {
                collectValues((UnmodifiableConfig) value, result);
            }
        }
    }
}
