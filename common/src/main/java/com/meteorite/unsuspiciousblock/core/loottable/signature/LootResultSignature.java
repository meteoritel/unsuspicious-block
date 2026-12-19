package com.meteorite.unsuspiciousblock.core.loottable.signature;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * 表示考古笔记中一个可匹配的战利品结果签名。
 */
public record LootResultSignature(ResourceLocation itemId, SignatureType type, @Nullable String data) {
    private static final String STORED_KEY_PREFIX = "usb_sig";
    private static final int SHORT_DIGEST_LENGTH = 8;

    public LootResultSignature {
        data = normalizeData(data);
    }

    // 构造普通物品签名
    public static LootResultSignature plain(ResourceLocation itemId) {
        return new LootResultSignature(itemId, SignatureType.PLAIN, null);
    }

    // 构造附魔近似签名
    public static LootResultSignature enchantedApprox(ResourceLocation itemId) {
        return new LootResultSignature(itemId, SignatureType.ENCHANTED_APPROX, null);
    }

    /** 使用目录签名策略和当前注册表编码物品身份。 */
    public static LootResultSignature componentExact(ItemStack stack, LootSignaturePolicy exclusions,
                                                      DynamicOps<JsonElement> ops) {
        return exclusions.identify(stack, ops);
    }

    static LootResultSignature ofIdentity(ResourceLocation itemId, DataComponentPatch identity, DynamicOps<JsonElement> ops) {
        if (identity.isEmpty()) return plain(itemId);
        String patchData = encodeComponentPatch(identity, ops);
        return patchData != null
                ? new LootResultSignature(itemId, SignatureType.COMPONENT_EXACT, patchData)
                : approximateItemOnly(itemId, "component_encode_failed");
    }

    /** 对已有地图签名移除随地图实例变化的字段。 */
    public LootResultSignature withoutMapInstance() {
        return withoutMapInstance(JsonOps.INSTANCE);
    }

    /** 使用当前注册表处理带组件的地图签名。 */
    public LootResultSignature withoutMapInstance(DynamicOps<JsonElement> ops) {
        if (this.type != SignatureType.COMPONENT_EXACT || !this.itemId.equals(BuiltInRegistries.ITEM.getKey(Items.FILLED_MAP))) {
            return this;
        }
        DataComponentPatch patch = decodeComponentPatch(this.data, ops);
        if (patch == null) return this;
        DataComponentPatch stable = patch.forget(type -> type == DataComponents.MAP_ID
                || type == DataComponents.MAP_DECORATIONS);
        if (stable.equals(patch)) return this;
        if (stable.isEmpty()) return plain(this.itemId);
        String encoded = encodeComponentPatch(stable, ops);
        return encoded == null ? this : new LootResultSignature(this.itemId, this.type, encoded);
    }

    // 构造近似回退签名
    public static LootResultSignature approximateItemOnly(ResourceLocation itemId, @Nullable String reason) {
        return new LootResultSignature(itemId, SignatureType.APPROX_ITEM_ONLY, reason);
    }

    /** 同一模组的黑箱注入按物品注册名合并，不读取实例组件。 */
    public static LootResultSignature similarInjection(ResourceLocation itemId, String source) {
        return new LootResultSignature(itemId, SignatureType.SIMILAR_INJECTION, source);
    }

    /** 来源命名空间只在黑箱注入签名中参与物品身份。 */
    public @Nullable String similarInjectionSource() {
        return type == SignatureType.SIMILAR_INJECTION ? data : null;
    }

    /** 判断持久化键是否对应类似注入签名。 */
    public static boolean isSimilarInjectionKey(String storedKey) {
        return storedKey.startsWith(STORED_KEY_PREFIX + "|" + SignatureType.SIMILAR_INJECTION.name() + "|");
    }

    /** 公共引用只保留注册名、身份类型和不可逆的组件身份摘要。 */
    public LootResultSignature displayReference() {
        if (type != SignatureType.COMPONENT_EXACT || isDisplayReference()) return this;
        var digest = LootCacheDigest.of(writer -> writer.text(toStoredKey()));
        return new LootResultSignature(itemId, type, "#" + digest);
    }

    /** 仅供展示的变体标识不会交给物品组件解码器。 */
    public boolean isDisplayReference() {
        return type == SignatureType.COMPONENT_EXACT && data != null && data.startsWith("#") && data.length() == 65;
    }

    /** 短码仅供搜索和展示，定位仍使用完整摘要。 */
    public String variantLabel() {
        return data != null && isDisplayReference() ? data.substring(1, 1 + SHORT_DIGEST_LENGTH) : "";
    }

    /** 存档与本地索引键。 */
    public String toStoredKey() {
        return STORED_KEY_PREFIX + "|" + this.type.name() + "|" + this.itemId + "|" + encodeData(this.data);
    }

    // 从持久化字符串恢复签名；兼容旧版仅以 item id 存储的 key
    @Nullable
    public static LootResultSignature fromStoredKey(String storedKey) {
        if (storedKey == null || storedKey.isBlank()) {
            return null;
        }
        if (!storedKey.startsWith(STORED_KEY_PREFIX + "|")) {
            ResourceLocation legacyItemId = ResourceLocation.tryParse(storedKey);
            return legacyItemId != null ? plain(legacyItemId) : null;
        }

        String[] parts = storedKey.split("\\|", 4);
        if (parts.length < 4) {
            return null;
        }

        SignatureType type;
        try {
            type = SignatureType.valueOf(parts[1].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return null;
        }

        ResourceLocation itemId = ResourceLocation.tryParse(parts[2]);
        if (itemId == null) {
            return null;
        }

        // 历史上保存过的 ENCHANTED_RANDOM / ENCHANTED_LEVEL 统一折叠为 ENCHANTED_APPROX。
        // 它们仅作为兼容旧数据的别名存在，不再以原始类型恢复。
        if (type == SignatureType.ENCHANTED_RANDOM || type == SignatureType.ENCHANTED_LEVEL) {
            return enchantedApprox(itemId);
        }
        String data = decodeData(parts[3]);
        if (type == SignatureType.SIMILAR_INJECTION && data == null) {
            return null;
        }
        // COMPONENT_EXACT 的组件数据缺失/损坏时降级为近似签名：
        // 否则会得到 data=null 的严格组件签名，匹配时以空组件预览栈参与最高优先级判定，
        // 把无组件的普通掉落错误归到该条目上
        if (type == SignatureType.COMPONENT_EXACT && data == null) {
            return approximateItemOnly(itemId, "component_data_missing");
        }
        return new LootResultSignature(itemId, type, data);
    }

    public boolean isEnchantedVariant() {
        return this.type == SignatureType.ENCHANTED_RANDOM
                || this.type == SignatureType.ENCHANTED_LEVEL
                || this.type == SignatureType.ENCHANTED_APPROX;
    }

    // 判断 stack 是否实际带有附魔（非空 ENCHANTMENTS 或 STORED_ENCHANTMENTS）。
    // 不能用 stack.has(ENCHANTMENTS)，因为工具/武器默认带有空的 ENCHANTMENTS 组件，has() 会误返回 true。
    public static boolean isActuallyEnchanted(ItemStack stack) {
        if (stack.isEnchanted()) {
            return true;
        }
        ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
        return stored != null && !stored.isEmpty();
    }

    /** 在无世界注册表时读取内置组件签名的预览。 */
    public ItemStack createPreviewStack() {
        return createPreviewStack(JsonOps.INSTANCE);
    }

    /** 使用消费端的注册表重建预览，缺少精确组件时该签名无法建立预览。 */
    public ItemStack createPreviewStack(DynamicOps<JsonElement> ops) {
        ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(this.itemId));
        if (stack.isEmpty()) {
            return ItemStack.EMPTY;
        }

        if (isDisplayReference()) return stack;
        if (this.type == SignatureType.COMPONENT_EXACT) {
            DataComponentPatch patch = decodeComponentPatch(this.data, ops);
            if (patch == null) return ItemStack.EMPTY;
            try {
                stack.applyComponentsAndValidate(patch);
            } catch (RuntimeException exception) {
                return ItemStack.EMPTY;
            }
        } else if (this.isEnchantedVariant()) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        }
        return stack;
    }

    @Nullable
    private static String encodeComponentPatch(DataComponentPatch patch, DynamicOps<JsonElement> ops) {
        return DataComponentPatch.CODEC.encodeStart(ops, patch).result()
                .map(LootCodecCanonicalizer::componentPatchJson).map(JsonElement::toString).orElse(null);
    }

    /** 使用当前注册表解析持久化组件补丁。 */
    public static @Nullable DataComponentPatch decodeComponentPatch(@Nullable String patchData, DynamicOps<JsonElement> ops) {
        if (patchData == null || patchData.isBlank()) {
            return null;
        }
        try {
            return DataComponentPatch.CODEC.parse(ops, JsonParser.parseString(patchData))
                    .result()
                    .orElse(null);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static String encodeData(@Nullable String data) {
        if (data == null) {
            return "";
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data.getBytes(StandardCharsets.UTF_8));
    }

    @Nullable
    private static String decodeData(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return null;
        }
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(encoded);
            return normalizeData(new String(bytes, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    @Nullable
    private static String normalizeData(@Nullable String data) {
        if (data == null) {
            return null;
        }
        String trimmed = data.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public enum SignatureType {
        PLAIN,
        COMPONENT_EXACT,
        ENCHANTED_RANDOM,
        ENCHANTED_LEVEL,
        ENCHANTED_APPROX,
        APPROX_ITEM_ONLY,
        SIMILAR_INJECTION
    }
}
