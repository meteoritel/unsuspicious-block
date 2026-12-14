package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.platform.Services;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** 显式导出时只读取已发布语义和字段形状，原始 Codec 值始终留在服务端。 */
final class LootTableExplanation {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Set<String> PRIVATE_FIELDS = Set.of("nbt", "tag", "components", "custom_data", "config", "path");
    private final LootTableSourceSnapshot tables;
    private final JsonArray nodes = new JsonArray();
    private final JsonArray drafts = new JsonArray();

    private LootTableExplanation(LootTableSourceSnapshot tables) {
        this.tables = tables;
    }

    static int export(CommandSourceStack source, CatalogGeneration generation, ResourceLocation id, boolean drafts) {
        var analysis = new LootTableExplanation(generation.session().sourceSnapshot());
        var report = analysis.report(source, generation, id);
        if (drafts) report.add("drafts", analysis.drafts);
        var directory = Services.PLATFORM.getGameDir().resolve("config").resolve(Constants.MOD_ID).resolve("explain");
        var file = directory.resolve((drafts ? "draft-" : "table-") + UUID.randomUUID() + ".json");
        try {
            Files.createDirectories(directory);
            Files.writeString(file, JSON.toJson(report), StandardOpenOption.CREATE_NEW);
        } catch (IOException failure) {
            Constants.LOG.warn("{}Cannot export loot explanation for {}", Constants.LOG_TAG, id, failure);
            source.sendFailure(Component.literal("explain: write_failed"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("explain " + id + " effective_table / ordered_modifier / post_generation "
                + file.getFileName()), false);
        return 1;
    }

    private JsonObject report(CommandSourceStack source, CatalogGeneration generation, ResourceLocation id) {
        var server = source.getServer();
        var report = new JsonObject();
        report.addProperty("table", id.toString());
        report.addProperty("loader", Services.PLATFORM.getPlatformName());
        report.addProperty("generation", generation.generation());
        var effective = new JsonObject();
        var resource = id.withPath("loot_table/" + id.getPath() + ".json");
        var packs = new JsonArray();
        for (var entry : server.getResourceManager().getResourceStack(resource)) {
            String pack = entry.sourcePackId().replace((char) 92, '/');
            packs.add(pack.substring(pack.lastIndexOf('/') + 1));
        }
        effective.add("packs_low_to_high", packs);
        effective.addProperty("callback_owner", "unattributed");
        effective.addProperty("encoding", tables.hasPartialEncoding(id) ? "partial" : "complete");
        visit(tables.effectiveJson(id), "table", "");
        effective.add("nodes", nodes);
        var conditions = generation.conditionInventory.entries().stream().filter(entry -> entry.table().equals(id.toString())).toList();
        effective.add("conditions", JSON.toJsonTree(conditions));
        report.add("effective_table", effective);

        var ordered = new JsonArray();
        var slots = Services.PLATFORM.inspectLootModifiers(server, id);
        for (var slot : slots) {
            var rule = new JsonObject();
            rule.addProperty("index", slot.index());
            rule.addProperty("id", slot.modifierId().toString());
            if (slot.codecTypeId() != null) rule.addProperty("type", slot.codecTypeId().toString());
            if (slot.provenance() != null) rule.addProperty("base", slot.provenance().tier().name());
            rule.addProperty("digest", slot.codecDigest());
            rule.addProperty("cacheable", slot.cacheable());
            rule.add("bindings", JSON.toJsonTree(slot.bindings()));
            ordered.add(rule);
        }
        for (var rule : generation.orderedRules(id)) {
            if (slots.stream().anyMatch(slot -> slot.modifierId().equals(rule.id()))) continue;
            var platform = new JsonObject();
            platform.addProperty("id", rule.id().toString());
            platform.addProperty("owner", rule.owner());
            platform.addProperty("base", rule.domain().provenance().tier().name());
            ordered.add(platform);
        }
        report.add("ordered_modifier", ordered);
        report.addProperty("post_generation", "not_observed");
        var readings = new JsonArray();
        for (var sample : generation.conditionMeasurements()) {
            if (!sample.address().tableId().equals(id)) continue;
            var reading = new JsonObject();
            reading.addProperty("address", sample.address().toString());
            var items = new JsonArray();
            sample.reading().itemProbabilities().forEach((key, probability) -> {
                var signature = LootResultSignature.fromStoredKey(key);
                if (signature == null) return;
                var item = new JsonObject();
                item.addProperty("item", signature.itemId().toString());
                item.addProperty("evidence", probability.level().name());
                item.addProperty("lower", probability.lowerBound());
                item.addProperty("upper", probability.upperBound());
                item.addProperty("completion", generation.completion(id).signatures().contains(signature));
                var removal = sample.reading().removals().get(key);
                if (removal != null) {
                    item.addProperty("removed_by", removal.ownerModId());
                    item.addProperty("modifier", removal.modifierId().toString());
                }
                items.add(item);
            });
            reading.add("items", items);
            readings.add(reading);
        }
        report.add("measurements", readings);
        return report;
    }

    private void visit(JsonElement element, String kind, String position) {
        if (!element.isJsonObject()) return;
        var node = element.getAsJsonObject();
        String field = switch (kind) {
            case "entry" -> "type";
            case "condition", "function" -> kind;
            default -> "";
        };
        if (!field.isEmpty() && node.get(field) instanceof JsonPrimitive type && type.isString()) {
            var id = ResourceLocation.tryParse(type.getAsString());
            if (id != null) describe(node, kind, position, id);
        }
        for (String key : List.of("pools", "entries", "children", "conditions", "terms", "functions")) {
            if (!(node.get(key) instanceof JsonArray children)) continue;
            String childKind = switch (key) {
                case "entries", "children" -> "entry";
                case "functions" -> "function";
                case "pools" -> "pool";
                default -> "condition";
            };
            for (int i = 0; i < children.size(); i++) visit(children.get(i), childKind, position + "/" + key + "/" + i);
        }
        if (node.has("term")) visit(node.get("term"), "condition", position + "/term");
        if (node.has("modifier")) visit(node.get("modifier"), "function", position + "/modifier");
        if ("minecraft:loot_table".equals(node.has("type") && node.get("type").isJsonPrimitive()
                ? node.get("type").getAsString() : "") && node.has("value")) visit(node.get("value"), "table", position + "/value");
    }

    private void describe(JsonObject node, String kind, String position, ResourceLocation type) {
        var row = new JsonObject();
        row.addProperty("position", position);
        row.addProperty("kind", kind);
        row.addProperty("type", type.toString());
        boolean known = switch (kind) {
            case "condition" -> LootConditionHandlers.get(type) != null;
            case "function" -> LootFunctionHandlers.get(type) != null;
            default -> type.getNamespace().equals("minecraft");
        };
        String status = known ? "native" : tables.contracts().status(kind, type, node);
        row.addProperty("status", status);
        if (!known) {
            var fields = new JsonObject();
            fields(node, "$", fields, 0);
            row.add("fields", fields);
            if (!kind.equals("condition") && (status.equals("unknown") || status.equals("binding_failed"))) {
                var draft = new JsonObject();
                draft.addProperty("_review_required", true);
                draft.addProperty("schema_version", 1);
                draft.addProperty("kind", kind);
                draft.addProperty("type", type.toString());
                draft.addProperty("operator", kind.equals("entry") ? "candidate_items" : "opaque_identity");
                if (kind.equals("entry")) draft.addProperty("items_from_codec", "$.REVIEW_ITEM_FIELD");
                draft.add("_observed_fields", fields);
                drafts.add(draft);
            }
        }
        nodes.add(row);
    }

    private static void fields(JsonObject object, String prefix, JsonObject fields, int depth) {
        if (depth >= 4) return;
        for (var entry : object.entrySet()) {
            String name = entry.getKey();
            if (!name.matches("[a-zA-Z0-9_-]{1,48}") || PRIVATE_FIELDS.contains(name) || fields.size() >= 64) continue;
            String path = prefix + "." + name;
            var field = entry.getValue();
            if (field instanceof JsonArray array) {
                path += "[]";
                if (array.isEmpty()) {
                    fields.addProperty(path, "empty");
                    continue;
                }
                field = array.get(0);
            }
            if (field instanceof JsonObject child) {
                fields(child, path, fields, depth + 1);
            } else if (field instanceof JsonPrimitive literal) {
                String type = literal.isString() ? "string" : "boolean";
                fields.addProperty(path, literal.isNumber() ? "number" : type);
            }
        }
    }
}
