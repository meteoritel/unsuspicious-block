package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/** 表级代表性自然生成环境，约束绑定到指定世界及原点读取。 */
public record LootTableContextPrior(Optional<EntityTarget> entity, ResourceLocation dimension,
                                    List<ResourceLocation> biomes, boolean truncate) {
    private static final String DIRECTORY = "loot_table_context_priors";
    private static final int VERSION = 1;

    public LootTableContextPrior {
        biomes = List.copyOf(biomes);
    }

    /** 在资源代次冻结表的完整预设及其注册表依赖。 */
    public static Map<ResourceLocation, LootTableContextPrior> load(MinecraftServer server, Set<ResourceLocation> tables,
                                                                    Set<ResourceLocation> dimensions,
                                                                    Function<ResourceLocation, Set<ResourceLocation>> reachableBiomes) {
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
            var context = json.get("default_context");
            if (context == null) throw new IllegalArgumentException("Missing default_context");
            // 空值作为覆盖结果参与数据包优先级，获胜时从生效预设中移除。
            if (context.isJsonNull()) return null;
            return parse(file, context.getAsJsonObject(), server.registryAccess(), dimensions, reachableBiomes);
        });
    }

    private static LootTableContextPrior parse(ResourceLocation file, JsonObject context, RegistryAccess registries,
                                               Set<ResourceLocation> dimensions,
                                               Function<ResourceLocation, Set<ResourceLocation>> reachableBiomes) {
        fields(context, Set.of("world", "dimension", "structures", "biomes", "origin_rounding"));
        Optional<EntityTarget> world = switch (string(context.get("world"))) {
            case "loot_context" -> Optional.empty();
            case "this_entity" -> Optional.of(EntityTarget.THIS);
            case "attacking_entity" -> Optional.of(EntityTarget.ATTACKER);
            default -> throw new IllegalArgumentException("Unknown world data source");
        };
        var dimension = ResourceLocation.parse(string(context.get("dimension")));
        if (!dimensions.contains(dimension)) throw new IllegalArgumentException("Unknown dimension: " + dimension);
        var expanded = expandBiomes(file, context, registries);
        boolean attacker = world.filter(EntityTarget.ATTACKER::equals).isPresent();
        boolean truncate = false;
        if (context.has("origin_rounding") || attacker && !expanded.isEmpty()) {
            truncate = switch (string(context.get("origin_rounding"))) {
                case "floor" -> false;
                case "truncate" -> true;
                default -> throw new IllegalArgumentException("Unknown origin rounding mode");
            };
        }
        Set<ResourceLocation> reachable = reachableBiomes.apply(dimension);
        var intersection = expanded.stream().filter(reachable::contains).sorted().toList();
        var selected = intersection.isEmpty() ? expanded.stream().sorted().toList() : intersection;
        return new LootTableContextPrior(world, dimension, selected, truncate);
    }

    private static Set<ResourceLocation> expandBiomes(ResourceLocation file, JsonObject context, RegistryAccess registries) {
        var biomes = registries.registryOrThrow(Registries.BIOME);
        Set<ResourceLocation> result = new LinkedHashSet<>();
        if (context.has("structures")) {
            var structures = registries.registryOrThrow(Registries.STRUCTURE);
            for (String name : strings(context.get("structures"))) {
                var id = ResourceLocation.parse(name);
                var structure = structures.get(id);
                if (structure == null) {
                    Constants.LOG.warn("{}Natural environment preset {} references unknown structure {}", Constants.LOG_TAG, file, id);
                    continue;
                }
                structure.biomes().stream().flatMap(holder -> holder.unwrapKey().stream())
                        .map(ResourceKey::location).filter(biomes::containsKey).forEach(result::add);
            }
        }
        if (context.has("biomes")) {
            for (String name : strings(context.get("biomes"))) {
                if (name.startsWith("#")) {
                    var tag = TagKey.create(Registries.BIOME, ResourceLocation.parse(name.substring(1)));
                    HolderSet.Named<Biome> members = biomes.getTag(tag)
                            .orElseThrow(() -> new IllegalArgumentException("Unknown biome tag: " + name));
                    members.stream().map(Holder::unwrapKey).flatMap(Optional::stream)
                            .map(ResourceKey::location).forEach(result::add);
                } else {
                    var id = ResourceLocation.parse(name);
                    if (!biomes.containsKey(id)) throw new IllegalArgumentException("Unknown biome: " + id);
                    result.add(id);
                }
            }
        }
        return result;
    }

    private static List<ResourceLocation> ids(JsonElement element) {
        var ids = strings(element).stream().map(ResourceLocation::parse).distinct().toList();
        if (ids.isEmpty()) throw new IllegalArgumentException("Preset requires a non-empty list of table IDs");
        return ids;
    }

    private static List<String> strings(JsonElement element) {
        if (element == null || !element.isJsonArray()) throw new IllegalArgumentException("Preset requires a list of IDs");
        return element.getAsJsonArray().asList().stream().map(LootTableContextPrior::string).toList();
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
