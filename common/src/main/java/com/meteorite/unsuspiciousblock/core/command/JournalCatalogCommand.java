package com.meteorite.unsuspiciousblock.core.command;

import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.ConditionReport;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableNames;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDraftExporter;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierRuntimeProfiler;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.util.Map;

/**
 * 服务器共享目录维护；与执行玩家的笔记进度分别管理。
 */
public final class JournalCatalogCommand {
    private static final String KEY = "command.unsuspiciousblock.usb.journal.catalog.";

    private JournalCatalogCommand() {
    }

    /**
     * 构建目录维护子树，由 /usb 根节点检查权限。
     */
    public static LiteralArgumentBuilder<CommandSourceStack> build() {
        return Commands.literal("catalog")
                .then(Commands.literal("list").executes(context -> list(context.getSource())))
                .then(Commands.literal("status").executes(context -> status(context.getSource())))
                .then(Commands.literal("rebuild").executes(context -> rebuild(context.getSource())))
                .then(ConditionReport.commands())
                .then(Commands.literal("explain").then(Commands.literal("table")
                        .then(Commands.argument("id", ResourceLocationArgument.id())
                                .executes(context -> ArchaeologyJournalServerCatalog.explainTable(context.getSource(),
                                        ResourceLocationArgument.getId(context, "id"), false))
                                .then(Commands.literal("export-draft")
                                        .executes(context -> ArchaeologyJournalServerCatalog.explainTable(context.getSource(),
                                                ResourceLocationArgument.getId(context, "id"), true))))))
                .then(glm());
    }

    private static LiteralArgumentBuilder<CommandSourceStack> glm() {
        return Commands.literal("glm")
                .then(Commands.literal("profile")
                        .then(Commands.literal("start").executes(context -> profileStart(context.getSource())))
                        .then(Commands.literal("stop").executes(context -> profileStop(context.getSource())))
                        .then(Commands.literal("clear").executes(context -> profileClear(context.getSource())))
                        .then(Commands.literal("status").executes(context -> profileStatus(context.getSource())))
                )
                .then(Commands.literal("inspect")
                        .then(Commands.argument("table_or_modifier", ResourceLocationArgument.id())
                                .executes(context -> inspect(context.getSource(),
                                        ResourceLocationArgument.getId(context, "table_or_modifier")))))
                .then(Commands.literal("export-draft")
                        .then(Commands.argument("modifier_or_type", ResourceLocationArgument.id())
                                .executes(context -> exportDraft(context.getSource(),
                                        ResourceLocationArgument.getId(context, "modifier_or_type")))));
    }

    private static int list(CommandSourceStack source) {
        ArchaeologyJournalServerCatalog.ensureLoaded(source.getServer());
        var catalog = ArchaeologyJournalServerCatalog.staticTables();
        if (catalog.isEmpty()) {
            source.sendSuccess(() -> Component.translatable(KEY + "list.empty"), false);
            return 0;
        }
        source.sendSuccess(() -> Component.translatable(KEY + "list.header", catalog.size()), false);
        int index = 0;
        for (TableDefinition table : catalog.values()) {
            int lineIndex = ++index;
            ResourceLocation tableId = table.id();
            source.sendSuccess(() -> Component.translatable(KEY + "list.entry", lineIndex, tableId.toString(),
                    LootTableNames.translationKey(tableId), LootTableNames.fallbackName(tableId),
                    LootTableNames.resolveDisplayName(tableId)), false);
        }
        return catalog.size();
    }

    private static int status(CommandSourceStack source) {
        ArchaeologyJournalServerCatalog.ensureLoaded(source.getServer());
        var counts = ArchaeologyJournalServerCatalog.baselineCounts();
        var prewarm = ArchaeologyJournalServerCatalog.prewarmStatus();
        LootProbabilitySimulationWorker worker = LootProbabilitySimulationWorker.get();
        String status = ArchaeologyJournalServerCatalog.hasRebuildFailed() ? "rebuild.failed"
                : prewarm.pending() > 0 || worker != null && worker.isBusy() ? "busy" : "idle";
        Component queue = Component.translatable(KEY + status);
        source.sendSuccess(() -> Component.translatable(KEY + "status", queue,
                counts.getOrDefault(EvaluationStatus.COMPLETE, 0), counts.getOrDefault(EvaluationStatus.PENDING, 0),
                counts.getOrDefault(EvaluationStatus.FAILED, 0)), false);
        source.sendSuccess(() -> Component.literal("Prewarm pending=%d, baseline queued=%d, Measurement hits=%d, measurement baseline hits=%d"
                .formatted(prewarm.pending(), prewarm.queued(), prewarm.measurementHits(), prewarm.measurementBaselineHits())), false);
        var failures = ArchaeologyJournalServerCatalog.compileFailures();
        if (!failures.isEmpty()) {
            source.sendSuccess(() -> Component.translatable(KEY + "compile_failures", failures.size()), false);
            failures.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry ->
                    source.sendSuccess(() -> Component.translatable(KEY + "compile_failure", entry.getKey().toString(),
                            entry.getValue().toString()), false));
        }
        return 1;
    }

    private static int rebuild(CommandSourceStack source) {
        if (!ServerLootTableConfigManager.rebuild(source.getServer())) {
            source.sendFailure(Component.translatable(KEY + "rebuild.failed"));
            return 0;
        }
        int total = ArchaeologyJournalServerCatalog.staticTables().size();
        Constants.LOG.info(Constants.LOG_TAG + "[catalog-rebuild] generation={} tables={}",
                ArchaeologyJournalServerCatalog.currentGenerationId(), total);
        source.sendSuccess(() -> Component.translatable(KEY + "rebuild.started", total), true);
        return 1;
    }

    private static int profileStart(CommandSourceStack source) {
        LootModifierRuntimeProfiler.startSession();
        source.sendSuccess(() -> Component.translatable(KEY + "glm.profile.started"), true);
        return 1;
    }

    private static int profileStop(CommandSourceStack source) {
        LootModifierRuntimeProfiler.stopSession();
        source.sendSuccess(() -> Component.translatable(KEY + "glm.profile.stopped"), true);
        return 1;
    }

    private static int profileClear(CommandSourceStack source) {
        LootModifierRuntimeProfiler.clear();
        source.sendSuccess(() -> Component.translatable(KEY + "glm.profile.cleared"), true);
        return 1;
    }

    private static int profileStatus(CommandSourceStack source) {
        var status = LootModifierRuntimeProfiler.status();
        source.sendSuccess(() -> Component.translatable(KEY + "glm.profile.status", status.active(),
                status.adminSession(), status.debugMode(), status.observedEvents(), status.profiles().size()), false);
        return 1;
    }

    private static int inspect(CommandSourceStack source, ResourceLocation target) {
        var slots = Services.PLATFORM.inspectLootModifiers(source.getServer(), target);
        if (slots.isEmpty()) {
            source.sendFailure(Component.translatable(KEY + "glm.inspect.empty", target.toString()));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.header", target.toString(), slots.size()), false);
        var discoveries = ArchaeologyJournalServerCatalog.discoveredEdges();
        for (var slot : slots) {
            sendSlot(source, slot);
            for (var edge : discoveries) {
                if (!slot.modifierId().equals(edge.slot().modifier())) continue;
                source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.edge",
                        edge.slot().host().toString(), edge.key().tableId().toString(), edge.key().callMode().name(),
                        edge.origin().name(), edge.cycle() ? "dynamic_cycle" : edge.effect().name()), false);
            }
        }
        for (var profile : LootModifierRuntimeProfiler.profiles(target)) sendProfile(source, profile);
        return slots.size();
    }

    private static void sendSlot(CommandSourceStack source, LootModifierDiagnostics.Slot slot) {
        var provenance = slot.provenance();
        int tier = provenance == null ? -1 : provenance.tier().ordinal();
        String tierName = provenance == null ? "unresolved" : provenance.tier().name();
        String sourceId = provenance == null ? "unresolved" : provenance.sourceId();
        String semanticVersion = provenance == null ? "unresolved" : provenance.semanticVersion();
        String codecType = slot.codecTypeId() == null ? "unresolved" : slot.codecTypeId().toString();
        source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.slot", slot.index() + 1,
                slot.modifierId().toString(), codecType, tier, tierName, sourceId, semanticVersion,
                slot.cacheable(), slot.resolved()), false);
        source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.scope",
                scopeSummary(slot.phaseZeroScope()), slot.outerChanceUpperBound(), String.join(" | ", slot.outerConditions())), false);
        if (slot.canonicalCodecJson() != null) {
            String preview = slot.canonicalCodecJson().length() <= 180 ? slot.canonicalCodecJson()
                    : slot.canonicalCodecJson().substring(0, 177) + "...";
            String digest = slot.codecDigest() == null ? "unavailable" : slot.codecDigest();
            source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.codec", digest,
                    slot.canonicalCodecJson().length(), preview), false);
        }
        for (var binding : slot.bindings()) {
            source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.binding", binding.kind(), binding.source(),
                    binding.layer() == null ? "-" : binding.layer(),
                    binding.semanticVersion() == null ? "-" : binding.semanticVersion(), binding.decision(),
                    binding.reason() == null ? "-" : binding.reason()), false);
        }
        for (String diagnostic : slot.diagnostics()) {
            source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.diagnostic", diagnostic), false);
        }
    }

    private static void sendProfile(CommandSourceStack source, LootModifierRuntimeProfiler.ProfileSummary profile) {
        source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.profile", profile.modifierId().toString(),
                profile.codecTypeId() == null ? "unresolved" : profile.codecTypeId().toString(), profile.steps(),
                profile.hostTables().toString(), profile.queriedTables().toString(), profile.operations().toString()), false);
        if (profile.outOfBandEvents() > 0) {
            source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.out_of_band",
                    profile.outOfBandEvents(), profile.outOfBandOperations().toString()), false);
        }
        for (var child : profile.childCalls()) {
            source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.child", child.tableId().toString(),
                    child.fullCall() ? "FULL" : "RAW", child.nativeCall(), child.count()), false);
        }
        for (var discovery : profile.discoveries()) {
            source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.discovery", discovery.tableId().toString(),
                    discovery.fullCall() ? "FULL" : "RAW", discovery.independentlyTracked()), false);
        }
        if (!profile.truncations().isEmpty()) {
            source.sendSuccess(() -> Component.translatable(KEY + "glm.inspect.truncated", profile.truncations().toString()), false);
        }
    }

    private static String scopeSummary(TableScope scope) {
        return switch (scope) {
            case TableScope.Unrestricted ignored -> "*";
            case TableScope.ExactTables exact ->
                    exact.ids().stream().map(ResourceLocation::toString).sorted().toList().toString();
            case TableScope.PrefixTables prefixes ->
                    prefixes.prefixes().stream().map(Object::toString).sorted().toList().toString();
            case TableScope.Union union ->
                    union.exact().ids().stream().map(ResourceLocation::toString).sorted().toList()
                            + " + " + union.prefixes().prefixes().stream().map(Object::toString).sorted().toList();
        };
    }

    private static int exportDraft(CommandSourceStack source, ResourceLocation identifier) {
        var draft = Services.PLATFORM.lootModifierDraft(source.getServer(), identifier);
        if (draft == null) {
            source.sendFailure(Component.translatable(KEY + "glm.export.empty", identifier.toString()));
            return 0;
        }
        try {
            var file = LootModifierDraftExporter.write(Services.PLATFORM.getGameDir(), draft,
                    ArchaeologyJournalServerCatalog.discoveredEdges());
            source.sendSuccess(() -> Component.translatable(KEY + "glm.export.saved", file.toString()), true);
            return 1;
        } catch (IOException failure) {
            source.sendFailure(Component.translatable(KEY + "glm.export.failed", failure.getMessage()));
            return 0;
        }
    }
}
