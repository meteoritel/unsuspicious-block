package com.meteorite.unsuspiciousblock.core.loottable.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult.ScopeBasis;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.DynamicOps;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

/** 将代次内的自定义条件描述绑定到生效谓词，只读 Codec 字段。 */
public final class LootConditionDescriptions {
    public static final LootConditionDescriptions EMPTY = new LootConditionDescriptions(Map.of(), new RuleDataPacks.Sources<>());
    private static final Pattern LABEL = Pattern.compile("[a-zA-Z0-9_.-]{1,160}");
    private static final int MAX_ARGUMENTS = 8;
    private static final int MAX_VALUE_LENGTH = 96;
    private static final Set<String> REPORTED_FAILURES = ConcurrentHashMap.newKeySet();
    private final Map<ResourceLocation, Description> descriptions;
    // 后台模拟线程与服务端主线程共享同一资源代次，按引用缓存需同步保护。
    private final Map<LootItemCondition, LootConditionInfo> resolved = Collections.synchronizedMap(new IdentityHashMap<>());

    private final RuleDataPacks.Sources<ResourceLocation> sources;

    private LootConditionDescriptions(Map<ResourceLocation, Description> descriptions, RuleDataPacks.Sources<ResourceLocation> sources) {
        this.descriptions = descriptions;
        this.sources = sources;
    }

    /** 按数据包优先级捕获整代条件补丁。 */
    public static LootConditionDescriptions load(ResourceManager manager) {
        var sources = new RuleDataPacks.Sources<ResourceLocation>();
        var selected = RuleDataPacks.conditions(manager, sources, LootConditionDescriptions::parse);
        return new LootConditionDescriptions(selected, sources);
    }

    private static Description parse(JsonObject json) {
        int version = json.get("schema_version").getAsInt();
        if (version == 3) {
            return parseDeclaration(json);
        }
        Semantics semantics = version == 2
                ? new Semantics(codecPath(json.get("chance_from_codec")), codecPath(json.get("table_id_from_codec")),
                        codecPath(json.get("table_prefix_from_codec")), configBinding(json.get("config_binding")), ScopeBasis.QUERY_ID)
                : Semantics.NONE;
        return new Description(version, display(json, false), semantics, false);
    }

    private static Display display(JsonObject json, boolean strict) {
        if (strict) requireFields(json, Set.of("category", "label_key", "field_bindings"));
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
                if (strict) {
                    requireFields(entry, Set.of("arg_index", "codec_path", "format"));
                    if (!(entry.get("arg_index") instanceof JsonPrimitive arg) || !arg.isNumber()) {
                        throw new IllegalArgumentException("Expected numeric arg_index");
                    }
                }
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
        return new Display(category, label, List.copyOf(bindings));
    }

    private static Description parseDeclaration(JsonObject json) {
        requireFields(json, Set.of("schema_version", "condition_type", "necessary_scope", "residual",
                "display", "config_binding"));
        var scope = json.has("necessary_scope") ? json.getAsJsonObject("necessary_scope") : new JsonObject();
        requireFields(scope, Set.of("table_id_from_codec", "table_prefix_from_codec", "scope_basis"));
        ScopeBasis basis = ScopeBasis.QUERY_ID;
        if (json.has("necessary_scope")) {
            if (!scope.has("table_id_from_codec") && !scope.has("table_prefix_from_codec")) {
                throw new IllegalArgumentException("Empty necessary_scope");
            }
            basis = switch (string(scope.get("scope_basis"))) {
                case "physical_table" -> ScopeBasis.PHYSICAL_TABLE;
                case "root_entry" -> ScopeBasis.ROOT_ENTRY;
                case "query_id" -> ScopeBasis.QUERY_ID;
                default -> throw new IllegalArgumentException("Unknown scope_basis");
            };
        }
        var display = json.has("display") ? display(json.getAsJsonObject("display"), true) : null;
        if (json.has("config_binding")) {
            requireFields(json.getAsJsonObject("config_binding"), Set.of("path", "mod_id", "config_type", "invert", "default"));
        }
        var config = configBinding(json.get("config_binding"));
        var residual = json.has("residual") ? json.getAsJsonObject("residual") : new JsonObject();
        String kind = json.has("residual") ? string(residual.get("kind")) : "unknown";
        CodecPath chance = null;
        switch (kind) {
            case "unknown" -> requireFields(residual, Set.of("kind"));
            case "pure_scope" -> {
                requireFields(residual, Set.of("kind"));
                if (scope.isEmpty()) {
                    throw new IllegalArgumentException("pure_scope requires a table restriction");
                }
            }
            case "independent_chance" -> {
                requireFields(residual, Set.of("kind", "chance_from_codec"));
                chance = new CodecPath(string(residual.get("chance_from_codec")));
            }
            default -> throw new IllegalArgumentException("Unsupported residual");
        }
        var table = scope.has("table_id_from_codec") ? new CodecPath(string(scope.get("table_id_from_codec"))) : null;
        var prefix = scope.has("table_prefix_from_codec") ? new CodecPath(string(scope.get("table_prefix_from_codec"))) : null;
        if (display == null && config == null && scope.isEmpty() && !json.has("residual")) {
            throw new IllegalArgumentException("Empty condition declaration");
        }
        var semantics = new Semantics(chance, table, prefix, config, basis);
        return new Description(3, display, semantics, kind.equals("unknown") && (json.has("residual") || !scope.isEmpty()));
    }

    private static void requireFields(JsonObject object, Set<String> allowed) {
        if (!allowed.containsAll(object.keySet())) {
            throw new IllegalArgumentException("Unknown declaration field");
        }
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
        return resolve(condition, ops, Services.PLATFORM::resolveLootConfig);
    }

    /** 由平台冻结动态配置，表域和字段解码始终沿用公共声明。 */
    public @Nullable LootConditionSemanticResult resolve(LootItemCondition condition, DynamicOps<JsonElement> ops,
                                                         Function<ConfigBinding, LootConditionSemanticResult> configs) {
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        var description = descriptions.get(id);
        if (description == null) {
            var selected = sources.selected.get(id);
            if (selected == null) {
                return null;
            }
            String failure = selected.size() > 1 ? "declaration_conflict" : sources.failures.get(selected.getFirst());
            return LootConditionSemanticResult.unknown(TableScope.Unrestricted.INSTANCE, "declaration", failure);
        }
        var semantics = description.semantics();
        if (semantics.equals(Semantics.NONE) && !description.unknown()) {
            return null;
        }
        var info = describe(condition, ops);
        String origin = "declaration:v" + description.version();
        var inputs = new Inputs();
        TableScope scope = TableScope.Unrestricted.INSTANCE;
        TriggerSpec trigger = null;
        if (semantics.hasCodecInputs()) {
            JsonElement encoded;
            try {
                encoded = LootItemCondition.DIRECT_CODEC.encodeStart(ops, condition).getOrThrow();
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                return LootConditionSemanticResult.unknown(scope, origin, "codec_failed");
            }
            var table = inputs.read(encoded, semantics.tableId(), "table_id",
                    value -> ResourceLocation.parse(string(value)));
            if (table != null) {
                scope = new TableScope.ExactTables(Set.of(table));
            }
            var prefix = inputs.read(encoded, semantics.prefix(), "table_prefix",
                    value -> TableScope.Prefix.parse(string(value)));
            if (prefix != null) {
                scope = scope.intersect(new TableScope.PrefixTables(Set.of(prefix)));
            }
            trigger = inputs.read(encoded, semantics.chance(), "probability", value -> {
                if (!(value instanceof JsonPrimitive number) || !number.isNumber()) {
                    throw new IllegalArgumentException("Expected a number");
                }
                return new TriggerSpec.ExactChance(number.getAsDouble());
            });
        }
        if (inputs.failure != null) {
            return new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope, info, null, false,
                    origin, inputs.failure, semantics.basis());
        }
        if (semantics.config() != null) {
            var config = configs.apply(semantics.config());
            if (config == null) {
                return new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope, info, null,
                        false, origin, "config_unresolved", semantics.basis());
            }
            return new LootConditionSemanticResult(config.trigger(), scope.intersect(config.scope()), info,
                    config.stateToken(), config.cacheable(), origin, "config_binding", semantics.basis());
        }
        if (description.unknown()) {
            return new LootConditionSemanticResult(new TriggerSpec.WorldFact(null), scope, info, null,
                    false, origin, "declared_unknown", semantics.basis());
        }
        String reason = trigger == null && description.version() == 2 ? "legacy_scope_only" : "matched";
        return new LootConditionSemanticResult(trigger, scope, info, null, true, origin, reason, semantics.basis());
    }

    private static final class Inputs {
        private @Nullable String failure;

        private <T> @Nullable T read(JsonElement encoded, @Nullable CodecPath path, String expected,
                                     Function<JsonElement, T> parse) {
            if (path == null) {
                return null;
            }
            String actual = "invalid_path";
            try {
                var values = path.readOptional(encoded);
                if (values.size() != 1) {
                    actual = values.isEmpty() ? "missing" : "multiple";
                    throw new IllegalArgumentException("Expected one value");
                }
                var value = values.getFirst();
                actual = kind(value);
                return parse.apply(value);
            } catch (RuntimeException invalid) {
                if (failure == null) {
                    failure = "binding_failed:" + path.expression() + ":" + expected + ":" + actual;
                }
                return null;
            }
        }

        private static String kind(JsonElement value) {
            if (value instanceof JsonPrimitive primitive) {
                if (primitive.isString()) {
                    return "string";
                }
                return primitive.isNumber() ? "number" : "boolean";
            }
            return value.isJsonNull() ? "null" : "structured";
        }
    }

    /** 已选择的配置依赖，供平台追踪修订。 */
    public @Nullable ConfigBinding config(ResourceLocation id) {
        var description = descriptions.get(id);
        return description == null ? null : description.semantics().config();
    }

    private static String string(@Nullable JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Expected a string");
        }
        return value.getAsString();
    }

    /** 报告只列公开资源标识和路径，隐藏真实值与配置路径。 */
    public record Declaration(String target, String resource, String pack, boolean selected, int version,
                              String status, Map<String, String> paths) {}

    /** 按可见资源记录选包和失败原因，未能读取目标的文件单独保留。 */
    public List<Declaration> declarations() {
        List<Declaration> result = new ArrayList<>();
        var unassigned = new HashSet<>(sources.packs.keySet());
        sources.visible.forEach((target, files) -> {
            var winners = sources.selected.get(target);
            for (var resource : files) {
                unassigned.remove(resource);
                boolean selected = winners.contains(resource);
                var description = selected ? descriptions.get(target) : null;
                String status = selected ? "selected" : "shadowed";
                if (selected && winners.size() > 1) {
                    status = "conflict";
                } else if (!BuiltInRegistries.LOOT_CONDITION_TYPE.containsKey(target)) {
                    status = "unregistered";
                }
                var paths = new TreeMap<String, String>();
                if (description != null) {
                    var semantics = description.semantics();
                    if (description.version() == 3 && (semantics.tableId() != null || semantics.prefix() != null)) {
                        paths.put("scope_basis", semantics.basis().name().toLowerCase(Locale.ROOT));
                    }
                    addPath(paths, "table_id_from_codec", semantics.tableId());
                    addPath(paths, "table_prefix_from_codec", semantics.prefix());
                    addPath(paths, "chance_from_codec", semantics.chance());
                }
                result.add(new Declaration(target.toString(), resource.toString(), sources.packs.get(resource),
                        selected, description == null ? 0 : description.version(),
                        sources.failures.getOrDefault(resource, status), Map.copyOf(paths)));
            }
        });
        for (var resource : unassigned) {
            result.add(new Declaration("", resource.toString(), sources.packs.get(resource), false, 0,
                    "unreadable_target", Map.of()));
        }
        result.sort(Comparator.comparing(Declaration::target).thenComparing(Declaration::resource));
        return List.copyOf(result);
    }

    private static void addPath(Map<String, String> paths, String name, @Nullable CodecPath path) {
        if (path != null) {
            paths.put(name, path.expression());
        }
    }

    /** 本代是否为该注册类型提供说明。 */
    public boolean contains(ResourceLocation id) {
        return descriptions.containsKey(id);
    }

    /** 返回条件的玩家说明及求值分类，字段绑定失败时标记未读到并记录诊断日志。 */
    public @Nullable LootConditionInfo describe(LootItemCondition condition, DynamicOps<JsonElement> ops) {
        ResourceLocation id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        Description description = descriptions.get(id);
        if (description == null || description.display() == null) return null;
        LootConditionInfo cached = resolved.get(condition);
        if (cached != null) return cached;
        LootConditionInfo built = bind(id, description.display(), condition, ops);
        synchronized (resolved) {
            LootConditionInfo existing = resolved.putIfAbsent(condition, built);
            return existing != null ? existing : built;
        }
    }

    private static LootConditionInfo bind(ResourceLocation id, Display description, LootItemCondition condition,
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

    private record Display(String category, String label, List<Binding> bindings) {}

    private record Description(int version, @Nullable Display display, Semantics semantics, boolean unknown) {}

    private record Semantics(@Nullable CodecPath chance, @Nullable CodecPath tableId, @Nullable CodecPath prefix,
                             @Nullable ConfigBinding config, ScopeBasis basis) {
        private static final Semantics NONE = new Semantics(null, null, null, null, ScopeBasis.QUERY_ID);

        Semantics {
            if (chance != null && config != null) {
                throw new IllegalArgumentException("Use only one condition probability source");
            }
        }

        boolean hasCodecInputs() {
            return chance != null || tableId != null || prefix != null;
        }
    }
    private record Binding(int index, CodecPath path) {}
}
