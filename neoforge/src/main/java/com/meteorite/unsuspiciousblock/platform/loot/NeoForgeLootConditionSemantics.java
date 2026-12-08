package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.ConfigBinding;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** 在同一资源代内绑定平台条件语义，并保留可独立核对的配置依赖。 */
public final class NeoForgeLootConditionSemantics {
    private static final String DIRECTORY = "loot_condition_descriptions";
    private static final String CONFIG_BINDING = "config_binding";
    private static final String TABLE_ID = "loot_table_id";
    private static final AtomicLong CONFIG_REVISION = new AtomicLong();

    private final AnalysisContext context;
    private final LootSemanticsRegistry.Snapshot spi;
    private final LootConditionDescriptions descriptions;
    private final Map<ResourceLocation, JsonObject> configDeclarations;
    private final Map<LootItemCondition, Resolved> resolved = Collections.synchronizedMap(new IdentityHashMap<>());

    private NeoForgeLootConditionSemantics(AnalysisContext context, LootSemanticsRegistry.Snapshot spi,
                                          LootConditionDescriptions descriptions, Map<ResourceLocation, JsonObject> configDeclarations) {
        this.context = context;
        this.spi = spi;
        this.descriptions = descriptions;
        this.configDeclarations = configDeclarations;
    }

    /** 捕获本轮数据包及 SPI，供平台绑定器在同一服务端资源代复用。 */
    public static NeoForgeLootConditionSemantics capture(MinecraftServer server) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        return capture(new AnalysisContext(server, ops), LootSemanticsRegistry.snapshot());
    }

    @SuppressWarnings("resource") // 配置读取借用当前服务端的资源管理器。
    static NeoForgeLootConditionSemantics capture(AnalysisContext context, LootSemanticsRegistry.Snapshot spi) {
        var manager = context.server().getResourceManager();
        return new NeoForgeLootConditionSemantics(context, spi, LootConditionDescriptions.load(manager),
                RuleDataPacks.load(manager, DIRECTORY, "condition_type", false, Set.of(1, 2),
                        (file, json) -> json.get("schema_version").getAsInt() == 2 && json.has(CONFIG_BINDING) ? json : null));
    }

    /** 供 NeoForge 配置事件标记重读边界，实际读取由服务端解析时完成。 */
    @SuppressWarnings("unused") // 平台配置事件的失效入口。
    public static void invalidateConfigSnapshot() {
        CONFIG_REVISION.incrementAndGet();
    }

    static long configRevision() {
        return CONFIG_REVISION.get();
    }

    /** 未建模的条件交给公共条件层。传入本次绑定使用的注册表操作。 */
    public @Nullable LootConditionSemanticResult resolveCondition(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        return resolve(condition, ops).result();
    }

    /** 查询标准配置的已生效概率与快照令牌，缺失或失配交给条件层按未知处理。 */
    public static @Nullable LootConditionSemanticResult resolveConfig(ConfigBinding binding) {
        try {
            return NeoForgeLootConfig.resolve(binding);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            Constants.LOG.debug("{}Cannot bind loot config {}: {}", Constants.LOG_TAG, binding, failure.toString());
            return null;
        }
    }

    NeoForgeLootConditionSemantics freshSnapshot() {
        return new NeoForgeLootConditionSemantics(context, spi, descriptions, configDeclarations);
    }

    Resolved resolve(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        if (ops != context.ops()) return bind(condition, ops);
        long revision = configRevision();
        return resolved.compute(condition, (key, previous) -> previous != null && previous.revision() == revision
                ? previous : bind(key, ops, revision));
    }

    private Resolved bind(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        return bind(condition, ops, configRevision());
    }

    private Resolved bind(LootItemCondition condition, DynamicOps<JsonElement> ops, long revision) {
        List<String> diagnostics = new ArrayList<>();
        if (condition instanceof LootTableIdCondition table) {
            var json = LootTableIdCondition.CODEC.codec().encodeStart(JsonOps.INSTANCE, table).getOrThrow();
            var scope = new TableScope.ExactTables(Set.of(LootRuleJson.id(json.getAsJsonObject().get(TABLE_ID))));
            return new Resolved(new LootConditionSemanticResult(null, scope, null, null, true), List.of(), null, revision);
        }
        ResourceLocation id;
        try {
            id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            return new Resolved(null, List.of("Condition type lookup failed: " + failure), null, revision);
        }
        if (id == null) return new Resolved(null, List.of("Unregistered condition type"), null, revision);
        var entries = spi.conditions().getOrDefault(id, List.of());
        if (entries.size() > 1) diagnostics.add("Conflicting condition SPI providers for " + id);
        if (entries.size() == 1) {
            var entry = entries.getFirst();
            var provider = entry.provider();
            try {
                ModVersionRange.require(id.getNamespace(), entry.target().modVersionRange(), null);
                var analysis = ops == context.ops() ? context : new AnalysisContext(context.server(), ops);
                String reason = provider.unsupportedReason(condition, analysis);
                if (reason != null) throw new IllegalArgumentException(reason);
                var result = provider.resolve(condition, analysis);
                if (result != null) {
                    var token = result.stateToken();
                    return new Resolved(result, List.of(), token == null ? null : () -> provider.currentState(token), revision);
                }
                diagnostics.add("Condition SPI declined " + id);
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                diagnostics.add("Condition SPI " + entry.target().sourceId() + " for " + id + ": " + failure);
            }
        }
        var config = configDeclarations.get(id);
        if (config != null && descriptions.contains(id)) return bindConfig(condition, ops, id, config, diagnostics, revision);
        LootConditionSemanticResult result;
        try {
            result = descriptions.resolve(condition, ops);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnostics.add("Condition declaration for " + id + ": " + failure);
            result = null;
        }
        return new Resolved(result, diagnostics, null, revision);
    }

    private Resolved bindConfig(LootItemCondition condition, DynamicOps<JsonElement> ops, ResourceLocation id,
                                JsonObject declaration, List<String> diagnostics, long revision) {
        TableScope scope = TableScope.Unrestricted.INSTANCE;
        try {
            scope = declaredScope(condition, ops, declaration);
            if (declaration.has("chance_from_codec")) throw new IllegalArgumentException("Use only one condition probability source");
            var binding = configBinding(LootRuleJson.object(declaration.get(CONFIG_BINDING)));
            var config = NeoForgeLootConfig.resolve(binding);
            if (config == null) {
                diagnostics.add("Unresolved config_binding for " + id + ": " + binding.path());
                return new Resolved(new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope,
                        descriptions.describe(condition, ops), null, false), diagnostics,
                        () -> state(binding), revision, true);
            }
            return new Resolved(new LootConditionSemanticResult(config.trigger(), scope,
                    descriptions.describe(condition, ops), config.stateToken(), config.cacheable()),
                    diagnostics, () -> state(binding), revision);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnostics.add("Invalid config_binding for " + id + ": " + failure);
            return new Resolved(new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope,
                    descriptions.describe(condition, ops), null, false), diagnostics, null, revision);
        }
    }

    private static @Nullable DynamicStateToken state(ConfigBinding binding) {
        var result = resolveConfig(binding);
        return result == null ? null : result.stateToken();
    }

    // 公共描述层的配置查找通过平台主入口。这里直接绑定配置，以便独立捕获同一声明的表约束。
    private static TableScope declaredScope(LootItemCondition condition, DynamicOps<JsonElement> ops, JsonObject row) {
        TableScope scope = TableScope.Unrestricted.INSTANCE;
        if (!row.has("table_id_from_codec") && !row.has("table_prefix_from_codec")) return scope;
        var encoded = LootItemCondition.DIRECT_CODEC.encodeStart(ops, condition).getOrThrow();
        if (row.has("table_id_from_codec")) {
            var path = declaredPath(row.get("table_id_from_codec"));
            scope = new TableScope.ExactTables(Set.of(LootRuleJson.id(path.single(encoded))));
        }
        if (row.has("table_prefix_from_codec")) {
            var path = declaredPath(row.get("table_prefix_from_codec"));
            var prefix = TableScope.Prefix.parse(LootRuleJson.string(path.single(encoded)));
            scope = scope.intersect(new TableScope.PrefixTables(Set.of(prefix)));
        }
        return scope;
    }

    private static CodecPath declaredPath(JsonElement value) {
        return new CodecPath(LootRuleJson.string(value instanceof JsonObject row ? row.get("codec_path") : value));
    }

    private static ConfigBinding configBinding(JsonObject row) {
        var path = LootRuleJson.required(row, "path");
        var segments = path.isJsonArray() ? LootRuleJson.array(path).stream().map(LootRuleJson::string).toList()
                : List.of(LootRuleJson.string(path).split("\\.", -1));
        Double fallback = null;
        if (row.has("default")) {
            var value = row.get("default");
            fallback = value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
                    ? (value.getAsBoolean() ? 1.0 : 0.0) : LootRuleJson.probability(value);
        }
        return new ConfigBinding(LootRuleJson.string(row, "mod_id"), LootRuleJson.string(row, "config_type"), segments,
                LootRuleJson.flag(row, "invert", false), fallback);
    }

    record Resolved(@Nullable LootConditionSemanticResult result, List<String> diagnostics,
                    @Nullable Supplier<DynamicStateToken> currentState, long revision, boolean watchMissing) {
        Resolved {
            diagnostics = List.copyOf(diagnostics);
        }

        Resolved(@Nullable LootConditionSemanticResult result, List<String> diagnostics,
                 @Nullable Supplier<DynamicStateToken> currentState, long revision) {
            this(result, diagnostics, currentState, revision, false);
        }

        boolean changed() {
            if (currentState == null) return false;
            try {
                var captured = watchMissing ? null : Objects.requireNonNull(result).stateToken();
                return !Objects.equals(captured, currentState.get());
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                Constants.LOG.debug("{}Cannot refresh loot condition state: {}", Constants.LOG_TAG, failure.toString());
                return true;
            }
        }
    }
}
