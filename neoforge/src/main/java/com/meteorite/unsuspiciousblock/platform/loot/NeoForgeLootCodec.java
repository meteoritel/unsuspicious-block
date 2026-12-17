package com.meteorite.unsuspiciousblock.platform.loot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootCodecCanonicalizer;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.jetbrains.annotations.Nullable;

final class NeoForgeLootCodec {
    private final IGlobalLootModifier modifier;
    private final DynamicOps<JsonElement> ops;
    private @Nullable Type type;

    NeoForgeLootCodec(IGlobalLootModifier modifier, DynamicOps<JsonElement> ops) {
        this.modifier = modifier;
        this.ops = ops;
    }

    synchronized Type type() {
        if (type != null) return type;
        try {
            var id = NeoForgeRegistries.GLOBAL_LOOT_MODIFIER_SERIALIZERS.getKey(modifier.codec());
            type = id == null ? new Type(null, "Unregistered modifier Codec") : new Type(id, null);
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            type = new Type(null, failure.toString());
        }
        return type;
    }

    static String owner(ResourceLocation instance, @Nullable ResourceLocation codecType) {
        return codecType == null ? instance.getNamespace() : codecType.getNamespace();
    }

    Reader reader() {
        return new Reader();
    }

    /** 一次解析或一次诊断内共享编码结果，资源代只持有类型信息。 */
    final class Reader {
        private @Nullable Encoding encoding;

        Encoding encode() {
            if (encoding != null) return encoding;
            try {
                var json = IGlobalLootModifier.DIRECT_CODEC.encodeStart(ops, modifier).getOrThrow().getAsJsonObject();
                String canonical = LootCodecCanonicalizer.json(json).toString();
                String digest = LootCacheDigest.of(writer -> writer.text(canonical)).toString();
                encoding = new Encoding(json, canonical, digest, null);
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                encoding = new Encoding(null, null, null, failure.toString());
            }
            return encoding;
        }

        @Nullable Encoding cached() {
            return encoding;
        }

        JsonObject copyJson() {
            var entry = encode();
            if (entry.json() == null) throw new IllegalStateException(entry.failure());
            return entry.json().deepCopy();
        }
    }

    record Type(@Nullable ResourceLocation id, @Nullable String failure) {}
    record Encoding(@Nullable JsonObject json, @Nullable String canonical, @Nullable String digest,
                    @Nullable String failure) {}
}
