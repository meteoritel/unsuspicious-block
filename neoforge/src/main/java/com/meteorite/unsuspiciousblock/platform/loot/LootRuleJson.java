package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.core.loottable.rules.CodecPath;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec.ExactChance;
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
import java.util.function.Supplier;
import java.util.stream.Collectors;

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

    static @Nullable String optionalString(JsonObject object, String key) {
        return object.has(key) ? string(object, key) : null;
    }

    static boolean flag(JsonObject object, String key, boolean fallback) {
        return object.has(key) ? bool(object.get(key)) : fallback;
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

    static List<JsonElement> entries(JsonObject object, String key) {
        return object.has(key) ? array(object.get(key)) : List.of();
    }

    static ResourceLocation id(JsonElement value) {
        var id = ResourceLocation.parse(string(value));
        if (id.getPath().isEmpty()) throw new IllegalArgumentException("Empty resource path: " + value);
        return id;
    }

    static List<JsonElement> codecList(String path, JsonObject encoded) {
        var values = new CodecPath(path).read(encoded);
        if (values.size() == 1 && values.getFirst() instanceof JsonArray array && !path.endsWith("[]")) {
            return array.asList();
        }
        return values;
    }

    static TableScope scope(@Nullable JsonElement value, Supplier<JsonObject> codec) {
        if (value == null) return TableScope.Unrestricted.INSTANCE;
        var row = object(value);
        if (row.size() != 1) throw new IllegalArgumentException("Expected exactly one table selector");
        if (row.has("prefix")) {
            var prefix = TableScope.Prefix.parse(string(row, "prefix"));
            return new TableScope.PrefixTables(Set.of(prefix));
        }
        List<JsonElement> tables = row.has("ids") ? array(row.get("ids"))
                : codecList(string(row, "from_codec_id_list"), codec.get());
        return new TableScope.ExactTables(tables.stream().map(LootRuleJson::id).collect(Collectors.toSet()));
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
        return entries(row, "conditions").stream().map(value -> predicate(value, ops)).toList();
    }
}
