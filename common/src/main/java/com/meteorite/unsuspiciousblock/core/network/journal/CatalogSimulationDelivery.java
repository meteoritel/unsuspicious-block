package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.ScenarioResult;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.SubmissionOutcome;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.SubmissionResult;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression.SizeLimitException;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload.Reason;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioResultPayload;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** 同步与异步模拟结果共用的传输入口。 */
public final class CatalogSimulationDelivery {
    private CatalogSimulationDelivery() {}

    static void deliverSimulation(ServerPlayer player, ScenarioResult result, long requestId, @Nullable Descriptor descriptor) {
        if (!deliverResult(player, result, requestId, true, descriptor, new HashMap<>())) {
            reject(player, result, requestId);
        }
    }

    /** 缓存命中的回执以成功交付完整测量为条件。 */
    static boolean deliverCached(ServerPlayer player, ScenarioResult result, long requestId) {
        return deliverResult(player, result, requestId, false, null, new HashMap<>());
    }

    /** 同输入的实机新证据使用独立于请求票据的增量。 */
    public static void deliverObservation(ServerPlayer player, ScenarioResult result) {
        deliverResult(player, result, SyncScenarioResultPayload.OBSERVATION_UPDATE, false, null, new HashMap<>());
    }

    private static boolean deliverResult(ServerPlayer player, ScenarioResult result, long requestId, boolean simulation,
                                         @Nullable Descriptor descriptor,
                                         Map<ScenarioMeasurementDelta, Optional<byte[]>> encoded) {
        var visible = descriptor == null ? ArchaeologyJournalServerCatalog.describe(player, result.ref()) : descriptor;
        if (visible == null) return false;
        var delta = result.delta().visibleCalls(visible);
        var wire = encoded.computeIfAbsent(delta, value -> encode(player, result, value));
        if (wire.isEmpty()) return false;
        Services.NETWORK.sendToPlayer(player, new SyncScenarioResultPayload(requestId, simulation,
                result.ref(), result.inputKey(), wire.get()));
        if (Constants.LOOT_PROFILE_ENABLED) {
            Constants.LOG.info("{}Loot scenario delivery: table={} generation={} request={} simulation={} status={} bytes={}",
                    Constants.LOG_TAG, result.ref().address().tableId(), result.ref().generation(), requestId, simulation,
                    delta.evaluationStatus(), wire.get().length);
        }
        return true;
    }

    private static Optional<byte[]> encode(ServerPlayer player, ScenarioResult result, ScenarioMeasurementDelta delta) {
        try {
            return Optional.of(SyncScenarioResultPayload.encodeMeasurement(result.ref(), delta, player.registryAccess()));
        } catch (SizeLimitException exception) {
            Constants.LOG.warn("{}Archaeology scenario measurement exceeds the encoding capacity: ref={}",
                    Constants.LOG_TAG, result.ref(), exception);
            return Optional.empty();
        }
    }

    private static void reject(ServerPlayer player, ScenarioResult result, long requestId) {
        Services.NETWORK.sendToPlayer(player, new ScenarioRequestRejectedPayload(
                requestId, result.ref(), result.inputKey(),
                ArchaeologyJournalServerCatalog.currentGenerationId(), Reason.SIMULATION_FAILED));
    }

    /** 向仍在线的请求者交付结果，共享基准由目录直接发布。 */
    public static void deliver(MinecraftServer server, SubmissionResult result) {
        Map<ScenarioMeasurementDelta, Optional<byte[]>> encoded = new HashMap<>();
        for (var entry : result.requesters().entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) continue;
            var ticket = entry.getValue();
            switch (result.outcome()) {
                case COMMITTED -> {
                    var scenario = Objects.requireNonNull(result.scenario());
                    if (!deliverResult(player, scenario, ticket.requestId(), true, null, encoded)) {
                        reject(player, scenario, ticket.requestId());
                    }
                }
                case FAILED, STALE -> Services.NETWORK.sendToPlayer(player, new ScenarioRequestRejectedPayload(
                        ticket.requestId(), ticket.ref(), result.inputKey(),
                        ArchaeologyJournalServerCatalog.currentGenerationId(), result.outcome() == SubmissionOutcome.STALE
                        ? Reason.STALE_HASH : Reason.SIMULATION_FAILED));
                case DUPLICATE, NO_WAITERS -> {
                }
            }
        }
    }
}
