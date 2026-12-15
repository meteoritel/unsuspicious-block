package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.ScenarioResult;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationTicket;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.network.journal.CatalogSimulationDelivery;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload.Calculate;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload.Close;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload.Watch;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload.Reason;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncPersonalScenarioPayload;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.List;

/** 服务端线程独占，每条连接最多跟踪一个可见调用，只缓存当前修订的终态。 */
public final class PersonalLootSessions {
    private static final int RECHECK_TICKS = 40;
    private static final Map<ServerGamePacketListenerImpl, Session> ACTIVE = new IdentityHashMap<>();
    // 使用进程内唯一修订，工作队列无需保存连接对象，也不会合并重连前的请求。
    private static long nextRevision;

    private PersonalLootSessions() {}

    /** 先验证调用可见性和公开输入，客户端没有提供个人数值的入口。 */
    public static void handle(ServerPlayer player, RequestPersonalScenarioPayload payload) {
        if (!Services.NETWORK.supportsJournal(player)) {
            return;
        }
        var session = ACTIVE.get(player.connection);
        switch (payload.command()) {
            case Close(var subscription) -> {
                if (session != null && session.subscription == subscription) {
                    forget(player);
                }
            }
            case Watch watch -> watch(player, watch);
            case Calculate(var requestId, var revision) -> {
                if (session != null && authorize(player, session.ref, session.plan.input(), revision)) {
                    session.calculate(player, requestId);
                }
            }
        }
    }

    private static void watch(ServerPlayer player, Watch watch) {
        forget(player);
        var choice = watch.selection();
        var bound = ArchaeologyJournalServerCatalog.simulationContext(player, choice.ref());
        if (bound == null || bound.rules().personal().isEmpty()) {
            return;
        }
        SimulationInput input;
        try {
            input = choice.input();
        } catch (IllegalArgumentException invalid) {
            return;
        }
        var resolved = bound.constraints().resolve(input.enabledConditions(), input.disabledMods(),
                input.params(), input.environment());
        if (resolved.isEmpty()) {
            return;
        }
        var plan = bound.personalPlan(resolved.get());
        var relevant = plan.modifiers().stream().filter(rule -> rule.personal() != null
                && rule.personal().scope().includes(plan.modifierTable())
                && plan.host().playerRole(rule.personal().equipment().role()) != null).count();
        if (relevant == 0 || relevant > SyncPersonalScenarioPayload.MAX_ENTRIES) {
            return;
        }
        var session = new Session(watch.subscription(), choice.ref(), plan);
        ACTIVE.put(player.connection, session);
        session.refresh(player);
    }

    /** 饰品回调可能早于属性生效，仅读取连接身份并合并脏标记。 */
    public static void equipmentChanged(LivingEntity entity) {
        if (entity instanceof ServerPlayer player) {
            var session = ACTIVE.get(player.connection);
            if (session != null) {
                session.dirty = true;
            }
        }
    }

    /** 只在打开相关调用的连接上检查维度、装备事件及无事件的状态令牌。 */
    public static void tick(MinecraftServer server) {
        var iterator = ACTIVE.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var player = entry.getKey().player;
            var session = entry.getValue();
            if (!session.dirty && session.dimension == player.level().dimension()
                    && server.getTickCount() - session.lastCheck < RECHECK_TICKS) {
                continue;
            }
            if (ArchaeologyJournalServerCatalog.simulationContext(player, session.ref) == null) {
                session.revoke(player);
                iterator.remove();
            } else {
                session.refresh(player);
            }
        }
    }

    static boolean authorize(ServerPlayer player, LootInvocationRef ref, SimulationInput input, long revision) {
        var session = ACTIVE.get(player.connection);
        if (session == null || session.revision != revision || !session.ref.equals(ref)
                || !session.plan.input().equals(input)
                || ArchaeologyJournalServerCatalog.simulationContext(player, ref) == null) {
            return false;
        }
        session.refresh(player);
        return session.revision == revision && !session.snapshot.effects().isEmpty();
    }

    /** 投递时只接受本连接刚刚核验的修订。预览和终态共用该边界。 */
    public static boolean current(ServerPlayer player, ScenarioResult result) {
        var session = ACTIVE.get(player.connection);
        return session != null && session.revision == result.personalRevision()
                && session.ref.equals(result.ref()) && session.plan.input().key().equals(result.inputKey());
    }

    static void remember(ServerPlayer player, ScenarioResult result) {
        ACTIVE.get(player.connection).cached = result;
    }

    /** 离开界面或断开连接后撤销所有未交付的个人请求。 */
    public static void forget(ServerPlayer player) {
        ACTIVE.remove(player.connection);
    }

    /** 目录退役或服务端停止时释放连接和计划。 */
    public static void clear() {
        ACTIVE.clear();
    }

    private static final class Session {
        private final long subscription;
        private final LootInvocationRef ref;
        private final LootInvocationPlan plan;
        private ResourceKey<Level> dimension;
        private PersonalLootSnapshot snapshot;
        private long revision;
        private int lastCheck;
        private boolean dirty;
        private @Nullable ScenarioResult cached;

        private Session(long subscription, LootInvocationRef ref, LootInvocationPlan plan) {
            this.subscription = subscription;
            this.ref = ref;
            this.plan = plan;
        }

        private void refresh(ServerPlayer player) {
            lastCheck = player.server.getTickCount();
            dirty = false;
            var currentDimension = player.level().dimension();
            var prior = dimension == currentDimension ? snapshot : null;
            dimension = currentDimension;
            var next = PersonalLootSnapshot.capture(player, ref, plan, prior);
            if (snapshot != null && snapshot.digest().equals(next.digest())) {
                return;
            }
            boolean visible = snapshot != null && !snapshot.entries().isEmpty();
            snapshot = next;
            revision = ++nextRevision;
            cached = null;
            if (visible || !next.entries().isEmpty()) {
                Services.NETWORK.sendToPlayer(player, new SyncPersonalScenarioPayload(subscription, ref,
                        plan.input().key(), revision, next.digest(), next.entries()));
            }
        }

        private void revoke(ServerPlayer player) {
            if (!snapshot.entries().isEmpty()) {
                Services.NETWORK.sendToPlayer(player, new SyncPersonalScenarioPayload(subscription, ref,
                        plan.input().key(), ++nextRevision, "", List.of()));
            }
        }

        private void calculate(ServerPlayer player, long requestId) {
            if (cached != null) {
                CatalogSimulationDelivery.deliverSimulation(player, cached, requestId, null);
                return;
            }
            var ticket = new SimulationTicket(requestId, ref);
            var outcome = ArchaeologyJournalServerCatalog.enqueuePersonal(player, ticket, plan.input(),
                    revision, snapshot.effects());
            if (outcome != ArchaeologyJournalServerCatalog.OnDemandOutcome.QUEUED) {
                var reason = switch (outcome) {
                    case REJECTED_QUEUE_FULL -> Reason.QUEUE_FULL;
                    case PLAYER_LIMIT -> Reason.PLAYER_LIMIT;
                    case STALE_HASH -> Reason.STALE_HASH;
                    default -> Reason.SIMULATION_FAILED;
                };
                Services.NETWORK.sendToPlayer(player, new ScenarioRequestRejectedPayload(requestId, ref,
                        plan.input().key(), ArchaeologyJournalServerCatalog.currentGenerationId(), reason));
            }
        }
    }
}
