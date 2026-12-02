package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 表级代表性自然生成环境，约束绑定到指定世界及原点读取。 */
public record LootTableContextPrior(Optional<EntityTarget> entity, ResourceLocation dimension,
                                    List<ResourceLocation> biomes, boolean truncate) {
    private static final String DIRECTORY = "loot_table_context_priors";
    private static final int VERSION = 1;

    public LootTableContextPrior {
        biomes = List.copyOf(biomes);
    }

    /** 在资源代次冻结表的完整预设及其注册表依赖。 */
    public static Map<ResourceLocation, LootTableContextPrior> load(MinecraftServer server, Set<ResourceLocation> tables) {
        var worlds = server.levelKeys();
        var biomes = server.registryAccess().registryOrThrow(Registries.BIOME);
        return RuleDataPacks.load(server.getResourceManager(), DIRECTORY, Set.of(VERSION), json -> {
            JsonObject targets = json.getAsJsonObject("tables");
            fields(targets, Set.of("ids"));
            var result = new LinkedHashSet<ResourceLocation>();
            for (var id : ids(targets.get("ids"))) {
                if (tables.contains(id)) result.add(id);
                else Constants.LOG.warn("{}Natural environment preset references unknown loot table {}", Constants.LOG_TAG, id);
            }
            return List.copyOf(result);
        }, (file, json) -> {
            fields(json, Set.of("schema_version", "tables", "default_context"));
            var context = json.getAsJsonObject("default_context");
            fields(context, Set.of("world", "dimension", "biomes", "origin_rounding"));
            var world = switch (string(context.get("world"))) {
                case "loot_context" -> Optional.<EntityTarget>empty();
                case "this_entity" -> Optional.of(EntityTarget.THIS);
                case "attacking_entity" -> Optional.of(EntityTarget.ATTACKER);
                default -> throw new IllegalArgumentException("Unknown world data source");
            };
            var dimension = ResourceLocation.parse(string(context.get("dimension")));
            if (!worlds.contains(ResourceKey.create(Registries.DIMENSION, dimension))) {
                throw new IllegalArgumentException("Unknown dimension: " + dimension);
            }
            List<ResourceLocation> ids = context.has("biomes") ? ids(context.get("biomes")) : List.of();
            for (var biome : ids) {
                if (biomes.getHolder(ResourceKey.create(Registries.BIOME, biome)).isEmpty()) {
                    throw new IllegalArgumentException("Unknown biome: " + biome);
                }
            }
            if (ids.isEmpty() == context.has("origin_rounding")) {
                throw new IllegalArgumentException("Biome constraints require the corresponding origin rounding mode");
            }
            boolean truncate = !ids.isEmpty() && switch (string(context.get("origin_rounding"))) {
                case "floor" -> false;
                case "truncate" -> true;
                default -> throw new IllegalArgumentException("Unknown origin rounding mode");
            };
            return new LootTableContextPrior(world, dimension, ids.stream().sorted().toList(), truncate);
        });
    }

    private static List<ResourceLocation> ids(JsonElement element) {
        if (element == null || !element.isJsonArray() || element.getAsJsonArray().isEmpty()) {
            throw new IllegalArgumentException("Preset requires a non-empty list of IDs");
        }
        return element.getAsJsonArray().asList().stream().map(LootTableContextPrior::string)
                .map(ResourceLocation::parse).distinct().toList();
    }

    private static void fields(JsonObject object, Set<String> allowed) {
        if (object == null || !allowed.containsAll(object.keySet())) {
            throw new IllegalArgumentException("Preset object is missing or contains unknown fields");
        }
    }

    private static String string(JsonElement element) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Preset requires a string field");
        }
        return element.getAsString();
    }
}
