package com.meteorite.unsuspiciousblock.core.journal.tracking.event;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.tracking.ArchaeologyChallengeChecker;
import com.meteorite.unsuspiciousblock.core.journal.tracking.ArchaeologyLootRuntimeTracker;
import com.meteorite.unsuspiciousblock.core.journal.tracking.JournalCompletionRewardChecker;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalLogHandler;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootSession;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.LootSettlementTarget;
import com.meteorite.unsuspiciousblock.core.journal.tracking.settlement.PendingTarget;

/**
 * 聚合战利品提交的命名结算链。
 */
public final class LootTrackingBootstrap {
    enum Step { UNLOCK, FIRST_UNLOCK, SETTLE, CHALLENGE, COMPLETION_REWARD }

    private LootTrackingBootstrap() {
    }

    /** 标记已公开扩展的 common 初始化位置；内建流程无需初始化。 */
    public static synchronized void registerListeners() {
        LegacyLootSubscriptions.markCommonInitialization();
    }

    static void run(LootDiscoveredEvent event) {
        var extensions = LegacyLootSubscriptions.dispatch(event);
        extensions.before(Step.UNLOCK);
        LootTrackingEvents.runStep(event, "unlock", () -> onUnlock(event));
        extensions.before(Step.FIRST_UNLOCK);
        LootTrackingEvents.runStep(event, "first-unlock", () -> onRecordFirstUnlock(event));
        extensions.before(Step.SETTLE);
        LootTrackingEvents.runStep(event, "settle", () -> onSettle(event));
        extensions.before(Step.CHALLENGE);
        LootTrackingEvents.runStep(event, "challenge", () -> onCheckChallenge(event));
        extensions.before(Step.COMPLETION_REWARD);
        LootTrackingEvents.runStep(event, "completion-reward", () -> onCheckCompletionReward(event));
        extensions.finish();
    }

    // 一次性应用本会话中每个表对应的发现物品
    private static void onUnlock(LootDiscoveredEvent event) {
        ArchaeologyLootRuntimeTracker.unlockSession(
                event.commit(), event.settlementTarget() instanceof LootSettlementTarget.Immediate);
    }

    // 首次发现元数据只记录一次并锚定根表
    private static void onRecordFirstUnlock(LootDiscoveredEvent event) {
        LootSession.Commit commit = event.commit();
        var context = commit.rootContext();
        JournalLogHandler.recordFirstUnlock(
                context.player(), context.rootTableId(), context.lootSource(),
                context.gameTime(), context.dayTime());
    }

    // 由策略决定立即写入最终日志或回传待定日志
    private static void onSettle(LootDiscoveredEvent event) {
        switch (event.settlementTarget()) {
            case LootSettlementTarget.Immediate ignored -> {
                ArchaeologyLootRuntimeTracker.recordCompletedSession(event.commit());
                if (Constants.LOOT_TRACE_ENABLED && !event.commit().finalItemCounts().isEmpty()) {
                    var context = event.commit().rootContext();
                    Constants.LOG.info("{}Loot settled immediately: trace={} table={} source={} player={} signatures={}",
                            Constants.LOG_TAG, context.traceId(), context.rootTableId(), context.lootSource(),
                            context.player().getUUID(), event.commit().finalItemCounts().size());
                }
            }
            case LootSettlementTarget.Deferred deferred -> {
                var entry = ArchaeologyLootRuntimeTracker.createPendingEntry(event.commit());
                deferred.pending().stage(event.commit(), entry);
                if (Constants.LOOT_TRACE_ENABLED && entry != null) {
                    var context = event.commit().rootContext();
                    String host = switch (deferred.pending()) {
                        case PendingTarget.Brush ignored -> "brush";
                        case PendingTarget.TrackedContainer ignored -> "container";
                        case PendingTarget.Inventory ignored -> null;
                    };
                    if (host != null) {
                        Constants.LOG.info("{}Pending loot staged: trace={} pending={} host={} table={} pos={} signatures={}",
                                Constants.LOG_TAG, context.traceId(), entry.entryId(), host, context.rootTableId(),
                                context.pos(), event.commit().finalItemCounts().size());
                    }
                }
            }
        }
    }

    private static void onCheckChallenge(LootDiscoveredEvent event) {
        ArchaeologyChallengeChecker.checkAndGrant(event.commit().rootContext().player(), event.state());
    }

    private static void onCheckCompletionReward(LootDiscoveredEvent event) {
        JournalCompletionRewardChecker.checkAndReward(
                event.commit().rootContext().player(), event.state(), event.commit().tableStack());
    }
}
