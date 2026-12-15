package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.core.journal.catalog.PersonalLootSessions;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.ScenarioResult;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.SubmissionOutcome;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.SubmissionResult;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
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
import java.util.UUID;

/** 同步与异步模拟结果共用的传输入口。 */
public final class CatalogSimulationDelivery {
    private CatalogSimulationDelivery() {}

    /** 已成功下发给玩家的 PENDING 预览快照，供终态零差异时跳过重复编码。 */
    public record DeliveredPreview(long requestId, ScenarioMeasurementDelta delta) {}

    /** 交付同一连接当前修订的缓存或即时测量。 */
    public static void deliverSimulation(ServerPlayer player, ScenarioResult result, long requestId, @Nullable Descriptor descriptor) {
        if (deliverResult(player, result, requestId, true, descriptor, null, new HashMap<>(), 0L) == null) {
            reject(player, result, requestId);
        }
    }

    /** 缓存命中的回执以成功交付完整测量为条件。 */
    static boolean deliverCached(ServerPlayer player, ScenarioResult result, long requestId) {
        return deliverResult(player, result, requestId, false, null, null, new HashMap<>(), 0L) != null;
    }

    /** 同输入的实机新证据使用独立于请求票据的增量。 */
    public static void deliverObservation(ServerPlayer player, ScenarioResult result) {
        deliverObservation(player, result, 0L);
    }

    /** 同输入的实机新证据使用独立于请求票据的增量，并可附带触发抽取的 traceId。 */
    public static void deliverObservation(ServerPlayer player, ScenarioResult result, long traceId) {
        deliverResult(player, result, SyncScenarioResultPayload.OBSERVATION_UPDATE,
                false, null, null, new HashMap<>(), traceId);
    }

    private static @Nullable ScenarioMeasurementDelta deliverResult(
            ServerPlayer player, ScenarioResult result, long requestId, boolean simulation,
            @Nullable Descriptor descriptor, @Nullable DeliveredPreview previousPreview,
            Map<ScenarioMeasurementDelta, Optional<byte[]>> encoded, long traceId) {
        if (result.personalRevision() != 0 && !PersonalLootSessions.current(player, result)) {
            return null;
        }
        boolean observation = !simulation && requestId == SyncScenarioResultPayload.OBSERVATION_UPDATE;
        var visible = descriptor == null ? ArchaeologyJournalServerCatalog.describe(player, result.ref()) : descriptor;
        if (visible == null) {
            if (observation && Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Server observation skipped: trace={} ref={} input={} player={} reason=not_visible",
                        Constants.LOG_TAG, traceId, result.ref(), result.inputKey(), player.getUUID());
            }
            return null;
        }
        var delta = result.delta().visibleCalls(visible);
        if (simulation && previousPreview != null
                && previousPreview.requestId() == requestId
                && delta.evaluationStatus() == EvaluationStatus.COMPLETE
                && delta.hasSameContent(previousPreview.delta())) {
            Services.NETWORK.sendToPlayer(player,
                    SyncScenarioResultPayload.confirmPreview(requestId, result.ref(), result.inputKey(), result.personalRevision()));
            if (Constants.LOOT_PROFILE_ENABLED) {
                Constants.LOG.info("{}Loot scenario delivery: table={} generation={} request={} simulation=true status={} bytes=0",
                        Constants.LOG_TAG, result.ref().address().tableId(), result.ref().generation(), requestId,
                        delta.evaluationStatus());
            }
            return delta;
        }
        var wire = encoded.computeIfAbsent(delta, value -> encode(player, result, value));
        if (wire.isEmpty()) return null;
        Services.NETWORK.sendToPlayer(player, new SyncScenarioResultPayload(requestId, simulation,
                result.ref(), result.inputKey(), result.personalRevision(), wire.get()));
        if (observation && Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Server observation delivered: trace={} table={} generation={} input={} player={} bytes={}",
                    Constants.LOG_TAG, traceId, result.ref().address().tableId(), result.ref().generation(),
                    result.inputKey(), player.getUUID(), wire.get().length);
        } else if (Constants.LOOT_PROFILE_ENABLED) {
            Constants.LOG.info("{}Loot scenario delivery: table={} generation={} request={} simulation={} status={} bytes={}",
                    Constants.LOG_TAG, result.ref().address().tableId(), result.ref().generation(), requestId, simulation,
                    delta.evaluationStatus(), wire.get().length);
        }
        return delta;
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

    /** 向仍在线的请求者交付 PENDING 预览，并返回每位玩家实际收到的预览快照。 */
    public static Map<UUID, DeliveredPreview> deliverPreview(MinecraftServer server, SubmissionResult result) {
        Map<UUID, DeliveredPreview> delivered = new HashMap<>();
        Map<ScenarioMeasurementDelta, Optional<byte[]>> encoded = new HashMap<>();
        for (var entry : result.requesters().entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) continue;
            var ticket = entry.getValue();
            switch (result.outcome()) {
                case COMMITTED -> {
                    var scenario = Objects.requireNonNull(result.scenario());
                    var sent = deliverResult(player, scenario, ticket.requestId(), true, null, null, encoded, 0L);
                    if (sent == null) {
                        reject(player, scenario, ticket.requestId());
                    } else if (sent.evaluationStatus() == EvaluationStatus.PENDING) {
                        delivered.put(entry.getKey(), new DeliveredPreview(ticket.requestId(), sent));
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
        return delivered;
    }

    /** 向仍在线的请求者交付结果，共享基准由目录直接发布。 */
    public static void deliver(MinecraftServer server, SubmissionResult result) {
        deliver(server, result, Map.of());
    }

    /** 向仍在线的请求者交付终态结果；与已下发预览内容一致时跳过重复编码与全量正文。 */
    public static void deliver(MinecraftServer server, SubmissionResult result,
                               Map<UUID, DeliveredPreview> deliveredPreviews) {
        Map<ScenarioMeasurementDelta, Optional<byte[]>> encoded = new HashMap<>();
        for (var entry : result.requesters().entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) continue;
            var ticket = entry.getValue();
            switch (result.outcome()) {
                case COMMITTED -> {
                    var scenario = Objects.requireNonNull(result.scenario());
                    var preview = deliveredPreviews.get(entry.getKey());
                    if (deliverResult(player, scenario, ticket.requestId(), true, null, preview, encoded, 0L) == null) {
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
