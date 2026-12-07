package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogReadSnapshot;
import com.meteorite.unsuspiciousblock.core.journal.sync.ArchaeologyJournalLogSyncSessionHolder;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestCatalogPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestTableDetailPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Cancel;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncCatalogHashPayload;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** 按已发布目录身份应答，重载期间只公告可交付的新版本。 */
public final class JournalCatalogHandler {
    private JournalCatalogHandler() {}

    public static void announce(ServerPlayer player) {
        ArchaeologyJournalServerCatalog.ensureLoaded(player.server);
        announce(player, ArchaeologyJournalServerCatalog.readSnapshot());
    }

    public static void broadcast(MinecraftServer server, long generation) {
        if (generation != ArchaeologyJournalServerCatalog.currentGenerationId()) return;
        CatalogReadSnapshot snapshot = ArchaeologyJournalServerCatalog.readSnapshot();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) announce(player, snapshot);
    }

    private static void announce(ServerPlayer player, CatalogReadSnapshot snapshot) {
        if (Services.NETWORK.supportsJournal(player)) {
            Services.NETWORK.sendToPlayer(player, new SyncCatalogHashPayload(snapshot.identity()));
            Services.NETWORK.sendToPlayer(player, ArchaeologyJournalServerCatalog.untrackedNotice());
        }
    }

    public static void handleRequestCatalog(ServerPlayer player, RequestCatalogPayload request) {
        if (!Services.NETWORK.supportsJournal(player)
                || !(player instanceof ArchaeologyJournalLogSyncSessionHolder holder)) return;
        var session = holder.unsuspiciousblock$getArchaeologyJournalLogSyncSession();
        if (!session.catalogTickets().advance(request.ticket())) return;
        ArchaeologyJournalServerCatalog.ensureLoaded(player.server);
        CatalogReadSnapshot snapshot = ArchaeologyJournalServerCatalog.readSnapshot();
        if (!snapshot.identity().equals(request.expected())) {
            announce(player, snapshot);
            return;
        }
        snapshot.enqueue(session.catalog(), request.ticket());
    }

    /** 详情按已授权的规范字节压缩，切表只替换详情流中的旧票据。 */
    public static void handleRequestDetail(ServerPlayer player, RequestTableDetailPayload request) {
        if (request.generation() < 0 || !Services.NETWORK.supportsJournal(player)
                || !(player instanceof ArchaeologyJournalLogSyncSessionHolder holder)) return;
        var session = holder.unsuspiciousblock$getArchaeologyJournalLogSyncSession();
        if (!session.beginDetail(request.ticket())) return;
        byte[] body = ArchaeologyJournalServerCatalog.tableDetail(player, request.generation(), request.table(), request.hash());
        Kind kind = Kind.TABLE_DETAIL;
        byte[] wire = null;
        if (body != null) {
            if (body.length <= kind.maxBytes()) {
                wire = JournalWireCompression.encode(kind.maxBytes(), output -> output.write(body)).bytes();
            } else {
                Constants.LOG.warn("{}Archaeology table detail {} has {} bytes; capacity is {} bytes",
                        Constants.LOG_TAG, request.table(), body.length, kind.maxBytes());
            }
        }
        session.detail().offer(kind, request.generation(), request.ticket(), wire);
    }

    /** 精确撤回客户端放弃的单表事务，释放它占用的发送容量。 */
    public static void handleCancel(ServerPlayer player, Cancel cancel) {
        if (player instanceof ArchaeologyJournalLogSyncSessionHolder holder) {
            holder.unsuspiciousblock$getArchaeologyJournalLogSyncSession().cancel(cancel);
        }
    }

    public static void tick(ServerPlayer player) {
        if (player instanceof ArchaeologyJournalLogSyncSessionHolder holder) {
            var session = holder.unsuspiciousblock$getArchaeologyJournalLogSyncSession();
            session.catalog().tick(player);
            session.detail().tick(player);
            session.invocation().tick(player);
        }
    }
}
