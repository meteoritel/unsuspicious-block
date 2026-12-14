package com.meteorite.tools.lootprobe;

import com.google.gson.Gson;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionSampling;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootConditionSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemConditionType;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 在不同资源代共享计数，分别观察静态声明、原生参数查询与试探。 */
public record CompatibilityCondition(String kind, String mode, String table, Optional<Double> chance,
                                     List<Double> values) implements LootItemCondition {
    static final ResourceLocation TABLE = ResourceLocation.fromNamespaceAndPath(LootProbe.ID, "archaeology/compat_glm");
    private static final Map<String, LootItemConditionType> TYPES = new HashMap<>();
    private static final Map<String, Integer> CALLS = new ConcurrentHashMap<>();

    static void register(DeferredRegister<LootItemConditionType> registry) {
        CALLS.put("apply", 0);
        for (var mode : List.of("permit", "deny", "none", "broken", "missing", "conflict", "undeclared",
                "exception", "probe-secret-sentinel", "short")) {
            for (var operation : List.of("params", "test", "success", "failure")) {
                CALLS.put(operation + "/" + mode, 0);
            }
        }
        for (var kind : List.of("compat_chance", "compat_scope", "compat_trial", "compat_conflict",
                "compat_unknown", "compat_invalid", "compat_array", "compat_version", "compat_legacy", "compat_config")) {
            var type = new LootItemConditionType(RecordCodecBuilder.<CompatibilityCondition>mapCodec(instance -> instance.group(
                    Codec.STRING.fieldOf("mode").forGetter(CompatibilityCondition::mode),
                    Codec.STRING.fieldOf("table").forGetter(CompatibilityCondition::table),
                    Codec.DOUBLE.optionalFieldOf("chance").forGetter(CompatibilityCondition::chance),
                    Codec.DOUBLE.listOf().optionalFieldOf("values", List.of()).forGetter(CompatibilityCondition::values)
            ).apply(instance, (mode, table, chance, values) ->
                    new CompatibilityCondition(kind, mode, table, chance, values))));
            TYPES.put(kind, type);
            registry.register(kind, () -> type);
        }
        LootSemanticsRegistry.registerCondition(new Provider("compat_trial", "probe"));
        LootSemanticsRegistry.registerCondition(new Provider("compat_conflict", "first"));
        LootSemanticsRegistry.registerCondition(new Provider("compat_conflict", "second"));
    }

    private static volatile boolean failTrial;

    /** 仅在已解锁、没有真实抽取的仿真窗口注入异常。 */
    public static void failTrial(boolean enabled) {
        failTrial = enabled;
    }

    static void count(String operation) {
        CALLS.merge(operation, 1, Integer::sum);
    }

    /** 只读快照，调用侧按窗口取增量。 */
    public static String counters() {
        return new Gson().toJson(CALLS);
    }

    @Override
    public LootItemConditionType getType() {
        return TYPES.get(kind);
    }

    @Override
    public Set<LootContextParam<?>> getReferencedContextParams() {
        count("params/" + mode);
        return Set.of();
    }

    @Override
    public boolean test(LootContext context) {
        count("test/" + mode);
        try {
            if (mode.equals("exception") && failTrial) {
                throw new IllegalStateException("controlled trial failure");
            }
            boolean result = switch (kind) {
                case "compat_scope" -> context.getQueriedLootTableId().toString().equals(table);
                default -> mode.equals("undeclared") ? context.hasParam(LootContextParams.THIS_ENTITY)
                        : chance.isEmpty() || context.getRandom().nextFloat() < chance.get();
            };
            count("success/" + mode);
            return result;
        } catch (RuntimeException failure) {
            count("failure/" + mode);
            throw failure;
        }
    }

    private record Provider(String type, String source) implements LootConditionSemanticsProvider {
        @Override
        public LootSemanticsRegistry.Target target() {
            return new LootSemanticsRegistry.Target(ResourceLocation.fromNamespaceAndPath(LootProbe.ID, type),
                    source, "1", null);
        }

        @Override
        public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, AnalysisContext context) {
            return null;
        }

        @Override
        public boolean deniesSampling(LootItemCondition condition, AnalysisContext context) {
            return ((CompatibilityCondition) condition).mode().equals("deny");
        }

        @Override
        public @Nullable ConditionSampling sampling(LootItemCondition condition, AnalysisContext context) {
            return switch (((CompatibilityCondition) condition).mode()) {
                case "none" -> null;
                case "broken" -> throw new IllegalArgumentException("controlled binding failure");
                case "missing" -> new ConditionSampling(Set.of(LootContextParams.THIS_ENTITY), false, false);
                default -> new ConditionSampling(Set.of(), false, false);
            };
        }
    }
}
