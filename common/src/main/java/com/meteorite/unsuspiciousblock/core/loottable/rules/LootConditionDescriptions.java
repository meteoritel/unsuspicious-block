package com.meteorite.unsuspiciousblock.core.loottable.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** 将代次内的自定义条件描述绑定到生效谓词，只读 Codec 字段。 */
public final class LootConditionDescriptions {
    public static final LootConditionDescriptions EMPTY = new LootConditionDescriptions(Map.of());
    private static final String DIRECTORY = "loot_condition_descriptions";
    private static final Pattern LABEL = Pattern.compile("[a-zA-Z0-9_.-]{1,160}");
    private static final int MAX_ARGUMENTS = 8;
    private static final int MAX_VALUE_LENGTH = 96;
    private static final Set<String> REPORTED_FAILURES = ConcurrentHashMap.newKeySet();
    private final Map<ResourceLocation, Description> descriptions;
    // 后台模拟线程与服务端主线程共享同一资源代次，按引用缓存需同步保护。
    private final Map<LootItemCondition, LootConditionInfo> resolved = Collections.synchronizedMap(new IdentityHashMap<>());

    private LootConditionDescriptions(Map<ResourceLocation, Description> descriptions) {
        this.descriptions = descriptions;
    }

    /** 按数据包优先级捕获整代条件补丁。 */
    public static LootConditionDescriptions load(ResourceManager manager) {
        return new LootConditionDescriptions(RuleDataPacks.load(manager, DIRECTORY, "condition_type", false, Set.of(1, 2),
                (file, json) -> parse(json)));
    }

    private static Description parse(JsonObject json) {
        var category = switch (string(json.get("category"))) {
            case "world_fact" -> "world_fact";
            case "custom" -> "custom";
            default -> throw new IllegalArgumentException("Unknown loot condition category");
        };
        String label = string(json.get("label_key"));
        if (!LABEL.matcher(label).matches()) throw new IllegalArgumentException("Invalid label_key");
        List<Binding> bindings = new ArrayList<>();
        if (json.has("field_bindings")) {
            var fields = json.getAsJsonArray("field_bindings");
            if (fields.size() > MAX_ARGUMENTS) throw new IllegalArgumentException("Too many condition arguments");
            for (JsonElement field : fields) {
                var entry = field.getAsJsonObject();
                int index = entry.get("arg_index") == null ? -1 : entry.get("arg_index").getAsBigDecimal().intValueExact();
                var path = new CodecPath(string(entry.get("codec_path")));
                if (!string(entry.get("format")).equals("literal")) throw new IllegalArgumentException("Unknown condition argument format");
                bindings.add(new Binding(index, path));
            }
        }
        bindings.sort(Comparator.comparingInt(Binding::index));
        for (int index = 0; index < bindings.size(); index++) {
            if (bindings.get(index).index() != index) throw new IllegalArgumentException("arg_index values must be consecutive starting from zero");
        }
        Semantics semantics = json.get("schema_version").getAsInt() == 2
                ? new Semantics(codecPath(json.get("chance_from_codec")), codecPath(json.get("table_id_from_codec")),
                        codecPath(json.get("table_prefix_from_codec")), configBinding(json.get("config_binding")))
                : Semantics.NONE;
        if (semantics.chance() != null && semantics.config() != null) {
            throw new IllegalArgumentException("Use only one condition probability source");
        }
        return new Description(category, label, List.copyOf(bindings), semantics);
    }

    private static @Nullable CodecPath codecPath(@Nullable JsonElement value) {
        if (value == null) return null;
        return new CodecPath(string(value instanceof JsonObject object ? object.get("codec_path") : value));
    }

    private static @Nullable ConfigBinding configBinding(@Nullable JsonElement value) {
        if (value == null) return null;
        var object = value.getAsJsonObject();
        var path = object.get("path");
        List<String> parts = path.isJsonArray() ? path.getAsJsonArray().asList().stream()
                .map(LootConditionDescriptions::string).toList() : List.of(string(path).split("\\.", -1));
        var invert = object.get("invert");
        if (invert != null && !(invert instanceof JsonPrimitive primitive && primitive.isBoolean())) {
            throw new IllegalArgumentException("Expected a boolean config_binding.invert");
        }
        var fallback = object.get("default");
        return new ConfigBinding(string(object.get("mod_id")), string(object.get("config_type")), parts,
                invert != null && invert.getAsBoolean(), fallback == null ? null : probability(fallback));
    }

    private static double probability(JsonElement value) {
        if (!(value instanceof JsonPrimitive primitive)) throw new IllegalArgumentException("Expected a probability");
        if (primitive.isBoolean()) return primitive.getAsBoolean() ? 1 : 0;
        if (!primitive.isNumber()) throw new IllegalArgumentException("Expected a numeric probability");
        return new TriggerSpec.ExactChance(primitive.getAsDouble()).probability();
    }

    /** 读取声明的领域输入。绑定失败时保留可证明的表域，触发降为不可缓存的未知事实。 */
    public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        var result = bind(condition, ops);
        return result == null ? null : result.attributed("declaration:v2", result.cacheable() ? "matched" : "binding_failed");
    }

    private @Nullable LootConditionSemanticResult bind(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        var description = descriptions.get(id);
        if (description == null || description.semantics().equals(Semantics.NONE)) return null;
        var semantics = description.semantics();
        TableScope scope = TableScope.Unrestricted.INSTANCE;
        try {
            if (semantics.hasCodecInputs()) {
                var encoded = LootItemCondition.DIRECT_CODEC.encodeStart(ops, condition).getOrThrow();
                if (semantics.tableId() != null) {
                    scope = new TableScope.ExactTables(Set.of(ResourceLocation.parse(string(semantics.tableId().single(encoded)))));
                }
                if (semantics.prefix() != null) {
                    var prefix = TableScope.Prefix.parse(string(semantics.prefix().single(encoded)));
                    scope = scope.intersect(new TableScope.PrefixTables(Set.of(prefix)));
                }
                if (semantics.chance() != null) {
                    var value = semantics.chance().single(encoded);
                    if (!(value instanceof JsonPrimitive primitive && primitive.isNumber())) {
                        throw new IllegalArgumentException("Expected a numeric chance_from_codec");
                    }
                    return new LootConditionSemanticResult(new TriggerSpec.ExactChance(probability(value)), scope,
                            describe(condition, ops), null, true);
                }
            }
            if (semantics.config() != null) {
                var config = Services.PLATFORM.resolveLootConfig(semantics.config());
                if (config == null) throw new IllegalArgumentException("Unresolved config_binding");
                return new LootConditionSemanticResult(config.trigger(), scope.intersect(config.scope()),
                        describe(condition, ops), config.stateToken(), config.cacheable());
            }
            return new LootConditionSemanticResult(null, scope, describe(condition, ops), null, true);
        } catch (RuntimeException failure) {
            reportFailure(id, failure);
            return new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope, describe(condition, ops),
                    null, false);
        }
    }

    private static String string(@Nullable JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Expected a string");
        }
        return value.getAsString();
    }

    /** 本代是否为该注册类型提供说明。 */
    public boolean contains(ResourceLocation id) {
        return descriptions.containsKey(id);
    }

    /** 返回条件的玩家说明及求值分类，字段绑定失败时标记未读到并记录诊断日志。 */
    public @Nullable LootConditionInfo describe(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        ResourceLocation id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        Description description = descriptions.get(id);
        if (description == null) return null;
        LootConditionInfo cached = resolved.get(condition);
        if (cached != null) return cached;
        LootConditionInfo built = bind(id, description, condition, ops);
        synchronized (resolved) {
            LootConditionInfo existing = resolved.putIfAbsent(condition, built);
            return existing != null ? existing : built;
        }
    }

    private static LootConditionInfo bind(ResourceLocation id, Description description, LootItemCondition condition,
                                          DynamicOps<JsonElement> ops) {
        try {
            JsonElement encoded = LootItemCondition.DIRECT_CODEC.encodeStart(ops, condition).getOrThrow();
            Object[] arguments = new Object[description.bindings().size()];
            for (Binding binding : description.bindings()) {
                JsonElement value = binding.path().single(encoded);
                if (!value.isJsonPrimitive() || value.getAsString().length() > MAX_VALUE_LENGTH) {
                    throw new IllegalArgumentException("Condition argument must be a literal within the length limit");
                }
                arguments[binding.index()] = value.getAsString();
            }
            var label = Component.translatable(description.label(), arguments);
            return new LootConditionInfo(id, label, null).withSemantics(new ConditionSemantics.Unknown(description.category()));
        } catch (RuntimeException failure) {
            reportFailure(id, failure);
            return LootConditionHandlers.unreadable(LootConditionHandlers.fallbackInfo(id))
                    .withMetadata("diagnostic", "condition_description_binding_failed");
        }
    }

    private static void reportFailure(ResourceLocation id, RuntimeException failure) {
        String key = id + "|" + failure.getClass().getSimpleName() + "|" + failure.getMessage();
        if (REPORTED_FAILURES.add(key)) {
            Constants.LOG.warn("{}Failed to bind custom condition description {}: {}", Constants.LOG_TAG, id, failure.getMessage());
        }
    }

    private record Description(String category, String label, List<Binding> bindings, Semantics semantics) {}

    private record Semantics(@Nullable CodecPath chance, @Nullable CodecPath tableId, @Nullable CodecPath prefix,
                             @Nullable ConfigBinding config) {
        private static final Semantics NONE = new Semantics(null, null, null, null);

        boolean hasCodecInputs() {
            return chance != null || tableId != null || prefix != null;
        }
    }
    private record Binding(int index, CodecPath path) {}
}
