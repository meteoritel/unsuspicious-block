package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Domain;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.meteorite.unsuspiciousblock.platform.loot.LootDeclaredEffects.EffectDeclaration;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ParseContext;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

final class NeoForgeLootTypeTemplates {
    private static final String DIRECTORY = "loot_modifier_types";
    private static final int SCHEMA = 1;
    private final Map<ResourceLocation, Template> templates;
    private final RuleDataPacks.Sources<ResourceLocation> sources = new RuleDataPacks.Sources<>();

    private final DynamicOps<JsonElement> ops;

    NeoForgeLootTypeTemplates(ResourceManager resources, DynamicOps<JsonElement> ops) {
        this.ops = ops;
        templates = RuleDataPacks.ranked(resources, DIRECTORY, Set.of(SCHEMA),
                json -> RuleDataPacks.target(json, "modifier_type"), this::parse, sources);
    }

    private Template parse(ResourceLocation file, JsonObject root) {
        var type = LootRuleJson.id(LootRuleJson.required(root, "modifier_type"));
        var context = new ParseContext(file, type, "template");
        LootRuleJson.fields(root, "template", "schema_version", "modifier_type", "priority",
                "mod_version_range", "contract", "cases");
        var contract = LootRuleJson.object(LootRuleJson.required(root, "contract"));
        LootRuleJson.fields(contract, "contract", "required_fields", "optional_fields");
        var fields = new ArrayList<Field>();
        if (contract.has("required_fields")) {
            for (var entry : LootRuleJson.object(contract.get("required_fields")).entrySet()) {
                var path = new CodecPath(entry.getKey());
                fields.add(new Field(path, fieldType(entry.getValue(), path), null));
            }
        }
        if (contract.has("optional_fields")) {
            var optional = LootRuleJson.object(contract.get("optional_fields")).entrySet().stream()
                    .sorted(Map.Entry.comparingByKey()).toList();
            for (var entry : optional) {
                var path = new CodecPath(entry.getKey());
                if (path.expression().contains("[]") || fields.stream().anyMatch(field -> field.path().equals(path))) {
                    throw context.fail("Expected a unique optional object field: " + path.expression());
                }
                var definition = LootRuleJson.object(entry.getValue());
                LootRuleJson.fields(definition, "contract.optional_fields." + path.expression(), "type", "default");
                var fieldType = fieldType(LootRuleJson.required(definition, "type"), path);
                var fallback = LootRuleJson.required(definition, "default");
                validate(path.expression(), fieldType, List.of(fallback), ops);
                fields.add(new Field(path, fieldType, literal(fallback)));
            }
        }

        var routes = new ArrayList<Route>();
        for (var entry : LootRuleJson.array(LootRuleJson.required(root, "cases"))) {
            var location = context.withSection("cases[" + routes.size() + "]");
            try {
                var route = LootRuleJson.object(entry);
                LootRuleJson.fields(route, "case", "when", "effect");
                var comparisons = new ArrayList<Comparison>();
                if (route.has("when")) {
                    var when = route.get("when");
                    var tests = when.isJsonArray() ? LootRuleJson.array(when) : List.of(when);
                    for (var test : tests) {
                        comparisons.add(comparison(LootRuleJson.object(test)));
                    }
                }
                var effect = LootDeclaredEffects.parse(route, ops, location);
                routes.add(new Route(List.copyOf(comparisons), effect));
            } catch (IllegalArgumentException failure) {
                throw location.fail(failure.getMessage(), failure);
            }
        }
        if (routes.isEmpty()) {
            throw context.fail("Expected nonempty cases");
        }
        var range = root.has("mod_version_range") ? LootRuleJson.string(root, "mod_version_range") : null;
        return new Template(file, range, List.copyOf(fields), List.copyOf(routes));
    }

    private static FieldType fieldType(JsonElement name, CodecPath path) {
        try {
            return FieldType.valueOf(LootRuleJson.string(name).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Invalid contract type at " + path.expression() + ": " + name, failure);
        }
    }

    List<RuleDataPacks.Candidate> candidates(ResourceLocation type) {
        return sources.candidates(type);
    }

    @Nullable Domain bind(ResourceLocation type, Supplier<JsonObject> codec) {
        var template = templates.get(type);
        if (template == null) {
            return null;
        }
        ModVersionRange.require(type.getNamespace(), template.versionRange(), null);
        JsonObject effective = codec.get();
        // 父路径默认值先填入当前槽位的私有副本，子路径随后按有效值校验。
        for (var field : template.fields()) {
            var path = field.path();
            if (field.fallback() != null && !path.exists(effective)) {
                insertDefault(effective, path, field.fallback().encode());
            } else {
                validate(path.expression(), field.type(), path.read(effective), ops);
            }
        }
        for (var route : template.routes()) {
            if (!route.comparisons().stream().allMatch(test -> test.test(effective))) {
                continue;
            }
            var effect = route.effect().bind(new LootDeclaredEffects.Fields(() -> effective, ops));
            var branch = new RuleBranch(TableScope.Unrestricted.INSTANCE, List.of(), List.of(), List.of(),
                    new ExactChance(1), effect, new RuleBranch.BranchNotes(effect.opaque() == null, List.of()));
            var provenance = new RuleProvenance(RuleProvenance.Tier.CODEC_TYPE, template.file().toString(), Integer.toString(SCHEMA));
            return new Domain(provenance, TableScope.Unrestricted.INSTANCE, new BranchModel.Sequential(List.of(branch)));
        }
        throw new IllegalArgumentException("No template case matched in " + template.file());
    }

    private static void insertDefault(JsonObject root, CodecPath path, JsonElement value) {
        var keys = path.expression().substring(2).split("\\.");
        var owner = root;
        for (int index = 0; index < keys.length - 1; index++) {
            String key = keys[index];
            if (!owner.has(key)) owner.add(key, new JsonObject());
            owner = owner.getAsJsonObject(key);
        }
        owner.add(keys[keys.length - 1], value);
    }

    private static void validate(String path, FieldType type, List<JsonElement> values, DynamicOps<JsonElement> ops) {
        try {
            for (var value : values) {
                switch (type) {
                    case RESOURCE_LOCATION -> LootRuleJson.id(value);
                    case BOOLEAN -> LootRuleJson.bool(value);
                    case NUMBER -> LootRuleJson.number(value);
                    case STRING -> {
                        if (!(value instanceof JsonPrimitive primitive && primitive.isString())) {
                            throw new IllegalArgumentException("Expected a string");
                        }
                    }
                    case ITEM_STACK_OR_ID -> LootRuleJson.stack(value, ops);
                    case ID_LIST -> LootRuleJson.array(value).forEach(LootRuleJson::id);
                    case ITEM_LIST -> LootRuleJson.array(value).forEach(item -> LootRuleJson.stack(item, ops));
                    case OBJECT -> LootRuleJson.object(value);
                    case ARRAY -> LootRuleJson.array(value);
                }
            }
        } catch (RuntimeException mismatch) {
            throw new IllegalArgumentException(path + " expected " + type + ": " + mismatch.getMessage(), mismatch);
        }
    }

    private static Comparison comparison(JsonObject when) {
        var path = new CodecPath(LootRuleJson.string(when, "codec_path"));
        if (when.size() != 2) {
            throw new IllegalArgumentException("A case predicate requires exactly one comparison");
        }
        var operator = when.keySet().stream().filter(key -> !key.equals("codec_path")).findFirst().orElseThrow();
        var expected = when.get(operator);
        return switch (operator) {
            case "exists" -> {
                boolean required = LootRuleJson.bool(expected);
                yield encoded -> path.exists(encoded) == required;
            }
            case "equals" -> {
                var value = literal(expected);
                yield encoded -> path.equals(encoded, value.encode());
            }
            case "in" -> {
                var options = LootRuleJson.array(expected).stream().map(NeoForgeLootTypeTemplates::literal).toList();
                yield encoded -> path.in(encoded, options.stream().map(Literal::encode).toList());
            }
            case "gt" -> {
                var bound = LootRuleJson.number(expected);
                yield encoded -> path.gt(encoded, bound);
            }
            case "gte" -> {
                var bound = LootRuleJson.number(expected);
                yield encoded -> path.gte(encoded, bound);
            }
            case "lt" -> {
                var bound = LootRuleJson.number(expected);
                yield encoded -> path.lt(encoded, bound);
            }
            case "lte" -> {
                var bound = LootRuleJson.number(expected);
                yield encoded -> path.lte(encoded, bound);
            }
            default -> throw new IllegalArgumentException("Unknown case comparison: " + operator);
        };
    }

    @FunctionalInterface
    private interface Comparison {
        boolean test(JsonObject encoded);
    }

    @FunctionalInterface
    private interface Literal {
        JsonElement encode();
    }

    // 默认值和比较常量可以是任意嵌套值。只保留不可变的值，写入槽位时才创建可变容器。
    private static Literal literal(JsonElement value) {
        if (value instanceof JsonObject object) {
            var fields = object.entrySet().stream().map(entry -> Map.entry(entry.getKey(), literal(entry.getValue()))).toList();
            return () -> {
                var result = new JsonObject();
                fields.forEach(field -> result.add(field.getKey(), field.getValue().encode()));
                return result;
            };
        }
        if (value instanceof JsonArray array) {
            var items = array.asList().stream().map(NeoForgeLootTypeTemplates::literal).toList();
            return () -> {
                var result = new JsonArray(items.size());
                items.forEach(item -> result.add(item.encode()));
                return result;
            };
        }
        if (value.isJsonNull()) {
            return () -> JsonNull.INSTANCE;
        }
        var primitive = value.getAsJsonPrimitive();
        if (primitive.isBoolean()) {
            boolean flag = primitive.getAsBoolean();
            return () -> new JsonPrimitive(flag);
        }
        if (primitive.isNumber()) {
            var number = primitive.getAsBigDecimal();
            return () -> new JsonPrimitive(number);
        }
        String text = primitive.getAsString();
        return () -> new JsonPrimitive(text);
    }

    private record Field(CodecPath path, FieldType type, @Nullable Literal fallback) {}
    private record Route(List<Comparison> comparisons, EffectDeclaration effect) {}
    private record Template(ResourceLocation file, @Nullable String versionRange, List<Field> fields, List<Route> routes) {}

    private enum FieldType { RESOURCE_LOCATION, BOOLEAN, NUMBER, STRING, ITEM_STACK_OR_ID, ID_LIST, ITEM_LIST, OBJECT, ARRAY }
}
