package com.meteorite.unsuspiciousblock.client.ui.support;


import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalPersonalCodec;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogIdentity;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogReadSnapshot;
import net.minecraft.core.RegistryAccess;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.ItemSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.TableSummary;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState.TableProgress;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestCatalogPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestJournalStateFullPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncCatalogHashPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.NotifyTableCompletionRewardPayload;
import com.meteorite.unsuspiciousblock.client.network.ClientNetwork;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SequencedMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 考古笔记客户端状态缓存。
 * <p>
 * 管理服务端推送的目录、玩家进度和日志数据，
 * 并通过回调通知 UI 层解锁事件（如 Toast 弹窗）。
 */
public final class ArchaeologyJournalClientState {

    // 解锁通知回调：表解锁、物品解锁、单表 100% 完成奖励
    // 由平台代码注入，将状态层与 UI 层解耦（状态层不直接引用 ui.toast）
    private static volatile Consumer<List<Component>> tableUnlockNotifier;
    private static volatile BiConsumer<List<Component>, List<ItemStack>> itemUnlockNotifier;
    private static volatile Consumer<Component> tableCompletionNotifier;
    private static final AtomicLong stateRevision = new AtomicLong();
    private static volatile ConnectionState connectionState = new ConnectionState();

    private static final class ConnectionState {
        private JournalCatalogIndex index = JournalCatalogIndex.EMPTY;
        private LootSignaturePolicy exclusions = LootSignaturePolicy.EMPTY;
        private final ArchaeologyJournalState journalState = new ArchaeologyJournalState();
        private final Map<ResourceLocation, ProjectedProgress> projectedProgress = new HashMap<>();
        private final Map<ResourceLocation, Long> tableProgressRevisions = new HashMap<>();
        private long baselineProgressRevision = -1;
        private final JournalTransferAssembly catalogAssembly = new JournalTransferAssembly();
        private @Nullable CatalogIdentity announcedCatalog;
        private @Nullable CatalogIdentity committedCatalog;
        private @Nullable CompletableFuture<@Nullable CatalogIndexData> catalogLookup;
        private long catalogTicket;
        private long catalogAnnouncementAppliedNanos;
        private long catalogRequestedNanos;
        private long catalogFirstFragmentNanos;
        private long catalogDeadline;
        private boolean catalogWaiting;
        private boolean catalogRetried;
        private boolean catalogFailed;
        private boolean catalogCapacityExceeded;
        private final List<ResourceLocation> pendingRewards = new ArrayList<>();
        private boolean catalogInitialized;
        private boolean stateInitialized;
        private final JournalTransferAssembly progress = new JournalTransferAssembly();
        private final Map<ResourceLocation, TableProgress> pendingUnlocks = new LinkedHashMap<>();
        private long committedProgress = -1;
        private long progressTicket;
        private long progressDeadline;
        private boolean waitingProgress = true;
        private boolean progressRetried;
        private boolean progressFailed;
    }

    private ArchaeologyJournalClientState() {
    }

    // 注册表解锁通知回调
    public static void registerTableUnlockNotifier(Consumer<List<Component>> notifier) {
        tableUnlockNotifier = notifier;
    }

    // 注册物品解锁通知回调
    public static void registerItemUnlockNotifier(BiConsumer<List<Component>, List<ItemStack>> notifier) {
        itemUnlockNotifier = notifier;
    }

    // 注册表 100% 完成奖励的通知回调
    public static void registerTableCompletionNotifier(Consumer<Component> notifier) {
        tableCompletionNotifier = notifier;
    }

    /**
     * 完整目录与进度均已提交，空目录也属于已就绪状态。
     */
    public static boolean isReadingReady() {
        return connectionState.catalogInitialized && connectionState.stateInitialized;
    }

    /** 共享内容缓存使用本连接的解锁进度，保持与服务端详情授权一致。 */
    public static boolean canReadTableDetail(ResourceLocation table) {
        return connectionState.journalState.isTableUnlocked(table);
    }

    private static void applyCatalog(CatalogIndexData payload, long generation) {
        connectionState.index = new JournalCatalogIndex(payload);
        connectionState.exclusions = LootSignaturePolicy.fromDeclarations(payload.itemVariants());
        connectionState.projectedProgress.clear();
        JournalClientConnection.scenario().catalog(generation);
        connectionState.catalogInitialized = true;
        flushUnlocks(connectionState);
        flushRewards(connectionState);
    }

    /** 只在该表进度或目录版本变动后重新解释历史签名。 */
    public static @Nullable ProgressView projectProgress(ResourceLocation table) {
        ConnectionState state = connectionState;
        var stored = state.journalState.getTable(table);
        if (stored == null) return null;
        long revision = state.tableProgressRevisions.getOrDefault(table, state.baselineProgressRevision);
        long generation = state.committedCatalog == null ? -1 : state.committedCatalog.generation();
        var cached = state.projectedProgress.get(table);
        if (cached != null && cached.revision() == revision && cached.generation() == generation) return cached.view();
        var projected = stored.viewFor(state.exclusions, JournalClientConnection.signatureOps());
        var view = new ProgressView(stored, projected);
        state.projectedProgress.put(table, new ProjectedProgress(revision, generation, view));
        return view;
    }

    private record ProjectedProgress(long revision, long generation, ProgressView view) {}

    /** 同一次进度发布共享签名投影和按物品 ID 合并的近似收集计数。 */
    public static final class ProgressView {
        private final boolean allItemsUnlocked;
        private final Map<LootResultSignature, Integer> exactCounts = new HashMap<>();
        private final Map<ResourceLocation, Integer> approximateCounts = new HashMap<>();
        private final Set<ResourceLocation> collectedItemIds;
        private final List<LootResultSignature> collectedSimilarItems;
        private final SequencedMap<LootResultSignature, Integer> historicalItems;

        private ProgressView(TableProgress stored, TableProgress projected) {
            this.allItemsUnlocked = stored.isAllItemsUnlocked();
            var historical = new LinkedHashMap<LootResultSignature, Integer>();
            var collectedIds = new LinkedHashSet<ResourceLocation>();
            var similarItems = new ArrayList<LootResultSignature>();
            for (var signature : projected.getItemSignatures()) {
                var progress = Objects.requireNonNull(projected.getItemProgress(signature));
                if (!progress.isUnlocked()) continue;
                exactCounts.put(signature, progress.getCount());
                approximateCounts.merge(signature.itemId(), progress.getCount(), Integer::sum);
                if (progress.getCount() > 0 && BuiltInRegistries.ITEM.containsKey(signature.itemId())) {
                    collectedIds.add(signature.itemId());
                }
                if (progress.getCount() > 0 && signature.similarInjectionSource() != null
                        && BuiltInRegistries.ITEM.containsKey(signature.itemId())) {
                    similarItems.add(signature);
                }
                if (stored == projected && (signature.type() == LootResultSignature.SignatureType.PLAIN || signature.isDisplayReference())) {
                    historical.put(signature, progress.getCount());
                }
            }
            if (stored != projected) {
                for (var signature : stored.getItemSignatures()) {
                    var progress = Objects.requireNonNull(stored.getItemProgress(signature));
                    if ((signature.type() == LootResultSignature.SignatureType.PLAIN || signature.isDisplayReference()) && progress.isUnlocked()) {
                        historical.put(signature, progress.getCount());
                    }
                }
            }
            collectedItemIds = Collections.unmodifiableSet(collectedIds);
            collectedSimilarItems = List.copyOf(similarItems);
            historicalItems = Collections.unmodifiableSequencedMap(historical);
        }

        /** 近似候选使用物品级收集证据，精确候选仍按完整签名匹配。 */
        public boolean isItemUnlocked(LootResultSignature signature) {
            if (signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY) {
                return this.allItemsUnlocked || approximateCounts.containsKey(signature.itemId());
            }
            return isItemUnlockedExact(signature);
        }

        /** 复用近似物品的汇总计数，避免逐个候选重新解码整张表的进度。 */
        public int getItemCount(LootResultSignature signature) {
            return signature.type() == LootResultSignature.SignatureType.APPROX_ITEM_ONLY
                    ? approximateCounts.getOrDefault(signature.itemId(), 0) : getItemCountExact(signature);
        }

        /** 介绍页按精确签名显示已存次数。 */
        public int getItemCountExact(LootResultSignature signature) {
            return exactCounts.getOrDefault(signature, 0);
        }

        /** 介绍页以精确签名区分已解锁但尚无计数的候选。 */
        public boolean isItemUnlockedExact(LootResultSignature signature) {
            return this.allItemsUnlocked || exactCounts.containsKey(signature);
        }

        /** 搜索可读取的实际获得记录。管理揭示以及零计数的旧记录不进入此集合。 */
        public Set<ResourceLocation> collectedItemIds() {
            return collectedItemIds;
        }

        /** 按完整来源签名保留实际获得的类似物品，供无场景结果时展示。 */
        public List<LootResultSignature> collectedSimilarItems() {
            return collectedSimilarItems;
        }

        /** 介绍页保留目录外普通物品和已获变体的历史计数。 */
        public Map<LootResultSignature, Integer> historicalItems() {
            return historicalItems;
        }
    }

    /** 公告与场景查询共用同一在途请求。 */
    public static void receiveCatalogHash(SyncCatalogHashPayload payload) {
        if (!JournalClientConnection.supportsJournal()) return;
        ConnectionState state = connectionState;
        CatalogIdentity identity = payload.identity();
        if (state.announcedCatalog != null && identity.compareTo(state.announcedCatalog) < 0) return;
        if (!identity.equals(state.announcedCatalog)) {
            long received = JournalClientConnection.inboundNanos();
            JournalClientConnection.profileCatalog("announcement_received", received, 0, 0, identity, 0);
            long applying = JournalClientConnection.profileTime();
            state.announcedCatalog = identity;
            state.catalogRetried = false;
            state.catalogFailed = false;
            state.catalogWaiting = false;
            state.catalogAssembly.clear();
            JournalClientConnection.scenario().awaitCatalog();
            lookupCatalog(state, identity);
            state.catalogAnnouncementAppliedNanos = JournalClientConnection.profileTime();
            JournalClientConnection.profileCatalog("announcement_applied", state.catalogAnnouncementAppliedNanos,
                    applying, 0, identity, 0);
        }
    }

    private static void lookupCatalog(ConnectionState state, CatalogIdentity identity) {
        if (state.catalogLookup != null) state.catalogLookup.cancel(false);
        state.catalogLookup = JournalClientConnection.contentCache().readIndex(identity, JournalClientConnection.catalogRegistries());
    }

    /** 场景报告过期时重新检查共享目录。 */
    static void refreshCatalog() {
        ConnectionState state = connectionState;
        if (state.catalogWaiting || state.catalogLookup != null) return;
        state.catalogRetried = false;
        state.catalogFailed = false;
        if (state.announcedCatalog != null && !state.announcedCatalog.equals(state.committedCatalog)) {
            lookupCatalog(state, state.announcedCatalog);
        } else {
            requestCatalog(state);
        }
    }

    private static void requestCatalog(ConnectionState state) {
        state.catalogAssembly.clear();
        state.catalogCapacityExceeded = false;
        state.catalogWaiting = true;
        state.catalogDeadline = JournalClientConnection.transferTime() + JournalTransferAssembly.RESPONSE_TIMEOUT_MS;
        long ticket = ++state.catalogTicket;
        state.catalogRequestedNanos = JournalClientConnection.profileTime();
        state.catalogFirstFragmentNanos = 0;
        String stage = ticket == 1 ? "first_request" : state.catalogRetried ? "retry_request" : "request";
        long since = state.catalogAnnouncementAppliedNanos == 0 ? JournalClientConnection.preferencesLoadedNanos()
                : state.catalogAnnouncementAppliedNanos;
        JournalClientConnection.profileCatalog(stage, state.catalogRequestedNanos, since,
                ticket, state.announcedCatalog, 0);
        ClientNetwork.sendToServer(new RequestCatalogPayload(ticket, state.announcedCatalog));
    }

    static void receiveCatalogTransfer(JournalTransferPayload piece, RegistryAccess registries) {
        ConnectionState state = connectionState;
        CatalogIdentity expected = state.announcedCatalog;
        if (!state.catalogWaiting || piece.ticket() != state.catalogTicket || expected == null
                || piece.revision() != expected.revision()) return;
        if (Constants.LOOT_PROFILE_ENABLED && piece.offset() == 0 && state.catalogFirstFragmentNanos == 0) {
            state.catalogFirstFragmentNanos = JournalClientConnection.inboundNanos();
            JournalClientConnection.profileCatalog("first_fragment", state.catalogFirstFragmentNanos,
                    state.catalogRequestedNanos, piece.ticket(), expected, piece.total());
        }
        if (piece.total() == 0) {
            state.catalogCapacityExceeded = true;
            failCatalog(state);
            return;
        }
        try {
            byte[] content = state.catalogAssembly.accept(piece, JournalClientConnection.transferTime());
            if (content == null) return;
            long received = JournalClientConnection.inboundNanos();
            long assembled = JournalClientConnection.profileTime();
            long[] verified = Constants.LOOT_PROFILE_ENABLED ? new long[1] : null;
            var data = CatalogReadSnapshot.decode(content, expected, registries,
                    verified == null ? null : () -> verified[0] = JournalClientConnection.profileTime());
            long decoded = JournalClientConnection.profileTime();
            commitCatalog(state, expected, data);
            JournalClientConnection.contentCache().storeIndex(expected, content);
            if (verified != null) {
                long committed = JournalClientConnection.profileTime();
                JournalClientConnection.profileCatalog("last_fragment", received, state.catalogFirstFragmentNanos,
                        piece.ticket(), expected, content.length);
                JournalClientConnection.profileCatalog("assembled", assembled, received, piece.ticket(), expected, content.length);
                JournalClientConnection.profileCatalog("digest_verified", verified[0], assembled,
                        piece.ticket(), expected, content.length);
                JournalClientConnection.profileCatalog("decoded", decoded, verified[0], piece.ticket(), expected, content.length);
                JournalClientConnection.profileCatalog("committed", committed, decoded,
                        piece.ticket(), expected, content.length, data.catalog().size());
            }
        } catch (RuntimeException exception) {
            Constants.LOG.warn(Constants.LOG_TAG + "Failed to apply the archaeology catalog transaction", exception);
            recoverCatalog(state);
        }
    }

    static void tickCatalog() {
        ConnectionState state = connectionState;
        if (state.catalogFailed) return;
        var lookup = state.catalogLookup;
        if (lookup != null) {
            if (!lookup.isDone()) return;
            state.catalogLookup = null;
            var data = lookup.getNow(null);
            if (data == null) {
                requestCatalog(state);
            } else {
                CatalogIdentity identity = Objects.requireNonNull(state.announcedCatalog);
                JournalClientConnection.profileCatalog("disk_cache_hit", JournalClientConnection.profileTime(),
                        state.catalogAnnouncementAppliedNanos, 0, identity, 0, data.catalog().size());
                commitCatalog(state, identity, data);
            }
            return;
        }
        long now = JournalClientConnection.transferTime();
        if (state.catalogDeadline == 0) {
            // 正常登录先等服务端公告，只有公告逾期才主动查询身份。
            state.catalogDeadline = now + JournalTransferAssembly.RESPONSE_TIMEOUT_MS;
            return;
        }
        if (state.announcedCatalog == null && state.catalogTicket == 0 && now >= state.catalogDeadline) {
            requestCatalog(state);
        } else if (state.catalogWaiting && (state.catalogAssembly.expired(now)
                || !state.catalogAssembly.active() && now >= state.catalogDeadline)) {
            recoverCatalog(state);
        }
    }

    private static void commitCatalog(ConnectionState state, CatalogIdentity identity, CatalogIndexData data) {
        state.catalogWaiting = false;
        state.catalogRetried = false;
        state.catalogCapacityExceeded = false;
        state.committedCatalog = identity;
        applyCatalog(data, identity.generation());
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Client catalog committed: generation={} revision={} tables={} hash={}",
                    Constants.LOG_TAG, identity.generation(), identity.revision(), data.catalog().size(), identity.hash());
        }
    }

    private static void recoverCatalog(ConnectionState state) {
        if (state.catalogRetried) {
            failCatalog(state);
            return;
        }
        state.catalogRetried = true;
        requestCatalog(state);
    }

    private static void failCatalog(ConnectionState state) {
        state.catalogAssembly.clear();
        state.catalogWaiting = false;
        state.catalogFailed = true;
        flushUnlocks(state);
        flushRewards(state);
    }

    /** 某个基础数据流进入终态时，阅读入口可提示重新打开。 */
    public static boolean readingFailed() {
        return connectionState.catalogFailed || connectionState.progressFailed;
    }

    /** 当前目录请求收到服务端的容量失败帧。 */
    public static boolean catalogCapacityExceeded() {
        return connectionState.catalogCapacityExceeded;
    }

    /** 用户再次打开笔记时允许重试终态数据流。 */
    public static void retryReading() {
        ConnectionState state = connectionState;
        if (state.catalogFailed) refreshCatalog();
        if (state.progressFailed) {
            state.progressFailed = false;
            state.progressRetried = false;
            recoverProgress(state);
        }
    }

    /** 完整进度事务按连接内已提交版本推进。 */
    static void receiveProgress(JournalTransferPayload piece) {
        ConnectionState state = connectionState;
        boolean baseline = piece.kind() == Kind.PROGRESS_BASELINE;
        if (state.progressFailed || piece.ticket() != state.progressTicket
                || piece.revision() < state.committedProgress
                || piece.revision() == state.committedProgress && !state.waitingProgress
                || !baseline && state.waitingProgress && state.progressTicket > 0) {
            if (piece.offset() == 0) {
                Constants.LOG.debug("{}Client progress ignored: kind={} revision={} ticket={} committed={} expected_ticket={} waiting={} failed={}",
                        Constants.LOG_TAG, piece.kind(), piece.revision(), piece.ticket(), state.committedProgress,
                        state.progressTicket, state.waitingProgress, state.progressFailed);
            }
            return;
        }
        if (piece.total() == 0) {
            Constants.LOG.warn("{}Client progress failed: kind={} revision={} ticket={} reason=server_failure_frame",
                    Constants.LOG_TAG, piece.kind(), piece.revision(), piece.ticket());
            failProgress(state);
            return;
        }
        if (!baseline && (state.waitingProgress || piece.revision() != state.committedProgress + 1)) {
            if (Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Client progress resync: revision={} committed={} ticket={} waiting={}",
                        Constants.LOG_TAG, piece.revision(), state.committedProgress, piece.ticket(), state.waitingProgress);
            } else {
                Constants.LOG.debug("{}Client progress resync: revision={} committed={} ticket={} waiting={}",
                        Constants.LOG_TAG, piece.revision(), state.committedProgress, piece.ticket(), state.waitingProgress);
            }
            recoverProgress(state);
            return;
        }
        if (baseline && piece.offset() == 0 && !state.progress.matches(piece)) state.progress.clear();
        try {
            byte[] bytes = state.progress.accept(piece, JournalClientConnection.transferTime());
            if (bytes == null) return;
            var tables = JournalPersonalCodec.decode(bytes, piece.kind(), JournalPersonalCodec::readProgress);
            Map<ResourceLocation, TableProgress> previous = state.journalState.applyPublication(tables, baseline);
            if (baseline) {
                state.baselineProgressRevision = piece.revision();
                state.tableProgressRevisions.clear();
                state.projectedProgress.clear();
            } else {
                for (var id : previous.keySet()) {
                    state.tableProgressRevisions.put(id, piece.revision());
                    state.projectedProgress.remove(id);
                }
            }
            boolean first = !state.stateInitialized;
            state.committedProgress = piece.revision();
            state.stateInitialized = true;
            state.waitingProgress = false;
            state.progressRetried = false;
            stateRevision.incrementAndGet();
            if (Constants.LOOT_TRACE_ENABLED) {
                int tableCount = baseline ? state.journalState.getTables().size() : previous.size();
                if (baseline) {
                    Constants.LOG.info("{}Client progress committed: kind={} revision={} ticket={} tables={}",
                            Constants.LOG_TAG, piece.kind(), piece.revision(), piece.ticket(), tableCount);
                } else {
                    Constants.LOG.info("{}Client progress committed: kind={} revision={} ticket={} tables={} table_ids={}",
                            Constants.LOG_TAG, piece.kind(), piece.revision(), piece.ticket(), tableCount, previous.keySet());
                }
            }
            var visibilityChanged = new LinkedHashSet<ResourceLocation>();
            for (var id : previous.keySet()) {
                var before = previous.get(id);
                if ((before != null && before.isUnlocked()) != state.journalState.isTableUnlocked(id)) {
                    visibilityChanged.add(id);
                }
            }
            if (baseline) {
                for (var id : state.journalState.getTables().keySet()) {
                    if (!previous.containsKey(id) && state.journalState.isTableUnlocked(id)) visibilityChanged.add(id);
                }
            }
            JournalClientConnection.scenario().progressVisibilityChanged(visibilityChanged);
            if (!first) {
                Iterable<ResourceLocation> updated = baseline ? state.journalState.getTables().keySet() : previous.keySet();
                for (ResourceLocation id : updated) {
                    if (!state.pendingUnlocks.containsKey(id)) state.pendingUnlocks.put(id, previous.get(id));
                }
                flushUnlocks(state);
            }
        } catch (RuntimeException exception) {
            Constants.LOG.warn(Constants.LOG_TAG + "Failed to apply the archaeology progress transaction", exception);
            recoverProgress(state);
        }
    }

    /** 连接 tick 驱动缺片恢复和明确失败。 */
    static void tickProgress() {
        ConnectionState state = connectionState;
        if (state.progressFailed) return;
        long now = System.currentTimeMillis();
        if (state.progressDeadline == 0) state.progressDeadline = now + JournalTransferAssembly.RESPONSE_TIMEOUT_MS;
        if (state.progress.expired(now) || state.waitingProgress && !state.progress.active()
                && now >= state.progressDeadline) recoverProgress(state);
    }

    private static void recoverProgress(ConnectionState state) {
        if (state.progressRetried) {
            failProgress(state);
            return;
        }
        state.progress.clear();
        state.waitingProgress = true;
        state.progressRetried = true;
        state.progressDeadline = JournalClientConnection.transferTime() + JournalTransferAssembly.RESPONSE_TIMEOUT_MS;
        ClientNetwork.sendToServer(new RequestJournalStateFullPayload(++state.progressTicket));
    }

    private static void failProgress(ConnectionState state) {
        state.progress.clear();
        state.progressFailed = true;
        state.waitingProgress = false;
    }

    // 收到服务端的 100% 完成奖励通知：解析表名后走回调（与另两条解锁通知同一解耦方式）
    public static void receiveTableCompletionReward(NotifyTableCompletionRewardPayload payload) {
        ConnectionState state = connectionState;
        if ((!state.catalogInitialized || state.catalogWaiting || state.catalogLookup != null) && !state.catalogFailed) {
            state.pendingRewards.add(payload.tableId());
            return;
        }
        notifyReward(payload.tableId());
    }

    private static void flushRewards(ConnectionState state) {
        state.pendingRewards.forEach(ArchaeologyJournalClientState::notifyReward);
        state.pendingRewards.clear();
    }

    private static void notifyReward(ResourceLocation tableId) {
        Component tableName = catalogTables().containsKey(tableId) ? ClientLootTableLanguageStore.displayName(tableId)
                : Component.literal(tableId.getPath());
        Consumer<Component> notifier = tableCompletionNotifier;
        if (notifier != null) {
            notifier.accept(tableName);
        }
    }

    /** 首页在目录或进度变化时检查可查来源，包含历史物品和当前模拟候选。 */
    public static boolean hasSearchableItem() {
        var runtime = JournalClientConnection.scenario().runtimeCandidates();
        for (var table : connectionState.journalState.getTables().entrySet()) {
            var id = table.getKey();
            if (!table.getValue().isUnlocked() || !connectionState.index.tables().containsKey(id)) continue;
            var progress = Objects.requireNonNull(projectProgress(id));
            if (!progress.collectedItemIds().isEmpty()
                    || directItems(id).stream().anyMatch(item -> progress.isItemUnlocked(item.signature()))
                    || runtime != null && id.equals(runtime.table()) && runtime.directByItem().values().stream()
                            .flatMap(List::stream).anyMatch(item -> progress.isItemUnlocked(item.signature()))) return true;
        }
        return false;
    }

    /** 快捷搜索检查当前目录中的可见候选与玩家跨表的实际获得记录。 */
    public static boolean hasItemSearchResult(ResourceLocation itemId) {
        for (var candidate : connectionState.index.itemTables(itemId).entrySet()) {
            if (!canReadTableDetail(candidate.getKey())) continue;
            var progress = Objects.requireNonNull(projectProgress(candidate.getKey()));
            if (candidate.getValue().stream().anyMatch(progress::isItemUnlocked)) return true;
        }
        var runtime = JournalClientConnection.scenario().runtimeCandidates();
        if (runtime != null && canReadTableDetail(runtime.table())) {
            var progress = Objects.requireNonNull(projectProgress(runtime.table()));
            if (runtime.directByItem().getOrDefault(itemId, List.of()).stream()
                    .anyMatch(item -> progress.isItemUnlocked(item.signature()))) {
                return true;
            }
        }
        for (var entry : connectionState.journalState.getTables().entrySet()) {
            if (!entry.getValue().isUnlocked() || !connectionState.index.tables().containsKey(entry.getKey())) {
                continue;
            }
            var progress = Objects.requireNonNull(projectProgress(entry.getKey()));
            if (progress.collectedItemIds().contains(itemId)) {
                return true;
            }
        }
        return false;
    }

    /** 目录消费者共享同一批轻量摘要，按表定位时无需构造详情。 */
    public static SequencedMap<ResourceLocation, TableSummary> catalogTables() {
        return connectionState.index.tables();
    }

    /** 直属摘要驱动物品搜索和目录行计数。 */
    public static List<ItemSummary> directItems(ResourceLocation table) {
        return connectionState.index.directItems(table);
    }

    /** 子表预览和介绍按目录拓扑去重读取摘要。 */
    public static List<ItemSummary> subtreeItems(ResourceLocation table) {
        return connectionState.index.subtreeItems(table);
    }

    /** 静态完成分母在目录提交时按服务端发布的资格去重。 */
    public static Set<LootResultSignature> completionSignatures(ResourceLocation table) {
        return connectionState.index.completion(table);
    }

    /** 分类与父子关系来自同一个已提交的索引。 */
    public static CatalogStructure getCatalogStructure() {
        return connectionState.index.structure();
    }

    public static long getStateRevision() {
        return stateRevision.get();
    }

    public static ArchaeologyJournalState getState() {
        return connectionState.journalState;
    }

    static void resetConnectionMemory() {
        var lookup = connectionState.catalogLookup;
        if (lookup != null) lookup.cancel(false);
        connectionState = new ConnectionState();
        stateRevision.incrementAndGet();
    }

    private static void flushUnlocks(ConnectionState state) {
        if (!state.catalogInitialized || state.catalogWaiting || state.catalogLookup != null || state.pendingUnlocks.isEmpty()) return;
        List<Component> newTables = new ArrayList<>();
        List<Component> itemNames = new ArrayList<>();
        List<ItemStack> itemIcons = new ArrayList<>();
        state.pendingUnlocks.forEach((tableId, oldProgress) -> {
            var table = state.index.tables().get(tableId);
            if (table == null) return;
            TableProgress newProgress = state.journalState.getTable(tableId);
            if (newProgress == null || !newProgress.isUnlocked()) return;
            if (oldProgress == null || !oldProgress.isUnlocked()) {
                newTables.add(ClientLootTableLanguageStore.displayName(tableId));
            }
            collectItemUnlocks(table, newProgress, oldProgress, itemNames, itemIcons);
        });
        state.pendingUnlocks.clear();
        notifyUnlocks(newTables, itemNames, itemIcons);
    }

    // 通知注册的回调；若未注册则静默忽略
    private static void notifyUnlocks(List<Component> newTables, List<Component> itemNames, List<ItemStack> itemIcons) {
        if (!newTables.isEmpty()) {
            Consumer<List<Component>> tn = tableUnlockNotifier;
            if (tn != null) tn.accept(newTables);
        }
        if (!itemNames.isEmpty()) {
            BiConsumer<List<Component>, List<ItemStack>> in = itemUnlockNotifier;
            if (in != null) in.accept(itemNames, itemIcons);
        }
    }

    // 收集单个表中物品的新解锁
    private static void collectItemUnlocks(TableSummary table,
                                           TableProgress newProgress,
                                           @Nullable TableProgress oldProgress,
                                           List<Component> outNames,
                                           List<ItemStack> outIcons) {
        if (newProgress.isAllItemsUnlocked() && (oldProgress == null || !oldProgress.isAllItemsUnlocked())) {
            return;
        }
        Set<LootResultSignature> declaredSignatures = new LinkedHashSet<>();
        for (ItemSummary item : table.items()) {
            var signature = item.signature();
            if (declaredSignatures.add(signature) && oldProgress != null
                    && newProgress.isItemUnlocked(signature) && !oldProgress.isItemUnlocked(signature)) {
                appendItemUnlock(signature, item.customName(), outNames, outIcons);
            }
        }
        for (var signature : newProgress.getItemSignatures()) {
            if (declaredSignatures.contains(signature) || !BuiltInRegistries.ITEM.containsKey(signature.itemId())) {
                continue;
            }
            var recorded = Objects.requireNonNull(newProgress.getItemProgress(signature));
            if (recorded.isUnlocked() && (oldProgress == null || !oldProgress.isItemUnlocked(signature))) {
                appendItemUnlock(signature, null, outNames, outIcons);
            }
        }
    }

    private static void appendItemUnlock(LootResultSignature signature, @Nullable Component customName,
                                         List<Component> names, List<ItemStack> icons) {
        var itemId = signature.itemId();
        ItemStack icon = JournalClientConnection.previewSignature(signature);
        if (icon.isEmpty()) {
            icon = new ItemStack(BuiltInRegistries.ITEM.get(itemId));
        }
        names.add(CatalogIndexData.displayName(itemId, customName));
        icons.add(icon);
    }
}
