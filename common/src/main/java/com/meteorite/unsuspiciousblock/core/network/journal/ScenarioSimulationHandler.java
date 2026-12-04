package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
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

    /** 读取仅对当前玩家可用的当代调用说明。 */
    public static void handleInvocation(ServerPlayer player, RequestLootInvocationPayload payload) {
        Services.NETWORK.sendToPlayer(player, new SyncLootInvocationPayload(payload.requestId(), payload.ref(),
                ArchaeologyJournalServerCatalog.describe(player, payload.ref())));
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
        if (request.ref().generation() != ArchaeologyJournalServerCatalog.currentGenerationId()) {
            reject(player, payload, "", ScenarioRequestRejectedPayload.Reason.STALE_HASH);
            return;
        }

        ScenarioParams params;
        try {
            params = new ScenarioParams(request.luck(), request.toolId(),
                    request.toolEnchantments());
        } catch (IllegalArgumentException exception) {
            Constants.LOG.debug(Constants.LOG_TAG + "Rejected invalid loot simulation parameters for {}: {}",
                    player.getGameProfile().getName(), exception.getMessage());
            reject(player, payload, "", ScenarioRequestRejectedPayload.Reason.REJECTED_INPUT);
            return;
        }

        ArchaeologyJournalServerCatalog.OnDemandResult result =
                ArchaeologyJournalServerCatalog.requestSimulation(player, request.ref(), request.enabledConditions(), request.disabledMods(), params, request.environment(),
                        new SimulationTicket(payload.requestId(), request.ref()));
        String inputKey = result.input() == null ? "" : result.input().key();
        switch (result.outcome()) {
            case QUEUED -> {
            }
            case CACHE_HIT -> CatalogSimulationDelivery.deliverSimulation(
                    player, Objects.requireNonNull(result.scenario()), payload.requestId());
            case UNKNOWN_TABLE -> reject(player, payload, inputKey,
                    ScenarioRequestRejectedPayload.Reason.UNKNOWN_TABLE);
            case STALE_HASH -> reject(player, payload, inputKey,
                    ScenarioRequestRejectedPayload.Reason.STALE_HASH);
            case REJECTED_INPUT -> reject(player, payload, inputKey,
                    ScenarioRequestRejectedPayload.Reason.REJECTED_INPUT);
            case REJECTED_QUEUE_FULL -> reject(player, payload, inputKey,
                    ScenarioRequestRejectedPayload.Reason.QUEUE_FULL);
            case PLAYER_LIMIT -> reject(player, payload, inputKey,
                    ScenarioRequestRejectedPayload.Reason.PLAYER_LIMIT);
            case SIMULATION_FAILED -> reject(player, payload, inputKey,
                    ScenarioRequestRejectedPayload.Reason.SIMULATION_FAILED);
        }
    }

    private static void reject(ServerPlayer player, RequestScenarioSimulationPayload payload,
                               String inputKey, ScenarioRequestRejectedPayload.Reason reason) {
        var request = payload.selection();
        Services.NETWORK.sendToPlayer(player, new ScenarioRequestRejectedPayload(
                payload.requestId(), request.ref(), inputKey,
                ArchaeologyJournalServerCatalog.currentGenerationId(), reason));
    }
}
