package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.journal.sync.ArchaeologyJournalLogSyncSessionHolder;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestJournalStateFullPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

/** 发布个人进度基线和实际更新的表，发布顺序随连接延续。 */
public final class JournalStateHandler {
    private JournalStateHandler() {}

    /** 受理脏表作为一个进度修订。 */
    public static void syncState(ServerPlayer player) {
        if (!Services.NETWORK.supportsJournal(player) || !(player instanceof ArchaeologyJournalStateHolder holder)
                || !(player instanceof ArchaeologyJournalLogSyncSessionHolder sessions)) return;
        ArchaeologyJournalState state = holder.unsuspiciousblock$getArchaeologyJournalState();
        Set<ResourceLocation> dirty = state.drainDirtyTables();
        if (dirty.isEmpty()) return;
        ArchaeologyJournalServerCatalog.registerPrewarm(player, dirty, true);
        var session = sessions.unsuspiciousblock$getArchaeologyJournalLogSyncSession();
        Kind kind = Kind.PROGRESS_CHANGE;
        long revision = state.getRevision();
        long ticket = session.progressTickets().latest();
        byte[] wire = JournalPersonalCodec.encode(kind, revision, ticket,
                buf -> JournalPersonalCodec.writeProgress(buf, state, dirty));
        session.progress().offer(kind, revision, ticket, wire);
        logPrepared(kind, player, revision, ticket, dirty.size(), wire, dirty);
    }

    /** 登录、破坏性更新及恢复均以当前修订覆盖既有队列。 */
    public static void syncStateFull(ServerPlayer player) {
        if (!Services.NETWORK.supportsJournal(player) || !(player instanceof ArchaeologyJournalStateHolder holder)
                || !(player instanceof ArchaeologyJournalLogSyncSessionHolder sessions)) return;
        ArchaeologyJournalState state = holder.unsuspiciousblock$getArchaeologyJournalState();
        var session = sessions.unsuspiciousblock$getArchaeologyJournalLogSyncSession();
        state.drainDirtyTables();
        ArchaeologyJournalServerCatalog.registerPrewarm(player, state.getTables().keySet(), false);
        Kind kind = Kind.PROGRESS_BASELINE;
        long revision = state.getRevision();
        long ticket = session.progressTickets().latest();
        session.progress().clear();
        byte[] wire = JournalPersonalCodec.encode(kind, revision, ticket,
                buf -> JournalPersonalCodec.writeProgress(buf, state, state.getTables().keySet()));
        session.progress().offer(kind, revision, ticket, wire);
        logPrepared(kind, player, revision, ticket, state.getTables().size(), wire, null);
    }

    private static void logPrepared(Kind kind, ServerPlayer player, long revision, long ticket,
                                    int tables, byte @Nullable [] wire, @Nullable Set<ResourceLocation> tableIds) {
        if (!Constants.LOOT_TRACE_ENABLED) return;
        String status = wire == null ? "encode_overflow" : "ok";
        int bytes = wire == null ? -1 : wire.length;
        if (tableIds == null) {
            Constants.LOG.info("{}Server progress prepared: kind={} player={} revision={} ticket={} tables={} bytes={} status={}",
                    Constants.LOG_TAG, kind, player.getUUID(), revision, ticket, tables, bytes, status);
        } else {
            Constants.LOG.info("{}Server progress prepared: kind={} player={} revision={} ticket={} tables={} bytes={} status={} table_ids={}",
                    Constants.LOG_TAG, kind, player.getUUID(), revision, ticket, tables, bytes, status, tableIds);
        }
    }

    /** 新票据的全量响应覆盖在途旧数据。 */
    public static void handleRequestFull(ServerPlayer player, RequestJournalStateFullPayload request) {
        if (player instanceof ArchaeologyJournalLogSyncSessionHolder holders
                && holders.unsuspiciousblock$getArchaeologyJournalLogSyncSession().progressTickets().advance(request.ticket())) {
            syncStateFull(player);
        }
    }

    /** 重生后继承旧队列并交付尚未发布的变化。 */
    public static void tick(ServerPlayer player) {
        if (player instanceof ArchaeologyJournalLogSyncSessionHolder holders) {
            syncState(player);
            holders.unsuspiciousblock$getArchaeologyJournalLogSyncSession().progress().tick(player);
        }
    }
}
