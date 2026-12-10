package com.meteorite.unsuspiciousblock.platform.plugin.artifacts;

import artifacts.Artifacts;
import artifacts.config.ConfigManager;
import artifacts.config.value.Value;
import artifacts.loot.ArtifactRarityAdjustedChance;
import artifacts.loot.ConfigValueChance;
import artifacts.loot.ConfigValueCondition;
import artifacts.loot.IsAprilFools;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootConditionSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Target;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

/**
 * Artifacts 战利品条件语义集成：直读其运行时配置状态，为概率求值与跨重启缓存签发精确门控与动态令牌。
 */
@SuppressWarnings("unused") // 在 Artifacts 已加载时经 OptionalModIntegration 反射实例化。
public final class ArtifactsLootConditionIntegration implements Runnable {
    private static final String MOD_ID = "artifacts";
    private static final String VERSION_RANGE = "[13.0.0,14.0.0)";
    private static final String SEMANTIC_VERSION = "1";
    private static final double RARITY_DISABLE_THRESHOLD = 9999.0D;
    private static final int FLOAT_RANDOM_STEPS = 1 << 24;

    private static final String CONFIG_VALUE_PREFIX = "config_value/";
    private static final String CONFIG_CHANCE_PREFIX = "config_chance/";
    private static final String ARTIFACT_RARITY_KEY = "general/artifactRarity";
    private static final String APRIL_FOOLS_KEY = "is_april_fools";

    @Override
    public void run() {
        LootSemanticsRegistry.registerCondition(new ConfigValueProvider());
        LootSemanticsRegistry.registerCondition(new RarityAdjustedChanceProvider());
        LootSemanticsRegistry.registerCondition(new ConfigValueChanceProvider());
        LootSemanticsRegistry.registerCondition(new AprilFoolsProvider());
    }

    private static Target providerTarget(String path) {
        return new Target(
                ResourceLocation.fromNamespaceAndPath(MOD_ID, path),
                "usb:artifacts/" + path,
                SEMANTIC_VERSION,
                VERSION_RANGE
        );
    }

    private static @Nullable Boolean readBooleanConfig(String key) {
        if (Artifacts.CONFIG == null) {
            return null;
        }
        for (ConfigManager manager : Artifacts.CONFIG.configs) {
            Value.ConfigValue<?> entry = manager.getValues().get(key);
            if (entry != null) {
                Object configured = entry.get();
                return configured instanceof Boolean enabled ? enabled : null;
            }
        }
        return null;
    }

    private static @Nullable Double readChanceConfig(String name) {
        if (Artifacts.CONFIG == null) {
            return null;
        }
        return switch (name) {
            case "archaeology" -> Artifacts.CONFIG.general.archaeologyChance.get();
            case "entity_equipment" -> Artifacts.CONFIG.general.entityEquipmentChance.get();
            case "everlasting_beef" -> Artifacts.CONFIG.items.everlastingBeefDropRate.get();
            default -> null;
        };
    }

    private static @Nullable Double readArtifactRarity() {
        if (Artifacts.CONFIG == null) {
            return null;
        }
        return Artifacts.CONFIG.general.artifactRarity.get();
    }

    private static double adjustedRarityChance(float defaultProbability, double rarity) {
        if (!Double.isFinite(rarity) || rarity > RARITY_DISABLE_THRESHOLD) {
            return 0.0D;
        }
        float rarityFloat = (float) rarity;
        float adjusted = defaultProbability / (defaultProbability + rarityFloat - rarityFloat * defaultProbability);
        if (Float.isNaN(adjusted) || adjusted <= 0.0F) {
            return 0.0D;
        }
        if (adjusted >= 1.0F) {
            return 1.0D;
        }
        return Math.clamp(Math.ceil((double) adjusted * FLOAT_RANDOM_STEPS) / FLOAT_RANDOM_STEPS, 0.0D, 1.0D);
    }

    private static final class ConfigValueProvider implements LootConditionSemanticsProvider {
        private static final Target TARGET = providerTarget("config_value");

        @Override
        public Target target() {
            return TARGET;
        }

        @Override
        public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, AnalysisContext context) {
            if (!(condition instanceof ConfigValueCondition)) {
                return null;
            }
            JsonElement encoded = LootItemCondition.DIRECT_CODEC.encodeStart(context.ops(), condition)
                    .result().orElse(null);
            if (!(encoded instanceof JsonObject object)
                    || !(object.get("value") instanceof JsonPrimitive value)) {
                return null;
            }
            if (value.isBoolean()) {
                return new LootConditionSemanticResult(
                        new ExactChance(value.getAsBoolean() ? 1.0D : 0.0D),
                        TableScope.Unrestricted.INSTANCE, null, null, true);
            }
            if (!value.isString()) {
                return null;
            }

            String key = value.getAsString();
            Boolean enabled = readBooleanConfig(key);
            if (enabled == null) {
                return null;
            }
            var token = new DynamicStateToken(MOD_ID, CONFIG_VALUE_PREFIX + key, Boolean.toString(enabled));
            return new LootConditionSemanticResult(
                    new ExactChance(enabled ? 1.0D : 0.0D),
                    TableScope.Unrestricted.INSTANCE, null, token, true);
        }

        @Override
        public @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
            if (!captured.key().startsWith(CONFIG_VALUE_PREFIX)) {
                return null;
            }
            String key = captured.key().substring(CONFIG_VALUE_PREFIX.length());
            Boolean enabled = readBooleanConfig(key);
            return enabled == null ? null : new DynamicStateToken(MOD_ID, captured.key(), Boolean.toString(enabled));
        }
    }

    private static final class RarityAdjustedChanceProvider implements LootConditionSemanticsProvider {
        private static final Target TARGET = providerTarget("artifact_rarity_adjusted_chance");

        @Override
        public Target target() {
            return TARGET;
        }

        @Override
        public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, AnalysisContext context) {
            if (!(condition instanceof ArtifactRarityAdjustedChance(float defaultProbability))) {
                return null;
            }
            Double rarity = readArtifactRarity();
            if (rarity == null) {
                return null;
            }
            double probability = adjustedRarityChance(defaultProbability, rarity);
            var token = new DynamicStateToken(MOD_ID, ARTIFACT_RARITY_KEY, Double.toString(rarity));
            return new LootConditionSemanticResult(
                    new ExactChance(probability),
                    TableScope.Unrestricted.INSTANCE, null, token, true);
        }

        @Override
        public @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
            if (!ARTIFACT_RARITY_KEY.equals(captured.key())) {
                return null;
            }
            Double rarity = readArtifactRarity();
            return rarity == null ? null : new DynamicStateToken(MOD_ID, ARTIFACT_RARITY_KEY, Double.toString(rarity));
        }
    }

    private static final class ConfigValueChanceProvider implements LootConditionSemanticsProvider {
        private static final Target TARGET = providerTarget("config_value_chance");

        @Override
        public Target target() {
            return TARGET;
        }

        @Override
        public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, AnalysisContext context) {
            if (!(condition instanceof ConfigValueChance)) {
                return null;
            }
            JsonElement encoded = LootItemCondition.DIRECT_CODEC.encodeStart(context.ops(), condition)
                    .result().orElse(null);
            if (!(encoded instanceof JsonObject object)
                    || !(object.get("config") instanceof JsonPrimitive name) || !name.isString()) {
                return null;
            }
            String configName = name.getAsString();
            Double chance = readChanceConfig(configName);
            if (chance == null) {
                return null;
            }
            double probability = Double.isNaN(chance) ? 0.0D : Math.clamp(chance, 0.0D, 1.0D);
            var token = new DynamicStateToken(MOD_ID, CONFIG_CHANCE_PREFIX + configName, Double.toString(chance));
            return new LootConditionSemanticResult(
                    new ExactChance(probability),
                    TableScope.Unrestricted.INSTANCE, null, token, true);
        }

        @Override
        public @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
            if (!captured.key().startsWith(CONFIG_CHANCE_PREFIX)) {
                return null;
            }
            String configName = captured.key().substring(CONFIG_CHANCE_PREFIX.length());
            Double chance = readChanceConfig(configName);
            return chance == null ? null : new DynamicStateToken(MOD_ID, captured.key(), Double.toString(chance));
        }
    }

    private static final class AprilFoolsProvider implements LootConditionSemanticsProvider {
        private static final Target TARGET = providerTarget("is_april_fools");

        @Override
        public Target target() {
            return TARGET;
        }

        @Override
        public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, AnalysisContext context) {
            if (!(condition instanceof IsAprilFools aprilFools)) {
                return null;
            }
            boolean active = aprilFools.test(null);
            var token = new DynamicStateToken(MOD_ID, APRIL_FOOLS_KEY, Boolean.toString(active));
            return new LootConditionSemanticResult(
                    new ExactChance(active ? 1.0D : 0.0D),
                    TableScope.Unrestricted.INSTANCE, null, token, true);
        }

        @Override
        public @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
            if (!APRIL_FOOLS_KEY.equals(captured.key())) {
                return null;
            }
            boolean active = new IsAprilFools().test(null);
            return new DynamicStateToken(MOD_ID, APRIL_FOOLS_KEY, Boolean.toString(active));
        }
    }
}
