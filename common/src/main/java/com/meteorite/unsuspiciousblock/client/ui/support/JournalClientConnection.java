package com.meteorite.unsuspiciousblock.client.ui.support;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.client.state.ScenarioSession;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogIdentity;
import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultPreviewCache;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import net.minecraft.world.item.ItemStack;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalLogEditResultPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalLogEditResultPayload.Operation;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalLogEditResultPayload.Result;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.DeleteJournalLogPayload;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import com.meteorite.unsuspiciousblock.client.ui.screen.ArchaeologyJournalScreen;
import com.meteorite.unsuspiciousblock.client.ui.screen.JournalLogNoteEditScreen;
import com.meteorite.unsuspiciousblock.client.ui.screen.JournalLogRetentionScreen;
import com.meteorite.unsuspiciousblock.client.network.ClientNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.RegistryAccess;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

/**
 * 连接归属、加载、接包提交与持久化的唯一推进宿主。
 */
public final class JournalClientConnection {
    private static final Queue<Inbound> incoming = new ConcurrentLinkedQueue<>();
    private static volatile @Nullable Session current;
    private static long epoch;
    private static Consumer<Component> editNotifier = message -> {};
    private static final JournalMirror OFFLINE_LOG = new JournalMirror();
    private static ScenarioSession scenario = new ScenarioSession(ClientNetwork::sendToServer, JournalClientConnection::transferTime,
                ArchaeologyJournalClientState::refreshCatalog, JournalClientConnection::catalogRegistries);

    private static final class ContentCacheHolder {
        private static final CatalogContentCache CACHE = new CatalogContentCache(Minecraft.getInstance().gameDirectory.toPath());
    }

    /** 客户端实例共享静态内容缓存，连接各自校验当前可见性。 */
    public static CatalogContentCache contentCache() {
        return ContentCacheHolder.CACHE;
    }

    static RegistryAccess catalogRegistries() {
        return Objects.requireNonNull(current).source.registryAccess();
    }

    /**
     * 当前连接唯一的场景动作与快照入口。
     */
    public static ScenarioSession scenario() {
        return scenario;
    }

    /** 用当前连接的注册表还原独立的物品预览栈。 */
    public static ItemStack previewSignature(LootResultSignature signature) {
        var session = current;
        return session == null ? signature.createPreviewStack() : session.signaturePreviews.apply(signature).copy();
    }

    /** 当前连接的签名编解码上下文。 */
    public static DynamicOps<JsonElement> signatureOps() {
        var session = current;
        return session == null ? JsonOps.INSTANCE : session.signaturePreviews.ops();
    }

    private static final List<Runnable> connectionResets = new ArrayList<>();

    private record Inbound(ClientPacketListener source, long epoch, long receivedNanos, Runnable apply) {
    }

    private static final class Session {
        private final long startedNanos;
        private final long originNanos;
        private final ClientPacketListener source;
        private final long epoch;
        private long receivedNanos;
        private long preferencesLoadedNanos;
        private long lastTickNanos;
        private long activeNanos;
        private boolean paused;
        private final JournalMirror mirror;
        private final LootResultPreviewCache signaturePreviews;
        private final boolean supported;
        private boolean loaded;
        private @Nullable PendingEdit edit;

        private Session(ClientPacketListener source, long epoch) {
            this.source = source;
            this.epoch = epoch;
            synchronized (incoming) {
                this.startedNanos = System.nanoTime();
                this.originNanos = Constants.LOOT_PROFILE_ENABLED ? incoming.stream()
                        .filter(message -> message.source() == source && message.epoch() == 0L)
                        .mapToLong(Inbound::receivedNanos).min().orElse(startedNanos) : startedNanos;
            }
            this.lastTickNanos = startedNanos;
            this.supported = ClientNetwork.supportsJournal();
            this.mirror = new JournalMirror();
            this.signaturePreviews = new LootResultPreviewCache(source.registryAccess());
            if (!supported) this.mirror.unavailable();
        }

        private void advanceClock(boolean paused) {
            long now = System.nanoTime();
            // 两端都处于运行态才计入间隔，避免恢复的第一个 tick 吃进暂停时间。
            if (!this.paused && !paused) activeNanos += now - lastTickNanos;
            lastTickNanos = now;
            this.paused = paused;
        }
    }

    private static final class PendingEdit {
        private final UUID id;
        private final Operation operation;
        private final @Nullable ResourceLocation table;
        private final Consumer<JournalLogEditResultPayload> complete;
        private final long deadline = transferTime() + JournalTransferAssembly.RESPONSE_TIMEOUT_MS;
        private @Nullable JournalLogEditResultPayload result;

        private PendingEdit(UUID id, Operation operation, @Nullable ResourceLocation table,
                            Consumer<JournalLogEditResultPayload> complete) {
            this.id = id;
            this.operation = operation;
            this.table = table;
            this.complete = complete;
        }
    }

    /** 跟踪当前编辑请求，已应用回执等待对应日志修订提交。 */
    public static boolean expectEdit(UUID id, Operation operation, @Nullable ResourceLocation table,
                                     Consumer<JournalLogEditResultPayload> complete) {
        Session session = current;
        if (session == null || session.edit != null) return false;
        session.edit = new PendingEdit(id, operation, table, complete);
        return true;
    }

    /** 当前草稿关闭后丢弃专属于该草稿的回执。 */
    public static void abandonEdit(@Nullable UUID id) {
        Session session = current;
        if (session != null && session.edit != null && session.edit.id.equals(id)) session.edit = null;
    }

    /** 当前连接的日志写操作在等待回执或对应修订。 */
    public static boolean isEditPending() {
        Session session = current;
        return session != null && session.edit != null;
    }

    /** 删除确认将同一身份的所有片交给服务端受理。 */
    public static void delete(List<DeleteJournalLogPayload> pieces) {
        DeleteJournalLogPayload first = pieces.getFirst();
        if (!expectEdit(first.requestId(), Operation.DELETE, first.tableId(), result -> editNotifier.accept(
                result.result() == Result.APPLIED
                        ? Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.success", result.removedCount())
                        : editMessage(result)))) return;
        pieces.forEach(ClientNetwork::sendToServer);
    }

    public static void registerLogEditNotifier(Consumer<Component> notifier) {
        editNotifier = notifier;
    }

    /** 只将回执交给身份、操作和表均匹配的编辑入口。 */
    public static void receiveEditResult(JournalLogEditResultPayload result) {
        Session session = current;
        PendingEdit pending = session == null ? null : session.edit;
        if (pending != null && pending.id.equals(result.requestId()) && pending.operation == result.operation()
                && Objects.equals(pending.table, result.tableId())) {
            pending.result = result;
        }
    }

    public static Component editMessage(JournalLogEditResultPayload result) {
        return switch (result.result()) {
            case APPLIED, UNCHANGED -> Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_edit_unchanged");
            case NOT_FOUND -> Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.not_found");
            case INVALID -> result.operation() == Operation.RETENTION || result.operation() == Operation.PRUNE
                    ? Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_retention.invalid_range", result.globalLimit())
                    : Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_delete.invalid");
            case SAVE_FAILED -> Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_edit_save_failed");
            case EXPIRED -> Component.translatable("screen.unsuspiciousblock.archaeology_journal.log_edit_expired");
        };
    }

    private static void tickEdit(Session session) {
        PendingEdit pending = session.edit;
        if (pending == null) return;
        JournalLogEditResultPayload result = pending.result;
        if (result == null || result.revision() > session.mirror.committed()) {
            if (transferTime() < pending.deadline) return;
            result = new JournalLogEditResultPayload(pending.id, pending.operation, pending.table,
                    Result.EXPIRED, 0, 0, 0, session.mirror.totals().limit());
        }
        session.edit = null;
        pending.complete.accept(result);
    }

    private JournalClientConnection() {
    }

    /**
     * 安装连接作用域复位动作，连接切换与断连共用同一序列。
     */
    public static void registerConnectionReset(Runnable reset) {
        connectionResets.add(reset);
    }

    /** 接包时记录连接和时刻，应用与本地 I/O 统一在客户端 tick 执行。 */
    public static void receive(ClientPacketListener source, Runnable apply) {
        Session session = current;
        long receivedEpoch = session != null && session.source == source ? session.epoch : 0L;
        synchronized (incoming) {
            incoming.add(new Inbound(source, receivedEpoch, profileTime(), apply));
        }
    }

    /** 当前连接的日志只读投影及历史查询入口。 */
    public static JournalMirror log() {
        Session session = current;
        return session == null ? OFFLINE_LOG : session.mirror;
    }

    /** 分片由当前连接使用各流的票据和注册表提交。 */
    public static void receiveTransfer(JournalTransferPayload piece) {
        Session session = current;
        if (session == null || !session.supported) return;
        RegistryAccess registries = session.source.registryAccess();
        switch (piece.kind().stream()) {
            case LOG -> session.mirror.receive(piece);
            case PROGRESS -> ArchaeologyJournalClientState.receiveProgress(piece);
            case CATALOG -> ArchaeologyJournalClientState.receiveCatalogTransfer(piece, registries);
            case DETAIL -> scenario.receiveDetailTransfer(piece, registries);
            case INVOCATION -> scenario.receiveInvocationTransfer(piece, registries);
        }
    }

    static long transferTime() {
        Session session = current;
        return session == null ? 1L : 1L + TimeUnit.NANOSECONDS.toMillis(session.activeNanos);
    }

    /** Fabric 同连接协商缺少版本化通道时展示不可用状态。 */
    public static boolean supportsJournal() {
        Session session = current;
        return session == null ? ClientNetwork.supportsJournal() : session.supported;
    }

    static long profileTime() {
        return Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
    }

    static long inboundNanos() {
        return Objects.requireNonNull(current).receivedNanos;
    }

    static long preferencesLoadedNanos() {
        return Objects.requireNonNull(current).preferencesLoadedNanos;
    }

    static void profileCatalog(String stage, long at, long since, long ticket,
                               @Nullable CatalogIdentity identity, int bytes) {
        profileCatalog(stage, at, since, ticket, identity, bytes, 0);
    }

    static void profileCatalog(String stage, long at, long since, long ticket,
                               @Nullable CatalogIdentity identity, int bytes, int tables) {
        if (!Constants.LOOT_PROFILE_ENABLED) {
            return;
        }
        Session session = Objects.requireNonNull(current);
        Constants.LOG.info("{}Archaeology catalog client: stage={} epoch={} ticket={} identity={} bytes={} tables={} elapsed_us={} stage_us={}",
                        Constants.LOG_TAG, stage, session.epoch, ticket, identity, bytes, tables,
                        (at - session.originNanos) / 1_000, since == 0L ? 0L : (at - since) / 1_000);
    }

    /** 目录、进度与日志事务共用客户端连接代次。 */
    public static long epoch() {
        return epoch;
    }

    /** 等到玩家就绪后加载偏好，再应用本连接收到的事务。 */
    public static void tick() {
        Minecraft minecraft = Minecraft.getInstance();
        ClientPacketListener source = minecraft.getConnection();
        Session session = current;
        if (source == null) {
            if (session != null) {
                disconnect();
            }
            JournalUiPreferencesStore.flushIfDirty();
            return;
        }
        if (session == null || session.source != source) {
            session = new Session(source, ++epoch);
            JournalUiPreferencesStore.beginConnection();
            resetConnectionStates();
            current = session;
            profileCatalog("session_created", session.startedNanos, 0, 0, null, 0);
        }
        session.advanceClock(minecraft.getSingleplayerServer() != null && minecraft.isPaused());
        if (!session.loaded) {
            // 偏好路径需要玩家身份，目录发布也要等到同一份偏好已应用。
            if (minecraft.player == null) return;
            long ready = profileTime();
            profileCatalog("player_ready", ready, session.startedNanos, 0, null, 0);
            Path preferencesPath = JournalLocalPersistence.resolveCurrentPath(JournalUiPreferencesStore.STORAGE_FILE);
            if (preferencesPath != null) {
                JournalUiPreferencesStore.loadCurrentPath(preferencesPath);
            }
            session.loaded = true;
            session.preferencesLoadedNanos = profileTime();
            profileCatalog("preferences_loaded", session.preferencesLoadedNanos, ready, 0, null, 0);
        }
        Inbound message;
        while ((message = incoming.poll()) != null) {
            if (message.source() == session.source
                    && (message.epoch() == 0L || message.epoch() == session.epoch)) {
                session.receivedNanos = message.receivedNanos();
                message.apply().run();
            }
        }
        JournalClientConnection.scenario().tick();
        var screen = minecraft.screen;
        if (!(screen instanceof ArchaeologyJournalScreen || screen instanceof JournalLogNoteEditScreen
                || screen instanceof JournalLogRetentionScreen)) {
            session.mirror.select(null);
        }
        if (session.supported) {
            session.mirror.tick();
            ArchaeologyJournalClientState.tickProgress();
            ArchaeologyJournalClientState.tickCatalog();
            tickEdit(session);
        }
        JournalUiPreferencesStore.tick();
    }

    public static void disconnect() {
        JournalUiPreferencesStore.beginConnection();
        current = null;
        epoch++;
        incoming.clear();
        resetConnectionStates();
    }

    private static void resetConnectionStates() {
        ArchaeologyJournalClientState.resetConnectionMemory();
        scenario.retire();
        scenario = new ScenarioSession(ClientNetwork::sendToServer, JournalClientConnection::transferTime,
                ArchaeologyJournalClientState::refreshCatalog, JournalClientConnection::catalogRegistries);
        for (Runnable reset : connectionResets) {
            reset.run();
        }
    }
}
