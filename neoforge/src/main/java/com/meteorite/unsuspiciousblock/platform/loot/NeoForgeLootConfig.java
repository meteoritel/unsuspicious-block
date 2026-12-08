package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.rules.ConfigBinding;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.config.ModConfigs;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

final class NeoForgeLootConfig {
    private NeoForgeLootConfig() {}

    static @Nullable LootConditionSemanticResult resolve(ConfigBinding binding) {
        var type = ModConfig.Type.valueOf(binding.configType().toUpperCase(Locale.ROOT));
        var container = ModList.get().getModContainerById(binding.modId());
        ModConfig source = null;
        ModConfigSpec.ConfigValue<?> value = null;
        if (container.isPresent()) {
            for (ModConfig config : ModConfigs.getModConfigs(container.orElseThrow().getModId())) {
                if (config.getType() != type || !(config.getSpec() instanceof ModConfigSpec spec) || !spec.isLoaded()) continue;
                if (!(spec.getValues().get(binding.path()) instanceof ModConfigSpec.ConfigValue<?> field)) continue;
                if (value != null) throw new IllegalArgumentException("Multiple loaded config specs contain " + binding.path());
                source = config;
                value = field;
            }
        }
        Double chance;
        String raw;
        if (value == null) {
            chance = binding.defaultChance();
            if (chance == null) return null;
            raw = "default";
        } else {
            // ConfigValue.get() 保留 NeoForge 对重启级配置的生效时机。
            Object configured = value.get();
            chance = switch (configured) {
                case Boolean enabled -> enabled ? 1.0 : 0.0;
                case Number number -> number.doubleValue();
                case null, default -> throw new IllegalArgumentException("Expected a numeric or boolean config value at " + binding.path());
            };
            raw = source.getFileName() + ":" + configured;
        }
        var probability = new ExactChance(binding.invert() ? 1 - chance : chance);
        var key = LootCacheDigest.of(writer -> {
            writer.text(type.name());
            writer.integer(binding.path().size());
            binding.path().forEach(writer::text);
            writer.text(Boolean.toString(binding.invert()));
            writer.text(String.valueOf(binding.defaultChance()));
        });
        var digest = LootCacheDigest.of(writer -> {
            writer.text(raw);
            writer.text(Double.toString(probability.probability()));
        });
        var token = new DynamicStateToken(binding.modId(), "mod-config/" + key, digest.toString());
        return new LootConditionSemanticResult(probability, TableScope.Unrestricted.INSTANCE, null, token, true);
    }
}
