package com.meteorite.unsuspiciousblock.core.loottable.rules;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/** 从同一资源代次选取每个声明目标的完整配置。 */
public final class RuleDataPacks {
    /** 实例声明与诊断草案共用的现役版本。 */
    public static final int MODIFIER_SCHEMA = 6;
    /** 修改器实例声明的资源目录。 */
    public static final String MODIFIER_DIRECTORY = "loot_modifier_rules";
    private static final int MAX_BYTES = 32 * 1024;

    private RuleDataPacks() {}

    /** 保存每个声明槽位的选包依据，供只读诊断使用。 */
    public static final class Sources<K> {
        final Map<ResourceLocation, String> packs = new HashMap<>();
        final Map<ResourceLocation, String> failures = new HashMap<>();
        final Map<K, List<ResourceLocation>> selected = new HashMap<>();
        final Map<K, List<ResourceLocation>> visible = new HashMap<>();
        private final Map<ResourceLocation, Integer> priorities = new HashMap<>();

        /** 每个可见文件分别标明覆盖、冲突或无效原因。 */
        public List<Candidate> candidates(K target) {
            var candidates = new ArrayList<Candidate>();
            var winners = selected.get(target);
            for (var file : visible.getOrDefault(target, List.of())) {
                String reason;
                if (!winners.contains(file)) {
                    reason = packs.get(file).equals(packs.get(winners.getFirst())) ? "lower_priority" : "lower_pack";
                } else if (winners.size() > 1) {
                    reason = "conflict";
                } else {
                    reason = failures.getOrDefault(file, "selected");
                }
                candidates.add(new Candidate(file, packs.get(file), priorities.get(file), reason));
            }
            return List.copyOf(candidates);
        }
    }

    /** 声明筛选只暴露资源位置和优先级。 */
    public record Candidate(ResourceLocation file, String pack, int priority, String reason) {}

    /** 同一目标的独立槽位分别按包序和包内优先级选择。 */
    public static <K, T> Map<K, T> ranked(ResourceManager manager, String directory, Set<Integer> versions,
                                         Function<JsonObject, K> target, BiFunction<ResourceLocation, JsonObject, T> parser,
                                         Sources<K> sources) {
        return load(manager, directory, true, versions, json -> List.of(target.apply(json)), parser, sources);
    }

    /** 按表展开声明目标并以数据包优先级选取完整记录。 */
    public static <T> Map<ResourceLocation, T> load(ResourceManager manager, String directory,
                                                    Set<Integer> versions, Function<JsonObject, List<ResourceLocation>> targets,
                                                    BiFunction<ResourceLocation, JsonObject, T> parser) {
        return load(manager, directory, false, versions, targets, parser, null);
    }

    private static <K, T> Map<K, T> load(ResourceManager manager, String directory, boolean usePriority,
                                                     Set<Integer> versions, Function<JsonObject, List<K>> targets,
                                                     BiFunction<ResourceLocation, JsonObject, T> parser,
                                                     Sources<K> sources) {
        var packs = manager.listPacks().map(PackResources::packId).toList();
        Map<K, Selection<T>> selected = new HashMap<>();
        var resources = manager.listResources(Constants.MOD_ID + "/" + directory, id -> id.getPath().endsWith(".json"));
        for (var id : resources.keySet().stream().sorted().toList()) {
            var resource = resources.get(id);
            List<K> targetIds = List.of();
            int priority = 0;
            T value = null;
            try (var input = resource.open()) {
                byte[] bytes = input.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Declaration exceeds the size limit");
                String text = new String(bytes, StandardCharsets.UTF_8);
                var json = JsonParser.parseString(text).getAsJsonObject();
                var version = json.get("schema_version");
                if (directory.equals(MODIFIER_DIRECTORY) && version != null && version.isJsonPrimitive()
                        && version.getAsJsonPrimitive().isNumber() && version.getAsBigDecimal().intValueExact() == 5) {
                    Constants.LOG.warn("{}Skipping declaration file={} pack={} reason=v5 retired, migrate to schema_version {}",
                            Constants.LOG_TAG, id, resource.sourcePackId(), MODIFIER_SCHEMA);
                    continue;
                }
                targetIds = targets.apply(json);
                if (usePriority && json.has("priority")) {
                    var rank = json.get("priority");
                    if (!rank.isJsonPrimitive() || !rank.getAsJsonPrimitive().isNumber()) {
                        throw new IllegalArgumentException("Expected integer priority");
                    }
                    priority = rank.getAsBigDecimal().intValueExact();
                }
                if (version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()
                        || !versions.contains(version.getAsBigDecimal().intValueExact())) {
                    throw new IllegalArgumentException("Unsupported schema_version");
                }
                if (version.getAsInt() == 3 || directory.equals("loot_node_contracts")) {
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
                sources.priorities.put(id, priority);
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
        Map<K, T> result = new LinkedHashMap<>();
        selected.forEach((id, entry) -> {
            if (sources != null) {
                sources.selected.put(id, entry.files());
            }
            if (entry.value() != null) result.put(id, entry.value());
            if (entry.files().size() > 1) {
                String reason = "conflicting declarations " + entry.files();
                Constants.LOG.warn("{}{} for {}", Constants.LOG_TAG, reason, id);
            }
        });
        return Map.copyOf(result);
    }

    static <T> Map<ResourceLocation, T> conditions(ResourceManager manager, Sources<ResourceLocation> sources,
                                                  Function<JsonObject, T> parser) {
        return load(manager, "loot_condition_descriptions", false, Set.of(1, 2, 3),
                json -> List.of(target(json, "condition_type")), (id, json) -> parser.apply(json),
                sources);
    }

    private static void verifyUniqueFields(JsonReader reader, int depth) throws IOException {
        if (depth > 6) {
            throw new IllegalArgumentException("Declaration exceeds nesting limit");
        }
        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
            reader.beginArray();
            while (reader.hasNext()) {
                verifyUniqueFields(reader, depth + 1);
            }
            reader.endArray();
            return;
        }
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return;
        }
        reader.beginObject();
        var seen = new HashSet<String>();
        while (reader.hasNext()) {
            if (!seen.add(reader.nextName())) {
                throw new IllegalArgumentException("Duplicate declaration field");
            }
            verifyUniqueFields(reader, depth + 1);
        }
        reader.endObject();
    }

    /** 读取声明的注册表标识，拒绝非字符串值。 */
    public static ResourceLocation target(JsonObject json, String field) {
        var key = json.get(field);
        if (key == null || !key.isJsonPrimitive() || !key.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Missing target field: " + field);
        }
        return ResourceLocation.parse(key.getAsString());
    }

    private record Selection<T>(int pack, int priority, T value, List<ResourceLocation> files) {}
}
