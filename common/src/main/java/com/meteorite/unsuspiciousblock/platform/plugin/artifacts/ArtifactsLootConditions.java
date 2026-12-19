package com.meteorite.unsuspiciousblock.platform.plugin.artifacts;

import artifacts.Artifacts;
import artifacts.loot.ArtifactRarityAdjustedChance;
import artifacts.loot.ConfigValueChance;
import artifacts.loot.ConfigValueCondition;
import artifacts.loot.IsAprilFools;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken.Usage;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.mojang.serialization.DynamicOps;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.function.DoubleFunction;

/** 两端共用的 Artifacts 战利品门槛与配置状态。由平台在确认兼容版本后调用。 */
public final class ArtifactsLootConditions {
    public static final String MOD_ID = "artifacts";
    public static final String CONFIG_VALUE = "config_value";
    public static final String CONFIG_CHANCE = "config_value_chance";
    public static final String RARITY_CHANCE = "artifact_rarity_adjusted_chance";
    public static final String APRIL_FOOLS = "is_april_fools";
    /** 原始配置与日期只触发重读，实际门槛已由 ExactChance 完整表达。 */
    public static final Usage STATE_USAGE = Usage.REFRESH_ONLY;

    private static final String BOOLEAN_PREFIX = "config_value/";
    private static final String CHANCE_PREFIX = "config_chance/";
    private static final String RARITY_KEY = "general/artifactRarity";
    private static final double RARITY_DISABLE_THRESHOLD = 9999.0;

    private ArtifactsLootConditions() {}

    /** 绑定生效条件。外部条件与无法解析的 Artifacts 条件交回调用方处理。 */
    public static @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        return switch (condition) {
            case ConfigValueCondition config -> booleanCondition(config, ops);
            case ConfigValueChance config -> {
                var encoded = ConfigValueChance.CODEC.codec().encodeStart(ops, config).result().orElse(null);
                if (!(encoded instanceof JsonObject object) || !(object.get("config") instanceof JsonPrimitive name)
                        || !name.isString()) {
                    yield null;
                }
                String key = CHANCE_PREFIX + name.getAsString();
                yield resolveState(key, value -> new ExactChance(Double.isNaN(value) ? 0 : Math.clamp(value, 0, 1)));
            }
            case ArtifactRarityAdjustedChance(float base) -> resolveState(RARITY_KEY, rarity -> {
                float scale = (float) rarity;
                float threshold = rarity > RARITY_DISABLE_THRESHOLD ? 0 : base / (base + scale - scale * base);
                return ExactChance.fromFloat(Float.isNaN(threshold) ? 0 : threshold);
            });
            case IsAprilFools aprilFools -> {
                boolean active = aprilFools.test(null);
                yield known(new ExactChance(active ? 1 : 0), token(APRIL_FOOLS, active));
            }
            default -> null;
        };
    }

    /** 按配置原值或当天开关核对已观测依赖，变化时重新绑定门槛。 */
    public static @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
        String key = captured.key();
        if (key.equals(APRIL_FOOLS)) {
            return token(key, new IsAprilFools().test(null));
        }
        if (key.startsWith(BOOLEAN_PREFIX)) {
            Boolean enabled = readBoolean(key.substring(BOOLEAN_PREFIX.length()));
            return enabled == null ? null : token(key, enabled);
        }
        Double chance = readNumber(key);
        return chance == null ? null : token(key, chance);
    }

    private static @Nullable LootConditionSemanticResult booleanCondition(ConfigValueCondition condition, DynamicOps<JsonElement> ops) {
        var encoded = ConfigValueCondition.CODEC.codec().encodeStart(ops, condition).result().orElse(null);
        if (!(encoded instanceof JsonObject object) || !(object.get("value") instanceof JsonPrimitive value)) {
            return null;
        }
        if (value.isBoolean()) {
            return known(new ExactChance(value.getAsBoolean() ? 1 : 0), null);
        }
        if (!value.isString()) {
            return null;
        }
        String name = value.getAsString();
        Boolean enabled = readBoolean(name);
        return enabled == null ? null : known(new ExactChance(enabled ? 1 : 0), token(BOOLEAN_PREFIX + name, enabled));
    }

    private static @Nullable LootConditionSemanticResult resolveState(String key, DoubleFunction<ExactChance> chance) {
        Double value = readNumber(key);
        return value == null ? null : known(chance.apply(value), token(key, value));
    }

    private static @Nullable Boolean readBoolean(String name) {
        var config = Artifacts.CONFIG;
        if (config == null) {
            return null;
        }
        for (var manager : config.configs) {
            var value = manager.getValues().get(name);
            if (value != null) {
                return value.get() instanceof Boolean enabled ? enabled : null;
            }
        }
        return null;
    }

    private static @Nullable Double readNumber(String key) {
        var config = Artifacts.CONFIG;
        if (config == null) {
            return null;
        }
        return switch (key) {
            case RARITY_KEY -> config.general.artifactRarity.get();
            case CHANCE_PREFIX + "archaeology" -> config.general.archaeologyChance.get();
            case CHANCE_PREFIX + "entity_equipment" -> config.general.entityEquipmentChance.get();
            case CHANCE_PREFIX + "everlasting_beef" -> config.items.everlastingBeefDropRate.get();
            default -> null;
        };
    }

    private static DynamicStateToken token(String key, Object value) {
        return new DynamicStateToken(MOD_ID, key, value.toString());
    }

    private static LootConditionSemanticResult known(ExactChance chance, @Nullable DynamicStateToken state) {
        return new LootConditionSemanticResult(chance, TableScope.Unrestricted.INSTANCE, null, state, true);
    }
}
