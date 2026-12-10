package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.ScenarioResult;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.SubmissionResult;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioResultPayload;

import java.util.Objects;

import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

/**
 * 同步与异步模拟结果共用的传输 adapter。
 */
public final class CatalogSimulationDelivery {
    private CatalogSimulationDelivery() {
    }

    /** 按请求票据交付测量，使即时命中与异步完成走同一消费路径。 */
    public static void deliverSimulation(ServerPlayer player, ScenarioResult result, long requestId) {
        deliverSimulation(player, result, requestId, null);
    }

    static void deliverSimulation(ServerPlayer player, ScenarioResult result, long requestId, @Nullable Descriptor descriptor) {
        deliverResult(player, result, requestId, true, descriptor);
    }

    /** 将缓存状态查询附带的测量交给当前选中的场景。 */
    public static void deliverCached(ServerPlayer player, ScenarioResult result, long requestId) {
        deliverResult(player, result, requestId, false, null);
    }

    private static void deliverResult(ServerPlayer player, ScenarioResult result, long requestId, boolean simulation,
                                      @Nullable Descriptor descriptor) {
        var visible = descriptor == null ? ArchaeologyJournalServerCatalog.describe(player, result.ref()) : descriptor;
        if (visible != null) {
            Services.NETWORK.sendToPlayer(player, new SyncScenarioResultPayload(requestId, simulation,
                    result.ref(), result.inputKey(), result.delta().visibleCalls(visible)));
        }
    }

    /** 同输入的实机新证据使用独立于请求票据的增量。 */
    public static void deliverObservation(ServerPlayer player, ScenarioResult result) {
        deliverResult(player, result, SyncScenarioResultPayload.OBSERVATION_UPDATE, false, null);
    }

    /** 向仍在线的请求者交付结果，共享基准由目录直接发布。 */
    public static void deliver(MinecraftServer server, SubmissionResult result) {
        for (var entry : result.requesters().entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) continue;
            var ticket = entry.getValue();
            switch (result.outcome()) {
                case COMMITTED ->
                        deliverSimulation(player, Objects.requireNonNull(result.scenario()), ticket.requestId());
                case FAILED, STALE -> Services.NETWORK.sendToPlayer(player, new ScenarioRequestRejectedPayload(
                        ticket.requestId(), ticket.ref(), result.inputKey(),
                        ArchaeologyJournalServerCatalog.currentGenerationId(), result.outcome()
                        == ArchaeologyJournalServerCatalog.SubmissionOutcome.STALE
                        ? ScenarioRequestRejectedPayload.Reason.STALE_HASH : ScenarioRequestRejectedPayload.Reason.SIMULATION_FAILED));
                case DUPLICATE, NO_WAITERS -> {
                }
            }
        }
    }

}
