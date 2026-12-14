package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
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
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.Nullable;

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

    NeoForgeLootTypeTemplates(ResourceManager manager) {
        templates = RuleDataPacks.ranked(manager, DIRECTORY, Set.of(SCHEMA),
                json -> RuleDataPacks.target(json, "modifier_type"), Template::new, sources);
    }

    List<RuleDataPacks.Candidate> candidates(ResourceLocation type) {
        return sources.candidates(type);
    }

    @Nullable Domain bind(ResourceLocation type, Supplier<JsonObject> codec, DynamicOps<JsonElement> ops) {
        var template = templates.get(type);
        if (template == null) return null;
        var row = template.json();
        var contract = LootRuleJson.object(LootRuleJson.required(row, "contract"));
        var range = LootRuleJson.optionalString(row, "mod_version_range");
        var contractRange = LootRuleJson.optionalString(contract, "mod_version_range");
        if (range != null && contractRange != null) throw new IllegalArgumentException("Duplicate mod_version_range");
        ModVersionRange.require(type.getNamespace(), range == null ? contractRange : range, null);

        JsonObject effective = codec.get();
        verifyFields(contract, effective, ops);
        var effects = new LootDeclaredEffects(ops, () -> effective);
        for (var entry : LootRuleJson.array(LootRuleJson.required(row, "cases"))) {
            var route = LootRuleJson.object(entry);
            if (route.has("when") && !matches(route.get("when"), effective)) continue;
            var effect = LootRuleJson.object(LootRuleJson.required(route, "effect"));
            var branch = new RuleBranch(TableScope.Unrestricted.INSTANCE, List.of(), List.of(), List.of(),
                    new ExactChance(1), effects.bind(LootRuleJson.string(effect, "kind"), effect), RuleBranch.BranchNotes.DEFAULT);
            var provenance = new RuleProvenance(RuleProvenance.Tier.CODEC_TYPE, template.file().toString(), Integer.toString(SCHEMA));
            return new Domain(provenance, TableScope.Unrestricted.INSTANCE, new BranchModel.Sequential(List.of(branch)));
        }
        throw new IllegalArgumentException("No template case matched");
    }

    private static void verifyFields(JsonObject contract, JsonObject effective, DynamicOps<JsonElement> ops) {
        if (contract.has("required_fields")) {
            for (var field : LootRuleJson.object(contract.get("required_fields")).entrySet()) {
                validate(field.getKey(), LootRuleJson.string(field.getValue()), new CodecPath(field.getKey()).read(effective), ops);
            }
        }
        if (contract.has("optional_fields")) {
            var fields = LootRuleJson.object(contract.get("optional_fields")).entrySet().stream()
                    .sorted(Map.Entry.comparingByKey()).toList();
            // 路径前缀先于其后代，父对象的默认值可作为子字段的有效输入。
            for (var field : fields) {
                var path = new CodecPath(field.getKey());
                var spec = LootRuleJson.object(field.getValue());
                var type = LootRuleJson.string(spec, "type");
                var fallback = LootRuleJson.required(spec, "default");
                if (path.expression().contains("[]")) throw new IllegalArgumentException("Defaults require an object field: " + path.expression());
                validate(path.expression(), type, List.of(fallback), ops);
                var value = path.singleOptional(effective);
                if (value.isEmpty()) insertDefault(effective, path, fallback);
                else validate(path.expression(), type, List.of(value.orElseThrow()), ops);
            }
        }
    }

    private static void insertDefault(JsonObject root, CodecPath path, JsonElement value) {
        var keys = path.expression().substring(2).split("\\.");
        var owner = root;
        for (int index = 0; index < keys.length - 1; index++) {
            String key = keys[index];
            if (!owner.has(key)) owner.add(key, new JsonObject());
            owner = owner.getAsJsonObject(key);
        }
        owner.add(keys[keys.length - 1], value.deepCopy());
    }

    private static void validate(String path, String typeName, List<JsonElement> values, DynamicOps<JsonElement> ops) {
        try {
            var type = FieldType.valueOf(typeName.toUpperCase(Locale.ROOT));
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
            throw new IllegalArgumentException(path + " expected " + typeName + ": " + mismatch.getMessage(), mismatch);
        }
    }

    private static boolean matches(JsonElement value, JsonObject effective) {
        if (value.isJsonArray()) {
            return LootRuleJson.array(value).stream().allMatch(test -> matches(test, effective));
        }
        var when = LootRuleJson.object(value);
        var path = new CodecPath(LootRuleJson.string(when, "codec_path"));
        if (when.size() != 2) throw new IllegalArgumentException("A case predicate requires exactly one comparison");
        var comparison = when.entrySet().stream().filter(entry -> !entry.getKey().equals("codec_path")).findFirst().orElseThrow();
        var expected = comparison.getValue();
        return switch (comparison.getKey()) {
            case "exists" -> path.exists(effective) == LootRuleJson.bool(expected);
            case "equals" -> path.equals(effective, expected);
            case "in" -> path.in(effective, LootRuleJson.array(expected));
            case "gt" -> path.gt(effective, LootRuleJson.number(expected));
            case "gte" -> path.gte(effective, LootRuleJson.number(expected));
            case "lt" -> path.lt(effective, LootRuleJson.number(expected));
            case "lte" -> path.lte(effective, LootRuleJson.number(expected));
            default -> throw new IllegalArgumentException("Unknown case comparison: " + comparison.getKey());
        };
    }

    private record Template(ResourceLocation file, JsonObject json) {}

    private enum FieldType { RESOURCE_LOCATION, BOOLEAN, NUMBER, STRING, ITEM_STACK_OR_ID, ID_LIST, ITEM_LIST, OBJECT, ARRAY }
}
