package com.meteorite.unsuspiciousblock.core.loottable.diagnostics;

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
    public record Snapshot(long generation, String resourceDigest, ConditionInventory inventory) {}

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
                .then(Commands.literal("report")
                        .executes(context -> export(context.getSource(), new Filter(null, null)))
                        .then(Commands.literal("table").then(Commands.argument("id", ResourceLocationArgument.id())
                                .executes(context -> export(context.getSource(),
                                        new Filter(ResourceLocationArgument.getId(context, "id"), null)))))
                        .then(Commands.literal("type").then(Commands.argument("id", ResourceLocationArgument.id())
                                .executes(context -> export(context.getSource(),
                                        new Filter(null, ResourceLocationArgument.getId(context, "id")))))));
    }

    private static int export(CommandSourceStack source, Filter filter) {
        var server = source.getServer();
        var snapshot = ArchaeologyJournalServerCatalog.conditionSnapshot(server);
        if (snapshot == null) {
            source.sendFailure(Component.literal("conditions: unavailable"));
            return 0;
        }
        var directory = Services.PLATFORM.getGameDir().resolve("config").resolve(Constants.MOD_ID).resolve("conditions");
        String loader = Services.PLATFORM.getPlatformName();
        CompletableFuture.supplyAsync(() -> encode(snapshot, filter, loader))
                .thenAccept(report -> stage(server, source, snapshot, directory, report))
                .exceptionally(failure -> {
                    server.execute(() -> source.sendFailure(Component.literal("conditions: encoding_failed")));
                    return null;
                });
        return 1;
    }

    private static JsonObject encode(Snapshot snapshot, Filter filter, String loader) {
        var report = new JsonObject();
        report.addProperty("report_version", 1);
        report.addProperty("mode", "report");
        report.addProperty("loader", loader);
        report.addProperty("generation", snapshot.generation());
        report.addProperty("resource_digest", snapshot.resourceDigest());
        report.add("filter", JSON.toJsonTree(filter));
        var entries = new JsonArray();
        int bytes = 0;
        boolean truncated = snapshot.inventory().truncated();
        var sorted = snapshot.inventory().entries().stream().filter(filter::matches)
                .sorted(Comparator.comparing(ConditionInventory.Entry::table)
                        .thenComparing(ConditionInventory.Entry::position)
                        .thenComparing(ConditionInventory.Entry::type)).toList();
        for (var entry : sorted) {
            var row = JSON.toJsonTree(entry).getAsJsonObject();
            row.addProperty("evidence", "not_collected");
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
