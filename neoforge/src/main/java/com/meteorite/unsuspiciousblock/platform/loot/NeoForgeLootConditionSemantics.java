package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.ToolAbility;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.common.loot.CanItemPerformAbility;
import com.meteorite.unsuspiciousblock.core.loottable.rules.ConfigBinding;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.DynamicStateToken;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionAdmission;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.AnalysisContext;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics.Binding;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootConditionSemanticsProvider;
import com.meteorite.unsuspiciousblock.platform.loot.spi.LootSemanticsRegistry.Layer;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.neoforged.neoforge.common.loot.LootTableIdCondition;
import org.jetbrains.annotations.Nullable;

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
    private static final String TABLE_ID = "loot_table_id";
    private static final AtomicLong CONFIG_REVISION = new AtomicLong();

    private final AnalysisContext context;
    private final ConditionTrust trust;
    private final Map<LootItemCondition, LootSpiSelection<LootConditionSemanticsProvider, AnalysisContext>> owners;
    private final LootSemanticsRegistry.Snapshot spi;
    private final LootConditionDescriptions descriptions;
    private final Map<LootItemCondition, Resolved> resolved = Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<ConfigBinding, Optional<LootConditionSemanticResult>> configValues = new ConcurrentHashMap<>();
    private final Map<ConfigBinding, Resolved> observedConfigs = new ConcurrentHashMap<>();
    private final Map<DynamicStateToken, Resolved> observedTokens = new ConcurrentHashMap<>();

    private NeoForgeLootConditionSemantics(AnalysisContext context, LootSemanticsRegistry.Snapshot spi,
                                          LootConditionDescriptions descriptions) {
        this.context = context;
        this.spi = spi;
        this.descriptions = descriptions;
        trust = ConditionTrust.load();
        owners = Collections.synchronizedMap(new IdentityHashMap<>());
    }

    private NeoForgeLootConditionSemantics(NeoForgeLootConditionSemantics previous) {
        context = previous.context;
        spi = previous.spi;
        descriptions = previous.descriptions;
        trust = previous.trust;
        owners = previous.owners;
    }

    /** 捕获本轮数据包及 SPI，供平台绑定器在同一服务端资源代复用。 */
    public static NeoForgeLootConditionSemantics capture(MinecraftServer server) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        return capture(new AnalysisContext(server, ops), LootSemanticsRegistry.snapshot());
    }

    @SuppressWarnings("resource") // 配置读取借用当前服务端的资源管理器。
    static NeoForgeLootConditionSemantics capture(AnalysisContext context, LootSemanticsRegistry.Snapshot spi) {
        var manager = context.server().getResourceManager();
        return new NeoForgeLootConditionSemantics(context, spi, LootConditionDescriptions.load(manager));
    }

    LootConditionDescriptions descriptions() {
        return descriptions;
    }

    /** 供 NeoForge 配置事件标记重读边界，实际读取由服务端解析时完成。 */
    public static void invalidateConfigSnapshot() {
        CONFIG_REVISION.incrementAndGet();
    }

    /** 只读联动据此判断是否需要重新捕获配置。 */
    public static long configRevision() {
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
        var bound = resolve(condition, ops);
        var selection = owners.get(condition);
        if (selection == null) return ConditionAdmission.Blocked.UNDECLARED;
        if (selection.problem() == LootSpiSelection.Problem.CONFLICT) return ConditionAdmission.Blocked.CONFLICT;
        if (selection.problem() == LootSpiSelection.Problem.FAILED) return ConditionAdmission.Blocked.FAILED;
        if (bound.result() != null) {
            return bound.result().reason().equals("spi_binding_failed")
                    ? ConditionAdmission.Blocked.FAILED : ConditionAdmission.Blocked.STATIC;
        }
        var entry = selection.owner();
        if (entry == null) return ConditionAdmission.Blocked.UNDECLARED;
        var target = entry.target();
        if (!trust.permits(target)) return ConditionAdmission.Blocked.UNTRUSTED;
        var analysis = Objects.requireNonNull(selection.value());
        try {
            if (entry.provider().deniesSampling(condition, analysis)) {
                return ConditionAdmission.Blocked.DENIED;
            }
            var contract = entry.provider().sampling(condition, analysis);
            if (contract == null) return ConditionAdmission.Blocked.UNDECLARED;
            return new ConditionAdmission.Allowed(target.sourceId(), target.semanticVersion(), contract);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            Constants.LOG.debug("{}Cannot bind loot condition trial for {}", Constants.LOG_TAG, target.typeId(), failure);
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
        return new NeoForgeLootConditionSemantics(this);
    }

    Resolved resolve(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        return resolved.computeIfAbsent(condition, key -> bind(key, ops));
    }

    List<Binding> bindings(LootItemCondition condition) {
        var bound = resolved.get(condition);
        return bound == null ? List.of() : bound.bindings();
    }

    private Resolved bind(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        List<Binding> bindings = List.of();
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
        if (!entries.isEmpty()) {
            var analysis = ops == context.ops() ? context : new AnalysisContext(context.server(), ops);
            // 静态语义可随输入刷新，试探归属在整个资源代内保持不变。
            var selection = owners.computeIfAbsent(condition, key -> LootSpiSelection.select(entries,
                    Layer.BUILTIN_FALLBACK, provider -> provider.unsupportedReason(key, analysis),
                    entry -> new LootSpiSelection.Attempt<>(analysis, null)));
            bindings = selection.bindings();
            if (selection.problem() != null) {
                return unresolved(selection.problem(), bindings);
            }
            var entry = selection.owner();
            if (entry != null) {
                try {
                    var result = entry.provider().resolve(condition, Objects.requireNonNull(selection.value()));
                    if (result != null) {
                        var token = result.stateToken();
                        String origin = "spi:" + entry.target().sourceId() + "@" + entry.target().semanticVersion();
                        return new Resolved(result.attributed(origin, "matched"), List.of(),
                                token == null ? null : () -> entry.provider().currentState(token), null, bindings);
                    }
                    bindings = selection.ownerDecision("declined", "static_only");
                } catch (RuntimeException | LinkageError | AssertionError failure) {
                    return unresolved(LootSpiSelection.Problem.FAILED, selection.ownerDecision("failed", failure.toString()));
                }
            }
        }
        var binding = descriptions.config(id);
        var result = descriptions.resolve(condition, ops, config ->
                configValues.computeIfAbsent(config, key -> Optional.ofNullable(resolveConfig(key))).orElse(null));
        if (binding != null && result != null && !result.reason().startsWith("binding_failed")) {
            return new Resolved(result, List.of(), () -> state(binding), binding, bindings);
        }
        return new Resolved(result, List.of(), null, null, bindings);
    }

    private static Resolved unresolved(LootSpiSelection.Problem problem, List<Binding> bindings) {
        String reason = problem == LootSpiSelection.Problem.CONFLICT ? "spi_conflict" : "spi_binding_failed";
        var sources = bindings.stream().filter(binding -> binding.decision().equals("failed")
                || binding.decision().equals("conflict")).map(Binding::source).sorted().toList();
        var unknown = LootConditionSemanticResult.unknown(TableScope.Unrestricted.INSTANCE, "spi:" + String.join(",", sources), reason);
        return new Resolved(unknown, List.of(reason), null, null, bindings);
    }

    static @Nullable ResourceLocation tableId(LootItemCondition condition) {
        if (!(condition instanceof LootTableIdCondition table)) return null;
        var json = LootTableIdCondition.CODEC.codec().encodeStart(JsonOps.INSTANCE, table).getOrThrow();
        return LootRuleJson.id(json.getAsJsonObject().get(TABLE_ID));
    }

    private static @Nullable DynamicStateToken state(ConfigBinding binding) {
        var result = resolveConfig(binding);
        return result == null ? null : result.stateToken();
    }

    record Resolved(@Nullable LootConditionSemanticResult result, List<String> diagnostics,
                    @Nullable Supplier<DynamicStateToken> currentState, @Nullable ConfigBinding config,
                    List<Binding> bindings) {
        Resolved(@Nullable LootConditionSemanticResult result, List<String> diagnostics,
                 @Nullable Supplier<DynamicStateToken> currentState, @Nullable ConfigBinding config) {
            this(result, diagnostics, currentState, config, List.of());
        }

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
