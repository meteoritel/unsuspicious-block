package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges;
import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.cache.BlackboxProbeFingerprint;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.ReplayInputs;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.ChildContextKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Slot;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Effect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet.OutputOrigins;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogDisplayDerivation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BranchModel;
import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.item.ModItems;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState.TableProgress;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.journal.tracking.JournalCompletionRewardChecker;
import com.meteorite.unsuspiciousblock.core.journal.tracking.LootRuntimeObservation.Limit;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.Snapshot;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.CompiledLootTable;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionPreviewContext;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootTableCompiler;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGate;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGateAnalysis;
import com.meteorite.unsuspiciousblock.core.loottable.cache.BlackboxLootData;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheStorage;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Entries;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableNames;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection.ChildEntrance;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.ConditionReport;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootDebugMode;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite.Kind;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.NativeInjection;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Position;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnchantmentInputs;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationTicket;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulator.SimResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootTableContextPrior;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.MeasurementInputs;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationProfile;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationScenarioPlanner;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.network.journal.CatalogSimulationDelivery;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalCatalogHandler;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalStateHandler;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioCachePayload.CacheOutcome;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncUntrackedCatalogNoticePayload.Entry;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncUntrackedCatalogNoticePayload.Reason;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncUntrackedCatalogNoticePayload;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nullable;

/**
 * 构建和发布服务端考古目录，调度按需概率模拟。
 * 主线程一次发布目录、配置与签名策略，模拟结果按目录代次校验后提交。
 */
public final class ArchaeologyJournalServerCatalog {
    private static final int DYNAMIC_STATE_CHECK_TICKS = 20;
    private static final int SMELTING_CHECK_TICKS = 100;
    private static final int MAX_AUTO_REFRESH_BACKOFF_TICKS = 1200;
    // 逐条下发的上限；超出部分只保留总数，提示行不随表数量无限膨胀。
    private static final int UNTRACKED_NOTICE_LIMIT = 64;

    private static volatile Applied applied;
    private static long generationCounter;
    private static boolean loadAttempted;
    private static boolean rebuildFailed;
    private static final AtomicBoolean CONFIGURATION_REFRESH_REQUESTED = new AtomicBoolean();
    private static ResourceAnalysis resourceAnalysis;

    private ArchaeologyJournalServerCatalog() {
    }

    /**
     * 首次启动时构建目录。后续失败由重载或管理命令触发重试。
     */
    public static void ensureLoaded(MinecraftServer server) {
        if (!loadAttempted) {
            rebuild(server, ServerLootTableConfigManager.snapshot(), false);
        }
    }

    /** 空闲于实际抽取之外，每个 tick 最多预热一张新遇见的表。 */
    public static void tick(MinecraftServer server) {
        ensureLoaded(server);
        var resources = resourceAnalysis;
        var current = applied;
        if (resources != null && current != null && current.catalog().matchesResources(server)) {
            resources.warmEncounter(current.preview());
            var discoveries = resources.discoveries;
            boolean pending = discoveries.changed();
            discoveries.drain();
            discoveries.flush();
            if (!pending && discoveries.changed()) resources.nextPublication = server.getTickCount() + DYNAMIC_STATE_CHECK_TICKS;
            if (discoveries.changed() && server.getTickCount() >= resources.nextPublication) {
                resources.nextPublication = server.getTickCount() + DYNAMIC_STATE_CHECK_TICKS;
                var worker = LootProbabilitySimulationWorker.get();
                if (worker == null || !worker.hasPlayerRequests()) {
                    republishDiscoveries(server, current);
                }
            }
        }
    }

    /** 保留生效资源、编译器和配置，按新拓扑签发地址。 */
    private static void republishDiscoveries(MinecraftServer server, Applied current) {
        CatalogGeneration generation;
        try {
            generation = buildGeneration(server, current.config(), current.signatureExclusions(), current.preview(), false);
        } catch (RuntimeException failure) {
            Constants.LOG.error(Constants.LOG_TAG + "Failed to publish discovered loot calls", failure);
            return;
        }
        applied = new Applied(current.config(), current.signatureExclusions(), generation, current.preview());
        retireSimulations(server);
        JournalCatalogHandler.broadcast(server, generation.generation());
    }

    /** 只接收当前服务端资源的物理调用。返回是否新增了可挂载的发现边。 */
    public static boolean observeChildCalls(MinecraftServer server, Slot slot, Set<ChildCallKey> keys,
                                         Effect effect, Origin origin, boolean cycle) {
        var resources = resourceAnalysis;
        if (resources == null || resources.registries() != server.reloadableRegistries() || !server.isSameThread()) return false;
        var store = resources.discoveries;
        if (origin == Origin.RUNTIME) {
            store.enqueue(slot, keys, effect, cycle);
            return false;
        }
        boolean pending = store.changed();
        boolean added = store.observe(slot, keys, effect, origin, cycle);
        if (!pending && store.changed()) resources.nextPublication = server.getTickCount() + DYNAMIC_STATE_CHECK_TICKS;
        return added;
    }

    /** 诊断与目录投影读取同一份已归一化调用。 */
    public static List<DiscoveredLootEdges.Edge> discoveredEdges() {
        return resourceAnalysis == null ? List.of() : resourceAnalysis.discoveries.snapshot();
    }

    /** 账本与目录使用同一代次的活跃槽位和产物归属。 */
    public static @Nullable OutputOrigins outputOrigins(MinecraftServer server, ResourceLocation table,
                                                        ResourceLocation modifier) {
        var generation = currentGeneration();
        if (generation == null || !generation.matchesResources(server)) {
            return null;
        }
        return generation.ruleInputs().modifiers().tableRules(table).origins().get(modifier);
    }

    /** 查询真实修改器边是否已经确定为黑箱。 */
    public static @Nullable String blackBoxOwner(MinecraftServer server, ResourceLocation table,
                                                  ResourceLocation modifier, ResourceLocation child) {
        var generation = currentGeneration();
        if (generation == null || !generation.matchesResources(server)) {
            return null;
        }
        return generation.ruleInputs().modifiers().blackBoxOwner(table, modifier, child);
    }

    /** 查询已声明的子表调用边及其原生输出可读性。 */
    public static @Nullable NativeInjection nativeInjection(MinecraftServer server, ResourceLocation host,
                                                             ResourceLocation modifier, ResourceLocation child,
                                                             boolean full) {
        var generation = currentGeneration();
        if (generation == null || !generation.matchesResources(server)) {
            return null;
        }
        var outputs = generation.unreadableChildOutputs(child);
        if (outputs.isEmpty()) {
            return null;
        }
        for (var edge : generation.ruleInputs().modifiers().edgesFor(host)) {
            if (edge.modifier().equals(modifier) && edge.target().equals(child)
                    && edge.call().kind().runsModifiers() == full) {
                return new NativeInjection(edge.owner(), outputs);
            }
        }
        return null;
    }

    /** 判断该服当前目录是否需要终表黑箱证据。 */
    public static boolean observesLoot(MinecraftServer server, ResourceLocation table) {
        var generation = currentGeneration();
        if (generation == null || !generation.matchesResources(server)) {
            return false;
        }
        var definition = generation.staticTable(table);
        if (definition == null) {
            return false;
        }
        var modifiers = generation.ruleInputs().modifiers();
        return definition.possibleUnlisted() || modifiers.observesBlackBox(table)
                || modifiers.edgesFor(table).stream().anyMatch(edge ->
                        !generation.unreadableChildOutputs(edge.target()).isEmpty());
    }

    private record ObservationSkipKey(ResourceLocation table, String reason) {}

    private record AttributionTruncationKey(ResourceLocation table, Limit limit) {}

    private record LootrUnavailableKey(ResourceLocation table, String inventoryType) {}

    /** 按代次与限制类型去重账本截断告警，防止超限表每次抽取重复刷屏。 */
    public static boolean markAttributionTruncationLogged(long generationId, ResourceLocation table, Limit limit) {
        var generation = currentGeneration();
        return generation == null || generation.generation() != generationId
                || generation.markDiagnosticLogged(new AttributionTruncationKey(table, limit));
    }

    /** 按当前目录代次对 Lootr 兼容不可用告警执行 (table, inventoryType) 去重。 */
    public static boolean markLootrUnavailableLogged(ResourceLocation table, String inventoryType) {
        var generation = currentGeneration();
        return generation == null || generation.markDiagnosticLogged(new LootrUnavailableKey(table, inventoryType));
    }

    /** 将确定存活的类似物品发布给当前调用的所有场景。 */
    public static void recordLootWitnesses(MinecraftServer server, List<ResourceLocation> path,
                                           Set<LootResultSignature> hits, long traceId) {
        var table = path.getLast();
        var generation = currentGeneration();
        if (generation == null || !generation.matchesResources(server)) {
            logObservationSkip(generation, table, "resources", traceId);
            return;
        }
        var ref = generation.witnessRef(path);
        var bound = ref == null ? null : generation.resolve(ref, ignored -> true);
        if (bound == null) {
            logObservationSkip(generation, table, "unresolved_entry", traceId);
            return;
        }
        String structure = generation.observationStructure(path);
        if (structure == null) {
            logObservationSkip(generation, table, "structure", traceId);
            return;
        }
        var knownStatic = new HashSet<LootResultSignature>();
        for (var item : bound.planningTable().items()) {
            knownStatic.add(item.signature());
        }
        var unpredicted = new LinkedHashSet<LootResultSignature>();
        for (var signature : hits) {
            if (!knownStatic.contains(signature)) {
                unpredicted.add(signature);
            }
        }
        if (unpredicted.isEmpty() || !generation.observationStore().record(path, structure, unpredicted)) {
            return;
        }
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Runtime loot witness: trace={} path={} generation={} signatures={}",
                    Constants.LOG_TAG, traceId, path, generation.generation(), unpredicted);
        }
        for (var watcher : generation.watchers(bound).entrySet()) {
            var input = watcher.getValue().input();
            var playerId = watcher.getKey();
            var player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                generation.forgetWatcher(playerId);
            } else {
                var reading = generation.watchedReading(playerId);
                if (reading == null) {
                    if (Constants.LOOT_TRACE_ENABLED) {
                        Constants.LOG.info("{}Runtime observation skipped for watcher: trace={} table={} player={} reason=no_measurement",
                                Constants.LOG_TAG, traceId, table, playerId);
                    }
                    continue;
                }
                var watched = generation.watchedProbe(watcher.getValue());
                CatalogSimulationDelivery.deliverObservation(player,
                        scenarioResult(generation, bound, input, reading, watched, EvaluationStatus.COMPLETE,
                                watcher.getValue().missingSite()), traceId);
            }
        }
    }

    private static void logObservationSkip(@Nullable CatalogGeneration generation, ResourceLocation table,
                                           String reason, long traceId) {
        if (Constants.LOOT_TRACE_ENABLED) {
            Constants.LOG.info("{}Runtime observation skipped: trace={} table={} reason={}",
                    Constants.LOG_TAG, traceId, table, reason);
        } else if (generation != null && generation.markDiagnosticLogged(new ObservationSkipKey(table, reason))) {
            Constants.LOG.debug("{}Runtime observation skipped: table={} reason={}",
                    Constants.LOG_TAG, table, reason);
        }
    }

    /** 将合法宿主的运行期表纳入目录发现。 */
    public static void recordRuntimeEncounter(MinecraftServer server, ResourceLocation table) {
        if (!server.isSameThread()) {
            return;
        }
        var resources = resourceAnalysis;
        if (resources != null && resources.registries() == server.reloadableRegistries()) {
            resources.recordEncounter(table);
        }
    }

    /**
     * 配置事件可在后台线程派发，目录读取和发布留给服务端线程。
     */
    public static void requestConfigurationRefresh() {
        CONFIGURATION_REFRESH_REQUESTED.set(true);
    }

    /** 标准配置在收到事件后刷新。外部动态输入由捕获器在有界检查点核对。 */
    public static void refreshLootConfiguration(MinecraftServer server) {
        var resources = resourceAnalysis;
        if (resources == null || resources.registries() != server.reloadableRegistries()) {
            return;
        }

        boolean eventRequested = CONFIGURATION_REFRESH_REQUESTED.getAndSet(false);
        int tick = server.getTickCount();
        boolean retryingFailure = resources.inAutoRefreshBackoff();
        if (retryingFailure && !eventRequested && !resources.readyForAutoRefreshRetry(tick)) {
            return;
        }

        boolean driftRequested = resources.consumeDriftRefresh();
        boolean immediate = eventRequested || retryingFailure || driftRequested;
        if (immediate || tick % DYNAMIC_STATE_CHECK_TICKS == 0) {
            var captures = resources.rules().refreshConfiguration(activeAnalysisTables());
            if (captures != resources.captures()) {
                if (!rebuild(server, ServerLootTableConfigManager.snapshot(), false, captures)) {
                    resources.recordAutoRefreshFailure(tick);
                }
                return;
            }
        }

        if ((immediate || tick % SMELTING_CHECK_TICKS == 0) && applied != null && applied.preview().smeltingChanged()) {
            if (!rebuild(server, ServerLootTableConfigManager.snapshot(), false)) {
                resources.recordAutoRefreshFailure(tick);
            }
            return;
        }

        if (retryingFailure) {
            resources.clearAutoRefreshBackoff();
        }
    }

    /**
     * 资源或配置更新后构建并发布新目录。手动重建可替换旧概率缓存。
     */
    public static boolean rebuild(MinecraftServer server, Snapshot settings, boolean discardMeasurements) {
        return rebuild(server, settings, discardMeasurements, null);
    }

    private static boolean rebuild(MinecraftServer server, Snapshot settings, boolean discardMeasurements,
                                   @Nullable LootRuleCapture captures) {
        loadAttempted = true;
        CatalogGeneration generation;
        ResourceAnalysis previousResources = resourceAnalysis;
        boolean replacingCatalog = applied != null;
        LootSignaturePolicy signatureExclusions = LootSignaturePolicy.load(server.getResourceManager(),
                settings.settings().signatureExclusions());
        var preview = new LootFunctionPreviewContext(server.overworld());
        long buildStart = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
        try {
            if (captures != null) resourceAnalysis = captureResources(server, captures);
            generation = buildGeneration(server, settings, signatureExclusions, preview, discardMeasurements);
            CatalogReadSnapshot snapshot = generation.readSnapshot();
            if (Constants.LOOT_PROFILE_ENABLED) {
                LootRuleCapture.Stats captureStats = resources(server).captures().stats();
                Constants.LOG.info("{}Loot catalog build: generation={} roots={} closure={} tables={} modifiers_compiled={}/{} modifiers_skipped={} elapsed_us={} initial_wire_bytes={}",
                        Constants.LOG_TAG, generation.generation(), generation.structure().rootCategories().size(),
                        generation.session().compiledTables().size(), generation.staticTables().size(),
                        captureStats.compiled(), captureStats.total(), captureStats.skipped(),
                        (System.nanoTime() - buildStart) / 1_000, snapshot.wireBytes());
            }
        } catch (RuntimeException exception) {
            if (captures != null) resourceAnalysis = previousResources;
            rebuildFailed = true;
            Constants.LOG.error(Constants.LOG_TAG + "Failed to load the archaeology loot catalog", exception);
            if (!canExecute(server)) {
                retireSimulations(server);
            }
            return false;
        }

        if (discardMeasurements) {
            LootCacheStorage.clear(server);
            resources(server).discoveries.clear();
        }
        boolean reproject = !signatureExclusions().declarations().equals(signatureExclusions.declarations());
        applied = new Applied(settings, signatureExclusions, generation, preview);
        generation.observationStore().revalidate(generation::observationStructure);
        rebuildFailed = false;
        if (resourceAnalysis != null) {
            resourceAnalysis.clearAutoRefreshBackoff();
        }
        var identity = generation.readSnapshot().identity();
        Constants.LOG.info("{}Server catalog published: generation={} revision={} tables={} hash={}",
                Constants.LOG_TAG, identity.generation(), identity.revision(), generation.staticTables().size(),
                identity.hash());
        if (generation.conditionInventory.entries().stream().anyMatch(entry ->
                entry.replay().equals("no_isolation") || entry.reason().equals("unmodeled"))) {
            Constants.LOG.info("{}Loot compatibility: untrusted conditions and opaque modifiers use passive evidence. "
                    + "Inspect with /usb journal catalog conditions report", Constants.LOG_TAG);
        }
        retireSimulations(server);
        var worker = LootProbabilitySimulationWorker.get();
        if (worker != null) worker.resetFuses();
        JournalCatalogHandler.broadcast(server, generation.generation());
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            var state = ArchaeologyJournalStateHolder.getState(player);
            if (state != null && reproject) {
                state.invalidateProjection();
                JournalStateHandler.syncStateFull(player);
            } else if (state != null) registerPrewarm(player, state.getTables().keySet(), false);
            if (replacingCatalog) JournalCompletionRewardChecker.checkAndRewardAll(player);
        }
        return true;
    }

    private static void retireSimulations(MinecraftServer server) {
        PersonalLootSessions.clear();
        LootProbabilitySimulationWorker worker = LootProbabilitySimulationWorker.get();
        if (worker != null) {
            for (CatalogSimulationSubmission submission : worker.retire()) {
                CatalogSimulationDelivery.deliver(server, submissionResult(SubmissionOutcome.STALE, submission, null));
            }
        }
    }

    /**
     * 当前资源与已发布目录一致时，模拟器可以读取运行时表。
     */
    public static boolean canExecute(MinecraftServer server) {
        CatalogGeneration generation = currentGeneration();
        return generation != null && generation.matchesResources(server);
    }

    private static Set<ResourceLocation> activeAnalysisTables() {
        Applied current = applied;
        return current == null ? Set.of() : current.catalog().session().compiledTables().keySet();
    }

    private static boolean capturedInputsChanged() {
        var resources = Objects.requireNonNull(resourceAnalysis);
        if (CONFIGURATION_REFRESH_REQUESTED.get() || resources.captures().inputsChanged(activeAnalysisTables())
                || applied.preview().smeltingChanged()) {
            // 仅通知主线程核对输入漂移，不覆写外部配置事件标记，避免打断同一失败的自动重试退避。
            resources.requestDriftRefresh();
            return true;
        }
        return false;
    }

    public static boolean hasRebuildFailed() {
        return rebuildFailed;
    }

    private static ResourceAnalysis resources(MinecraftServer server) {
        if (resourceAnalysis == null || resourceAnalysis.registries() != server.reloadableRegistries()) {
            long started = System.nanoTime();
            var rules = Services.PLATFORM.captureLootRules(server);
            Constants.LOG.debug("{}Captured loot modifier inputs: capture_us={}", Constants.LOG_TAG,
                    (System.nanoTime() - started) / 1_000);
            resourceAnalysis = captureResources(server, rules);
        }
        return resourceAnalysis;
    }

    private static ResourceAnalysis captureResources(MinecraftServer server, LootRuleCapture captures) {
        var registries = server.reloadableRegistries();
        ResourceManager manager = server.getResourceManager();
        LootTableSourceSnapshot sources = LootTableSourceSnapshot.capture(server);
        var conditions = captures.descriptions(manager);
        LootRuleSet rules = new LootRuleSet(captures, server.registryAccess(), conditions, sources);
        return new ResourceAnalysis(registries, manager, sources, rules, captures,
                new LootTableCompiler(server.registryAccess(), sources, conditions, rules),
                JournalCategoryLoader.load(manager), new DiscoveredLootEdges(server, sources, rules));
    }

    /**
     * 在服务端主线程读取当前生效资源，支持尚未收录到目录的表。
     * 原版调用边在前，修改器及其调用边保留根表执行顺序。
     */
    public static EffectiveLootEvidence inspectEffectiveLoot(MinecraftServer server, ResourceLocation table) {
        var resources = resources(server);
        var calls = new ArrayList<>(resources.sources().shape(table).calls());
        for (var edge : resources.rules().edgesFor(table)) {
            calls.add(edge.call());
        }
        return new EffectiveLootEvidence(List.copyOf(calls), resources.rules().forTable(table));
    }

    /** 同一份生效资源中的表调用边和适用修改器。 */
    public record EffectiveLootEvidence(List<LootCallSite> calls, List<LootModifierRule> modifiers) {}

    static final class ResourceAnalysis {
        private final ReloadableServerRegistries.Holder registries;
        private final ResourceManager resourceManager;
        private final LootTableSourceSnapshot sources;
        private final LootRuleSet rules;
        private final LootRuleCapture captures;
        private final LootTableCompiler compiler;
        private final JournalCategoryLoader.CategorySet categories;
        private final DiscoveredLootEdges discoveries;
        private int nextPublication;
        private boolean driftRefreshPending;
        private int autoRefreshBackoffTicks;
        private int nextAutoRefreshTick;
        private final Set<ResourceLocation> encountered = new HashSet<>();
        private final ArrayDeque<ResourceLocation> pendingEncounters = new ArrayDeque<>();
        private @Nullable Map<ResourceLocation, LootEntryFacts.Entry> entries;

        private ResourceAnalysis(ReloadableServerRegistries.Holder registries, ResourceManager resourceManager,
                                 LootTableSourceSnapshot sources, LootRuleSet rules, LootRuleCapture captures,
                                 LootTableCompiler compiler, JournalCategoryLoader.CategorySet categories,
                                 DiscoveredLootEdges discoveries) {
            this.discoveries = discoveries;
            this.registries = registries;
            this.resourceManager = resourceManager;
            this.sources = sources;
            this.rules = rules;
            this.captures = captures;
            this.compiler = compiler;
            this.categories = categories;
        }

        ReloadableServerRegistries.Holder registries() {
            return registries;
        }

        LootTableSourceSnapshot sources() {
            return sources;
        }

        LootRuleSet rules() {
            return rules;
        }

        LootRuleCapture captures() {
            return captures;
        }

        LootTableCompiler compiler() {
            return compiler;
        }

        JournalCategoryLoader.CategorySet categories() {
            return categories;
        }

        private void requestDriftRefresh() {
            driftRefreshPending = true;
        }

        private boolean consumeDriftRefresh() {
            boolean pending = driftRefreshPending;
            driftRefreshPending = false;
            return pending;
        }

        private boolean inAutoRefreshBackoff() {
            return autoRefreshBackoffTicks > 0;
        }

        private boolean readyForAutoRefreshRetry(int tick) {
            return tick >= nextAutoRefreshTick;
        }

        private void recordAutoRefreshFailure(int tick) {
            autoRefreshBackoffTicks = autoRefreshBackoffTicks == 0
                    ? DYNAMIC_STATE_CHECK_TICKS
                    : Math.min(MAX_AUTO_REFRESH_BACKOFF_TICKS, autoRefreshBackoffTicks * 2);
            nextAutoRefreshTick = tick + autoRefreshBackoffTicks;
        }

        private void clearAutoRefreshBackoff() {
            driftRefreshPending = false;
            autoRefreshBackoffTicks = 0;
            nextAutoRefreshTick = 0;
        }

        private void recordEncounter(ResourceLocation table) {
            if (sources.tableIds().contains(table) && encountered.add(table)) {
                pendingEncounters.addLast(table);
            }
        }

        private void warmEncounter(LootFunctionPreviewContext preview) {
            ResourceLocation table = pendingEncounters.pollFirst();
            if (table == null) {
                return;
            }
            LootFunctionDescriptions.withPreviewContext(preview, () -> compiler.compile(Set.of(table)));
        }

        /**
         * 入口事实延迟到存在追踪表时才扫描世界生成 processor_list，避免空目录期全量解析 JSON。
         */
        Map<ResourceLocation, LootEntryFacts.Entry> entries() {
            if (entries == null) {
                entries = LootEntryFacts.capture(resourceManager, sources.tableIds());
            }
            return entries;
        }
    }

    private record Applied(Snapshot config, LootSignaturePolicy signatureExclusions,
                           CatalogGeneration catalog, LootFunctionPreviewContext preview) {
    }

    private static @Nullable CatalogGeneration currentGeneration() {
        Applied current = applied;
        return current == null ? null : current.catalog();
    }

    /**
     * 与当前目录同步发布的配置。
     */
    public static @Nullable Snapshot appliedConfiguration() {
        Applied current = applied;
        return current == null ? null : current.config();
    }

    /**
     * 命中收录规则却没有进入当前已发布目录的表清单。
     *
     * <p>判定只读取已生效的收录规则与已发布目录，不参与收录判定本身，
     * 也不改动任何配置；成因分类仅用装载期能直接读到的数据，
     * 其余情况一律归为未产出投影，客户端只做只读提示。</p>
     */
    public static SyncUntrackedCatalogNoticePayload untrackedNotice() {
        Applied current = applied;
        if (current == null) return new SyncUntrackedCatalogNoticePayload(0L, 0, List.of());
        var rules = current.config().rules();
        CatalogGeneration catalog = current.catalog();
        var compileFailures = catalog.session().compileFailures();
        List<Entry> untracked = new ArrayList<>();
        for (ResourceLocation tableId : catalog.session().referenceGraph().nodes()) {
            if (!rules.explain(tableId).match().isRootCandidate() || catalog.isTracked(tableId)) continue;
            Reason reason = !LootDebugMode.allows(tableId) ? Reason.DEBUG_FILTER
                    : compileFailures.containsKey(tableId) ? Reason.COMPILE_FAILED
                    : Reason.PROJECTION_MISSING;
            untracked.add(new Entry(tableId, reason));
        }
        untracked.sort(Comparator.comparing(entry -> entry.tableId().toString()));
        return new SyncUntrackedCatalogNoticePayload(catalog.generation(), untracked.size(),
                List.copyOf(untracked.subList(0, Math.min(untracked.size(), UNTRACKED_NOTICE_LIMIT))));
    }

    public static LootSignaturePolicy signatureExclusions() {
        Applied current = applied;
        return current == null ? LootSignaturePolicy.EMPTY : current.signatureExclusions();
    }

    /**
     * 应用只影响日志和超时的配置，沿用目录代次和签名策略。
     */
    public static void applyWithoutRebuild(Snapshot config) {
        Applied current = applied;
        applied = new Applied(config, current.signatureExclusions(), current.catalog(), current.preview());
        rebuildFailed = false;
    }

    /**
     * 用正式目录算法构建候选，省略概率、广播与发布。
     */
    public static ArchaeologyJournalCatalog.LoadResult preview(MinecraftServer server, Snapshot config) {
        return ArchaeologyJournalCatalog.load(0, resources(server), server.registryAccess(),
                new LootFunctionPreviewContext(server.overworld()), config.rules(),
                LootSignaturePolicy.load(server.getResourceManager(), config.settings().signatureExclusions()), discoveredEdges());
    }

    private static CatalogGeneration buildGeneration(MinecraftServer server, Snapshot config,
                                                     LootSignaturePolicy signatureExclusions,
                                                     LootFunctionPreviewContext preview, boolean discardMeasurements) {
        long generation = ++generationCounter;
        ResourceAnalysis resources = resources(server);
        ArchaeologyJournalCatalog.LoadResult loadResult = ArchaeologyJournalCatalog.load(
                generation, resources, server.registryAccess(), preview, config.rules(), signatureExclusions,
                discardMeasurements ? List.of() : resources.discoveries.snapshot());
        loadResult.staticTables().keySet().stream().sorted().forEach(LootTableNames::resolveDisplayName);
        LootTableNames.logMissingTranslationSummary();
        if (!loadResult.nativeCycleComponents().isEmpty()) {
            Constants.LOG.warn(Constants.LOG_TAG + "Excluding loot tables involved in native reference cycles: {}",
                    loadResult.nativeCycleComponents());
        }
        var compileFailures = loadResult.session().compileFailures();
        if (!compileFailures.isEmpty()) {
            Constants.LOG.warn(Constants.LOG_TAG + "Catalog generation {} failed to compile {} loot tables: {}", generation,
                    compileFailures.size(), compileFailures.keySet().stream().sorted().toList());
        }
        var declarations = loadResult.declarations();
        var expansions = loadResult.expansions();
        Map<ResourceLocation, TableDefinition> staticTables = loadResult.staticTables();
        Map<String, String> sourceNames = new LinkedHashMap<>();
        sourceNames.put(Constants.MOD_ID, LootReadableFormat.modDisplayName(Constants.MOD_ID).getString());
        declarations.values().forEach(rules -> rules.forEach(rule ->
                sourceNames.computeIfAbsent(rule.source(), source -> LootReadableFormat.modDisplayName(source).getString())));
        for (TableDefinition table : staticTables.values()) {
            for (var item : table.items()) {
                for (var path : item.acquisitionPaths()) {
                    if (path.inlineSource() != null) {
                        sourceNames.computeIfAbsent(path.inlineSource(),
                                source -> LootReadableFormat.modDisplayName(source).getString());
                    }
                }
            }
        }
        ServerLevel level = server.overworld();
        CatalogGeneration catalogGeneration = new CatalogGeneration(
                loadResult.session(), loadResult.topology(), loadResult.structure(), staticTables,
                expansions, loadResult.rulePool(), sourceNames, server.registryAccess(), server.reloadableRegistries(), loadResult.parents(),
                signatureExclusions,
                new CatalogGeneration.InvocationResources(resources, level, loadResult.defaultTools()));

        catalogGeneration.readSnapshot();
        if (!discardMeasurements) resources.discoveries.published(loadResult.disabled());
        if (!loadResult.disabled().isEmpty()) {
            Constants.LOG.warn("{}Disabled cyclic modifier calls in catalog {}: {}", Constants.LOG_TAG,
                    generation, loadResult.disabled());
        }
        logUnknownConditions(loadResult.session());
        Constants.LOG.debug("{}Prepared loot catalog: generation={} tables={}",
                Constants.LOG_TAG, generation, staticTables.size());
        return catalogGeneration;
    }

    private static final int UNKNOWN_CONDITION_EXAMPLES = 4;

    private static void logUnknownConditions(LootTableAnalysisSession session) {
        var affected = new TreeMap<ResourceLocation, Set<ResourceLocation>>();
        session.compiledTables().forEach((table, compiled) -> {
            for (var condition : compiled.unknownConditions()) {
                affected.computeIfAbsent(condition, ignored -> new TreeSet<>()).add(table);
            }
        });
        affected.forEach((condition, tables) -> {
            Constants.LOG.warn("{}Unknown loot condition: generation={} type={} tables={} examples={}",
                    Constants.LOG_TAG, session.generation(), condition, tables.size(),
                    tables.stream().limit(UNKNOWN_CONDITION_EXAMPLES).toList());
            Constants.LOG.debug("{}Unknown loot condition tables: generation={} type={} tables={}",
                    Constants.LOG_TAG, session.generation(), condition, tables);
        });
    }

    private static final int MAX_TOOL_ABILITY_OPTIONS = 32;

    static SimulationConstraintCatalog buildConstraintCatalog(ResourceAnalysis resources, LootTableAnalysisSession session,
                                                              TableDefinition table, List<ChildEntrance> entrances, Set<ResourceLocation> retainedChildren,
                                                              ServerLevel level, ResourceLocation defaultToolId,
                                                              LootHost host, @Nullable LootTableContextPrior prior, boolean full) {
        ResourceLocation tableId = table.id();
        SimulationScenarioPlanner.ConditionPlan plan = SimulationScenarioPlanner.planConditions(table, entrances, retainedChildren,
                full ? resources.rules() : null, host);
        boolean fishing = host.actor() == LootHost.Actor.FISHING_HOOK;
        SimulationProfile baseProfile = SimulationProfile.eligibleConditions(level, fishing ? "fishing" : "");
        var defaultTool = BuiltInRegistries.ITEM.get(defaultToolId);
        if (host.toolFact() == LootHost.Fact.ABSENT) {
            defaultTool = Items.AIR;
        } else if (defaultTool == Items.AIR) {
            if (fishing) defaultTool = Items.FISHING_ROD;
            else if (host.parameters() == LootContextParamSets.BLOCK && host.actor() == LootHost.Actor.PLAYER) {
                defaultTool = ModItems.COPPER_PAN;
            }
        }
        baseProfile = baseProfile.withTool(new ItemStack(defaultTool));

        Map<ResourceLocation, String> tools = new LinkedHashMap<>();
        boolean toolSelectionAllowed = false;
        Map<ResourceLocation, Integer> enchantmentLevels = new LinkedHashMap<>();
        HolderLookup.RegistryLookup<Enchantment> enchantments =
                level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        var products = session.compiledTables();
        var injections = (full ? resources.rules().edgesFor(tableId) : List.<InjectionEdge>of()).stream()
                .filter(edge -> !edge.target().equals(tableId) && products.containsKey(edge.target())).toList();
        for (ResourceLocation node : session.referenceGraph().catalogDependencies(tableId, products.keySet(), full)) {
            CompiledLootTable compiled = products.get(node);
            toolSelectionAllowed |= compiled.hasMatchTool();
            compiled.referencedTools().forEach(tools::putIfAbsent);
            for (ResourceLocation enchantmentId : SimulationConstraintCatalog.referencedEnchantments(
                    compiled, node.equals(tableId) ? injections : List.of())) {
                if (enchantmentLevels.containsKey(enchantmentId)) {
                    continue;
                }
                // 等级控件的范围由生效的附魔定义决定。
                enchantments.get(ResourceKey.create(Registries.ENCHANTMENT, enchantmentId))
                        .ifPresent(holder -> enchantmentLevels.put(enchantmentId,
                                holder.value().definition().maxLevel()));
            }
        }
        Set<ResourceLocation> semanticEnchantments = new LinkedHashSet<>();
        Set<ConditionSemantics.ToolAbility> toolAbilities = new LinkedHashSet<>();
        if (full) toolAbilities.addAll(resources.rules().toolAbilities(tableId, host));
        Stream.concat(table.items().stream().flatMap(item -> item.acquisitionPaths().stream())
                                .flatMap(path -> Stream.concat(path.allConditions().stream(),
                                        path.functions().stream().flatMap(ArchaeologyJournalServerCatalog::functionConditions))),
                        table.childTableProbabilities().stream().flatMap(child -> child.conditions().stream()))
                .forEach(condition -> ConditionTree.walkLogic(condition, leaf -> {
                    if (leaf.semantics() instanceof ConditionSemantics.EnchantedChance chance)
                        semanticEnchantments.add(chance.enchantment());
                    if (leaf.semantics() instanceof ConditionSemantics.ToolAbility ability)
                        toolAbilities.add(ability);
                    if (leaf.semantics() instanceof ConditionSemantics.ToolPredicate tool)
                        tool.enchantments().forEach(requirement -> semanticEnchantments.addAll(requirement.ids()));
                }));
        semanticEnchantments.forEach(id -> enchantments.get(ResourceKey.create(Registries.ENCHANTMENT, id))
                .ifPresent(holder -> enchantmentLevels.putIfAbsent(id, holder.value().definition().maxLevel())));
        if (!toolAbilities.isEmpty() && host.toolFact() == LootHost.Fact.PRESENT) {
            toolSelectionAllowed = true;
            addToolAbilityOptions(level, toolAbilities, tools, baseProfile.tool());
        }
        if (host.toolFact() == LootHost.Fact.ABSENT) {
            tools.clear();
            toolSelectionAllowed = false;
            enchantmentLevels.clear();
        }
        return SimulationConstraintCatalog.build(host, plan, baseProfile, tools, toolSelectionAllowed,
                enchantmentLevels, prior, resources.sources(), entrances, collectChildEntryLuckGates(entrances),
                Set.copyOf(entrances.stream().filter(ChildEntrance::luckAffected).map(ChildEntrance::id).toList()));
    }

    private static Stream<LootConditionInfo> functionConditions(LootFunctionInfo function) {
        return Stream.concat(function.conditions().stream(),
                function.children().stream().flatMap(ArchaeologyJournalServerCatalog::functionConditions));
    }

    private static void addToolAbilityOptions(ServerLevel level, Set<ConditionSemantics.ToolAbility> abilities,
                                              Map<ResourceLocation, String> tools, ItemStack defaultTool) {
        var seen = new LinkedHashSet<Set<ConditionSemantics.ToolAbility>>();
        seen.add(toolAbilities(defaultTool, abilities));
        for (ResourceLocation id : tools.keySet()) {
            seen.add(toolAbilities(new ItemStack(BuiltInRegistries.ITEM.get(id)), abilities));
        }
        int added = 0;
        var itemIds = BuiltInRegistries.ITEM.keySet().stream().sorted().toList();
        for (var id : itemIds) {
            var stack = new ItemStack(BuiltInRegistries.ITEM.get(id));
            if (stack.isEmpty() || !stack.isItemEnabled(level.enabledFeatures())) continue;
            var supported = toolAbilities(stack, abilities);
            if (seen.add(supported)) {
                tools.put(id, null);
                if (++added == MAX_TOOL_ABILITY_OPTIONS) break;
            }
        }
    }

    private static Set<ConditionSemantics.ToolAbility> toolAbilities(ItemStack stack,
                                                                      Set<ConditionSemantics.ToolAbility> abilities) {
        var supported = new LinkedHashSet<ConditionSemantics.ToolAbility>();
        for (var ability : abilities) {
            if (ability.matches(stack)) supported.add(ability);
        }
        return Set.copyOf(supported);
    }

    /**
     * 同一子表有多个入口时，采用最宽松的幸运门槛。
     */
    private static Map<ResourceLocation, LuckGate> collectChildEntryLuckGates(
            List<ChildEntrance> entrances) {
        Map<ResourceLocation, List<LuckGate>> gatesByTarget = new LinkedHashMap<>();
        for (var entrance : entrances) {
            gatesByTarget.computeIfAbsent(entrance.id(), ignored -> new ArrayList<>()).add(entrance.luck());
        }
        Map<ResourceLocation, LuckGate> result = new LinkedHashMap<>();
        for (Map.Entry<ResourceLocation, List<LuckGate>> entry : gatesByTarget.entrySet()) {
            LuckGate combined = LuckGateAnalysis.combineEntryGates(entry.getValue());
            if (!combined.isTrivial()) {
                result.put(entry.getKey(), combined);
            }
        }
        return result;
    }

    /** 过期请求通过目录公告恢复，权限或容量拒绝则直接结束详情事务。 */
    public record TableDetailReply(boolean stale, byte @Nullable [] wire) {}

    /** 只有当代已解锁表的摘要匹配后，才能读取共享的冻结详情。 */
    public static TableDetailReply tableDetail(ServerPlayer player, long generation, ResourceLocation table, String hash) {
        var current = currentGeneration();
        if (current == null || current.generation() != generation || !current.matchesResources(player.server)) {
            return new TableDetailReply(true, null);
        }
        if (!canReadProbability(player, table)) return new TableDetailReply(false, null);
        if (!current.matchesDetail(table, hash)) return new TableDetailReply(true, null);
        return new TableDetailReply(false, current.frozenDetail(table));
    }

    public static CatalogReadSnapshot readSnapshot() {
        CatalogGeneration generation = currentGeneration();
        return (generation == null ? CatalogGeneration.empty(generationCounter) : generation).readSnapshot();
    }

    /**
     * 获取当前玩家可读取的抽取入口。
     */
    @SuppressWarnings("unused") // 战利品注入探针通过 AutoJS 调用。
    public static @Nullable Entries invocations(ServerPlayer player, ResourceLocation table) {
        var current = currentGeneration();
        return current == null || !current.matchesResources(player.server) ? null
                : current.entries(table, id -> canReadProbability(player, id));
    }

    /**
     * 读取当前玩家能够访问的调用说明。
     */
    public static @Nullable Descriptor describe(ServerPlayer player, LootInvocationRef ref) {
        var current = currentGeneration();
        return current == null || !current.matchesResources(player.server) ? null
                : current.describe(ref, id -> canReadProbability(player, id));
    }

    /** 记录主动同步时服务器读取的坐标，供同一场景的后续试抽使用。 */
    public static void bindSyncedPosition(ServerPlayer player, LootInvocationRef ref, SimulationInput input) {
        var generation = currentGeneration();
        if (generation != null && ref.generation() == generation.generation()) {
            generation.syncPosition(player.getUUID(), ref, input, requestPosition(player));
        }
    }

    /** 玩家断开连接时清理当代的观察订阅与已同步位置，避免重连沿用旧连接坐标。 */
    public static void forgetPlayer(UUID playerId) {
        var generation = currentGeneration();
        if (generation != null) {
            generation.forgetWatcher(playerId);
        }
    }

    private static Position requestPosition(ServerPlayer player) {
        return new Position(player.serverLevel().dimension(), player.position());
    }

    /**
     * 在同一服务端调用中签发说明、恢复场景并读取或受理测量。
     */
    public static @Nullable InvocationOpening openInvocation(ServerPlayer player, SimulationTicket ticket,
                                                             @Nullable SimulationInput preferred) {
        var generation = currentGeneration();
        if (generation == null || !generation.matchesResources(player.server)) return null;
        Predicate<ResourceLocation> visible = id -> canReadProbability(player, id);
        var bound = generation.resolve(ticket.ref(), visible);
        if (bound == null) return null;
        var descriptor = generation.describe(bound, visible);
        var restored = Objects.requireNonNull(descriptor.options()).restore(preferred);
        if (restored == null) return new InvocationOpening(descriptor, null);
        var input = restored.input();
        var result = capturedInputsChanged() ? new OnDemandResult(OnDemandOutcome.STALE_HASH, input)
                : requestMeasurement(player, generation, bound, input, ticket);
        return new InvocationOpening(descriptor, result);
    }

    /**
     * 同份签发说明和对应的测量受理结果。
     */
    public record InvocationOpening(Descriptor descriptor, @Nullable OnDemandResult result) {
    }

    /**
     * 查找实际调用的场景约束以及构建计划所需的数据。
     */
    public static CatalogGeneration.@Nullable BoundInvocation simulationContext(ServerPlayer player, LootInvocationRef ref) {
        return resolveInvocation(currentGeneration(), player, ref);
    }

    /** 仅在调用已通过可见性校验后解析签发给该调用的物品引用。 */
    public static @Nullable String resolveTarget(CatalogGeneration.BoundInvocation bound, String key) {
        var generation = currentGeneration();
        return generation == null ? null : generation.resolveTarget(bound, key);
    }

    @Contract("null, _, _ -> null")
    private static CatalogGeneration.@Nullable BoundInvocation resolveInvocation(
            @Nullable CatalogGeneration generation, ServerPlayer player, LootInvocationRef ref) {
        return generation == null || !generation.matchesResources(player.server) || capturedInputsChanged() ? null
                : generation.resolve(ref, id -> canReadProbability(player, id));
    }

    /**
     * 展示入口统一选择 overlay，尚未完成模拟时使用静态表。
     */
    public static @Nullable TableDefinition displayTable(ResourceLocation id) {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? null : generation.displayTable(id);
    }

    /**
     * 汇总本代静态目录的基准状态。
     */
    public static Map<EvaluationStatus, Integer> baselineCounts() {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? Map.of() : generation.baselineCounts();
    }

    /**
     * 当前已发布目录的静态编译失败及其原因。
     */
    public static Map<ResourceLocation, RuntimeException> compileFailures() {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? Map.of() : generation.session().compileFailures();
    }

    /**
     * 目录发布后即可读取静态候选，概率由模拟结果另行提供。
     */
    public static Map<ResourceLocation, TableDefinition> staticTables() {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? Map.of() : generation.staticTables();
    }

    /**
     * 返回本代实际显示为收录根表的战利品表。
     */
    public static Set<ResourceLocation> rootTableIds() {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? Set.of() : generation.structure().rootCategories().keySet();
    }

    /**
     * 返回与当前完成候选口径一致的玩家进度视图。
     */
    public static TableProgress projectProgress(TableProgress progress) {
        Applied current = applied;
        if (current == null) return progress;
        return progress.viewFor(current.signatureExclusions(), current.catalog().signaturePreviews().ops());
    }

    /**
     * 使用服务端已发布目录的注册表读取本代候选签名。
     */
    public static ItemStack previewSignature(LootResultSignature signature) {
        var current = currentGeneration();
        return current == null ? signature.createPreviewStack() : current.signaturePreviews().apply(signature);
    }

    /**
     * 当前服务端目录的签名编解码上下文。
     */
    public static DynamicOps<JsonElement> signatureOps() {
        var current = currentGeneration();
        return current == null ? JsonOps.INSTANCE : current.signaturePreviews().ops();
    }

    /**
     * 已发布目录中的直接父表。
     */
    public static List<ResourceLocation> parents(ResourceLocation tableId) {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? List.of() : generation.parents(tableId);
    }

    /**
     * 已发布目录中的顶层分类，子表沿打开的父表路径继承分类。
     */
    public static @Nullable ResourceLocation catalogCategory(ResourceLocation tableId) {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? null : generation.structure().rootCategories().get(tableId);
    }

    /**
     * 检测签名折叠是否将精确候选合并为物品级候选。
     */
    public static boolean hasMergedVariants(@Nullable TableDefinition previous, TableDefinition next,
                                            LootSignaturePolicy exclusions) {
        if (previous == null) return false;
        Set<LootResultSignature> remaining = new HashSet<>();
        next.items().forEach(item -> remaining.add(item.signature()));
        return previous.items().stream().map(ItemDefinition::signature)
                .filter(signature -> signature.type() == LootResultSignature.SignatureType.COMPONENT_EXACT)
                .filter(signature -> !remaining.contains(signature))
                .map(signature -> exclusions.project(signature, signatureOps()))
                .anyMatch(remaining::contains);
    }

    /**
     * 获取指定表及后代的静态完成候选。
     */
    public static List<ItemDefinition> completionItems(ResourceLocation tableId) {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? List.of() : generation.completionItems(tableId);
    }

    /**
     * 获取当前目录的静态表定义，表未收录时返回 {@code null}。
     */
    @Nullable
    public static TableDefinition staticTable(ResourceLocation tableId) {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? null : generation.staticTable(tableId);
    }

    /**
     * 只为当前运行时资源建立新的追踪归属。
     */
    public static boolean tracked(MinecraftServer server, ResourceLocation tableId) {
        CatalogGeneration generation = currentGeneration();
        return generation != null && generation.matchesResources(server) && generation.staticTable(tableId) != null;
    }

    /** 只核对真实抽取所用的当代资源，调用路径在结算前独立采集。 */
    public static boolean matchesTrackingGeneration(MinecraftServer server, long id) {
        CatalogGeneration generation = currentGeneration();
        return generation != null && generation.generation() == id && generation.matchesResources(server);
    }

    /** 结算时将真实路径投影到已收录的表，折叠表沿用最近的目录宿主。 */
    public static List<ResourceLocation> runtimeSettlementPath(List<ResourceLocation> path) {
        CatalogGeneration generation = currentGeneration();
        if (generation == null || path.size() <= 1) return List.of();
        List<ResourceLocation> tables = new ArrayList<>();
        var topology = generation.topology();
        var independent = generation.structure().rootCategories();
        @Nullable ResourceLocation host = path.getFirst();
        for (ResourceLocation child : path.subList(1, path.size())) {
            var view = host == null ? null : topology.view(host);
            boolean retained = independent.containsKey(child) || view != null && view.children().contains(child);
            if (retained && generation.isTracked(child)) {
                tables.add(child);
                host = child;
            } else if (view != null && !view.folded().contains(child)) {
                host = null;
            }
        }
        return tables;
    }

    /** 真实原生或 GLM 边与已发布引用图比对，仅用于诊断动态发现。 */
    public static boolean representsRuntimeCall(ResourceLocation source, ResourceLocation target,
                                                boolean nativeCall, boolean fullCall) {
        CatalogGeneration generation = currentGeneration();
        if (generation == null) return false;
        boolean declared = generation.session().referenceGraph().directEdges(source).stream()
                .anyMatch(call -> (call.kind() == Kind.NATIVE_RAW) == nativeCall && call.target().equals(target) && call.kind().runsModifiers() == fullCall);
        if (!declared) return false;
        var view = generation.topology().view(source);
        return view.children().contains(target) || view.folded().contains(target)
                || generation.topology().hosts(source).stream().anyMatch(host -> {
                    var projected = generation.topology().view(host);
                    return projected.children().contains(target) || projected.folded().contains(target);
                });
    }

    /**
     * 当前目录中折叠表的宿主，可用于追踪管理。
     */
    public static List<ResourceLocation> foldedHosts(ResourceLocation tableId) {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? List.of() : generation.topology().hosts(tableId);
    }

    /**
     * 已捕获的会话和显示路径可以读取最近发布的目录。
     */
    public static boolean tracked(ResourceLocation tableId) {
        CatalogGeneration generation = currentGeneration();
        return generation != null && generation.isTracked(tableId);
    }

    /**
     * 查询已解锁表的模拟缓存。仅在请求选中结果且缓存命中时返回展示数据。
     */
    public static CachedStatus cachedStatus(ServerPlayer player, LootInvocationRef ref,
                                            List<String> enabledConditions, List<String> disabledMods, ScenarioParams params,
                                            SimulationInput.Environment environment, boolean fetchSelected) {
        var generation = currentGeneration();
        var bound = resolveInvocation(generation, player, ref);
        if (bound == null) return new CachedStatus(CacheOutcome.STALE_HASH, "", null);
        var resolved = bound.constraints().resolve(enabledConditions, disabledMods, params, environment);
        if (resolved.isEmpty()) return new CachedStatus(CacheOutcome.REJECTED_INPUT, "", null);
        var input = resolved.get();
        var prepared = simulationRequest(generation, bound, input, player.getUUID(), null, fetchSelected ? player : null);
        if (fetchSelected) {
            generation.watch(player.getUUID(), prepared);
        }
        var cached = lookupSimulation(player.server, generation, bound, prepared);
        var request = cached.request();
        if (!cached.ready()) {
            var worker = LootProbabilitySimulationWorker.get();
            if (cached.probeReady() && !request.enchantments().requestScoped() && worker != null
                    && worker.enqueueCacheRequest(request, cached.blackbox()) && request.baseline()) {
                generation.admitBaseline(request.tableId());
            }
            return new CachedStatus(CacheOutcome.MISS, input.key(), null);
        }
        var selected = fetchSelected ? cached.result(generation, bound) : null;
        return new CachedStatus(CacheOutcome.HIT, input.key(), selected);
    }

    /**
     * 受理一次签发调用的测量，命中时直接读取当代结果。
     */
    public static OnDemandResult requestSimulation(ServerPlayer player, LootInvocationRef ref,
                                                   List<String> enabledConditions, List<String> disabledMods,
                                                   ScenarioParams params, SimulationInput.Environment environment, SimulationTicket ticket) {
        if (!canReadProbability(player, ref.address().tableId()))
            return new OnDemandResult(OnDemandOutcome.UNKNOWN_TABLE, null);
        var generation = currentGeneration();
        var bound = resolveInvocation(generation, player, ref);
        if (bound == null) return new OnDemandResult(OnDemandOutcome.STALE_HASH, null);
        return bound.constraints().resolve(enabledConditions, disabledMods, params, environment)
                .map(input -> requestMeasurement(player, generation, bound, input, ticket))
                .orElseGet(() -> new OnDemandResult(OnDemandOutcome.REJECTED_INPUT, null));
    }

    private static OnDemandResult requestMeasurement(ServerPlayer player, CatalogGeneration generation,
                                                     CatalogGeneration.BoundInvocation bound,
                                                     SimulationInput input, SimulationTicket ticket) {
        var prepared = simulationRequest(generation, bound, input, player.getUUID(), ticket, player);
        generation.watch(player.getUUID(), prepared);
        var cached = lookupSimulation(player.server, generation, bound, prepared);
        var request = cached.request();
        if (cached.ready()) {
            return new OnDemandResult(OnDemandOutcome.CACHE_HIT, input, cached.result(generation, bound));
        }
        var worker = LootProbabilitySimulationWorker.get();
        if (worker == null) return new OnDemandResult(OnDemandOutcome.SIMULATION_FAILED, input);
        var outcome = worker.enqueuePlayerRequest(request, cached.reading(), cached.blackbox());
        if (outcome == LootProbabilitySimulationWorker.EnqueueOutcome.ACCEPTED && request.baseline()) {
            generation.admitBaseline(request.tableId());
        }
        return switch (outcome) {
            case ACCEPTED -> new OnDemandResult(OnDemandOutcome.QUEUED, input);
            case REJECTED_QUEUE_FULL -> new OnDemandResult(OnDemandOutcome.REJECTED_QUEUE_FULL, input);
            case PLAYER_LIMIT -> new OnDemandResult(OnDemandOutcome.PLAYER_LIMIT, input);
        };
    }

    /** 两区独立查找，单独命中的试抽可随基础测量作业直接交付。 */
    private static CachedSimulation lookupSimulation(MinecraftServer server, CatalogGeneration generation,
                                                     CatalogGeneration.BoundInvocation bound, SimulationRequest prepared) {
        if (prepared.probe() != null) prepared = freezeReplay(generation, prepared);
        var blackbox = generation.blackboxEvidence(server, prepared);
        var cached = generation.cachedMeasurement(prepared);
        if (cached != null) {
            return new CachedSimulation(prepared.withFingerprint(cached.fingerprint()), cached.reading(), blackbox);
        }

        var request = captureMeasurementKey(generation, prepared);
        return new CachedSimulation(request, restoreMeasurement(generation, bound, request), blackbox);
    }

    private record CachedSimulation(SimulationRequest request, @Nullable SimulationMeasurement reading,
                                    @Nullable BlackboxLootEvidence blackbox) {
        private boolean probeReady() {
            return request.probe() == null || blackbox != null;
        }

        private boolean ready() {
            return reading != null && probeReady();
        }

        private ScenarioResult result(CatalogGeneration generation, CatalogGeneration.BoundInvocation bound) {
            return scenarioResult(generation, bound, request.input(), Objects.requireNonNull(reading), blackbox,
                    EvaluationStatus.COMPLETE, request.binding().missingSite());
        }
    }

    private static SimulationRequest simulationRequest(
            CatalogGeneration generation, CatalogGeneration.BoundInvocation bound, SimulationInput input,
            @Nullable UUID player, @Nullable SimulationTicket ticket, @Nullable ServerPlayer requester) {
        return prepareRequest(generation, bound, bound.plan(input), player, ticket, requester, 0L);
    }

    static OnDemandOutcome enqueuePersonal(ServerPlayer player, SimulationTicket ticket, SimulationInput input,
                                            long revision, Map<ResourceLocation, BranchModel> effects) {
        var generation = currentGeneration();
        var bound = resolveInvocation(generation, player, ticket.ref());
        if (bound == null) {
            return OnDemandOutcome.STALE_HASH;
        }
        var worker = LootProbabilitySimulationWorker.get();
        if (worker == null) {
            return OnDemandOutcome.SIMULATION_FAILED;
        }
        var plan = bound.personalPlan(input).withPersonalEffects(effects);
        var request = prepareRequest(generation, bound, plan, player.getUUID(), ticket, null, revision);
        return switch (worker.enqueuePlayerRequest(request, null, null)) {
            case ACCEPTED -> OnDemandOutcome.QUEUED;
            case REJECTED_QUEUE_FULL -> OnDemandOutcome.REJECTED_QUEUE_FULL;
            case PLAYER_LIMIT -> OnDemandOutcome.PLAYER_LIMIT;
        };
    }

    /** 排队期间其他请求可能已完成同一场景的试抽，只复查本代内存。 */
    public static @Nullable BlackboxLootEvidence rememberedProbe(SimulationRequest request) {
        var generation = currentGeneration();
        if (generation == null || generation.generation() != request.generation()) return null;
        return generation.rememberedProbe(request);
    }

    private static SimulationRequest freezeReplay(CatalogGeneration generation, SimulationRequest parent) {
        var children = new LinkedHashMap<ChildCallKey, SimulationRequest>();
        for (var site : parent.discoveries()) {
            var context = site.queriesChild() ? ChildContextKey.CHILD_QUERY : ChildContextKey.INHERITED;
            var key = new ChildCallKey(site.target(), site.kind(), context);
            children.computeIfAbsent(key, ignored -> childRequest(generation, parent, parent.ref().address().descend(List.of(site))));
        }
        var fingerprint = BlackboxProbeFingerprint.capture(generation.simulationLevel(), parent, List.copyOf(children.values()),
                () -> {
                    var settings = ServerLootTableConfigManager.effectiveSettings();
                    var worker = LootProbabilitySimulationWorker.get();
                    if (worker == null || !settings.blackboxProbingEnabled()) return null;
                    return parent.rules().modifiers().nativeChain(id -> settings.allowsBlackboxProbe(id) && !worker.isFused(id));
                });
        return parent.withReplay(new ReplayInputs(children, fingerprint));
    }

    /** 子表沿已签发路径求值，复用本抽宿主的场景、世界选择与输入。 */
    private static SimulationRequest childRequest(CatalogGeneration generation, SimulationRequest parent,
                                                  LootInvocationAddress address) {
        var ref = new LootInvocationRef(parent.generation(), address, parent.ref().token());
        var bound = generation.bindDiscoveredCall(ref);
        var context = bound.context();
        var inherited = parent.plan();
        var plan = new LootInvocationPlan(address, parent.input(), inherited.scenario(), inherited.host(),
                inherited.worldSelection(), context.queryId(), bound.rules().baseline(), context.scope());
        return prepareRequest(generation, bound, plan, null, null, null, 0);
    }

    private static SimulationRequest prepareRequest(
            CatalogGeneration generation, CatalogGeneration.BoundInvocation bound, LootInvocationPlan plan,
            @Nullable UUID player, @Nullable SimulationTicket ticket, @Nullable ServerPlayer requester, long personalRevision) {
        var input = plan.input();
        var ref = bound.ref();
        var groups = new LinkedHashMap<ResourceLocation, List<LootInvocationAddress>>();
        for (var group : generation.callGroups(ref.address())) {
            groups.put(group.tableId(), group.calls().stream().map(LootInvocationRef::address).toList());
        }
        var ruleInputs = generation.ruleInputs();
        var worker = LootProbabilitySimulationWorker.get();
        var probe = requester == null || worker == null ? BlackboxLootTrial.Binding.NONE
                : BlackboxLootTrial.bind(requester.server, bound.constraints(), plan, ruleInputs.tables(),
                ServerLootTableConfigManager.effectiveSettings(), requestPosition(requester),
                generation.syncedPosition(requester.getUUID(), ref, input), worker::isFused);
        var enchantments = LootEnchantmentInputs.capture(plan, ruleInputs);
        return new SimulationRequest(ref, bound.planningTable(), generation.topology().view(ref.address().tableId()),
                plan, groups, ruleInputs, generation.conditionTrials(), player, ticket,
                personalRevision == 0 && generation.isDefaultBaseline(bound, input), enchantments, null, probe, personalRevision, null);
    }

    private static SimulationRequest captureMeasurementKey(CatalogGeneration generation, SimulationRequest request) {
        return request.withFingerprint(MeasurementInputs.capture(generation.simulationLevel(), request));
    }

    private static @Nullable SimulationMeasurement restoreMeasurement(CatalogGeneration generation,
                                                                      CatalogGeneration.BoundInvocation bound,
                                                                      SimulationRequest request) {
        var worker = LootProbabilitySimulationWorker.get();
        var fingerprint = request.fingerprint();
        if (fingerprint == null) {
            if (worker != null) worker.recordMeasurementUnfingerprintable(request.generation());
            return null;
        }
        var reading = generation.restoreMeasurement(fingerprint, bound, request);
        if (Constants.LOOT_PROFILE_ENABLED) {
            Constants.LOG.info("{}Loot measurement cache: table={} input={} status={} baseline={} generation={}",
                    Constants.LOG_TAG, request.tableId(), request.input().key(), reading == null ? "miss" : "hit",
                    request.baseline(), request.generation());
        }
        if (reading == null) {
            if (worker != null) worker.recordMeasurementMiss(request.generation());
            return null;
        }
        if (request.baseline()) generation.publishSimulated(bound, request, reading);
        if (worker != null) worker.recordMeasurementHit(request.generation(), request.baseline());
        return reading;
    }

    /**
     * 服务端个人进度决定场景查询和基准需求的可见性。
     */
    public static boolean canReadProbability(ServerPlayer player, ResourceLocation tableId) {
        var state = ArchaeologyJournalStateHolder.getState(player);
        return state != null && state.isTableUnlocked(tableId);
    }

    /** 仅登记已解锁表 ID，避免登录或目录发布帧绑定全部调用。 */
    public static void registerPrewarm(ServerPlayer player, Collection<ResourceLocation> tableIds, boolean newlyUnlocked) {
        var generation = currentGeneration();
        var state = ArchaeologyJournalStateHolder.getState(player);
        if (generation == null || state == null || !generation.matchesResources(player.server)) return;
        var ordered = tableIds.stream().sorted().toList();
        for (var table : newlyUnlocked ? ordered.reversed() : ordered) {
            if (state.isTableUnlocked(table)) generation.registerPrewarm(table, newlyUnlocked);
        }
        if (newlyUnlocked) return;
        for (var recent : state.getRecentLootTables().reversed()) {
            if (state.isTableUnlocked(recent.tableId())) generation.prioritizePrewarm(recent.tableId());
        }
    }

    /** 预热单步的结果，用于区分可继续恢复、后台任务入队和当前无表可推进。 */
    public enum PrewarmStep { HIT, ENQUEUED, SKIPPED, EMPTY }

    /**
     * 由空闲工作器在主线程调用，每步最多消费一个表 ID，并在编译前优先恢复共享基准。
     * 返回结果决定工作器是否可在当前 tick 继续预热。
     */
    public static PrewarmStep advancePrewarm(MinecraftServer server, LootProbabilitySimulationWorker worker) {
        var generation = currentGeneration();
        if (generation == null || !generation.hasPendingPrewarm() || !generation.matchesResources(server)
                || capturedInputsChanged()) {
            return PrewarmStep.EMPTY;
        }
        var table = generation.pollPrewarm();
        var entries = generation.entries(table, ignored -> true);
        if (entries == null || entries.defaultRef() == null) {
            return PrewarmStep.SKIPPED;
        }
        var bound = Objects.requireNonNull(generation.resolve(entries.defaultRef(), ignored -> true));
        var input = bound.constraints().baselineInput();
        var prepared = simulationRequest(generation, bound, input, null, null, null);
        if (prepared.enchantments().requestScoped()) {
            return PrewarmStep.SKIPPED;
        }
        var request = captureMeasurementKey(generation, prepared);
        if (restoreMeasurement(generation, bound, request) != null) {
            return PrewarmStep.HIT;
        }
        worker.enqueueBaseline(request);
        generation.admitBaseline(table);
        return PrewarmStep.ENQUEUED;
    }

    /** 管理命令区分尚未绑定、已入队以及跨重启命中的基准。 */
    public static PrewarmStatus prewarmStatus() {
        var generation = currentGeneration();
        return generation == null ? new PrewarmStatus(0, 0, 0, 0) : generation.prewarmStatus();
    }

    /** 当前代次的预热队列及 L2 命中计数。 */
    public record PrewarmStatus(int pending, int queued, int measurementHits, int measurementBaselineHits) {}

    /**
     * 按需请求的受理结果，已签发的输入提供回执所需的输入键。
     */
    public record OnDemandResult(OnDemandOutcome outcome, @Nullable SimulationInput input,
                                 @Nullable ScenarioResult scenario) {
        public OnDemandResult(OnDemandOutcome outcome, @Nullable SimulationInput input) {
            this(outcome, input, null);
        }
    }

    /**
     * 单输入的缓存状态及按请求附带的展示结果。
     */
    public record CachedStatus(CacheOutcome outcome, String inputKey, @Nullable ScenarioResult selected) {
    }

    /**
     * 完整且归属于一份签发输入的展示结果。
     */
    public record ScenarioResult(LootInvocationRef ref, String inputKey, ScenarioMeasurementDelta delta, long personalRevision) {
    }

    /**
     * 模拟提交结果，携带传输层所需的输入身份和等待者。
     */
    public record SubmissionResult(SubmissionOutcome outcome, long generation, ResourceLocation tableId,
                                   String inputKey, Map<UUID, SimulationTicket> requesters,
                                   @Nullable ScenarioResult scenario) {
    }

    /**
     * 提交终态；过期结果按原票据拒绝，重复完成不再交付。
     */
    public enum SubmissionOutcome {COMMITTED, FAILED, STALE, DUPLICATE, NO_WAITERS}

    /**
     * 按需模拟请求的受理结果。
     */
    public enum OnDemandOutcome {
        QUEUED,
        /**
         * 当前表内容和输入已有测量值，可直接生成同格式的结果。
         */
        CACHE_HIT,
        /**
         * 表未收录、尚未解锁或不可用。
         */
        UNKNOWN_TABLE,
        /**
         * 客户端需要同步当前目录。
         */
        STALE_HASH,
        /**
         * 条件或参数组合未获当前目录签发。
         */
        REJECTED_INPUT,
        REJECTED_QUEUE_FULL,
        /**
         * 需要入队，且该玩家的在途请求达到上限。
         */
        PLAYER_LIMIT,
        SIMULATION_FAILED
    }

    /** 按当前生效资源导出表诊断，不排队测量。 */
    public static int explainTable(CommandSourceStack source, ResourceLocation table, boolean drafts) {
        var current = currentGeneration();
        if (current == null || !current.matchesResources(source.getServer())
                || !current.session().sourceSnapshot().tableIds().contains(table)) {
            source.sendFailure(Component.literal("explain: unavailable " + table));
            return 0;
        }
        return LootTableExplanation.export(source, current, table, drafts);
    }

    /** 仅引用已发布目录，不为诊断重建或签发场景。 */
    public static @Nullable ConditionReport.Snapshot conditionSnapshot(MinecraftServer server) {
        var current = currentGeneration();
        if (current == null || !current.matchesResources(server)) {
            return null;
        }
        var identity = current.readSnapshot().identity();
        return new ConditionReport.Snapshot(current.generation(), String.valueOf(identity.hash()),
                current.conditionInventory, current.boundAddresses(), current.trialOutcomes(),
                current.conditionMeasurements(), current.conditionConfirmations(), discoveredEdges());
    }

    /**
     * 当代目录代次；未加载时为 0（回执里用它让客户端丢弃过期消息）。
     */
    public static long currentGenerationId() {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? 0L : generation.generation();
    }

    /**
     * 校验提交凭据、代次、表哈希与输入归属，成功后才写缓存及共享基准。
     */
    public static SubmissionResult commitSimulated(SimResult result, CatalogSimulationSubmission submission,
                                                    MinecraftServer server, @Nullable BlackboxLootEvidence blackbox) {
        var request = submission.request();
        if (!submission.claim()) return submissionResult(SubmissionOutcome.DUPLICATE, submission, null);
        CatalogGeneration generation = currentGeneration();
        var ref = request.ref();
        if (generation == null || !generation.matchesResources(server)
                || generation.generation() != ref.generation()
                || !result.tableId().equals(request.tableId()) || !result.input().equals(request.input())
                || capturedInputsChanged())
            return submissionResult(SubmissionOutcome.STALE, submission, null);
        var bound = generation.resolve(ref, ignored -> true);
        var input = result.input();
        if (bound == null || bound.constraints().resolve(input.enabledConditions(), input.disabledMods(),
                input.params(), input.environment()).filter(input::equals).isEmpty())
            return submissionResult(SubmissionOutcome.STALE, submission, null);
        if (submission.publishesBaseline() && !input.equals(bound.constraints().baselineInput()))
            return submissionResult(SubmissionOutcome.STALE, submission, null);
        if (!submission.publishesBaseline()) {
            var requesters = submission.requesters().isEmpty() ? Set.of(Objects.requireNonNull(request.requester()))
                    : submission.requesters().keySet();
            if (requesters.stream().noneMatch(id -> {
                var player = server.getPlayerList().getPlayer(id);
                return player != null && generation.resolve(ref, table -> canReadProbability(player, table)) != null;
            })) return submissionResult(SubmissionOutcome.STALE, submission, null);
        }
        if (request.personalRevision() != 0) {
            var player = server.getPlayerList().getPlayer(Objects.requireNonNull(request.requester()));
            if (player == null || !PersonalLootSessions.authorize(player, ref, input, request.personalRevision())) {
                return submissionResult(SubmissionOutcome.NO_WAITERS, submission, null);
            }
            if (!result.successful()) {
                return submissionResult(SubmissionOutcome.FAILED, submission, null);
            }
            var status = result.complete() ? EvaluationStatus.COMPLETE : EvaluationStatus.PENDING;
            var delta = CatalogDisplayDerivation.delta(bound.staticProjection().table(), bound.planningTable(),
                    bound.constraints(), input, result.measurement(), Set.of(), status, generation.signaturePreviews().ops());
            var scenario = new ScenarioResult(ref, input.key(), delta, request.personalRevision());
            if (result.complete()) {
                PersonalLootSessions.remember(player, scenario);
            }
            return submissionResult(SubmissionOutcome.COMMITTED, submission, scenario);
        }
        if (!result.successful()) {
            if (submission.publishesBaseline() && !request.enchantments().dynamic()) {
                generation.publishBaselineFailure(bound, input);
            }
            return submissionResult(SubmissionOutcome.FAILED, submission, null);
        }
        if (!result.complete()) {
            return submissionResult(SubmissionOutcome.COMMITTED, submission,
                    scenarioResult(generation, bound, input, result.measurement(), blackbox, EvaluationStatus.PENDING,
                            request.binding().missingSite()));
        }
        var reading = generation.recordMeasurement(request, result.measurement(), bound.constraints().baselineInput());
        if (submission.publishesBaseline()) generation.publishSimulated(bound, request, reading);
        if (blackbox != null) {
            generation.recordBlackboxEvidence(server, request, blackbox);
        }
        if (submission.requesters().isEmpty()) return submissionResult(SubmissionOutcome.NO_WAITERS, submission, null);
        return submissionResult(SubmissionOutcome.COMMITTED, submission,
                scenarioResult(generation, bound, input, reading, blackbox, EvaluationStatus.COMPLETE,
                        request.binding().missingSite()));
    }

    /** 熔断撤回关联的试抽证据，并刷新仍在查阅受影响场景的玩家。 */
    public static void invalidateBlackboxEvidence(MinecraftServer server, long generationId, ResourceLocation modifier) {
        var generation = currentGeneration();
        if (generation == null || generation.generation() != generationId) return;
        BlackboxLootData.get(server).invalidate(modifier);
        generation.invalidatedWatchers(modifier).forEach((playerId, watch) -> {
            var player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                generation.forgetWatcher(playerId);
                return;
            }
            var bound = generation.resolve(watch.ref(), table -> canReadProbability(player, table));
            if (bound == null) return;
            var reading = generation.watchedReading(playerId);
            if (reading != null) CatalogSimulationDelivery.deliverObservation(player,
                    scenarioResult(generation, bound, watch.input(), reading, null, EvaluationStatus.COMPLETE, false));
        });
    }

    /** 终态与失效任务都释放基准的在途标记，允许后续需求重新登记。 */
    public static void finishBaseline(SimulationRequest request) {
        var generation = currentGeneration();
        if (generation != null && generation.generation() == request.generation()) {
            generation.finishBaseline(request.tableId());
        }
    }

    private static SubmissionResult submissionResult(SubmissionOutcome outcome,
                                                     CatalogSimulationSubmission submission, @Nullable ScenarioResult scenario) {
        var request = submission.request();
        var waiters = request.personalRevision() != 0 && outcome == SubmissionOutcome.STALE
                ? Map.<UUID, SimulationTicket>of() : submission.requesters();
        return new SubmissionResult(outcome, request.generation(), request.tableId(), request.input().key(), waiters, scenario);
    }

    private static ScenarioResult scenarioResult(CatalogGeneration generation, CatalogGeneration.BoundInvocation bound,
                                                 SimulationInput input, SimulationMeasurement reading,
                                                 @Nullable BlackboxLootEvidence blackbox, EvaluationStatus status, boolean missingSite) {
        var delta = generation.delta(bound, input, reading, blackbox, status);
        return new ScenarioResult(bound.ref(), input.key(), missingSite ? delta.withoutProbeSite() : delta, 0L);
    }

    /**
     * 服务端停止后释放目录状态，允许下次启动重新加载。
     */
    public static void invalidate() {
        applied = null;
        resourceAnalysis = null;
        loadAttempted = false;
        rebuildFailed = false;
        CONFIGURATION_REFRESH_REQUESTED.set(false);
    }

}
