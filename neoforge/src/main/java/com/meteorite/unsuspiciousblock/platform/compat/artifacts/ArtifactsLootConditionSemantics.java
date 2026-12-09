package com.meteorite.unsuspiciousblock.platform.compat.artifacts;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ProbabilityFormat;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootConditionSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Target;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 将 Artifacts 自有配置绑定到笔记条件的过渡适配。
 *
 * @deprecated 反射配置适配已进入待废弃流程，后续第三方条件接入路线确定后移除。
 */
@Deprecated
public final class ArtifactsLootConditionSemantics implements LootConditionSemanticsProvider {
    private static final String MOD_ID = "artifacts";
    private static final String API_CLASS = "artifacts.Artifacts";
    private static final String CONDITION_CLASS = "artifacts.loot.ConfigValueChance";
    private static final String LABEL = "screen.unsuspiciousblock.archaeology_journal.condition.artifacts_config_chance";
    private static final ResourceLocation TYPE = ResourceLocation.fromNamespaceAndPath(MOD_ID, "config_value_chance");
    private static final Target TARGET = new Target(TYPE, TYPE.toString(), "1", "[13.0.0,14.0.0)");
    private static final Map<String, ConfigField> FIELDS = Map.of(
            "archaeology", new ConfigField("general", "archaeologyChance"),
            "entity_equipment", new ConfigField("general", "entityEquipmentChance"),
            "everlasting_beef", new ConfigField("items", "everlastingBeefDropRate"));

    private final Map<String, Supplier<?>> suppliers = new ConcurrentHashMap<>();

    /** 绑定范围跟随已核实的配置布局，版本检查由 SPI 管线统一执行。 */
    @Override
    public Target target() {
        return TARGET;
    }

    /** 通过公开 Codec 选取配置项，各条件共用 Artifacts 自身已经生效的配置值。 */
    @Override
    public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, AnalysisContext context) {
        if (!ModList.get().isLoaded(MOD_ID)) return null;
        var conditionClass = condition.getClass();
        if (!CONDITION_CLASS.equals(conditionClass.getName())) {
            throw new IllegalArgumentException("Unexpected condition implementation: " + conditionClass.getName());
        }
        var encoded = LootItemCondition.DIRECT_CODEC.encodeStart(context.ops(), condition).getOrThrow();
        if (!(encoded instanceof JsonObject json) || !(json.get("config") instanceof JsonPrimitive value) || !value.isString()) {
            throw new IllegalArgumentException("Expected a string config in the Artifacts condition Codec");
        }
        String key = value.getAsString();
        var field = FIELDS.get(key);
        if (field == null) throw new IllegalArgumentException("Unsupported Artifacts chance config: " + key);

        var supplier = suppliers.computeIfAbsent(key, ignored -> readSupplier(conditionClass.getClassLoader(), field));
        var chance = chance(supplier);
        var description = new LootConditionInfo(TYPE,
                Component.translatable(LABEL, ProbabilityFormat.roundedPercent(chance.probability())), null);
        return new LootConditionSemanticResult(chance, TableScope.Unrestricted.INSTANCE,
                description, token(key, chance), true);
    }

    /** 用原配置 Supplier 核对令牌，覆盖 Artifacts 自有配置热更新。 */
    @Override
    public @Nullable DynamicStateToken currentState(DynamicStateToken captured) {
        if (!ModList.get().isLoaded(MOD_ID)) return null;
        var supplier = suppliers.get(captured.key());
        return supplier == null ? null : token(captured.key(), chance(supplier));
    }

    private static Supplier<?> readSupplier(ClassLoader loader, ConfigField field) {
        try {
            var api = Class.forName(API_CLASS, false, loader);
            var config = api.getField("CONFIG").get(null);
            if (config == null) throw new IllegalStateException("Artifacts config has not been initialized");
            var section = config.getClass().getField(field.section()).get(config);
            if (section == null || !(section.getClass().getField(field.name()).get(section) instanceof Supplier<?> supplier)) {
                throw new IllegalStateException("Artifacts config field is not a Supplier: " + field.name());
            }
            return supplier;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot access the public Artifacts config field " + field.name(), failure);
        }
    }

    private static ExactChance chance(Supplier<?> supplier) {
        if (supplier.get() instanceof Double probability) return new ExactChance(probability);
        throw new IllegalArgumentException("Expected an Artifacts probability as a Double");
    }

    private static DynamicStateToken token(String key, ExactChance chance) {
        return new DynamicStateToken(MOD_ID, key, Double.toHexString(chance.probability()));
    }

    private record ConfigField(String section, String name) {}
}
