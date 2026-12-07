package com.meteorite.unsuspiciousblock.core.loottable.source;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;

import java.util.List;
import java.util.function.UnaryOperator;

/** 规约战利品 Codec 的结构值，使摘要和签名独立于集合的迭代顺序。 */
public final class LootCodecCanonicalizer {
    private static final String COMPONENTS = "components";
    private static final Codec<List<String>> EFFECT_CURES = Codec.STRING.listOf();

    private LootCodecCanonicalizer() {}

    /** 为有效表、条件和物品栈提供同一份规范 JSON，便于同时提取依赖和计算摘要。 */
    public static JsonElement json(JsonElement value) {
        return orderedJson(value, true);
    }

    /** 为精确物品签名提供可直接持久化的组件补丁。 */
    public static JsonElement componentPatchJson(JsonElement value) {
        return orderedJson(componentPatch(JsonOps.INSTANCE, value), false);
    }

    /** 使用原编码类型规约单个组件，保留独立读取组件时的依赖语义。 */
    public static <T> T component(DynamicOps<T> ops, String id, T value) {
        return component(id, new Dynamic<>(ops, value)).getValue();
    }

    /** 组件补丁有明确的类型键，可在原编码类型中保留不透明组件值。 */
    public static <T> T componentPatch(DynamicOps<T> ops, T value) {
        return componentPatch(new Dynamic<>(ops, value)).getValue();
    }

    /** 保留栈与补丁的外层编码，使配方产物可用于 L1 依赖摘要。 */
    public static <T> T stack(DynamicOps<T> ops, T value) {
        return stack(new Dynamic<>(ops, value)).getValue();
    }

    private static JsonElement orderedJson(JsonElement value, boolean findComponents) {
        if (value instanceof JsonObject object) {
            var ordered = new JsonObject();
            for (var key : object.keySet().stream().sorted().toList()) {
                var child = object.get(key);
                // 自定义 NBT 可包含同名字段，由所属数据格式解释。
                var canonical = findComponents && key.equals(COMPONENTS) ? componentPatchJson(child)
                        : orderedJson(child, findComponents && !key.equals("tag") && !key.equals("nbt"));
                ordered.add(key, canonical);
            }
            return ordered;
        }
        if (value instanceof JsonArray array) {
            var ordered = new JsonArray(array.size());
            for (var element : array) ordered.add(orderedJson(element, findComponents));
            return ordered;
        }
        return value;
    }

    private static <T> Dynamic<T> componentPatch(Dynamic<T> patch) {
        return patch.updateMapValues(pair -> pair.mapSecond(value -> component(pair.getFirst().asString(""), value)));
    }

    private static <T> Dynamic<T> component(String id, Dynamic<T> value) {
        return switch (id) {
            case "minecraft:food", "food" -> value
                    .update("effects", effects -> mapList(effects, entry -> entry.update("effect", LootCodecCanonicalizer::effect)))
                    .update("using_converts_to", LootCodecCanonicalizer::stack);
            case "minecraft:potion_contents", "potion_contents" ->
                    value.update("custom_effects", effects -> mapList(effects, LootCodecCanonicalizer::effect));
            case "minecraft:container", "container" ->
                    mapList(value, slot -> slot.update("item", LootCodecCanonicalizer::stack));
            case "minecraft:bundle_contents", "bundle_contents", "minecraft:charged_projectiles", "charged_projectiles" ->
                    mapList(value, LootCodecCanonicalizer::stack);
            default -> value;
        };
    }

    private static <T> Dynamic<T> stack(Dynamic<T> stack) {
        return stack.update(COMPONENTS, LootCodecCanonicalizer::componentPatch);
    }

    private static <T> Dynamic<T> mapList(Dynamic<T> value, UnaryOperator<Dynamic<T>> mapper) {
        return value.asStreamOpt().result().map(elements -> value.createList(elements.map(mapper))).orElse(value);
    }

    private static <T> Dynamic<T> effect(Dynamic<T> effect) {
        // NeoForge 将 MobEffectInstance 的身份集合编码成名称列表，隐藏效果使用同一规约。
        return effect.update("neoforge:cures", LootCodecCanonicalizer::sortedCures)
                .update("hidden_effect", LootCodecCanonicalizer::effect);
    }

    private static <T> Dynamic<T> sortedCures(Dynamic<T> value) {
        return value.read(EFFECT_CURES).result()
                .map(cures -> value.createList(cures.stream().sorted().map(value::createString))).orElse(value);
    }
}
