package com.meteorite.unsuspiciousblock.core.loottable.diagnostics;

import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges.Edge;
import java.util.List;
import com.meteorite.unsuspiciousblock.core.loottable.rules.RuleDataPacks;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.meteorite.unsuspiciousblock.Constants;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 将运行期观察转换为隔离的待审校声明文件。 */
public final class LootModifierDraftExporter {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final String REVIEW_REQUIRED = "_review_required";

    private LootModifierDraftExporter() {}

    /** 只写入配置目录内的草案专属路径，不接触任何数据包加载位置。 */
    public static Path write(Path gameDirectory, LootModifierDiagnostics.DraftSource source, List<Edge> discoveries) throws IOException {
        Path directory = gameDirectory.resolve("config").resolve(Constants.MOD_ID).resolve("glm_drafts");
        Files.createDirectories(directory);
        String stem = source.typeTemplate() ? "type__" + fileStem(source.codecTypeId())
                : "rule__" + fileStem(source.modifierId());
        Path output = directory.resolve(stem + ".json");
        var document = draft(source);
        var edges = discoveries.stream().filter(edge -> edge.slot().modifier().equals(source.modifierId())).toList();
        if (!edges.isEmpty()) document.add("discovered_edges", LootModifierDiagnostics.discoveries(edges));
        String content = JSON.toJson(document).replace("\r\n", "\n").replace('\r', '\n');
        Files.writeString(output, content + "\n", StandardCharsets.UTF_8);
        return output;
    }

    private static JsonObject draft(LootModifierDiagnostics.DraftSource source) {
        JsonObject draft = new JsonObject();
        draft.addProperty("schema_version", source.typeTemplate() ? 1 : RuleDataPacks.MODIFIER_SCHEMA);
        draft.addProperty(REVIEW_REQUIRED, true);
        JsonArray notes = new JsonArray();
        notes.add("Review the codec fields, operation semantics, table scope, conditions, and probability before use.");
        notes.add("This file is an inert draft in config/unsuspiciousblock/glm_drafts and is not loaded automatically.");
        draft.add("_review_notes", notes);
        draft.add("codec_example", JsonParser.parseString(source.canonicalCodecJson()));
        if (source.typeTemplate()) {
            draft.addProperty("modifier_type", source.codecTypeId().toString());
            JsonObject contract = new JsonObject();
            contract.add("required_fields", new JsonObject());
            draft.add("contract", contract);
            JsonObject effect = new JsonObject();
            effect.addProperty("kind", "no_op");
            JsonObject route = new JsonObject();
            route.add("effect", effect);
            JsonArray cases = new JsonArray();
            cases.add(route);
            draft.add("cases", cases);
        } else {
            draft.addProperty("target_modifier", source.modifierId().toString());
            draft.addProperty("target_modifier_type", source.codecTypeId().toString());
            draft.addProperty("mode", "standalone");
            JsonObject tables = new JsonObject();
            tables.addProperty("unrestricted", true);
            draft.add("tables", tables);
            JsonObject branch = new JsonObject();
            branch.addProperty("id", "review_required");
            JsonObject effect = new JsonObject();
            effect.addProperty("kind", "no_op");
            branch.add("effect", effect);
            JsonArray branches = new JsonArray();
            branches.add(branch);
            draft.add("branches", branches);
        }
        if (!source.profiles().isEmpty()) {
            JsonArray profiles = new JsonArray();
            source.profiles().forEach(entry -> profiles.add(profile(entry)));
            draft.add("runtime_profiles", profiles);
        }
        return draft;
    }

    private static JsonObject profile(LootModifierRuntimeProfiler.ProfileSummary profile) {
        JsonObject result = new JsonObject();
        result.addProperty("modifier_id", profile.modifierId().toString());
        result.addProperty("codec_type_id", profile.codecTypeId() == null ? "" : profile.codecTypeId().toString());
        result.addProperty("unresolved", profile.unresolved());
        result.addProperty("steps", profile.steps());
        result.add("host_tables", strings(profile.hostTables().stream().map(ResourceLocation::toString).toList()));
        result.add("queried_tables", strings(profile.queriedTables().stream().map(ResourceLocation::toString).toList()));
        result.add("operations", JSON.toJsonTree(profile.operations()));
        result.add("out_of_band_operations", JSON.toJsonTree(profile.outOfBandOperations()));
        result.addProperty("out_of_band_events", profile.outOfBandEvents());
        JsonArray children = new JsonArray();
        for (var child : profile.childCalls()) {
            JsonObject entry = new JsonObject();
            entry.addProperty("table_id", child.tableId().toString());
            entry.addProperty("call", child.fullCall() ? "FULL" : "RAW");
            entry.addProperty("native", child.nativeCall());
            entry.addProperty("count", child.count());
            children.add(entry);
        }
        result.add("child_calls", children);
        JsonObject truncations = new JsonObject();
        profile.truncations().forEach((limit, count) -> truncations.addProperty(limit.name(), count));
        result.add("truncations", truncations);
        return result;
    }

    private static JsonArray strings(Iterable<String> values) {
        JsonArray result = new JsonArray();
        values.forEach(result::add);
        return result;
    }

    private static String fileStem(ResourceLocation id) {
        return (id.getNamespace() + "__" + id.getPath()).replace('/', '_');
    }
}
