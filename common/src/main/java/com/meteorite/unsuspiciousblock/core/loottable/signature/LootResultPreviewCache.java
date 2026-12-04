package com.meteorite.unsuspiciousblock.core.loottable.signature;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/** 由一次客户端连接或服务端目录代次持有的签名预览缓存。返回的预览栈供只读访问。 */
public final class LootResultPreviewCache implements Function<LootResultSignature, ItemStack> {
    private final DynamicOps<JsonElement> ops;
    private final Map<LootResultSignature, ItemStack> previews = new ConcurrentHashMap<>();

    public LootResultPreviewCache(HolderLookup.Provider registries) {
        this.ops = RegistryOps.create(JsonOps.INSTANCE, registries);
    }

    /** 当前缓存所绑定的注册表编解码上下文。 */
    public DynamicOps<JsonElement> ops() {
        return ops;
    }

    @Override
    public ItemStack apply(LootResultSignature signature) {
        return previews.computeIfAbsent(signature, value -> value.createPreviewStack(ops));
    }
}
