package com.meteorite.unsuspiciousblock.core.loottable.signature;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.Constants;
import com.mojang.serialization.DynamicOps;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 定义考古笔记卡片和收集进度共用的物品身份。 */
public final class LootSignaturePolicy {
    public static final LootSignaturePolicy EMPTY = new LootSignaturePolicy(Set.of(), Set.of());
    private static final TagKey<Item> ITEM_IDENTITY = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "journal_item_identity"));
    private static final Set<DataComponentType<?>> IDENTITY_COMPONENTS = Set.of(
            DataComponents.CUSTOM_NAME, DataComponents.ITEM_NAME, DataComponents.POTION_CONTENTS);

    private final Set<DataComponentType<?>> types;
    private final Set<ResourceLocation> itemIds;

    private LootSignaturePolicy(Set<DataComponentType<?>> types, Set<ResourceLocation> itemIds) {
        this.types = Set.copyOf(types);
        this.itemIds = Set.copyOf(itemIds);
    }

    /** 捕获本代生效的服务器物品标签和组件排除配置。 */
    public static LootSignaturePolicy resolve(List<String> ids) {
        Set<ResourceLocation> itemIds = new HashSet<>();
        BuiltInRegistries.ITEM.getTag(ITEM_IDENTITY)
                .ifPresent(tag -> tag.forEach(item -> itemIds.add(BuiltInRegistries.ITEM.getKey(item.value()))));
        return resolve(ids, itemIds);
    }

    /** 按目录载荷提供的物品名单解析签名策略。 */
    public static LootSignaturePolicy resolve(List<String> ids, Set<ResourceLocation> itemIds) {
        Set<DataComponentType<?>> types = new HashSet<>();
        for (String id : ids) {
            DataComponentType<?> type = BuiltInRegistries.DATA_COMPONENT_TYPE.get(ResourceLocation.parse(id));
            if (type == null) {
                Constants.LOG.warn("{}Unknown data component '{}' in signature exclusions", Constants.LOG_TAG, id);
            } else {
                types.add(type);
            }
        }
        return new LootSignaturePolicy(types, itemIds);
    }

    /** 已按物品 ID 归并的注册物品。 */
    public Set<ResourceLocation> itemIds() {
        return this.itemIds;
    }

    /** 求值可能改写的组件中，按当前签名规则归为实例态的部分。 */
    public List<ResourceLocation> excludedComponents(Set<DataComponentType<?>> written) {
        return written.stream().filter(type -> !keepsComponent(type))
                .map(type -> Objects.requireNonNull(BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type))).sorted().toList();
    }

    /** 判断组件变化是否影响玩家能在目录中独立查找的物品。 */
    public boolean keepsComponent(DataComponentType<?> type) {
        return IDENTITY_COMPONENTS.contains(type) && !this.types.contains(type);
    }

    /** 从补丁提取目录身份，同时保留身份组件的显式移除。 */
    public DataComponentPatch identityPatch(ResourceLocation itemId, DataComponentPatch patch) {
        return this.itemIds.contains(itemId) ? DataComponentPatch.EMPTY : patch.forget(type -> !keepsComponent(type));
    }

    /** 将已保存的收集签名投影到本代目录口径。 */
    public LootResultSignature project(LootResultSignature signature, DynamicOps<JsonElement> ops) {
        var itemId = signature.itemId();
        if (this.itemIds.contains(itemId) || signature.isEnchantedVariant()) return LootResultSignature.plain(itemId);
        if (signature.type() != LootResultSignature.SignatureType.COMPONENT_EXACT) return signature;
        var patch = LootResultSignature.decodeComponentPatch(signature.data(), ops);
        if (patch == null) return signature;
        var identity = identityPatch(itemId, patch);
        return identity.equals(patch) ? signature : LootResultSignature.ofIdentity(itemId, identity, ops);
    }
}
