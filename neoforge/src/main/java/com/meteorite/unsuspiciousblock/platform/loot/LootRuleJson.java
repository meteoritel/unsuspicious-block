package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
import com.meteorite.unsuspiciousblock.platform.loot.LootRuleDocument.ParseContext;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

final class LootRuleJson {
    private LootRuleJson() {}

    static JsonElement required(JsonObject object, String key) {
        var value = object.get(key);
        if (value == null) throw new IllegalArgumentException("Missing field: " + key);
        return value;
    }

    static String string(@Nullable JsonElement value) {
        if (value instanceof JsonPrimitive primitive && primitive.isString() && !primitive.getAsString().isBlank()) {
            return primitive.getAsString();
        }
        throw new IllegalArgumentException("Expected a nonempty string");
    }

    static String string(JsonObject object, String key) {
        return string(required(object, key));
    }

    static boolean bool(JsonElement value) {
        if (value instanceof JsonPrimitive primitive && primitive.isBoolean()) return primitive.getAsBoolean();
        throw new IllegalArgumentException("Expected a boolean");
    }

    static BigDecimal number(JsonElement value) {
        if (value instanceof JsonPrimitive primitive && primitive.isNumber()) return primitive.getAsBigDecimal();
        throw new IllegalArgumentException("Expected a number");
    }

    static double probability(JsonElement value) {
        return new ExactChance(number(value).doubleValue()).probability();
    }

    static JsonObject object(JsonElement value) {
        if (value instanceof JsonObject object) return object;
        throw new IllegalArgumentException("Expected an object");
    }

    static List<JsonElement> array(JsonElement value) {
        if (value instanceof JsonArray array) return array.asList();
        throw new IllegalArgumentException("Expected an array");
    }

    static ResourceLocation id(JsonElement value) {
        var id = ResourceLocation.tryParse(string(value));
        if (id == null || id.getPath().isEmpty()) throw new IllegalArgumentException("Invalid resource ID: " + value);
        return id;
    }

    static List<JsonElement> codecList(CodecPath path, JsonObject encoded) {
        var values = path.read(encoded);
        if (values.size() == 1 && values.getFirst() instanceof JsonArray array && !path.expression().endsWith("[]")) {
            return array.asList();
        }
        return values;
    }

    static void fields(JsonObject object, Set<String> allowed, String section) {
        for (String name : object.keySet()) {
            if (!allowed.contains(name)) {
                throw new IllegalArgumentException(section + ": unsupported field '" + name + "'");
            }
        }
    }

    static void fields(JsonObject object, String section, String... allowed) {
        fields(object, Set.of(allowed), section);
    }

    static ResourceLocation tagId(String rawTag, ParseContext context) {
        ResourceLocation tagId = ResourceLocation.tryParse(rawTag.substring(1));
        if (tagId == null || tagId.getPath().isEmpty()) {
            throw context.fail("Invalid tag id: " + rawTag);
        }
        return tagId;
    }

    static Item item(JsonElement value) {
        var id = id(value);
        var item = BuiltInRegistries.ITEM.getOptional(id)
                .orElseThrow(() -> new IllegalArgumentException("Unknown item: " + id));
        if (new ItemStack(item).isEmpty()) throw new IllegalArgumentException("Empty item: " + id);
        return item;
    }

    static ItemStack stack(JsonElement value, DynamicOps<JsonElement> ops) {
        return value.isJsonObject() ? ItemStack.CODEC.parse(ops, value).getOrThrow(IllegalArgumentException::new)
                : new ItemStack(item(value));
    }

    static LootItemCondition predicate(JsonElement value, DynamicOps<JsonElement> ops) {
        return LootItemCondition.DIRECT_CODEC.parse(ops, value).getOrThrow(IllegalArgumentException::new);
    }

    static List<LootItemCondition> predicates(JsonObject row, DynamicOps<JsonElement> ops) {
        if (!row.has("conditions")) {
            return List.of();
        }
        return array(row.get("conditions")).stream().map(value -> predicate(value, ops)).toList();
    }
}
