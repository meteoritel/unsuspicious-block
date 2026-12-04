package com.meteorite.unsuspiciousblock.core.loottable.signature;

import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 当前目录的物品级身份与实例态组件策略。 */
public final class LootSignaturePolicy {
    public static final LootSignaturePolicy EMPTY = new LootSignaturePolicy(Set.of(), Set.of());
    private static final TagKey<Item> ITEM_IDENTITY = TagKey.create(Registries.ITEM,
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "journal_item_identity"));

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
        return written.stream().filter(types::contains)
                .map(type -> Objects.requireNonNull(BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type))).sorted().toList();
    }

    /** 将适用物品的所有签名映射到同一个收集身份。 */
    public LootResultSignature normalize(LootResultSignature signature) {
        return signature.type() != LootResultSignature.SignatureType.PLAIN && this.itemIds.contains(signature.itemId())
                ? LootResultSignature.plain(signature.itemId()) : signature;
    }

    /** 检查补丁中的组件身份，包含显式移除的组件。 */
    public boolean containsExcluded(DataComponentPatch patch) {
        return patch.entrySet().stream().anyMatch(entry -> this.types.contains(entry.getKey()));
    }
}
