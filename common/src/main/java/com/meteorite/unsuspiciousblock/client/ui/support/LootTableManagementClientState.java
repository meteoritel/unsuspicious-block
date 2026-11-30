package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.client.network.ClientNetwork;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.EditResult;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.Preview;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableNameEdit;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableNameEdit.Result;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateLootTableTranslationsPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestLootTableManagementPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestLootTableManagementPayload.View;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.UpdateTrackedLootTablePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootManagementDataPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootManagementDataPayload.Kind;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootTableManagementPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootTableManagementPayload.ConfigView;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootTableManagementPayload.Receipt;
import io.netty.buffer.Unpooled;
import net.minecraft.Util;
import net.minecraft.network.FriendlyByteBuf;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/** 当前客户端连接内的公共索引、个人状态与请求回执。 */
public final class LootTableManagementClientState {
    private static ConnectionState connection = new ConnectionState(Util::getMillis);
    private static long revision;

    private LootTableManagementClientState() {}

    private static final class ConnectionState {
        private final LongSupplier clock;
        private List<SyncLootTableManagementPayload.Entry> entries = List.of();
        private List<SyncLootTableManagementPayload.RecentEntry> recent = List.of();
        private Map<String, Map<String, String>> unresolvedNames = Map.of();
        private final Map<Integer, EditRequest<List<Result>>> names = new LinkedHashMap<>();
        private long indexRevision = -1;
        private boolean canEditNames;
        private @Nullable ConfigView configuration;
        private final Map<Integer, TrackingEdit> tracking = new LinkedHashMap<>();
        private int nextRequestId;
        private final Map<Kind, Assembly> incoming = new EnumMap<>(Kind.class);

        private ConnectionState(LongSupplier clock) {
            this.clock = clock;
        }

        private void forget(int requestId, Kind kind) {
            if (kind == Kind.PREVIEW) tracking.remove(requestId);
            else names.remove(requestId);
            Assembly assembly = incoming.get(kind);
            if (assembly != null && assembly.revision == requestId) incoming.remove(kind);
        }
    }

    /** 编辑事务的传输终态。 */
    public enum EditFailure { EXPIRED, DISCONNECTED, INVALID_BATCH }

    /** 请求完成的结果，或者在取得业务结果前结束等待的原因。 */
    public sealed interface EditReply<T> {
        /** 服务端已返回完整结果。 */
        record Finished<T>(T result) implements EditReply<T> {}
        /** 等待在完整结果到达前结束。 */
        record Failed<T>(EditFailure reason) implements EditReply<T> {}
    }

    /** 配置预览或写入的业务结果。 */
    public record TrackingResult(EditResult status, @Nullable Preview preview) {}

    /** 当前连接上的一次编辑等待。关闭界面只撤回客户端等待。 */
    public static final class EditRequest<T> {
        private final ConnectionState owner;
        private final int id;
        private final Kind kind;
        private final long deadline;
        private @Nullable EditReply<T> reply;

        private EditRequest(ConnectionState owner, int id, Kind kind) {
            this.owner = owner;
            this.id = id;
            this.kind = kind;
            this.deadline = owner.clock.getAsLong() + JournalTransferAssembly.RESPONSE_TIMEOUT_MS;
        }

        /** 返回完整终态，等待中的请求返回空值。 */
        public @Nullable EditReply<T> poll() {
            if (owner != connection) return new EditReply.Failed<>(EditFailure.DISCONNECTED);
            if (reply != null) return reply;
            if (owner.clock.getAsLong() < deadline) return null;
            close();
            return new EditReply.Failed<>(EditFailure.EXPIRED);
        }

        /** 释放该请求的回执与尚未完成的分片。 */
        public void close() {
            owner.forget(id, kind);
        }

        private void complete(EditReply<T> value) {
            if (owner.clock.getAsLong() >= deadline) {
                close();
                return;
            }
            reply = value;
            close();
        }
    }

    private static final class TrackingEdit {
        private final EditRequest<TrackingResult> request;
        private final boolean previewRequested;
        private @Nullable Preview preview;
        private boolean previewAccepted;

        private TrackingEdit(EditRequest<TrackingResult> request, boolean previewRequested) {
            this.request = request;
            this.previewRequested = previewRequested;
        }

        private void receive(EditResult status) {
            switch (status) {
                case SAVED -> { }
                case PREVIEWED -> {
                    if (!previewRequested) return;
                    previewAccepted = true;
                    finishPreview();
                }
                case UNCHANGED, CONFLICT, INVALID, READ_ONLY, WRITE_FAILED, PREVIEW_FAILED, APPLIED, APPLY_FAILED,
                        SUPERSEDED -> request.complete(new EditReply.Finished<>(new TrackingResult(status, null)));
            }
        }

        private void finishPreview() {
            if (previewAccepted && preview != null) {
                request.complete(new EditReply.Finished<>(new TrackingResult(EditResult.PREVIEWED, preview)));
            }
        }
    }

    private static final class Assembly {
        private final long revision;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private int nextSequence;

        private Assembly(long revision) {
            this.revision = revision;
        }
    }

    public static void receive(SyncLootTableManagementPayload payload) {
        connection.configuration = payload.config();
        connection.canEditNames = payload.canEditNames();
        if (payload.recentEntries() != null) {
            connection.recent = List.copyOf(payload.recentEntries());
            revision++;
        }
        if (payload.receipt() != null) {
            Receipt receipt = payload.receipt();
            TrackingEdit edit = connection.tracking.get(receipt.requestId());
            if (edit != null) edit.receive(receipt.result());
        }
    }

    /** 分片完整到达后才替换客户端读取的快照。 */
    public static void receiveData(SyncLootManagementDataPayload payload) {
        TrackingEdit edit = connection.tracking.get((int) payload.revision());
        EditRequest<List<Result>> names = connection.names.get((int) payload.revision());
        if (payload.kind() == Kind.PREVIEW && (edit == null || !edit.previewRequested)
                || payload.kind() == Kind.NAME_RESULT && names == null) return;
        if (payload.sequence() == 0) connection.incoming.put(payload.kind(), new Assembly(payload.revision()));
        Assembly assembly = connection.incoming.get(payload.kind());
        if (assembly == null || assembly.revision != payload.revision()
                || assembly.nextSequence != payload.sequence()) return;
        assembly.bytes.writeBytes(payload.bytes());
        assembly.nextSequence++;
        if (!payload.last()) return;
        connection.incoming.remove(payload.kind());
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(assembly.bytes.toByteArray()));
        try {
            switch (payload.kind()) {
                case INDEX -> {
                    connection.entries = List.copyOf(SyncLootTableManagementPayload.readEntries(buffer));
                    connection.indexRevision = payload.revision();
                    revision++;
                }
                case NAMES -> {
                    ClientLootTableLanguageStore.receiveServerTranslations(readNames(buffer));
                    connection.unresolvedNames = readNames(buffer);
                    revision++;
                }
                case NAME_RESULT -> {
                    List<Result> results = SyncLootManagementDataPayload.readNameResults(buffer);
                    names.complete(results.isEmpty() ? new EditReply.Failed<>(EditFailure.INVALID_BATCH)
                            : new EditReply.Finished<>(List.copyOf(results)));
                }
                case PREVIEW -> {
                    edit.preview = SyncLootTableManagementPayload.readPreview(buffer);
                    edit.finishPreview();
                }
            }
        } finally {
            buffer.release();
        }
    }

    private static Map<String, Map<String, String>> readNames(FriendlyByteBuf buf) {
        Map<String, Map<String, String>> translations = new LinkedHashMap<>();
        int languages = buf.readVarInt();
        for (int index = 0; index < languages; index++) {
            String language = buf.readUtf();
            int count = buf.readVarInt();
            Map<String, String> names = new LinkedHashMap<>();
            for (int entry = 0; entry < count; entry++) names.put(buf.readUtf(), buf.readUtf());
            translations.put(language, Map.copyOf(names));
        }
        return Map.copyOf(translations);
    }

    public static void reset() {
        reset(Util::getMillis);
    }

    static void reset(LongSupplier clock) {
        connection = new ConnectionState(clock);
        revision++;
    }

    public static List<SyncLootTableManagementPayload.Entry> entries() { return connection.entries; }
    public static List<SyncLootTableManagementPayload.RecentEntry> recentEntries() { return connection.recent; }
    public static Map<String, Map<String, String>> unresolvedNames() { return connection.unresolvedNames; }
    public static boolean canEdit() { return connection.canEditNames; }
    public static boolean indexReady() { return connection.indexRevision >= 0; }
    public static @Nullable ConfigView configuration() { return connection.configuration; }
    public static long revision() { return revision; }

    /** 发送一个有内容的名称批次并等待逐条结果。 */
    public static EditRequest<List<Result>> submitNames(List<LootTableNameEdit> entries) {
        int requestId = ++connection.nextRequestId;
        var packets = UpdateLootTableTranslationsPayload.split(requestId, entries);
        var pending = new EditRequest<List<Result>>(connection, requestId, Kind.NAME_RESULT);
        connection.names.put(requestId, pending);
        packets.forEach(ClientNetwork::sendToServer);
        return pending;
    }

    public static void requestSnapshot() { request(View.INDEX); }
    public static void requestConfiguration() { request(View.CONFIG); }
    public static void closeSnapshot() { request(View.CLOSED); }

    private static void request(View view) {
        ClientNetwork.sendToServer(new RequestLootTableManagementPayload(view, connection.indexRevision));
    }

    /** 请求规则差异，后续提交使用同一配置与资源版本。 */
    public static EditRequest<TrackingResult> requestPreview(long revision, long resourceRevision,
                                                            UpdateTrackedLootTablePayload.Edit edit) {
        return send(revision, resourceRevision, true, edit);
    }

    /** 提交草稿并等待其应用终态。 */
    public static EditRequest<TrackingResult> submit(long revision, long resourceRevision,
                                                    UpdateTrackedLootTablePayload.Edit edit) {
        return send(revision, resourceRevision, false, edit);
    }

    private static EditRequest<TrackingResult> send(long revision, long resourceRevision, boolean preview,
                                                     UpdateTrackedLootTablePayload.Edit edit) {
        int requestId = ++connection.nextRequestId;
        var packets = UpdateTrackedLootTablePayload.split(requestId, revision, resourceRevision, preview, edit);
        var pending = new EditRequest<TrackingResult>(connection, requestId, Kind.PREVIEW);
        connection.tracking.put(requestId, new TrackingEdit(pending, preview));
        packets.forEach(ClientNetwork::sendToServer);
        return pending;
    }
}
