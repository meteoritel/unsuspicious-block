package com.meteorite.unsuspiciousblock.core.loottable.signature;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 定义考古笔记卡片和收集进度共用的物品身份。 */
public final class LootSignaturePolicy {
    public static final LootSignaturePolicy EMPTY = new LootSignaturePolicy(Map.of());
    private static final TagKey<Item> ITEM_IDENTITY = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "journal_item_identity"));
    private final Map<ResourceLocation, List<ResourceLocation>> declarations;
    private final Map<ResourceLocation, Set<DataComponentType<?>>> components;

    private LootSignaturePolicy(Map<ResourceLocation, List<ResourceLocation>> declarations) {
        this.declarations = Map.copyOf(declarations);
        Map<ResourceLocation, Set<DataComponentType<?>>> components = new LinkedHashMap<>();
        declarations.forEach((item, ids) -> {
            Set<DataComponentType<?>> types = new LinkedHashSet<>();
            ids.forEach(id -> types.add(BuiltInRegistries.DATA_COMPONENT_TYPE.get(id)));
            components.put(item, Set.copyOf(types));
        });
        this.components = Map.copyOf(components);
    }

    /** 捕获本代生效的服务器物品标签和组件排除配置。 */
    public static LootSignaturePolicy load(ResourceManager resources, List<String> exclusions) {
        Set<ResourceLocation> merged = new LinkedHashSet<>();
        BuiltInRegistries.ITEM.getTag(ITEM_IDENTITY)
                .ifPresent(tag -> tag.forEach(item -> merged.add(BuiltInRegistries.ITEM.getKey(item.value()))));
        Set<ResourceLocation> excluded = new LinkedHashSet<>();
        exclusions.forEach(id -> excluded.add(ResourceLocation.parse(id)));
        var records = RuleDataPacks.load(resources, "journal_item_variants", Set.of(1),
                json -> List.of(itemId(json)), (id, json) -> componentIds(json));
        Map<ResourceLocation, List<ResourceLocation>> effective = new LinkedHashMap<>();
        records.forEach((item, ids) -> {
            if (merged.contains(item)) return;
            var retained = ids.stream().filter(id -> !excluded.contains(id)).toList();
            if (!retained.isEmpty()) effective.put(item, retained);
        });
        return new LootSignaturePolicy(effective);
    }

    private static ResourceLocation itemId(JsonObject json) {
        var field = json.get("item");
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Expected an item ID");
        }
        var id = ResourceLocation.parse(field.getAsString());
        if (!BuiltInRegistries.ITEM.containsKey(id)) throw new IllegalArgumentException("Unknown item " + id);
        return id;
    }

    private static List<ResourceLocation> componentIds(JsonObject json) {
        Set<ResourceLocation> ids = new LinkedHashSet<>();
        var values = json.get("components");
        if (values == null || !values.isJsonArray()) throw new IllegalArgumentException("Expected a list of component IDs");
        for (var value : values.getAsJsonArray()) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("Expected a data component ID");
            }
            var id = ResourceLocation.parse(value.getAsString());
            var type = BuiltInRegistries.DATA_COMPONENT_TYPE.get(id);
            if (type == null) throw new IllegalArgumentException("Unknown data component " + id);
            if (type.isTransient()) throw new IllegalArgumentException("Data component has no persistent codec " + id);
            ids.add(id);
        }
        return ids.stream().sorted().toList();
    }

    /** 供客户端使用本代服务器已经解析的有效声明。 */
    public static LootSignaturePolicy fromDeclarations(Map<ResourceLocation, List<ResourceLocation>> declarations) {
        return new LootSignaturePolicy(declarations);
    }

    /** 返回本代实际启用的物品变体声明。 */
    public Map<ResourceLocation, List<ResourceLocation>> declarations() {
        return declarations;
    }

    /** 返回该物品用于区分目录变体的组件。 */
    public Set<DataComponentType<?>> components(ResourceLocation itemId) {
        return components.getOrDefault(itemId, Set.of());
    }

    /** 从补丁提取目录身份，同时保留身份组件的显式移除。 */
    public DataComponentPatch identityPatch(ResourceLocation itemId, DataComponentPatch patch) {
        var retained = components(itemId);
        return retained.isEmpty() ? DataComponentPatch.EMPTY : patch.forget(type -> !retained.contains(type));
    }

    /** 以最终物品及生效白名单投影目录、求值和实物记录共用的身份。 */
    public LootResultSignature identify(ItemStack stack, DynamicOps<JsonElement> ops) {
        var item = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return LootResultSignature.ofIdentity(item, identityPatch(item, stack.getComponentsPatch()), ops);
    }

    /** 将已保存的收集签名投影到本代目录口径。 */
    public LootResultSignature project(LootResultSignature signature, DynamicOps<JsonElement> ops) {
        if (signature.type() == LootResultSignature.SignatureType.SIMILAR_INJECTION) {
            return signature;
        }
        var itemId = signature.itemId();
        if (components(itemId).isEmpty() || signature.isEnchantedVariant()) return LootResultSignature.plain(itemId);
        if (signature.type() != LootResultSignature.SignatureType.COMPONENT_EXACT || signature.isDisplayReference()) return signature;
        var patch = LootResultSignature.decodeComponentPatch(signature.data(), ops);
        if (patch == null) return signature;
        return LootResultSignature.ofIdentity(itemId, identityPatch(itemId, patch), ops);
    }
}
