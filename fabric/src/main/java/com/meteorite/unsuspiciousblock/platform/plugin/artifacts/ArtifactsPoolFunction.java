package com.meteorite.unsuspiciousblock.platform.plugin.artifacts;

import artifacts.loot.ReplaceWithLootTableFunction;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import org.jetbrains.annotations.Nullable;

/** 识别 Fabric 生效池中的 Artifacts 首栈替换调用。 */
public final class ArtifactsPoolFunction {
    private ArtifactsPoolFunction() {}

    /** 从 Artifacts 的 Codec 读取原始子表键。 */
    public static @Nullable ResourceLocation target(LootItemConditionalFunction function, DynamicOps<JsonElement> ops) {
        if (!(function instanceof ReplaceWithLootTableFunction replacement)
                || function.getClass() != ReplaceWithLootTableFunction.class) {
            return null;
        }
        var encoded = ReplaceWithLootTableFunction.CODEC.codec().encodeStart(ops, replacement).result().orElse(null);
        if (encoded instanceof JsonObject object && object.get("loot_table") instanceof JsonPrimitive target
                && target.isString()) {
            return ResourceLocation.tryParse(target.getAsString());
        }
        return null;
    }
}
