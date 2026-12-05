package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.OnDemandResult;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestLootInvocationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootInvocationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioCachePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioSimulationPayload;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationTicket;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioCachePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioCachePayload.CacheOutcome;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/**
 * 按需模拟请求与缓存查询的服务端处理。
 */
public final class ScenarioSimulationHandler {
    private static final long CACHE_COOLDOWN_MS = 100;
    private static final Map<ServerPlayer, Long> CACHE_REQUESTS = new WeakHashMap<>();

    private ScenarioSimulationHandler() {
    }

    /** 先下发签发说明，再用同一票据交付首开测量。 */
    public static void handleInvocation(ServerPlayer player, RequestLootInvocationPayload payload) {
        var initial = payload.initialScenario();
        if (initial == null) {
            replyInvocation(player, payload, ArchaeologyJournalServerCatalog.describe(player, payload.ref()), null);
            return;
        }
        SimulationInput preferred;
        try {
            preferred = initial.preference() == null ? null : initial.preference().input();
        } catch (IllegalArgumentException exception) {
            replyInvocation(player, payload, ArchaeologyJournalServerCatalog.describe(player, payload.ref()), null);
            return;
        }
        var ticket = new SimulationTicket(payload.requestId(), payload.ref());
        var opening = ArchaeologyJournalServerCatalog.openInvocation(player, ticket, preferred);
        if (opening == null) {
            replyInvocation(player, payload, null, null);
            return;
        }
        var result = opening.result();
        replyInvocation(player, payload, opening.descriptor(), result == null ? null : Objects.requireNonNull(result.input()).key());
        if (result != null) deliverRequestResult(player, ticket, result, opening.descriptor());
    }

    private static void replyInvocation(ServerPlayer player, RequestLootInvocationPayload payload,
                                        @Nullable Descriptor descriptor, @Nullable String inputKey) {
        Services.NETWORK.sendToPlayer(player, new SyncLootInvocationPayload(payload.requestId(), payload.ref(), descriptor, inputKey));
    }

    /**
     * 处理客户端的只读缓存状态查询；命中且请求拉取时附带下发完整单表结果。
     */
    public static void handleCache(ServerPlayer player, RequestScenarioCachePayload payload) {
        var request = payload.selection();
        ScenarioParams params;
        try {
            params = new ScenarioParams(request.luck(), request.toolId(), request.toolEnchantments());
        } catch (IllegalArgumentException exception) {
            replyCache(player, payload, "", CacheOutcome.REJECTED_INPUT);
            return;
        }
        long now = System.currentTimeMillis();
        Long last = CACHE_REQUESTS.put(player, now);
        if (last != null && now - last < CACHE_COOLDOWN_MS) {
            replyCache(player, payload, "", CacheOutcome.BUSY);
            return;
        }
        if (request.ref().generation() != ArchaeologyJournalServerCatalog.currentGenerationId()) {
            replyCache(player, payload, "", CacheOutcome.STALE_HASH);
            return;
        }
        var status = ArchaeologyJournalServerCatalog.cachedStatus(player, request.ref(), request.enabledConditions(), request.disabledMods(), params, request.environment(), payload.fetchSelected());
        if (status.selected() != null) {
            CatalogSimulationDelivery.deliverCached(player, status.selected(), payload.requestId());
        }
        replyCache(player, payload, status.inputKey(), status.outcome());
    }

    private static void replyCache(ServerPlayer player, RequestScenarioCachePayload payload, String inputKey, CacheOutcome outcome) {
        var request = payload.selection();
        Services.NETWORK.sendToPlayer(player, new SyncScenarioCachePayload(payload.requestId(), request.ref(), inputKey, outcome));
    }

    /**
     * 处理一次按需模拟请求（在服务端主线程调用）。
     */
    public static void handleRequest(ServerPlayer player, RequestScenarioSimulationPayload payload) {
        var request = payload.selection();
        var ticket = new SimulationTicket(payload.requestId(), request.ref());
        if (request.ref().generation() != ArchaeologyJournalServerCatalog.currentGenerationId()) {
            reject(player, ticket, "", ScenarioRequestRejectedPayload.Reason.STALE_HASH);
            return;
        }

        ScenarioParams params;
        try {
            params = new ScenarioParams(request.luck(), request.toolId(),
                    request.toolEnchantments());
        } catch (IllegalArgumentException exception) {
            Constants.LOG.debug(Constants.LOG_TAG + "Rejected invalid loot simulation parameters for {}: {}",
                    player.getGameProfile().getName(), exception.getMessage());
            reject(player, ticket, "", ScenarioRequestRejectedPayload.Reason.REJECTED_INPUT);
            return;
        }

        ArchaeologyJournalServerCatalog.OnDemandResult result =
                ArchaeologyJournalServerCatalog.requestSimulation(player, request.ref(), request.enabledConditions(), request.disabledMods(), params, request.environment(),
                        ticket);
        deliverRequestResult(player, ticket, result, null);
    }

    private static void deliverRequestResult(ServerPlayer player, SimulationTicket ticket, OnDemandResult result,
                                             @Nullable Descriptor descriptor) {
        String inputKey = result.input() == null ? "" : result.input().key();
        switch (result.outcome()) {
            case QUEUED -> {
            }
            case CACHE_HIT -> CatalogSimulationDelivery.deliverSimulation(
                    player, Objects.requireNonNull(result.scenario()), ticket.requestId(), descriptor);
            case UNKNOWN_TABLE -> reject(player, ticket, inputKey,
                    ScenarioRequestRejectedPayload.Reason.UNKNOWN_TABLE);
            case STALE_HASH -> reject(player, ticket, inputKey,
                    ScenarioRequestRejectedPayload.Reason.STALE_HASH);
            case REJECTED_INPUT -> reject(player, ticket, inputKey,
                    ScenarioRequestRejectedPayload.Reason.REJECTED_INPUT);
            case REJECTED_QUEUE_FULL -> reject(player, ticket, inputKey,
                    ScenarioRequestRejectedPayload.Reason.QUEUE_FULL);
            case PLAYER_LIMIT -> reject(player, ticket, inputKey,
                    ScenarioRequestRejectedPayload.Reason.PLAYER_LIMIT);
            case SIMULATION_FAILED -> reject(player, ticket, inputKey,
                    ScenarioRequestRejectedPayload.Reason.SIMULATION_FAILED);
        }
    }

    private static void reject(ServerPlayer player, SimulationTicket ticket,
                               String inputKey, ScenarioRequestRejectedPayload.Reason reason) {
        Services.NETWORK.sendToPlayer(player, new ScenarioRequestRejectedPayload(
                ticket.requestId(), ticket.ref(), inputKey,
                ArchaeologyJournalServerCatalog.currentGenerationId(), reason));
    }
}
