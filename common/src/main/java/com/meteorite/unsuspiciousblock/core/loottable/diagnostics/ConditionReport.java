package com.meteorite.unsuspiciousblock.core.loottable.diagnostics;

import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges.Edge;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootConditionTrials;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import java.util.List;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions.Declaration;
import java.util.HashSet;
import java.util.HashMap;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;

/** 本地控制台按已发布的目录快照导出作者报告。 */
public final class ConditionReport {
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    private ConditionReport() {}

    /** 已脱离游戏对象的目录代次。 */
    public record Snapshot(long generation, String resourceDigest, ConditionInventory inventory,
                           List<LootInvocationAddress> boundAddresses, List<LootConditionTrials.Outcome> trials,
                           List<Measurement> measurements, List<Confirmation> confirmations, List<Edge> discoveries) {}

    /** 已完成的场景测量，导出时只取宿主事实和证据类别。 */
    public record Measurement(LootInvocationAddress address, LootHost host, SimulationMeasurement reading) {}

    /** 当前代次的分层读数，含尚未覆盖的批次。 */
    public record Confirmation(LootInvocationAddress address, BlackboxLootEvidence evidence) {}

    private record Filter(@Nullable ResourceLocation table, @Nullable ResourceLocation type) {
        boolean matches(ConditionInventory.Entry entry) {
            return (table == null || table.toString().equals(entry.table()))
                    && (type == null || type.toString().equals(entry.type()));
        }
    }

    /** 原版 withSource 在来源相同时返回原对象，排除玩家、命令方块和 RCON。 */
    public static LiteralArgumentBuilder<CommandSourceStack> commands() {
        return Commands.literal("conditions")
                .requires(source -> source.withSource(source.getServer()) == source && source.getEntity() == null)
                .then(command("report"))
                .then(command("preview"));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> command(String mode) {
        return Commands.literal(mode)
                .executes(context -> export(context.getSource(), mode, new Filter(null, null)))
                .then(Commands.literal("table").then(Commands.argument("id", ResourceLocationArgument.id())
                        .executes(context -> export(context.getSource(), mode,
                                new Filter(ResourceLocationArgument.getId(context, "id"), null)))))
                .then(Commands.literal("type").then(Commands.argument("id", ResourceLocationArgument.id())
                        .executes(context -> export(context.getSource(), mode,
                                new Filter(null, ResourceLocationArgument.getId(context, "id"))))));
    }

    private static int export(CommandSourceStack source, String mode, Filter filter) {
        var server = source.getServer();
        var snapshot = ArchaeologyJournalServerCatalog.conditionSnapshot(server);
        if (snapshot == null) {
            source.sendFailure(Component.literal("conditions: unavailable"));
            return 0;
        }
        var directory = Services.PLATFORM.getGameDir().resolve("config").resolve(Constants.MOD_ID).resolve("conditions");
        String loader = Services.PLATFORM.getPlatformName();
        CompletableFuture.supplyAsync(() -> encode(snapshot, filter, loader, mode))
                .thenAccept(report -> stage(server, source, snapshot, directory, report))
                .exceptionally(failure -> {
                    server.execute(() -> source.sendFailure(Component.literal("conditions: encoding_failed")));
                    return null;
                });
        return 1;
    }

    private static JsonObject encode(Snapshot snapshot, Filter filter, String loader, String mode) {
        var report = new JsonObject();
        report.addProperty("report_version", 1);
        report.addProperty("mode", mode);
        report.addProperty("loader", loader);
        report.addProperty("generation", snapshot.generation());
        report.addProperty("resource_digest", snapshot.resourceDigest());
        report.add("filter", JSON.toJsonTree(filter));
        report.add("discovered_edges", LootModifierDiagnostics.discoveries(snapshot.discoveries().stream()
                .filter(edge -> filter.table() == null || filter.table().equals(edge.slot().host())).toList()));
        var entries = new JsonArray();
        int bytes = 0;
        boolean truncated = snapshot.inventory().truncated();
        var sorted = snapshot.inventory().entries().stream().filter(filter::matches)
                .sorted(Comparator.comparing(ConditionInventory.Entry::table)
                        .thenComparing(ConditionInventory.Entry::position)
                        .thenComparing(ConditionInventory.Entry::type)).toList();
        var declarations = new JsonArray();
        var visibleTypes = new HashSet<String>();
        var tables = new HashSet<String>();
        var selected = new HashMap<String, Declaration>();
        for (var entry : sorted) {
            visibleTypes.add(entry.type());
            tables.add(entry.table());
        }
        for (var declaration : snapshot.inventory().declarations()) {
            if (filter.table() != null && !visibleTypes.contains(declaration.target())) {
                continue;
            }
            if (filter.type() != null && !filter.type().toString().equals(declaration.target())) {
                continue;
            }
            if (declaration.selected()) {
                selected.put(declaration.target(), declaration);
            }
            var document = JSON.toJsonTree(declaration);
            bytes += JSON.toJson(document).getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes > MAX_BYTES) {
                truncated = true;
                break;
            }
            declarations.add(document);
        }
        report.add("declarations", declarations);
        var bound = new HashSet<String>();
        for (var address : snapshot.boundAddresses()) bound.add(address.tableId().toString());
        var trials = new JsonArray();
        for (var trial : snapshot.trials()) {
            if (!tables.contains(trial.table()) || !visibleTypes.contains(trial.type())) continue;
            var row = JSON.toJsonTree(trial);
            bytes += JSON.toJson(row).getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes > MAX_BYTES) {
                truncated = true;
                break;
            }
            trials.add(row);
        }
        report.add("trials", trials);
        var measured = new HashSet<String>();
        var readings = new JsonArray();
        for (var measurement : snapshot.measurements()) {
            var address = measurement.address();
            String table = address.tableId().toString();
            if (!tables.contains(table)) {
                continue;
            }
            var reading = new JsonObject();
            reading.addProperty("table", table);
            reading.addProperty("address", address.toString());
            reading.addProperty("actor", measurement.host().actor().name());
            reading.addProperty("this_entity", measurement.host().fact(LootContextParams.THIS_ENTITY).name());
            reading.addProperty("attacking_entity", measurement.host().fact(LootContextParams.ATTACKING_ENTITY).name());
            reading.addProperty("tool", measurement.host().toolFact().name());
            reading.addProperty("origin", measurement.host().originFact().name());
            var kinds = measurement.reading().identityProbabilities().values().stream()
                    .map(value -> value.getClass().getSimpleName()).distinct().sorted().toList();
            reading.add("identity_evidence", JSON.toJsonTree(kinds));
            bytes += JSON.toJson(reading).getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes > MAX_BYTES) {
                truncated = true;
                break;
            }
            readings.add(reading);
            measured.add(table);
        }
        report.add("measurements", readings);
        var confirmations = new JsonArray();
        for (var confirmation : snapshot.confirmations()) {
            var table = confirmation.address().tableId();
            if (filter.table() != null && !filter.table().equals(table)
                    || filter.type() != null && !tables.contains(table.toString())) {
                continue;
            }
            var row = confirmation(confirmation);
            bytes += JSON.toJson(row).getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes > MAX_BYTES) {
                truncated = true;
                break;
            }
            confirmations.add(row);
        }
        report.add("confirmations", confirmations);
        for (var entry : sorted) {
            var row = JSON.toJsonTree(entry).getAsJsonObject();
            row.addProperty("evidence", measured.contains(entry.table()) ? "table_measured"
                    : bound.contains(entry.table()) ? "not_measured" : "not_collected");
            var declaration = selected.get(entry.type());
            if (declaration != null && mode.equals("preview")) {
                row.add("migration", migration(entry, declaration));
            }
            bytes += JSON.toJson(row).getBytes(StandardCharsets.UTF_8).length + 1;
            if (bytes > MAX_BYTES) {
                truncated = true;
                break;
            }
            entries.add(row);
        }
        report.add("entries", entries);
        report.addProperty("coverage", "compiled_tables");
        report.addProperty("truncated", truncated);
        if (truncated) {
            report.addProperty("action", "narrow_filter");
        }
        return report;
    }

    private static JsonObject confirmation(Confirmation confirmation) {
        var evidence = confirmation.evidence();
        var row = new JsonObject();
        row.addProperty("address", confirmation.address().toString());
        row.addProperty("draws", evidence.batch().draws());
        row.addProperty("stop_reason", evidence.batch().status().name());
        row.addProperty("full_coverage", evidence.batch().fullCoverage());
        var targets = new JsonObject();
        evidence.experiments().forEach((target, layers) -> {
            String id = target;
            if (target.startsWith("item:")) {
                id = "signature:" + LootCacheDigest.of(writer -> writer.text(target));
            }
            targets.add(id, JSON.toJsonTree(layers));
        });
        row.add("layers", targets);
        row.add("child_triggers", JSON.toJsonTree(evidence.children().triggers()));
        row.add("composed_probabilities", JSON.toJsonTree(evidence.children().readings()));
        return row;
    }

    private static JsonObject migration(ConditionInventory.Entry entry, Declaration declaration) {
        var preview = new JsonObject();
        String action;
        if (!declaration.status().equals("selected") || entry.reason().startsWith("binding_failed")
                || entry.reason().equals("codec_failed")) {
            action = "repair_binding";
        } else if (declaration.version() == 3) {
            action = "keep_v3";
        } else if (entry.reason().equals("config_binding") || entry.reason().equals("config_unresolved")) {
            action = "keep_v2_config";
        } else if (entry.reason().equals("legacy_scope_only")) {
            action = "confirm_pure_scope_or_unknown";
            preview.addProperty("inside", "true_to_unknown_unless_pure");
            preview.addProperty("outside", "false");
        } else if (entry.origin().equals("declaration:v2") && entry.residual().equals("CHANCE")) {
            action = "confirm_independent_chance";
            preview.addProperty("inside", "unchanged_if_independent");
            preview.addProperty("outside", "unchanged");
        } else if (declaration.paths().isEmpty()) {
            action = "keep_description";
        } else {
            action = "review_stronger_model";
        }
        preview.addProperty("action", action);
        preview.addProperty("loses_description_on_replacement", declaration.version() < 3);
        preview.add("paths", JSON.toJsonTree(declaration.paths()));
        return preview;
    }

    private static void stage(MinecraftServer server, CommandSourceStack source, Snapshot snapshot,
                              Path directory, JsonObject report) {
        try {
            Files.createDirectories(directory);
            var file = Files.createTempFile(directory, "conditions-", ".tmp");
            try {
                Files.writeString(file, JSON.toJson(report));
            } catch (IOException failure) {
                Files.deleteIfExists(file);
                throw failure;
            }
            server.execute(() -> publish(server, source, snapshot, file));
        } catch (IOException failure) {
            server.execute(() -> source.sendFailure(Component.literal("conditions: write_failed")));
        }
    }

    private static void publish(MinecraftServer server, CommandSourceStack source, Snapshot snapshot, Path file) {
        try {
            if (!ArchaeologyJournalServerCatalog.matchesTrackingGeneration(server, snapshot.generation())) {
                Files.deleteIfExists(file);
                source.sendFailure(Component.literal("conditions: stale"));
                return;
            }
            String name = file.getFileName().toString().replace(".tmp", ".json");
            Files.move(file, file.resolveSibling(name), StandardCopyOption.ATOMIC_MOVE);
            source.sendSuccess(() -> Component.literal("conditions: " + name), false);
        } catch (IOException failure) {
            source.sendFailure(Component.literal("conditions: publish_failed"));
        }
    }
}
