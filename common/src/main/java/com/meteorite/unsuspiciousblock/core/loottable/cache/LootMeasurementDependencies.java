package com.meteorite.unsuspiciousblock.core.loottable.cache;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionPreviewContext;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.updateDigest;

/** 冻结生效表、物品修饰器和修改器条件可能间接读取的资源。 */
final class LootMeasurementDependencies {
    private static final ResourceLocation REFERENCE = ResourceLocation.withDefaultNamespace("reference");
    private static final ResourceLocation FURNACE_SMELT = ResourceLocation.withDefaultNamespace("furnace_smelt");

    private enum Kind { MODIFIER, PREDICATE }

    private record Reference(Kind kind, ResourceLocation id) {
    }

    private record Digest(byte[] hash, Set<String> unresolved) {
        private Digest {
            unresolved = Set.copyOf(unresolved);
        }

        void addTo(MessageDigest digest, Set<String> reasons) {
            digest.update(hash);
            reasons.addAll(unresolved);
        }
    }

    private final LootFunctionPreviewContext preview;
    private final RegistryOps<JsonElement> ops;
    private final Map<Reference, Digest> references = new HashMap<>();
    private final Set<Reference> resolving = new LinkedHashSet<>();
    private final Map<LootItemCondition, Digest> conditions = new IdentityHashMap<>();
    private @Nullable Digest smelting;

    LootMeasurementDependencies(ServerLevel level) {
        preview = new LootFunctionPreviewContext(level);
        ops = RegistryOps.create(JsonOps.INSTANCE, level.getServer().reloadableRegistries().get());
    }

    void addTable(MessageDigest digest, JsonElement table, Set<String> unresolved) {
        scan(digest, table, unresolved);
    }

    String conditionFingerprint(LootItemCondition condition, Set<String> unresolved) {
        var reference = conditions.computeIfAbsent(condition, key -> {
            var content = LootTableSourceSnapshot.newDigest();
            Set<String> reasons = new LinkedHashSet<>();
            var json = encode(LootItemCondition.DIRECT_CODEC, key);
            if (json == null) {
                reasons.add("modifier_condition_codec");
            } else {
                scan(content, json, reasons);
            }
            return new Digest(content.digest(), reasons);
        });
        unresolved.addAll(reference.unresolved());
        return HexFormat.of().formatHex(reference.hash());
    }

    private void scan(MessageDigest digest, JsonElement json, Set<String> unresolved) {
        if (json instanceof JsonObject object) {
            ResourceLocation function = id(object, "function");
            if (REFERENCE.equals(function)) addReference(digest, object, Kind.MODIFIER, unresolved);
            if (REFERENCE.equals(id(object, "condition"))) addReference(digest, object, Kind.PREDICATE, unresolved);
            if (FURNACE_SMELT.equals(function)) {
                if (smelting == null) smelting = smeltingDigest();
                smelting.addTo(digest, unresolved);
            }
            for (var value : object.asMap().entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
                scan(digest, value.getValue(), unresolved);
            }
        } else if (json.isJsonArray()) {
            for (JsonElement child : json.getAsJsonArray()) scan(digest, child, unresolved);
        }
    }

    private void addReference(MessageDigest digest, JsonObject object, Kind kind, Set<String> unresolved) {
        ResourceLocation id = id(object, "name");
        if (id == null) {
            unresolved.add(kind + ":missing_id");
            return;
        }
        Reference key = new Reference(kind, id);
        Digest reference = references.get(key);
        if (reference == null) {
            if (!resolving.add(key)) {
                unresolved.add(kind + ":cycle:" + id);
                return;
            }
            reference = referenceDigest(key);
            resolving.remove(key);
            references.put(key, reference);
        }
        reference.addTo(digest, unresolved);
    }

    private Digest referenceDigest(Reference key) {
        var digest = LootTableSourceSnapshot.newDigest();
        Set<String> unresolved = new LinkedHashSet<>();
        var value = switch (key.kind()) {
            case MODIFIER -> encode(LootItemFunctions.ROOT_CODEC, preview.modifier(key.id()));
            case PREDICATE -> encode(LootItemCondition.DIRECT_CODEC, preview.predicate(key.id()));
        };
        updateDigest(digest, key.kind() + ":" + key.id());
        if (value == null) {
            unresolved.add(key.kind() + ":" + key.id());
        } else {
            updateDigest(digest, ConditionIdentity.canonicalJson(value).toString());
            scan(digest, value, unresolved);
        }
        return new Digest(digest.digest(), unresolved);
    }

    private Digest smeltingDigest() {
        var digest = LootTableSourceSnapshot.newDigest();
        Set<String> unresolved = new LinkedHashSet<>();
        updateDigest(digest, FURNACE_SMELT.toString());
        // 原版按配方管理器顺序选择首个匹配项，重叠配方的相对次序可能改变产物。
        for (var recipe : preview.level().getRecipeManager().getAllRecipesFor(RecipeType.SMELTING)) {
            updateDigest(digest, recipe.id().toString());
            if (recipe.value().getClass() != SmeltingRecipe.class) {
                unresolved.add("smelting:" + recipe.id());
                continue;
            }
            var value = encode(Recipe.CODEC, recipe.value());
            if (value == null) unresolved.add("smelting:" + recipe.id());
            else updateDigest(digest, ConditionIdentity.canonicalJson(value).toString());
        }
        return new Digest(digest.digest(), unresolved);
    }

    private <T> @Nullable JsonElement encode(Codec<T> codec, @Nullable T value) {
        if (value == null) return null;
        try {
            return codec.encodeStart(ops, value).result().orElse(null);
        } catch (RuntimeException exception) {
            Constants.LOG.debug(Constants.LOG_TAG + "Could not encode a loot measurement dependency", exception);
            return null;
        }
    }

    private static @Nullable ResourceLocation id(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? ResourceLocation.tryParse(value.getAsString()) : null;
    }
}
