package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationJob.Output;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.SubmissionOutcome;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogSimulationSubmission;
import com.meteorite.unsuspiciousblock.core.loottable.cache.BlackboxProbeFingerprint;
import com.meteorite.unsuspiciousblock.core.loottable.cache.MeasurementFingerprint;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogSimulationSubmission.Publication;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.SiteKey;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.network.journal.CatalogSimulationDelivery;
import com.meteorite.unsuspiciousblock.core.network.journal.CatalogSimulationDelivery.DeliveredPreview;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 战利品概率模拟主线程 tick 驱动器。
 * <p>
 * 主线程捕获生效规则并发布结果。后台执行已绑定场景的概率计划。
 * <p>
 * 改为在服务端每 tick 末尾（{@code END_SERVER_TICK}）由 {@link #tick(MinecraftServer)} 消费队列，
 * 每个 tick 按固定时间预算推进可续跑任务，复杂表会跨多个 tick 保留进度。
 * <p>
 * <b>去重键是 {@code (表, 输入)} 而不是表</b>（决策 38）：抽样次数与参数进入了输入身份，
 * 同一张表的两个参数组合是两个不同的问题，按表去重会让后一个请求把前一个顶掉。
 * <p>
 * 玩家正在查看的场景先于已解锁表的基准求值。
 * 模拟仅消费与服务器有效资源一致的目录代次。
 */
public final class LootProbabilitySimulationWorker {
    /**
     * 每 tick 用于准备和提交概率任务的时间预算。
     */
    static final long TICK_BUDGET_NANOS = 15_000_000L;
    /** 纯后台空闲预热（恢复磁盘命中与推进低优基准）的温和单 tick 预算。 */
    private static final long PREWARM_TICK_BUDGET_NANOS = 8_000_000L;
    /** 空闲预热向低优队列补齐任务的背压水位上限。 */
    private static final int PREWARM_LOW_QUEUE_WATERMARK = 4;

    /** 含玩家等待者的工作上限，覆盖排队和正在运行的任务。 */
    private static final int MAX_PENDING_PLAYER_REQUESTS = 32;

    /**
     * 每个玩家同时可有的在途请求数（决策 15）。连点场景是真实攻击面，限流按玩家计数。
     */
    private static final int MAX_IN_FLIGHT_PER_PLAYER = 2;

    private static final class ThreadCpuProfile {
        private static final ThreadMXBean BEAN = ManagementFactory.getThreadMXBean();
        private static final boolean ENABLED = BEAN.isCurrentThreadCpuTimeSupported() && BEAN.isThreadCpuTimeEnabled();
    }

    /**
     * 单例，随服务端生命周期创建/销毁
     */
    private static volatile LootProbabilitySimulationWorker instance;

    /**
     * 高优先级队列（玩家按需请求，插队）
     */
    private final Deque<WorkItem> highQueue = new ArrayDeque<>();
    /**
     * 已解锁表的基准请求。
     */
    private final Deque<WorkItem> lowQueue = new ArrayDeque<>();
    /**
     * 已入队任务索引，同一目录代次、表内容与输入共用任务。
     */
    private final Map<WorkKey, WorkItem> enqueued = new HashMap<>();
    /**
     * 每玩家在途请求计数——入队时加、完成时减；玩家退出时残留由上限自行收敛。
     */
    private final Map<UUID, Integer> playerInFlight = new HashMap<>();
    private final Set<CaptureWarning> captureWarnings = new HashSet<>();
    private final Set<ResourceLocation> fusedModifiers = new HashSet<>();
    private final ExecutorService computation = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "USB loot probability");
        thread.setDaemon(true);
        return thread;
    });

    private WorkItem current;
    private int pendingPlayerTasks;
    private @Nullable WorkItem cacheRequest;
    private int preemptions;
    private int exhaustedTicks;
    private int completedJobs;
    private int failedJobs;
    private int discardedJobs;
    private long cacheSummaryGeneration;
    private int measurementHits;
    private int measurementBaselineHits;
    private int measurementMisses;
    private int measurementUnfingerprintable;
    private int blackboxHits;

    private LootProbabilitySimulationWorker() {
    }

    /**
     * 创建并注册单例（服务端启动时调用）
     */
    public static void start() {
        if (instance != null) {
            Constants.LOG.warn(Constants.LOG_TAG + "Loot simulation worker is already running");
            return;
        }
        instance = new LootProbabilitySimulationWorker();
        Constants.LOG.debug(Constants.LOG_TAG + "Loot simulation worker started");
    }

    /**
     * 销毁单例（服务端停止时调用）
     */
    public static void stop() {
        LootProbabilitySimulationWorker worker = instance;
        if (worker != null) {
            worker.retire();
            worker.computation.shutdownNow();
        }
        instance = null;
        Constants.LOG.debug(Constants.LOG_TAG + "Loot simulation worker stopped");
    }

    /**
     * 取得当前实例，未启动时返回 null
     */
    public static LootProbabilitySimulationWorker get() {
        return instance;
    }

    /**
     * 便捷方法：若实例存在则驱动一次 tick（供平台 tick 事件调用）
     */
    public static void tickIfPresent(MinecraftServer server) {
        LootProbabilitySimulationWorker worker = instance;
        if (worker != null) worker.tick(server);
    }

    /**
     * 一个待模拟的输入。
     *
     * @param ref 当前目录签发的调用引用
     * @param requester  场景查询的请求者；共享基准为 {@code null}
     */
    public record SimulationRequest(LootInvocationRef ref, TableDefinition rawTable,
                                    CatalogTopology.View catalogView, LootInvocationPlan plan,
                                    Map<ResourceLocation, List<LootInvocationAddress>> callGroups,
                                    RuleInputs rules, LootConditionTrials conditionTrials,
                                    @Nullable UUID requester, @Nullable SimulationTicket ticket, boolean baseline,
                                    LootEnchantmentInputs enchantments, @Nullable MeasurementFingerprint fingerprint,
                                    BlackboxLootTrial.Binding binding, long personalRevision,
                                    @Nullable ReplayInputs replay) {
        public SimulationRequest {
            callGroups = Map.copyOf(callGroups);
            if (!ref.address().equals(plan.address())) {
                throw new IllegalArgumentException("Simulation plan belongs to a different invocation");
            }
        }

        /** 把同一次绑定的持久化键交给工作项，提交时沿用该输入快照。 */
        public SimulationRequest withFingerprint(@Nullable MeasurementFingerprint value) {
            return new SimulationRequest(ref, rawTable, catalogView, plan, callGroups, rules, conditionTrials,
                    requester, ticket, baseline, enchantments, value, binding, personalRevision, replay);
        }

        /** 固定发现边、子请求和持久键；不完整的回放只交付当次结果。 */
        public SimulationRequest withReplay(@Nullable ReplayInputs inputs) {
            return new SimulationRequest(ref, rawTable, catalogView, plan, callGroups, rules, conditionTrials,
                    requester, ticket, baseline, enchantments, fingerprint, binding, personalRevision, inputs);
        }

        /** 当前输入具备合法执行站点时返回试抽目标。 */
        public BlackboxLootTrial.@Nullable Target probe() {
            return binding.target();
        }

        /** 从签发地址取得分片和求值共用的表身份。 */
        public ResourceLocation tableId() { return ref.address().tableId(); }

        /** 物理透传位点独立于可导航子表，原生预览不执行修改器。 */
        public List<LootCallSite> discoveries() {
            var address = ref.address();
            if (!address.mode().runsModifiers() || address.path().size() >= LootInvocationAddress.MAX_PATH) return List.of();
            return catalogView.discoveries().stream()
                    .filter(site -> site.position().length() <= LootInvocationAddress.MAX_POSITION).toList();
        }

        /** 从调用令牌取得代次，提交时据此拒绝重载前的任务。 */
        public long generation() { return ref.generation(); }

        /** 使用已规范化的输入作为任务与测量的共同键。 */
        public SimulationInput input() { return plan.input(); }

        private WorkKey dedupKey() {
            var site = probe() == null ? null : probe().key();
            return new WorkKey(ref.generation(), ref.address(), input(), enchantments, site, binding.missingSite(), personalRevision);
        }
    }

    /** 编译前按物理调用去重的子请求及对应的黑箱持久输入。 */
    public record ReplayInputs(Map<ChildCallKey, SimulationRequest> children, @Nullable BlackboxProbeFingerprint.Inputs key) {
        public ReplayInputs {
            children = Map.copyOf(children);
        }
    }

    /** 一次概率请求使用的同代资源、规则与物品身份。 */
    public record RuleInputs(LootTableSourceSnapshot tables, LootRuleSet modifiers, LootSignaturePolicy identity) {}

    private record WorkKey(long generation, LootInvocationAddress address, SimulationInput input,
                           LootEnchantmentInputs enchantments,
                            @Nullable SiteKey probe, boolean missingSite, long personalRevision) {}

    /** 客户端请求与已签发调用引用的配对。 */
    public record SimulationTicket(long requestId, LootInvocationRef ref) {}

    /** 个人模拟工作的队列受理结果。 */
    public enum EnqueueOutcome { ACCEPTED, REJECTED_QUEUE_FULL, PLAYER_LIMIT }

    /**
     * 受理玩家模拟请求。
     */
    public EnqueueOutcome enqueuePlayerRequest(SimulationRequest request, @Nullable SimulationMeasurement measurement,
                                                @Nullable BlackboxLootEvidence blackbox) {
        WorkKey key = request.dedupKey();
        UUID player = request.requester();
        WorkItem item = this.enqueued.get(key);
        if (item != null && item.requesters.containsKey(player)) {
            item.requesters.put(player, request.ticket());
            return EnqueueOutcome.ACCEPTED;
        }
        if (this.playerInFlight.getOrDefault(player, 0) >= MAX_IN_FLIGHT_PER_PLAYER) {
            return EnqueueOutcome.PLAYER_LIMIT;
        }
        boolean takesTaskSlot = item == null || item.requesters.isEmpty();
        if (takesTaskSlot && this.pendingPlayerTasks >= MAX_PENDING_PLAYER_REQUESTS) {
            return EnqueueOutcome.REJECTED_QUEUE_FULL;
        }

        if (item == null) {
            item = new WorkItem(request, Priority.HIGH, measurement, blackbox);
            this.enqueued.put(key, item);
            this.highQueue.addLast(item);
        } else {
            promote(item);
        }
        item.requesters.put(player, request.ticket());
        this.playerInFlight.merge(player, 1, Integer::sum);
        if (takesTaskSlot) {
            this.pendingPlayerTasks++;
        }
        return EnqueueOutcome.ACCEPTED;
    }

    /** 缓存状态询问可抢占同一任务，或启动一个有界的无票据高优求值。 */
    public boolean enqueueCacheRequest(SimulationRequest request, @Nullable BlackboxLootEvidence blackbox) {
        var key = request.dedupKey();
        var existing = enqueued.get(key);
        if (existing != null) {
            promote(existing);
            return true;
        }
        if (cacheRequest != null) return false;
        var item = new WorkItem(request, Priority.HIGH, null, blackbox);
        cacheRequest = item;
        enqueued.put(key, item);
        highQueue.addLast(item);
        return true;
    }

    /** 已解锁的共享基准按身份去重，玩家打开该场景时可提升同一任务。 */
    public void enqueueBaseline(SimulationRequest request) {
        WorkItem existing = this.enqueued.get(request.dedupKey());
        if (existing != null) {
            existing.publication = Publication.BASELINE;
            return;
        }
        WorkItem item = new WorkItem(request, Priority.LOW, null, null);
        this.enqueued.put(request.dedupKey(), item);
        this.lowQueue.addLast(item);
    }

    /** 发现边合批发布时让在途玩家请求先完成。 */
    public boolean hasPlayerRequests() {
        return pendingPlayerTasks != 0;
    }

    /** 退役任务并返回尚未结束的玩家请求。 */
    public List<CatalogSimulationSubmission> retire() {
        logCacheSummary();
        for (WorkItem item : this.enqueued.values()) {
            if (item.job != null) item.job.cancel();
            if (item.children != null && item.children.job != null) item.children.job.cancel();
        }
        List<CatalogSimulationSubmission> waiting = this.enqueued.values().stream()
                .filter(item -> !item.requesters.isEmpty())
                .map(item -> new CatalogSimulationSubmission(item.request, item.publication, item.requesters))
                .toList();
        highQueue.clear();
        lowQueue.clear();
        current = null;
        enqueued.clear();
        playerInFlight.clear();
        captureWarnings.clear();
        pendingPlayerTasks = 0;
        cacheRequest = null;
        resetQueueStats();
        return waiting;
    }

    /**
     * 判断当前是否仍有模拟任务。
     */
    public boolean isBusy() {
        return this.current != null || !this.enqueued.isEmpty();
    }

    /**
     * 由服务端 tick 末尾调用：在主线程按 {@link #TICK_BUDGET_NANOS} 软预算推进任务。
     * 主线程准备和提交结果，后台线程仅消费已绑定的规则。
     */
    public void tick(MinecraftServer server) {
        ArchaeologyJournalServerCatalog.refreshLootConfiguration(server);
        if (!ArchaeologyJournalServerCatalog.canExecute(server)) return;
        long tickStartNanos = System.nanoTime();
        long deadlineNanos = tickStartNanos + TICK_BUDGET_NANOS;
        long prewarmDeadlineNanos = tickStartNanos + PREWARM_TICK_BUDGET_NANOS;
        long drainedGeneration = 0L;
        ServerLevel level = server.overworld();

        prioritizePlayers();

        boolean didWork = false;
        boolean advancedProbe = false;
        while (true) {
            if (this.current == null) {
                if (highQueue.isEmpty() && lowQueue.size() < PREWARM_LOW_QUEUE_WATERMARK
                        && System.nanoTime() < prewarmDeadlineNanos) {
                    didWork |= refillIdlePrewarm(server, prewarmDeadlineNanos);
                }
                this.current = pollNext();
            }
            if (this.current == null) {
                break;
            }
            long activeDeadline = this.current.priority == Priority.HIGH ? deadlineNanos : prewarmDeadlineNanos;
            if (didWork && System.nanoTime() >= activeDeadline) {
                break;
            }
            didWork = true;
            if (advanceCurrent(server, level, activeDeadline, !advancedProbe)) {
                drainedGeneration = this.current.request.generation();
                advancedProbe |= this.current.probe != null;
                this.current = null;
            } else {
                break;
            }
        }
        if (Constants.LOOT_PROFILE_ENABLED && System.nanoTime() >= deadlineNanos && isBusy()) exhaustedTicks++;
        if (drainedGeneration != 0L && this.current == null && highQueue.isEmpty() && lowQueue.isEmpty()) {
            if (Constants.LOOT_PROFILE_ENABLED && completedJobs + failedJobs + discardedJobs > 0) {
                Constants.LOG.info(Constants.LOG_TAG + "Loot simulation queue drained: generation={} completed={} failed={} discarded={} priority_switches={} budget_limited_ticks={}",
                        drainedGeneration, completedJobs, failedJobs, discardedJobs, preemptions, exhaustedTicks);
            }
            resetQueueStats();
        }
        if (cacheSummaryGeneration != 0L && !isBusy() && ArchaeologyJournalServerCatalog.prewarmStatus().pending() == 0) {
            logCacheSummary();
        }
    }

    private boolean refillIdlePrewarm(MinecraftServer server, long prewarmDeadlineNanos) {
        boolean progressed = false;
        while (lowQueue.size() < PREWARM_LOW_QUEUE_WATERMARK && System.nanoTime() < prewarmDeadlineNanos) {
            switch (ArchaeologyJournalServerCatalog.advancePrewarm(server, this)) {
                case HIT, SKIPPED, ENQUEUED -> progressed = true;
                case EMPTY -> {
                    return progressed;
                }
            }
        }
        return progressed;
    }

    /** 记录从磁盘恢复的测量，供当前代次的缓存摘要汇总。 */
    public void recordMeasurementHit(long generation, boolean baseline) {
        if (!Constants.LOOT_PROFILE_ENABLED) {
            return;
        }
        cacheSummaryGeneration = generation;
        measurementHits++;
        if (baseline) measurementBaselineHits++;
    }

    /** 记录一次测量查盘未命中，确保全未命中的冷启动同样输出缓存摘要。 */
    public void recordMeasurementMiss(long generation) {
        if (!Constants.LOOT_PROFILE_ENABLED) {
            return;
        }
        cacheSummaryGeneration = generation;
        measurementMisses++;
    }

    /** 记录一次因缺少稳定指纹而跳过查盘的测量查询。 */
    public void recordMeasurementUnfingerprintable(long generation) {
        if (!Constants.LOOT_PROFILE_ENABLED) {
            return;
        }
        cacheSummaryGeneration = generation;
        measurementUnfingerprintable++;
    }

    /** 从黑箱试抽区恢复一次常规场景证据。 */
    public void recordBlackboxHit(long generation) {
        if (!Constants.LOOT_PROFILE_ENABLED) {
            return;
        }
        cacheSummaryGeneration = generation;
        blackboxHits++;
    }

    /** 资源重载和显式重建重置熔断，发现边合批发布沿用本代故障记录。 */
    public void resetFuses() {
        fusedModifiers.clear();
    }

    /** 熔断状态由当前资源代次的工作器维护。 */
    public boolean isFused(ResourceLocation modifier) {
        return fusedModifiers.contains(modifier);
    }

    boolean firstSlowCapture(SimulationRequest request) {
        return captureWarnings.add(new CaptureWarning(request.generation(), request.tableId(), request.input().environment()));
    }

    private record CaptureWarning(long generation, ResourceLocation table, SimulationInput.Environment environment) {}

    private void logCacheSummary() {
        if (cacheSummaryGeneration == 0L) return;
        Constants.LOG.info(
                "{}Loot cache summary: generation={} measurement_hits={} measurement_baseline_hits={} blackbox_hits={} measurement_misses={} measurement_unfingerprintable={}",
                Constants.LOG_TAG, cacheSummaryGeneration, measurementHits, measurementBaselineHits, blackboxHits,
                measurementMisses, measurementUnfingerprintable);
        cacheSummaryGeneration = 0L;
        measurementHits = 0;
        measurementBaselineHits = 0;
        measurementMisses = 0;
        measurementUnfingerprintable = 0;
        blackboxHits = 0;
    }

    private void prioritizePlayers() {
        if (highQueue.isEmpty() || current == null || current.priority == Priority.HIGH) return;
        // 求值线程只有一个，撤回后台作业才可让打开页面的请求立即取得执行权。
        if (current.job != null) {
            current.job.cancel();
            current.job = null;
        }
        lowQueue.addFirst(current);
        current = null;
        preemptions++;
    }

    private void resetQueueStats() {
        this.preemptions = 0;
        this.exhaustedTicks = 0;
        this.completedJobs = 0;
        this.failedJobs = 0;
        this.discardedJobs = 0;
    }

    private WorkItem pollNext() {
        WorkItem item = this.highQueue.pollFirst();
        return item != null ? item : this.lowQueue.pollFirst();
    }

    // 返回 true 表示当前任务已经完成或失败，可继续消费预算内的下一任务。
    private boolean advanceCurrent(MinecraftServer server, ServerLevel level, long deadlineNanos, boolean allowProbe) {
        WorkItem item = this.current;
        if (Constants.LOOT_PROFILE_ENABLED && item.startedNanos == 0L) {
            item.startedNanos = System.nanoTime();
        }
        long sliceStartNanos = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
        long sliceStartCpuNanos = Constants.LOOT_PROFILE_ENABLED ? currentThreadCpuTime() : 0L;
        LootProbabilitySimulator.SimResult completedResult;
        try {
            if (item.job == null) {
                if (item.request.probe() != null && item.cachedBlackbox == null) {
                    item.cachedBlackbox = ArchaeologyJournalServerCatalog.rememberedProbe(item.request);
                }
                var output = item.request.probe() != null && item.cachedBlackbox == null ? Output.REPLAY : Output.MEASUREMENT;
                item.job = new LootProbabilitySimulationJob(level, item.request, item.cachedMeasurement, output);
            }
            boolean completed = item.job.advance(this.computation, deadlineNanos, this);
            if (!completed) {
                var preview = item.job.takePreview();
                if (preview != null) {
                    publishPreview(server, item, preview, null);
                    item.job.startSampling(this.computation);
                }
                return false;
            }
            completedResult = item.job.result();
            var target = item.request.probe();
            if (completedResult != null && completedResult.successful() && target != null && item.cachedBlackbox == null
                    && item.priority == Priority.HIGH && !item.requesters.isEmpty()
                    && item.requesters.keySet().stream().anyMatch(id -> server.getPlayerList().getPlayer(id) != null)) {
                if (!allowProbe) return false;
                if (item.probe == null) {
                    if (item.children == null) item.children = new ChildSolutions(Objects.requireNonNull(item.request.replay()));
                    if (!item.children.advance(level, deadlineNanos)) return false;
                    item.probe = new BlackboxLootProbe(item.request, target, item.job.probePrograms(),
                            completedResult.measurement(), item.children.solved,
                            fusedModifiers, id -> {
                        fusedModifiers.add(id);
                        ArchaeologyJournalServerCatalog.invalidateBlackboxEvidence(server, item.request.generation(), id);
                    });
                }
                long now = System.nanoTime();
                if (now >= deadlineNanos) return false;
                long probeDeadline = Math.min(deadlineNanos, now + BlackboxLootProbe.TICK_BUDGET_NANOS);
                if (!item.probe.advance(probeDeadline, ++item.probeTicks == WorkItem.PROBE_TICKS)) {
                    boolean checkpoint = item.probe.takePreview();
                    if (checkpoint || !item.previewDelivered) {
                        var preview = new LootProbabilitySimulator.SimResult(completedResult.tableId(),
                                completedResult.input(), completedResult.measurement(), true, false);
                        publishPreview(server, item, preview, checkpoint ? item.probe.evidence() : null);
                    }
                    return false;
                }
                item.probe.logFinished();
            }
        } finally {
            if (Constants.LOOT_PROFILE_ENABLED) {
                item.activeNanos += System.nanoTime() - sliceStartNanos;
                item.activeCpuNanos += currentThreadCpuTime() - sliceStartCpuNanos;
            }
        }
        complete(server, item, completedResult);
        return true;
    }

    private static void publishPreview(MinecraftServer server, WorkItem item, LootProbabilitySimulator.SimResult preview,
                                       @Nullable BlackboxLootEvidence blackbox) {
        if (item.requesters.isEmpty()) return;
        var submission = new CatalogSimulationSubmission(item.request, item.publication, item.requesters);
        item.deliveredPreviews.putAll(CatalogSimulationDelivery.deliverPreview(server,
                ArchaeologyJournalServerCatalog.commitSimulated(preview, submission, server, blackbox)));
        item.previewDelivered = true;
    }

    private void complete(MinecraftServer server, WorkItem item,
                          @Nullable LootProbabilitySimulator.SimResult result) {
        this.enqueued.remove(item.request.dedupKey());
        if (cacheRequest == item) cacheRequest = null;
        if (item.publication == Publication.BASELINE) ArchaeologyJournalServerCatalog.finishBaseline(item.request);
        if (!item.requesters.isEmpty()) {
            this.pendingPlayerTasks--;
            for (UUID waiter : item.requesters.keySet()) {
                this.playerInFlight.computeIfPresent(waiter, (player, count) -> count == 1 ? null : count - 1);
            }
        }
        if (result == null) {
            this.discardedJobs++;
            return;
        }
        var request = item.request;
        if (item.children != null && (!item.job.replayReproducible() || !item.children.reproducible)) {
            request = request.withReplay(null);
        }
        var submission = new CatalogSimulationSubmission(request, item.publication, item.requesters);
        long publishStart = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
        var blackbox = item.probe == null ? item.cachedBlackbox : item.probe.evidence();
        if (item.probe != null) blackbox.logResult(item.request, "simulation");
        if (blackbox != null && blackbox.modifiers().stream().anyMatch(fusedModifiers::contains)) {
            blackbox = null;
        }
        var published = ArchaeologyJournalServerCatalog.commitSimulated(result, submission, server, blackbox);
        CatalogSimulationDelivery.deliver(server, published, item.deliveredPreviews);
        long finishedNanos = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
        SubmissionOutcome outcome = published.outcome();
        switch (outcome) {
            case FAILED -> this.failedJobs++;
            case STALE, DUPLICATE -> {
                this.discardedJobs++;
                Constants.LOG.debug(Constants.LOG_TAG + "Loot simulation result discarded: table={} generation={} outcome={}",
                        item.request.tableId(), item.request.generation(), outcome);
            }
            case COMMITTED, NO_WAITERS -> {
                item.job.commitMeasurement(submission.publishesBaseline(), result.measurement());
                this.completedJobs++;
                if (Constants.LOOT_PROFILE_ENABLED) {
                    Constants.LOG.info(Constants.LOG_TAG + "Loot simulation completed: table={} publication={} environment={} generation={} input={} requests={} probe_ticks={}"
                                    + " samples={} elapsed_ms={} server_active_ms={} server_cpu_ms={} capture_us={} publish_us={} plan_us={} compile_us={}",
                            item.request.tableId(), item.publication, item.request.input().environment(), item.request.generation(),
                            item.request.input().key(), item.requesters.values().stream().map(SimulationTicket::requestId).toList(), item.probeTicks,
                            item.job.samples(), (finishedNanos - item.startedNanos) / 1_000_000,
                            item.activeNanos / 1_000_000, item.activeCpuNanos / 1_000_000,
                            item.job.captureMicros(), (finishedNanos - publishStart) / 1_000,
                            item.job.planMicros(), item.job.compileMicros());
                    Constants.LOG.info("{}Loot simulation details: table={} input={} {} {}", Constants.LOG_TAG,
                                    item.request.tableId(), item.request.input().key(), item.job.samplingSummary(),
                                    item.job.evaluationDiagnostics());
                }
            }
        }
    }

    // JVM 未启用线程 CPU 计量时用 0 表示无计量。
    private static long currentThreadCpuTime() {
        return ThreadCpuProfile.ENABLED ? ThreadCpuProfile.BEAN.getCurrentThreadCpuTime() : 0L;
    }

    private void promote(WorkItem item) {
        if (item.priority == Priority.HIGH) {
            return;
        }
        item.priority = Priority.HIGH;
        if (item != this.current && this.lowQueue.remove(item)) {
            this.highQueue.addFirst(item);
        }
    }

    /**
     * 可排队并保留续跑任务状态的工作项。
     */
    private static final class WorkItem {
        private static final int PROBE_TICKS = 40;
        private int probeTicks;
        private final SimulationRequest request;
        private final @Nullable SimulationMeasurement cachedMeasurement;
        private @Nullable BlackboxLootEvidence cachedBlackbox;
        private final Map<UUID, SimulationTicket> requesters = new LinkedHashMap<>();
        private final Map<UUID, DeliveredPreview> deliveredPreviews = new HashMap<>();
        private Priority priority;
        private Publication publication;
        private LootProbabilitySimulationJob job;
        private @Nullable BlackboxLootProbe probe;
        private @Nullable ChildSolutions children;
        private boolean previewDelivered;
        private long startedNanos;
        private long activeNanos;
        /**
         * 服务端线程在这些调度切片中消耗的 CPU 时间。
         */
        private long activeCpuNanos;

        private WorkItem(SimulationRequest request, Priority priority, @Nullable SimulationMeasurement cachedMeasurement,
                         @Nullable BlackboxLootEvidence cachedBlackbox) {
            this.cachedMeasurement = cachedMeasurement;
            this.cachedBlackbox = cachedBlackbox;
            this.request = request;
            this.priority = priority;
            this.publication = request.baseline() ? Publication.BASELINE : Publication.REQUEST_ONLY;
        }
    }

    /** 目录已切断动态环。一个宿主场景中相同子调用共用作业，先完成子表再启动父表确认。 */
    private final class ChildSolutions {
        private final Map<ChildCallKey, SimulationRequest> pending;
        private final Map<ChildCallKey, ChildProbabilityMath.Solution> solved = new HashMap<>();
        private @Nullable LootProbabilitySimulationJob job;
        private boolean reproducible = true;

        private ChildSolutions(ReplayInputs replay) {
            pending = new LinkedHashMap<>(replay.children());
        }

        private boolean advance(ServerLevel level, long deadline) {
            var iterator = pending.entrySet().iterator();
            while (iterator.hasNext()) {
                if (System.nanoTime() >= deadline) return false;
                var entry = iterator.next();
                if (job == null) {
                    job = new LootProbabilitySimulationJob(level, entry.getValue(), null, Output.CHILD);
                }
                if (!job.advance(computation, deadline, LootProbabilitySimulationWorker.this)) {
                    return false;
                }
                var result = job.result();
                if (result != null && result.successful() && job.completeCapture() && !job.distributions().isEmpty()) {
                    reproducible &= job.replayReproducible();
                    solved.put(entry.getKey(), new ChildProbabilityMath.Solution(job.distributions()));
                } else {
                    reproducible = false;
                }
                job = null;
                iterator.remove();
            }
            return true;
        }
    }

    private enum Priority {
        HIGH,
        LOW
    }

}
