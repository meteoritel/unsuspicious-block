package com.meteorite.unsuspiciousblock.core.loottable.rules;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Function;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiConsumer;

/** 从同一资源代次选取每个声明目标的完整配置。 */
public final class RuleDataPacks {
    private static final int MAX_BYTES = 32 * 1024;

    private RuleDataPacks() {}

    /** 按数据包顺序处理覆盖，同包可用显式优先级区分竞争声明。 */
    public static <T> Map<ResourceLocation, T> load(ResourceManager manager, String directory, String targetField,
                                                    boolean usePriority, Set<Integer> versions,
                                                    BiFunction<ResourceLocation, JsonObject, T> parser) {
        return load(manager, directory, targetField, usePriority, versions, parser, (target, reason) -> {});
    }

    /** 将最终生效的声明冲突交给指定的诊断接收方。 */
    public static <T> Map<ResourceLocation, T> load(ResourceManager manager, String directory, String targetField,
                                                    boolean usePriority, Set<Integer> versions,
                                                    BiFunction<ResourceLocation, JsonObject, T> parser,
                                                    BiConsumer<ResourceLocation, String> diagnostics) {
        return load(manager, directory, usePriority, versions, json -> List.of(target(json, targetField)), parser, diagnostics);
    }

    /** 按表展开声明目标并以数据包优先级选取完整记录。 */
    public static <T> Map<ResourceLocation, T> load(ResourceManager manager, String directory,
                                                    Set<Integer> versions, Function<JsonObject, List<ResourceLocation>> targets,
                                                    BiFunction<ResourceLocation, JsonObject, T> parser) {
        return load(manager, directory, false, versions, targets, parser, (target, reason) -> {});
    }

    private static <T> Map<ResourceLocation, T> load(ResourceManager manager, String directory, boolean usePriority,
                                                     Set<Integer> versions, Function<JsonObject, List<ResourceLocation>> targets,
                                                     BiFunction<ResourceLocation, JsonObject, T> parser,
                                                     BiConsumer<ResourceLocation, String> diagnostics) {
        var packs = manager.listPacks().map(PackResources::packId).toList();
        Map<ResourceLocation, Selection<T>> selected = new HashMap<>();
        var resources = manager.listResources(Constants.MOD_ID + "/" + directory, id -> id.getPath().endsWith(".json"));
        for (var id : resources.keySet().stream().sorted().toList()) {
            var resource = resources.get(id);
            List<ResourceLocation> targetIds = List.of();
            int priority = 0;
            T value = null;
            try (var input = resource.open()) {
                byte[] bytes = input.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Declaration exceeds the size limit");
                var json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
                targetIds = targets.apply(json);
                if (usePriority && json.has("priority")) {
                    priority = json.get("priority").getAsBigDecimal().intValueExact();
                }
                var version = json.get("schema_version");
                if (version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()
                        || !versions.contains(version.getAsBigDecimal().intValueExact())) {
                    throw new IllegalArgumentException("Unsupported schema_version");
                }
                value = parser.apply(id, json);
            } catch (IOException | RuntimeException failure) {
                Constants.LOG.warn("{}Failed to read declaration {}: {}", Constants.LOG_TAG, id, failure.getMessage());
            }
            var next = new Selection<>(packs.indexOf(resource.sourcePackId()), priority, value, List.of(id));
            for (var target : targetIds) {
                selected.merge(target, next, (previous, candidate) -> {
                    int comparison = Integer.compare(previous.pack(), candidate.pack());
                    if (comparison == 0) comparison = Integer.compare(previous.priority(), candidate.priority());
                    if (comparison != 0) return comparison > 0 ? previous : candidate;
                    var files = new ArrayList<>(previous.files());
                    files.add(id);
                    return new Selection<>(candidate.pack(), candidate.priority(), null, List.copyOf(files));
                });
            }
        }
        Map<ResourceLocation, T> result = new LinkedHashMap<>();
        selected.forEach((id, entry) -> {
            if (entry.value() != null) result.put(id, entry.value());
            if (entry.files().size() > 1) {
                String reason = "conflicting declarations " + entry.files();
                Constants.LOG.warn("{}{} for {}", Constants.LOG_TAG, reason, id);
                diagnostics.accept(id, reason);
            }
        });
        return Map.copyOf(result);
    }

    private static ResourceLocation target(JsonObject json, String field) {
        var key = json.get(field);
        if (key == null || !key.isJsonPrimitive() || !key.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Missing target field: " + field);
        }
        return ResourceLocation.parse(key.getAsString());
    }

    private record Selection<T>(int pack, int priority, T value, List<ResourceLocation> files) {}
}
