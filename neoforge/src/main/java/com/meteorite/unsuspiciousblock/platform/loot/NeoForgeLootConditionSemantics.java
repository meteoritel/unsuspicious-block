package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.ToolAbility;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.common.loot.CanItemPerformAbility;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.ConfigBinding;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionAdmission;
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
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** 在同一资源代内绑定平台条件语义，并保留可独立核对的配置依赖。 */
public final class NeoForgeLootConditionSemantics {
    private static final String DIRECTORY = "loot_condition_descriptions";
    private static final String CONFIG_BINDING = "config_binding";
    private static final String TABLE_ID = "loot_table_id";
    private static final AtomicLong CONFIG_REVISION = new AtomicLong();

    private final AnalysisContext context;
    private final ConditionTrust trust = ConditionTrust.load();
    private final LootSemanticsRegistry.Snapshot spi;
    private final LootConditionDescriptions descriptions;
    private final Map<ResourceLocation, JsonObject> configDeclarations;
    private final Map<LootItemCondition, Resolved> resolved = Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<ConfigBinding, Optional<LootConditionSemanticResult>> configValues = new ConcurrentHashMap<>();
    private final Map<ConfigBinding, Resolved> observedConfigs = new ConcurrentHashMap<>();
    private final Map<DynamicStateToken, Resolved> observedTokens = new ConcurrentHashMap<>();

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
    public static void invalidateConfigSnapshot() {
        CONFIG_REVISION.incrementAndGet();
    }

    static long configRevision() {
        return CONFIG_REVISION.get();
    }

    /** 未建模的条件交给公共条件层。传入本次绑定使用的注册表操作。 */
    public @Nullable LootConditionSemanticResult resolveCondition(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        var bound = resolve(condition, ops);
        if (bound.currentState() != null) {
            if (bound.config() != null) observedConfigs.putIfAbsent(bound.config(), bound);
            else if (bound.result() != null && bound.result().stateToken() != null) {
                observedTokens.putIfAbsent(bound.result().stateToken(), bound);
            }
        }
        return bound.result();
    }

    /** 匹配当前代次唯一且版本相容的试验提供方。 */
    ConditionAdmission sampling(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        if (id == null) {
            return ConditionAdmission.Blocked.FAILED;
        }
        var entries = spi.conditions().getOrDefault(id, List.of());
        if (entries.isEmpty()) {
            return ConditionAdmission.Blocked.UNDECLARED;
        }
        if (entries.size() > 1) {
            return ConditionAdmission.Blocked.CONFLICT;
        }
        var entry = entries.getFirst();
        var target = entry.target();
        if (!trust.permits(target)) {
            return ConditionAdmission.Blocked.UNTRUSTED;
        }
        try {
            ModVersionRange.require(id.getNamespace(), target.modVersionRange(), null);
            var analysis = new AnalysisContext(context.server(), ops);
            if (entry.provider().deniesSampling(condition, analysis)) {
                return ConditionAdmission.Blocked.DENIED;
            }
            var contract = entry.provider().sampling(condition, analysis);
            if (contract == null) {
                return ConditionAdmission.Blocked.UNDECLARED;
            }
            return new ConditionAdmission.Allowed(target.sourceId(), target.semanticVersion(), contract);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            Constants.LOG.debug("{}Cannot bind loot condition trial for {}", Constants.LOG_TAG, id, failure);
            return ConditionAdmission.Blocked.FAILED;
        }
    }

    boolean publishedInputsChanged(boolean checkConfig) {
        return checkConfig && observedConfigs.values().stream().anyMatch(Resolved::changed)
                || observedTokens.values().stream().anyMatch(Resolved::changed);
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
        if (ops != context.ops()) {
            var existing = resolved.get(condition);
            return existing == null ? bind(condition, ops) : existing;
        }
        return resolved.computeIfAbsent(condition, key -> bind(key, ops));
    }

    private Resolved bind(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        List<String> diagnostics = new ArrayList<>();
        var table = tableId(condition);
        if (table != null) {
            var scope = new TableScope.ExactTables(Set.of(table));
            return new Resolved(new LootConditionSemanticResult(null, scope, null, null, true), List.of(), null, null);
        }
        ResourceLocation id;
        try {
            id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            return new Resolved(null, List.of("Condition type lookup failed: " + failure), null, null);
        }
        if (id == null) return new Resolved(null, List.of("Unregistered condition type"), null, null);
        if (condition instanceof CanItemPerformAbility ability) {
            var encoded = CanItemPerformAbility.CODEC.codec().encodeStart(ops, ability).getOrThrow();
            String name = ops.getStringValue(ops.getMap(encoded).getOrThrow().get("ability")).getOrThrow();
            var description = new LootConditionInfo(id,
                    Component.translatable("condition.unsuspiciousblock.tool_ability", name), null)
                    .withSemantics(new ToolAbility(name));
            return new Resolved(new LootConditionSemanticResult(null, TableScope.Unrestricted.INSTANCE,
                    description, null, false), List.of(), null, null);
        }
        var entries = spi.conditions().getOrDefault(id, List.of());
        if (entries.size() > 1) {
            var providers = entries.stream().map(entry -> entry.target().sourceId()).sorted().toList();
            return unresolved("spi_conflict", String.join(",", providers));
        }
        if (entries.size() == 1) {
            var entry = entries.getFirst();
            var provider = entry.provider();
            try {
                ModVersionRange.require(id.getNamespace(), entry.target().modVersionRange(), null);
                var analysis = ops == context.ops() ? context : new AnalysisContext(context.server(), ops);
                String reason = provider.unsupportedReason(condition, analysis);
                if (reason != null) {
                    diagnostics.add("Condition SPI unsupported " + id);
                }
                var result = reason == null ? provider.resolve(condition, analysis) : null;
                if (result != null) {
                    var token = result.stateToken();
                    String origin = "spi:" + entry.target().sourceId() + "@" + entry.target().semanticVersion();
                    return new Resolved(result.attributed(origin, "matched"), List.of(), token == null ? null : () -> provider.currentState(token), null);
                }
                diagnostics.add("Condition SPI declined " + id);
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                return unresolved("spi_binding_failed", entry.target().sourceId());
            }
        }
        var config = configDeclarations.get(id);
        if (config != null && descriptions.contains(id)) return bindConfig(condition, ops, id, config, diagnostics);
        LootConditionSemanticResult result;
        try {
            result = descriptions.resolve(condition, ops);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnostics.add("Condition declaration for " + id + ": " + failure);
            result = null;
        }
        return new Resolved(result, diagnostics, null, null);
    }

    private static Resolved unresolved(String reason, String provider) {
        var unknown = LootConditionSemanticResult.unknown(TableScope.Unrestricted.INSTANCE, "spi:" + provider, reason);
        return new Resolved(unknown, List.of(reason), null, null);
    }

    static @Nullable ResourceLocation tableId(LootItemCondition condition) {
        if (!(condition instanceof LootTableIdCondition table)) return null;
        var json = LootTableIdCondition.CODEC.codec().encodeStart(JsonOps.INSTANCE, table).getOrThrow();
        return LootRuleJson.id(json.getAsJsonObject().get(TABLE_ID));
    }

    private Resolved bindConfig(LootItemCondition condition, DynamicOps<JsonElement> ops, ResourceLocation id,
                                JsonObject declaration, List<String> diagnostics) {
        TableScope scope = TableScope.Unrestricted.INSTANCE;
        try {
            scope = declaredScope(condition, ops, declaration);
            if (declaration.has("chance_from_codec")) throw new IllegalArgumentException("Use only one condition probability source");
            var binding = configBinding(LootRuleJson.object(declaration.get(CONFIG_BINDING)));
            var config = configValues.computeIfAbsent(binding, key -> Optional.ofNullable(resolveConfig(key)))
                    .orElse(null);
            if (config == null) {
                diagnostics.add("Unresolved config_binding for " + id + ": " + binding.path());
                return new Resolved(new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope,
                        descriptions.describe(condition, ops), null, false), diagnostics,
                        () -> state(binding), binding);
            }
            return new Resolved(new LootConditionSemanticResult(config.trigger(), scope,
                    descriptions.describe(condition, ops), config.stateToken(), config.cacheable()),
                    diagnostics, () -> state(binding), binding);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            diagnostics.add("Invalid config_binding for " + id + ": " + failure);
            return new Resolved(new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope,
                    descriptions.describe(condition, ops), null, false), diagnostics, null, null);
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
                    @Nullable Supplier<DynamicStateToken> currentState, @Nullable ConfigBinding config) {
        Resolved {
            diagnostics = List.copyOf(diagnostics);
        }

        boolean changed(boolean checkConfig) {
            return (config == null || checkConfig) && changed();
        }

        boolean changed() {
            if (currentState == null) return false;
            try {
                var captured = Objects.requireNonNull(result).stateToken();
                return !Objects.equals(captured, currentState.get());
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                Constants.LOG.debug("{}Cannot refresh loot condition state: {}", Constants.LOG_TAG, failure.toString());
                return true;
            }
        }
    }
}
