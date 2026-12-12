package com.meteorite.unsuspiciousblock.core.network.journal;

import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalLogState;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalLogState.TableLogHistory;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation.Change;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation.TableChange;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation.TableRemoved;
import com.meteorite.unsuspiciousblock.core.journal.state.JournalLogMutation.ClearHistories;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalPersonalCodec.Delta;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** 日志会话的权威发送顺序，查询快照与变更共用有界队列。 */
public final class JournalLogPublication {
    private final JournalTransferOutbox outbox = new JournalTransferOutbox();
    private final Map<ResourceLocation, JournalLogSummary.Projection> summaries = new LinkedHashMap<>();
    private long revision;
    private long query;
    private long summaryTicket = -1;
    private @Nullable ResourceLocation selectedTable;
    private boolean started;
    private int limit;

    /** 建立或恢复摘要。恢复后客户端重新发起当前详情查询。 */
    public void baseline(ArchaeologyJournalLogState state, long ticket) {
        if (ticket <= summaryTicket) return;
        summaryTicket = ticket;
        outbox.clear();
        selectedTable = null;
        summaries.clear();
        state.getTables().forEach((id, history) -> summaries.put(id, JournalLogSummary.project(id, history)));
        limit = TableLogHistory.getGlobalMaxEntries();
        started = true;
        offer(Kind.LOG_SUMMARY, ticket, buf -> JournalPersonalCodec.writeSummary(buf, summaries, limit));
    }

    /** 冻结表历史和当前修订。切表后队列不再发送旧详情。 */
    public void select(ArchaeologyJournalLogState state, ResourceLocation tableId, long ticket) {
        if (ticket <= query) return;
        outbox.cancelHistory();
        query = ticket;
        selectedTable = tableId;
        TableLogHistory history = state.getTable(tableId);
        offer(Kind.LOG_HISTORY, ticket, buf -> JournalPersonalCodec.writeHistory(buf, tableId,
                history == null ? List.of() : history.getEntries()));
    }

    /** 取消指定查询，保留已排队的摘要事务。 */
    public void close(long ticket) {
        if (ticket < query) return;
        query = ticket;
        outbox.cancelHistory();
        selectedTable = null;
    }

    /** 接收已提交变更，只有订阅中的表附带条目内容。 */
    public long publish(ArchaeologyJournalLogState state, Change change) {
        revision++;
        if (!started) return revision;
        ResourceLocation id = null;
        TableChange detail = null;
        ClearHistories scope = null;
        switch (change) {
            case TableChange table -> {
                var projection = JournalLogSummary.project(table.tableId(), Objects.requireNonNull(state.getTable(table.tableId())));
                summaries.put(table.tableId(), projection);
                id = table.tableId();
                if (id.equals(selectedTable)) detail = table;
            }
            case TableRemoved removed -> {
                summaries.remove(removed.tableId());
                id = removed.tableId();
            }
            case ClearHistories clear -> {
                scope = clear;
                if (clear == ClearHistories.ALL_TABLES) summaries.clear();
                else summaries.replaceAll((key, table) -> new JournalLogSummary.Projection(
                        table.summary().emptyEntries(), table.archaeology(), table.containers(), null));
            }
        }
        sendChange(scope, id, detail);
        return revision;
    }

    /** 世界规则更新时也交付新的有效上限。 */
    public void tick(ServerPlayer player) {
        if (!started) return;
        if (limit != TableLogHistory.getGlobalMaxEntries()) {
            revision++;
            sendChange(null, null, null);
        }
        outbox.tick(player);
    }

    private void sendChange(@Nullable ClearHistories scope, @Nullable ResourceLocation id, @Nullable TableChange detail) {
        limit = TableLogHistory.getGlobalMaxEntries();
        var projection = id == null ? null : summaries.get(id);
        var delta = new Delta(JournalLogSummary.totals(summaries, limit), scope, id,
                projection == null ? null : projection.summary(), detail);
        offer(Kind.LOG_CHANGE, query, buf -> JournalPersonalCodec.writeDelta(buf, delta));
    }

    private void offer(Kind kind, long ticket, Consumer<FriendlyByteBuf> writer) {
        outbox.offer(kind, revision, ticket, JournalPersonalCodec.encode(kind, revision, ticket, writer));
    }
}
