package com.meteorite.unsuspiciousblock.core.loottable.rules;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;
import java.util.HashSet;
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
        return load(manager, directory, usePriority, versions, json -> List.of(target(json, targetField)), parser, diagnostics, null);
    }

    /** 按表展开声明目标并以数据包优先级选取完整记录。 */
    public static <T> Map<ResourceLocation, T> load(ResourceManager manager, String directory,
                                                    Set<Integer> versions, Function<JsonObject, List<ResourceLocation>> targets,
                                                    BiFunction<ResourceLocation, JsonObject, T> parser) {
        return load(manager, directory, false, versions, targets, parser, (target, reason) -> {}, null);
    }

    private static <T> Map<ResourceLocation, T> load(ResourceManager manager, String directory, boolean usePriority,
                                                     Set<Integer> versions, Function<JsonObject, List<ResourceLocation>> targets,
                                                     BiFunction<ResourceLocation, JsonObject, T> parser,
                                                     BiConsumer<ResourceLocation, String> diagnostics,
                                                     Sources sources) {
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
                String text = new String(bytes, StandardCharsets.UTF_8);
                var json = JsonParser.parseString(text).getAsJsonObject();
                targetIds = targets.apply(json);
                if (usePriority && json.has("priority")) {
                    priority = json.get("priority").getAsBigDecimal().intValueExact();
                }
                var version = json.get("schema_version");
                if (version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()
                        || !versions.contains(version.getAsBigDecimal().intValueExact())) {
                    throw new IllegalArgumentException("Unsupported schema_version");
                }
                if (sources != null && version.getAsInt() == 3) {
                    verifyUniqueFields(new JsonReader(new StringReader(text)), 0);
                }
                value = parser.apply(id, json);
            } catch (IOException | RuntimeException failure) {
                if (sources != null) {
                    sources.failures.put(id, "Unsupported schema_version".equals(failure.getMessage())
                            ? "unsupported_version" : "invalid_declaration");
                }
                Constants.LOG.warn("{}Failed to read declaration {}: {}", Constants.LOG_TAG, id, failure.getMessage());
            }
            if (sources != null) {
                String pack = resource.sourcePackId().replace('\\', '/');
                sources.packs.put(id, pack.substring(pack.lastIndexOf('/') + 1));
                for (var target : targetIds) {
                    sources.visible.computeIfAbsent(target, ignored -> new ArrayList<>()).add(id);
                }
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
            if (sources != null) {
                sources.selected.put(id, entry.files());
            }
            if (entry.value() != null) result.put(id, entry.value());
            if (entry.files().size() > 1) {
                String reason = "conflicting declarations " + entry.files();
                Constants.LOG.warn("{}{} for {}", Constants.LOG_TAG, reason, id);
                diagnostics.accept(id, reason);
            }
        });
        return Map.copyOf(result);
    }

    static final class Sources {
        final Map<ResourceLocation, String> packs = new HashMap<>();
        final Map<ResourceLocation, String> failures = new HashMap<>();
        final Map<ResourceLocation, List<ResourceLocation>> selected = new HashMap<>();
        final Map<ResourceLocation, List<ResourceLocation>> visible = new HashMap<>();
    }

    static <T> Map<ResourceLocation, T> conditions(ResourceManager manager, Sources sources,
                                                  Function<JsonObject, T> parser) {
        return load(manager, "loot_condition_descriptions", false, Set.of(1, 2, 3),
                json -> List.of(target(json, "condition_type")), (id, json) -> parser.apply(json),
                (target, reason) -> {}, sources);
    }

    // v3 只允许嵌套对象和标量，树解析前后的重名字段无法从 JsonObject 区分。
    private static void verifyUniqueFields(JsonReader reader, int depth) throws IOException {
        if (depth > 2 || reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw new IllegalArgumentException("Invalid declaration structure");
        }
        reader.beginObject();
        var seen = new HashSet<String>();
        while (reader.hasNext()) {
            if (!seen.add(reader.nextName())) {
                throw new IllegalArgumentException("Duplicate declaration field");
            }
            if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                verifyUniqueFields(reader, depth + 1);
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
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
