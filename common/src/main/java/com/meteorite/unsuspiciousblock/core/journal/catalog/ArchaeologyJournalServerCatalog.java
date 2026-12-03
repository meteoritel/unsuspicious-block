package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalState.TableProgress;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager.Snapshot;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.*;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.*;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection.ChildEntrance;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootTableReferenceGraph;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultPreviewCache;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.*;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationTicket;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulator.SimResult;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.network.journal.CatalogSimulationDelivery;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalCatalogHandler;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioCachePayload.CacheOutcome;
import com.meteorite.unsuspiciousblock.core.world.LootProbabilityData;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import org.jetbrains.annotations.Nullable;

import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 构建和发布服务端考古目录，调度按需概率模拟。
 * 主线程一次发布目录、配置与签名策略，模拟结果按目录代次校验后提交。
 */
public final class ArchaeologyJournalServerCatalog {
    // 分析语义影响概率缓存身份，改动测量口径时更新此版本。
    private static final String SIMULATION_CACHE_VERSION = "loot-analysis-v55";
    private static final int CONFIGURATION_POLL_TICKS = 100;

    private static volatile Applied applied;
    private static long generationCounter;
    private static boolean loadAttempted;
    private static boolean rebuildFailed;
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

    /**
     * 检查 Loader 的运行配置是否需要发布新代。
     */
    public static void refreshLootConfiguration(MinecraftServer server) {
        if (resourceAnalysis == null || resourceAnalysis.registries() != server.reloadableRegistries()
                || server.getTickCount() % CONFIGURATION_POLL_TICKS != 0) return;
        LootRuleCapture captures = resourceAnalysis.captures().refresh();
        if (captures == resourceAnalysis.captures() && !resourceAnalysis.rules().configurationChanged()) return;
        rebuild(server, ServerLootTableConfigManager.snapshot(), false, captures);
    }

    /**
     * 资源或配置更新后构建并发布新目录。手动重建可替换旧概率缓存。
     */
    public static boolean rebuild(MinecraftServer server, Snapshot settings, boolean discardMeasurements) {
        return rebuild(server, settings, discardMeasurements, null);
    }

    private static boolean rebuild(MinecraftServer server, Snapshot settings, boolean discardMeasurements,
                                   @Nullable LootRuleCapture captures) {
        CachePolicy policy = discardMeasurements ? CachePolicy.REPLACE : CachePolicy.REUSE;
        loadAttempted = true;
        CatalogGeneration generation;
        ResourceAnalysis previousResources = resourceAnalysis;
        LootSignaturePolicy signatureExclusions = LootSignaturePolicy.resolve(
                settings.settings().signatureExclusions());
        try {
            if (captures != null) resourceAnalysis = captureResources(server, captures);
            generation = buildGeneration(server, settings, signatureExclusions, policy);
            generation.readSnapshot();
        } catch (RuntimeException exception) {
            if (captures != null) resourceAnalysis = previousResources;
            rebuildFailed = true;
            Constants.LOG.error(Constants.LOG_TAG + "Failed to load the archaeology loot catalog", exception);
            if (!canExecute(server)) {
                retireSimulations(server);
            }
            return false;
        }

        if (policy == CachePolicy.REPLACE) {
            LootProbabilityData.get(server.overworld()).clear();
        }
        LootResultPreviewCache.clear();
        applied = new Applied(settings, signatureExclusions, generation);
        rebuildFailed = false;
        retireSimulations(server);
        JournalCatalogHandler.broadcast(server, generation.generation());
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            var state = ArchaeologyJournalStateHolder.getState(player);
            if (state != null) demandBaseline(player, state.getTables().keySet());
        }
        return true;
    }

    private static void retireSimulations(MinecraftServer server) {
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

    public static boolean hasRebuildFailed() {
        return rebuildFailed;
    }

    private enum CachePolicy {REUSE, REPLACE}

    private static ResourceAnalysis resources(MinecraftServer server) {
        if (resourceAnalysis == null || resourceAnalysis.registries() != server.reloadableRegistries()) {
            resourceAnalysis = captureResources(server, Services.PLATFORM.captureLootRules(server));
        }
        return resourceAnalysis;
    }

    private static ResourceAnalysis captureResources(MinecraftServer server, LootRuleCapture captures) {
        var registries = server.reloadableRegistries();
        ResourceManager manager = server.getResourceManager();
        LootTableSourceSnapshot sources = LootTableSourceSnapshot.capture(server);
        var conditions = LootConditionDescriptions.load(manager);
        LootRuleSet rules = new LootRuleSet(captures.rules(), server.registryAccess(), conditions, sources);
        List<InjectionEdge> injectionEdges = rules.edges(sources.tableIds());
        LootTableReferenceGraph graph = LootTableReferenceGraph.build(sources, injectionEdges);
        var injectionsBySource = injectionEdges.stream().collect(Collectors.groupingBy(InjectionEdge::source));
        return new ResourceAnalysis(registries, sources, graph, injectionEdges, injectionsBySource, rules, captures,
                UUID.randomUUID().toString(), new LootTableCompiler(server.registryAccess(), sources, conditions),
                JournalCategoryLoader.load(manager), conditions);
    }

    /**
     * 返回当代已经捕获的修改器，保留当前根表的实际执行顺序。
     */
    public static List<LootModifierRule> effectiveModifiers(MinecraftServer server, ResourceLocation table) {
        return resources(server).rules().forTable(table);
    }

    /** 读取当前运行时资源的生效表快照。 */
    public static LootTableSourceSnapshot effectiveTables(MinecraftServer server) {
        return resources(server).sources();
    }

    /** 读取当前运行时资源的注入规则与条件配置。 */
    public static LootRuleSet effectiveRules(MinecraftServer server) {
        return resources(server).rules();
    }

    record ResourceAnalysis(ReloadableServerRegistries.Holder registries, LootTableSourceSnapshot sources,
                            LootTableReferenceGraph graph, List<InjectionEdge> injectionEdges,
                            Map<ResourceLocation, List<InjectionEdge>> injectionsBySource,
                            LootRuleSet rules, LootRuleCapture captures, String reloadSalt, LootTableCompiler compiler,
                            JournalCategoryLoader.CategorySet categories, LootConditionDescriptions conditionDescriptions) {
    }

    private record Applied(Snapshot config, LootSignaturePolicy signatureExclusions,
                           CatalogGeneration catalog) {
    }

    private static CatalogGeneration currentGeneration() {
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

    public static LootSignaturePolicy signatureExclusions() {
        Applied current = applied;
        return current == null ? LootSignaturePolicy.EMPTY : current.signatureExclusions();
    }

    /**
     * 应用只影响日志和超时的配置，沿用目录代次和签名策略。
     */
    public static void applyWithoutRebuild(Snapshot config) {
        Applied current = applied;
        applied = new Applied(config, current.signatureExclusions(), current.catalog());
        rebuildFailed = false;
    }

    /**
     * 用正式目录算法构建候选，省略概率、广播与发布。
     */
    public static ArchaeologyJournalCatalog.LoadResult preview(MinecraftServer server, Snapshot config) {
        return loadStaticCatalog(server, 0, resources(server), config,
                LootSignaturePolicy.resolve(config.settings().signatureExclusions()));
    }

    private static ArchaeologyJournalCatalog.LoadResult loadStaticCatalog(MinecraftServer server, long generation,
                                                                          ResourceAnalysis resources, Snapshot config, LootSignaturePolicy signatureExclusions) {
        return ArchaeologyJournalCatalog.load(generation, resources, server.registryAccess(),
                new LootFunctionPreviewContext(server.overworld()), config.rules(), signatureExclusions);
    }

    private static CatalogGeneration buildGeneration(MinecraftServer server, Snapshot config,
                                               LootSignaturePolicy signatureExclusions, CachePolicy policy) {
        long generation = ++generationCounter;
        ResourceAnalysis resources = resources(server);
        ArchaeologyJournalCatalog.LoadResult loadResult = loadStaticCatalog(
                server, generation, resources, config, signatureExclusions);
        loadResult.staticTables().keySet().stream().sorted().forEach(LootTableNames::resolveDisplayName);
        LootTableNames.logMissingTranslationSummary();
        if (!loadResult.cyclicTables().isEmpty()) {
            Constants.LOG.warn(Constants.LOG_TAG + "Excluding loot tables involved in reference cycles: {}", loadResult.cyclicTables());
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
        sourceNames.put(Constants.MOD_ID, Services.PLATFORM.getModDisplayName(Constants.MOD_ID));
        declarations.values().forEach(rules -> rules.forEach(rule ->
                sourceNames.computeIfAbsent(rule.source(), Services.PLATFORM::getModDisplayName)));
        for (TableDefinition table : staticTables.values()) {
            for (var item : table.items()) {
                for (var path : item.acquisitionPaths()) {
                    if (path.inlineSource() != null) {
                        sourceNames.computeIfAbsent(path.inlineSource(), Services.PLATFORM::getModDisplayName);
                    }
                }
            }
        }
        ServerLevel level = server.overworld();
        Map<ResourceLocation, SimulationConstraintCatalog> constraintCatalogs = new LinkedHashMap<>();
        for (Map.Entry<ResourceLocation, TableDefinition> entry : staticTables.entrySet()) {
            SimulationConstraintCatalog constraint = buildConstraintCatalog(
                    resources, loadResult.session(), entry.getKey(), expansions.get(entry.getKey()), level,
                    loadResult.defaultTools().get(entry.getKey()));
            if (Constants.LOG.isDebugEnabled()) {
                Constants.LOG.debug(Constants.LOG_TAG + "Loot scenario options: table={} {} parameters={} natural_environment={} truncated={}",
                        entry.getKey(), constraint.describe(), constraint.parameterKinds(), constraint.contextPrior() != null,
                        constraint.scenarioBudgetExhausted());
            }
            constraintCatalogs.put(entry.getKey(), constraint);
        }
        Map<ResourceLocation, String> tableHashes = computeTableHashes(
                resources, loadResult, server.registryAccess(), config.settings().signatureExclusions(),
                signatureExclusions.itemIds());
        CatalogGeneration catalogGeneration = new CatalogGeneration(
                loadResult.session(), loadResult.topology(), loadResult.structure(), staticTables, tableHashes, constraintCatalogs,
                expansions, sourceNames, server.registryAccess(), server.reloadableRegistries(), loadResult.parents(),
                config.settings().signatureExclusions(), signatureExclusions.itemIds(), loadResult.foldedItems());

        LootProbabilityData probabilityData = LootProbabilityData.get(level);
        int restored = 0;
        if (policy == CachePolicy.REUSE) {
            for (var entry : constraintCatalogs.entrySet()) {
                ResourceLocation tableId = entry.getKey();
                SimulationConstraintCatalog constraint = entry.getValue();
                SimulationInput baseline = constraint.baselineInput();
                if (probabilityData.needsResimulation(tableId, tableHashes.get(tableId))
                        || !probabilityData.hasMeasurement(tableId, baseline.key())) continue;
                catalogGeneration.publishSimulated(deriveTable(
                        catalogGeneration, tableId, constraint, baseline, probabilityData));
                restored++;
            }
        }
        Constants.LOG.info(Constants.LOG_TAG + "Prepared loot catalog: generation={} tables={} restored_baselines={}",
                generation, staticTables.size(), restored);
        return catalogGeneration;
    }

    /** 父表的场景参数涵盖其子表路径使用的工具与附魔。 */
    private static SimulationConstraintCatalog buildConstraintCatalog(
            ResourceAnalysis resources, LootTableAnalysisSession session, ResourceLocation tableId, ExpandedTable expansion,
            ServerLevel level, ResourceLocation defaultToolId) {
        TableDefinition table = expansion.planning();
        SimulationScenarioPlanner.ConditionPlan plan = SimulationScenarioPlanner.planConditions(tableId, expansion, resources.rules());
        SimulationProfile baseProfile = SimulationProfile.eligibleConditions(level, table.type())
                .withTool(new ItemStack(BuiltInRegistries.ITEM.get(defaultToolId)));

        Map<ResourceLocation, String> tools = new LinkedHashMap<>();
        boolean toolSelectionAllowed = false;
        Map<ResourceLocation, Integer> enchantmentLevels = new LinkedHashMap<>();
        HolderLookup.RegistryLookup<Enchantment> enchantments =
                level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        var products = session.compiledTables();
        var injections = resources.injectionsBySource().getOrDefault(tableId, List.of()).stream()
                .filter(edge -> !edge.target().equals(tableId) && products.containsKey(edge.target())).toList();
        for (ResourceLocation node : session.referenceGraph().catalogDependencies(tableId, products.keySet())) {
            CompiledLootTable compiled = products.get(node);
            toolSelectionAllowed |= compiled.hasMatchTool();
            compiled.referencedTools().forEach(tools::putIfAbsent);
            for (ResourceLocation enchantmentId : summaryEnchantments(compiled, node.equals(tableId) ? injections : List.of())) {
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
        Stream.concat(table.items().stream().flatMap(item -> item.acquisitionPaths().stream())
                                .flatMap(path -> path.allConditions().stream()),
                        table.childTableProbabilities().stream().flatMap(child -> child.conditions().stream()))
                .forEach(condition -> ConditionTree.walkLogic(condition, leaf -> {
                    if (leaf.semantics() instanceof ConditionSemantics.EnchantedChance chance)
                        semanticEnchantments.add(chance.enchantment());
                    if (leaf.semantics() instanceof ConditionSemantics.ToolPredicate tool)
                        tool.enchantments().forEach(requirement -> semanticEnchantments.addAll(requirement.ids()));
                }));
        semanticEnchantments.forEach(id -> enchantments.get(ResourceKey.create(Registries.ENCHANTMENT, id))
                .ifPresent(holder -> enchantmentLevels.putIfAbsent(id, holder.value().definition().maxLevel())));
        return SimulationConstraintCatalog.build(plan, baseProfile, tools, toolSelectionAllowed,
                enchantmentLevels, resources.sources().contextPrior(tableId), resources.sources(),
                collectChildEntryLuckGates(expansion), Set.copyOf(expansion.entrances().stream()
                         .filter(ChildEntrance::luckAffected).map(ChildEntrance::id).toList()));
    }

    /** 同一子表有多个入口时，采用最宽松的幸运门槛。 */
    private static Map<ResourceLocation, LuckGate> collectChildEntryLuckGates(
            ExpandedTable expansion) {
        Map<ResourceLocation, List<LuckGate>> gatesByTarget = new LinkedHashMap<>();
        for (var entrance : expansion.entrances()) {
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

    public static CatalogReadSnapshot readSnapshot() {
        CatalogGeneration generation = currentGeneration();
        return (generation == null ? CatalogGeneration.empty(generationCounter) : generation).readSnapshot();
    }

    /**
     * 推荐/探测使用同一代的固定上下文，不暴露当代可变对象。
     */
    public record SimulationContext(long generation, String tableHash,
                                    SimulationConstraintCatalog constraints, TableDefinition planningTable,
                                    ScenarioBranchCatalog.Plan branches) {
    }

    public static @Nullable SimulationContext simulationContext(MinecraftServer server, ResourceLocation id) {
        CatalogGeneration generation = currentGeneration();
        if (generation == null || !generation.matchesResources(server) || generation.constraintCatalog(id) == null)
            return null;
        return new SimulationContext(generation.generation(), generation.tableHash(id),
                generation.constraintCatalog(id), generation.planningTable(id), generation.branches(id));
    }

    /**
     * 展示入口统一选择 overlay，尚未完成模拟时使用静态表。
     */
    public static @Nullable TableDefinition displayTable(ResourceLocation id) {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? null : generation.displayTable(id);
    }

    /**
     * 查询已解锁表的模拟缓存。仅在请求选中结果且缓存命中时返回展示数据。
     */
    public static CachedStatus cachedStatus(ServerPlayer player, ResourceLocation tableId, String hash,
                                            List<String> enabledConditions, List<String> disabledMods, ScenarioParams params,
                                            SimulationInput.Environment environment, boolean fetchSelected) {
        if (!canReadProbability(player, tableId)) return new CachedStatus(CacheOutcome.REJECTED_INPUT, "", null);
        CatalogGeneration generation = currentGeneration();
        if (generation == null || !generation.matchesResources(player.server)
                || !generation.isTracked(tableId) || !hash.equals(generation.tableHash(tableId))) {
            return new CachedStatus(CacheOutcome.STALE_HASH, "", null);
        }
        SimulationConstraintCatalog constraint = generation.constraintCatalog(tableId);
        Optional<SimulationInput> resolved = constraint == null
                ? Optional.empty() : constraint.resolve(enabledConditions, disabledMods, params, environment);
        if (resolved.isEmpty()) {
            return new CachedStatus(CacheOutcome.REJECTED_INPUT, "", null);
        }
        SimulationInput input = resolved.get();
        LootProbabilityData data = LootProbabilityData.get(player.server.overworld());
        if (data.needsResimulation(tableId, hash)) {
            return new CachedStatus(CacheOutcome.MISS, input.key(), null);
        }
        boolean cached = data.hasMeasurement(tableId, input.key());
        ScenarioResult selected = cached && fetchSelected
                ? scenarioResult(generation, tableId, input, data) : null;
        return new CachedStatus(cached ? CacheOutcome.HIT : CacheOutcome.MISS, input.key(), selected);
    }

    /**
     * 服务端受理一次按需模拟请求：校验输入与表哈希，命中缓存则直接派生，否则入高优先级队列。
     */
    public static OnDemandResult requestSimulation(ServerPlayer player, ResourceLocation tableId,
                                                   String expectedTableHash, List<String> enabledConditions, List<String> disabledMods,
                                                   ScenarioParams params, SimulationInput.Environment environment, SimulationTicket ticket) {
        CatalogGeneration generation = currentGeneration();
        if (generation == null || !generation.isTracked(tableId) || !canReadProbability(player, tableId)) {
            return new OnDemandResult(OnDemandOutcome.UNKNOWN_TABLE, null);
        }
        if (!generation.matchesResources(player.server)) {
            return new OnDemandResult(OnDemandOutcome.STALE_HASH, null);
        }
        TableDefinition raw = generation.staticTable(tableId);
        TableDefinition planningTable = generation.planningTable(tableId);
        SimulationConstraintCatalog constraint = generation.constraintCatalog(tableId);
        if (raw == null || planningTable == null || constraint == null) {
            return new OnDemandResult(OnDemandOutcome.UNKNOWN_TABLE, null);
        }
        String hash = generation.tableHash(tableId);
        if (!hash.equals(expectedTableHash)) {
            return new OnDemandResult(OnDemandOutcome.STALE_HASH, null);
        }
        Optional<SimulationInput> resolved = constraint.resolve(enabledConditions, disabledMods, params, environment);
        if (resolved.isEmpty()) {
            return new OnDemandResult(OnDemandOutcome.REJECTED_INPUT, null);
        }
        SimulationInput input = resolved.get();

        LootProbabilityData probabilityData = LootProbabilityData.get(player.server.overworld());
        if (!probabilityData.needsResimulation(tableId, hash)
                && probabilityData.getMeasurement(tableId, input.key()) != null) {
            Constants.LOG.debug(Constants.LOG_TAG + "Reusing cached loot simulation: table={} input={}", tableId, input.key());
            return new OnDemandResult(OnDemandOutcome.CACHE_HIT, input,
                    scenarioResult(generation, tableId, input, probabilityData));
        }

        SimulationScenario scenario = constraint.buildExecutionScenario(input, planningTable);
        LootProbabilitySimulationWorker worker = LootProbabilitySimulationWorker.get();
        if (worker == null) return new OnDemandResult(OnDemandOutcome.SIMULATION_FAILED, input);
        LootProbabilitySimulationWorker.EnqueueOutcome outcome = worker.enqueuePlayerRequest(
                new LootProbabilitySimulationWorker.SimulationRequest(
                        tableId, raw, generation.topology().view(tableId), input, scenario,
                        generation.generation(), hash, player.getUUID(), ticket));
        return switch (outcome) {
            case ACCEPTED -> new OnDemandResult(OnDemandOutcome.QUEUED, input);
            case REJECTED_QUEUE_FULL -> new OnDemandResult(OnDemandOutcome.REJECTED_QUEUE_FULL, input);
            case PLAYER_LIMIT -> new OnDemandResult(OnDemandOutcome.PLAYER_LIMIT, input);
        };
    }

    /** 服务端个人进度决定场景查询和基准需求的可见性。 */
    public static boolean canReadProbability(ServerPlayer player, ResourceLocation tableId) {
        var state = ArchaeologyJournalStateHolder.getState(player);
        return state != null && state.isTableUnlocked(tableId);
    }

    /** 从已提交的玩家进度请求缺失的共享基准。多个玩家共享相同基准任务。 */
    public static void demandBaseline(ServerPlayer player, Collection<ResourceLocation> tableIds) {
        CatalogGeneration generation = currentGeneration();
        LootProbabilitySimulationWorker worker = LootProbabilitySimulationWorker.get();
        if (generation == null || worker == null || !generation.matchesResources(player.server)) return;
        for (ResourceLocation tableId : tableIds) {
            if (!canReadProbability(player, tableId) || generation.hasBaselineOutcome(tableId)) continue;
            SimulationConstraintCatalog constraint = generation.constraintCatalog(tableId);
            if (constraint == null) continue;
            worker.enqueueBaseline(new LootProbabilitySimulationWorker.SimulationRequest(
                    tableId, generation.staticTable(tableId), generation.topology().view(tableId), constraint.baselineInput(),
                    constraint.baselineScenario(generation.planningTable(tableId)),
                    generation.generation(), generation.tableHash(tableId), null, null));
        }
    }

    /** 按需请求的受理结果，已签发的输入提供回执所需的输入键。 */
    public record OnDemandResult(OnDemandOutcome outcome, @Nullable SimulationInput input,
                                 @Nullable ScenarioResult scenario) {
        public OnDemandResult(OnDemandOutcome outcome, @Nullable SimulationInput input) {
            this(outcome, input, null);
        }
    }

    /** 单输入的缓存状态及按请求附带的展示结果。 */
    public record CachedStatus(CacheOutcome outcome, String inputKey, @Nullable ScenarioResult selected) {
    }

    /**
     * 完整且归属于一份签发输入的展示结果。
     */
    public record ScenarioResult(long generation, String hash, String inputKey, CatalogTableDto table) {
    }

    /** 模拟提交结果，携带传输层所需的输入身份和等待者。 */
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
        /** 当前表内容和输入已有测量值，可直接生成同格式的结果。 */
        CACHE_HIT,
        /** 表未收录、尚未解锁或不可用。 */
        UNKNOWN_TABLE,
        /** 客户端需要同步当前目录。 */
        STALE_HASH,
        /** 条件或参数组合未获当前目录签发。 */
        REJECTED_INPUT,
        REJECTED_QUEUE_FULL,
        /** 需要入队，且该玩家的在途请求达到上限。 */
        PLAYER_LIMIT,
        SIMULATION_FAILED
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
    public static SubmissionResult commitSimulated(SimResult result,
                                                   CatalogSimulationSubmission submission, MinecraftServer server) {
        var request = submission.request();
        if (!submission.claim()) return submissionResult(SubmissionOutcome.DUPLICATE, submission, null);
        CatalogGeneration generation = currentGeneration();
        if (generation == null || !generation.matchesResources(server)
                || generation.generation() != request.generation()
                || !generation.tableHash(request.tableId()).equals(request.tableHash())
                || !result.tableId().equals(request.tableId()) || !result.input().equals(request.input()))
            return submissionResult(SubmissionOutcome.STALE, submission, null);
        SimulationConstraintCatalog constraint = generation.constraintCatalog(result.tableId());
        if (constraint == null || constraint.resolve(result.input().enabledConditions(), result.input().disabledMods(),
                result.input().params(), result.input().environment()).isEmpty())
            return submissionResult(SubmissionOutcome.STALE, submission, null);
        if (submission.publishesBaseline() && !request.input().equals(constraint.baselineInput()))
            return submissionResult(SubmissionOutcome.STALE, submission, null);
        if (!result.successful()) {
            if (submission.publishesBaseline()) generation.publishBaselineFailure(request.rawTable());
            return submissionResult(SubmissionOutcome.FAILED, submission, null);
        }
        LootProbabilityData probabilityData = LootProbabilityData.get(server.overworld());
        ResourceLocation tableId = result.tableId();
        String hash = request.tableHash();
        SimulationInput input = result.input();
        String inputKey = input.key();
        if (!result.complete()) {
            var preview = CatalogDisplayDerivation.derive(request.rawTable(), constraint, generation.planningTable(tableId),
                    input, cacheMeasurement(result.measurement()), EvaluationStatus.PENDING);
            return submissionResult(SubmissionOutcome.COMMITTED, submission,
                    new ScenarioResult(generation.generation(), hash, inputKey, generation.project(preview)));
        }
        boolean alreadyStored = !probabilityData.needsResimulation(tableId, hash)
                && probabilityData.getMeasurement(tableId, inputKey) != null;
        if (!alreadyStored) {
            probabilityData.putMeasurement(tableId, hash, inputKey, constraint.baselineInput().key(),
                    cacheMeasurement(result.measurement()));
        }

        TableDefinition derived = deriveTable(generation, tableId, constraint, input, probabilityData);
        if (submission.publishesBaseline()) generation.publishSimulated(derived);
        if (submission.requesters().isEmpty()) return submissionResult(SubmissionOutcome.NO_WAITERS, submission, null);
        return submissionResult(SubmissionOutcome.COMMITTED, submission,
                new ScenarioResult(generation.generation(), hash, inputKey, generation.project(derived)));
    }

    private static LootProbabilityData.InputMeasurement cacheMeasurement(SimulationMeasurement measurement) {
        Map<String, LootProbabilityData.DiscoveryRecord> discoveries = new LinkedHashMap<>();
        for (String signatureKey : measurement.discoveredSignatures().keySet()) {
            discoveries.put(signatureKey, new LootProbabilityData.DiscoveryRecord(
                    measurement.discoveredDirectly().contains(signatureKey),
                    measurement.discoveredChildSources().getOrDefault(signatureKey, List.of()),
                    measurement.discoveredInlineSources().getOrDefault(signatureKey, List.of())));
        }
        return new LootProbabilityData.InputMeasurement(measurement.itemProbabilities(),
                measurement.childProbabilities(), measurement.groupProbabilities(), measurement.possibleUnlisted(), discoveries);
    }

    private static SubmissionResult submissionResult(SubmissionOutcome outcome,
                                                     CatalogSimulationSubmission submission, @Nullable ScenarioResult scenario) {
        var request = submission.request();
        return new SubmissionResult(outcome, request.generation(), request.tableId(), request.input().key(),
                submission.requesters(), scenario);
    }

    private static ScenarioResult scenarioResult(CatalogGeneration generation, ResourceLocation tableId,
                                                 SimulationInput input, LootProbabilityData data) {
        TableDefinition derived = deriveTable(generation, tableId, generation.constraintCatalog(tableId), input, data);
        return new ScenarioResult(generation.generation(), generation.tableHash(tableId), input.key(), generation.project(derived));
    }


    /** 服务端停止后释放目录状态，允许下次启动重新加载。 */
    public static void invalidate() {
        applied = null;
        resourceAnalysis = null;
        loadAttempted = false;
        rebuildFailed = false;
        LootResultPreviewCache.clear();
    }

    /**
     * 获取本代展示定义，包含已发布的运行时发现。
     */
    public static Map<ResourceLocation, TableDefinition> displayTables() {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? Map.of() : generation.displayTables();
    }

    /**
     * 汇总本代静态目录的基准状态。
     */
    public static Map<EvaluationStatus, Integer> baselineCounts() {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? Map.of() : generation.baselineCounts();
    }

    /** 当前已发布目录的静态编译失败及其原因。 */
    public static Map<ResourceLocation, RuntimeException> compileFailures() {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? Map.of() : generation.session().compileFailures();
    }

    /** 目录发布后即可读取静态候选，概率由模拟结果另行提供。 */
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
    public static TableProgress projectProgress(ResourceLocation tableId, TableProgress progress) {
        Applied current = applied;
        if (current == null) return progress;
        var folded = current.catalog().foldedItems(tableId);
        return progress.viewFor(folded.isEmpty() ? List.of() : current.catalog().completionItems(tableId),
                folded, current.signatureExclusions());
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

    /** 检测签名折叠是否将精确候选合并为物品级候选。 */
    public static boolean hasMergedVariants(@Nullable TableDefinition previous, TableDefinition next,
                                            Set<ResourceLocation> foldedItems, LootSignaturePolicy exclusions) {
        if (previous == null) return false;
        Set<ResourceLocation> plainItems = new HashSet<>();
        Set<LootResultSignature> remaining = new HashSet<>();
        next.items().forEach(item -> {
            remaining.add(item.signature());
            if (item.signature().type() == LootResultSignature.SignatureType.PLAIN) plainItems.add(item.id());
        });
        return previous.items().stream().map(ItemDefinition::signature)
                .filter(signature -> signature.type() == LootResultSignature.SignatureType.COMPONENT_EXACT)
                .filter(signature -> foldedItems.contains(signature.itemId())
                        && plainItems.contains(signature.itemId()) && !remaining.contains(signature))
                .map(signature -> LootResultSignature.decodeComponentPatch(signature.data()))
                .anyMatch(patch -> patch != null && exclusions.containsExcluded(patch));
    }

    /**
     * 获取指定表及后代的静态完成候选。
     */
    public static List<ItemDefinition> completionItems(ResourceLocation tableId) {
        CatalogGeneration generation = currentGeneration();
        return generation == null ? List.of() : generation.completionItems(tableId);
    }

    /** 获取当前目录的静态表定义，表未收录时返回 {@code null}。 */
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

    /** 仅当资源代次匹配、子表未在路径中出现，且最近的目录祖先收录或折叠该子表时放行。 */
    public static boolean blocksTraversal(MinecraftServer server, List<ResourceLocation> path, ResourceLocation child) {
        CatalogGeneration generation = currentGeneration();
        if (generation == null || !generation.matchesResources(server) || path.contains(child)) return true;
        for (ResourceLocation ancestor : path.reversed()) {
            if (!generation.isTracked(ancestor)) continue;
            var view = generation.topology().view(ancestor);
            return !view.children().contains(child) && !view.folded().contains(child);
        }
        return true;
    }

    /** 当前目录中折叠表的宿主，可用于追踪管理。 */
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

    private static TableDefinition deriveTable(CatalogGeneration generation, ResourceLocation tableId,
                                               SimulationConstraintCatalog constraint, SimulationInput input, LootProbabilityData probabilityData) {
        TableDefinition raw = generation.staticTable(tableId);
        TableDefinition planning = generation.planningTable(tableId);
        if (raw == null || planning == null) throw new IllegalStateException("Table is absent from the current catalog generation: " + tableId);
        return CatalogDisplayDerivation.derive(raw, constraint, planning, input,
                Objects.requireNonNull(probabilityData.getMeasurement(tableId, input.key())), EvaluationStatus.COMPLETE);
    }

    // 读取原始函数 JSON，确保展示树的裁剪不会遗漏需按资源代次失效的外部依赖。
    private static boolean hasReloadSensitiveFunctions(@Nullable CompiledLootTable compiled) {
        if (compiled == null) {
            return true;
        }
        Deque<Iterator<JsonElement>> pending = new ArrayDeque<>();
        int visited = 0;
        for (CompiledLootTable.Event event : compiled.events()) {
            List<List<JsonElement>> chains = switch (event) {
                case CompiledLootTable.ItemPath path -> List.of(path.entryFunctions(), path.inheritedFunctions());
                case CompiledLootTable.ReferenceSite site -> List.of(site.siteFunctions(), site.inheritedFunctions());
            };
            for (List<JsonElement> chain : chains) {
                pending.push(chain.iterator());
                while (!pending.isEmpty()) {
                    var iterator = pending.peek();
                    if (!iterator.hasNext()) {
                        pending.pop();
                        continue;
                    }
                    if (++visited > 4096) {
                        return true;
                    }
                    JsonElement element = iterator.next();
                    if (element.isJsonArray()) {
                        pending.push(element.getAsJsonArray().iterator());
                    } else if (element.isJsonObject()) {
                        JsonObject object = element.getAsJsonObject();
                        JsonElement type = object.get("function");
                        if (type != null && type.isJsonPrimitive() && type.getAsJsonPrimitive().isString()) {
                            String id = type.getAsString();
                            if (id.equals("minecraft:reference") || id.equals("reference")
                                    || id.equals("minecraft:furnace_smelt") || id.equals("furnace_smelt")) {
                                return true;
                            }
                        }
                        pending.push(object.asMap().values().iterator());
                    }
                }
            }
        }
        return false;
    }

    private static Map<ResourceLocation, String> computeTableHashes(
            ResourceAnalysis resources, ArchaeologyJournalCatalog.LoadResult catalog,
            HolderLookup.Provider registries, List<String> signatureExclusions, Set<ResourceLocation> itemIdentities) {
        MessageDigest digest = LootTableSourceSnapshot.newDigest();
        LootTableSourceSnapshot.updateDigest(digest, SIMULATION_CACHE_VERSION);
        LootTableSourceSnapshot.updateDigest(digest, resources.sources().environmentFingerprint());
        signatureExclusions.stream().sorted()
                .forEach(id -> LootTableSourceSnapshot.updateDigest(digest, id));
        itemIdentities.stream().sorted()
                .forEach(id -> LootTableSourceSnapshot.updateDigest(digest, "item_identity:" + id));
        updateLootFunctionRegistryDigest(digest, registries);
        byte[] sharedDigest = digest.digest();

        Map<ResourceLocation, byte[]> nodeDigests = new HashMap<>();
        Map<ResourceLocation, String> hashes = new LinkedHashMap<>();
        for (ResourceLocation tableId : catalog.staticTables().keySet()) {
            digest.update(sharedDigest);
            var preset = resources.sources().contextPrior(tableId);
            if (preset != null) LootTableSourceSnapshot.updateDigest(digest, preset.toString());
            resources.rules().fingerprint(tableId).forEach(rule -> LootTableSourceSnapshot.updateDigest(digest, rule));
            LootTableSourceSnapshot.updateDigest(digest, catalog.defaultTools().get(tableId).toString());
            CatalogTopology.View view = catalog.topology().view(tableId);
            view.children().forEach(child -> LootTableSourceSnapshot.updateDigest(digest, "child:" + child));
            view.folded().stream().sorted().forEach(child -> LootTableSourceSnapshot.updateDigest(digest, "folded:" + child));
            catalog.staticTables().get(tableId).sourceGroups().keySet().stream().sorted()
                    .forEach(source -> LootTableSourceSnapshot.updateDigest(digest, "group:" + source));
            updateEnchantmentDigest(digest, registries, summaryEnchantments(null,
                    resources.injectionsBySource().getOrDefault(tableId, List.of())));
            for (ResourceLocation node : resources.graph().programDependencies(tableId)) {
                byte[] localDigest = nodeDigests.computeIfAbsent(node, id -> {
                    MessageDigest local = LootTableSourceSnapshot.newDigest();
                    LootTableSourceSnapshot.updateDigest(local, id.toString());
                    CompiledLootTable compiled = catalog.session().compiledTables().get(id);
                    if (!catalog.session().compileFailures().containsKey(id)) {
                        resources.sources().updateSourceDigest(id, local);
                    }
                    resources.rules().configurationFingerprint(resources.sources().table(id))
                            .forEach(value -> LootTableSourceSnapshot.updateDigest(local, value));
                    for (var edge : resources.graph().directEdges(id)) {
                        if (edge.kind() != LootCallSite.Kind.NATIVE_RAW) continue;
                        LootTableSourceSnapshot.updateDigest(local, edge.kind().name());
                        LootTableSourceSnapshot.updateDigest(local, edge.target().toString());
                        LootTableSourceSnapshot.updateDigest(local, edge.position());
                    }
                    updateCompiledProductDigest(local, catalog.nativeTables().get(id));
                    if (compiled != null) {
                        compiled.referencedTools().keySet().stream().sorted()
                                .forEach(tool -> LootTableSourceSnapshot.updateDigest(local, tool.toString()));
                        // 保留标签成员与引用位置的对应关系，重叠标签也会改变实际抽取权重。
                        for (var event : compiled.events()) {
                            if (event instanceof CompiledLootTable.ItemPath path && path.sourceItemTag() != null) {
                                LootTableSourceSnapshot.updateDigest(local, path.sourceItemTag().toString());
                                LootTableSourceSnapshot.updateDigest(local, path.itemId().toString());
                            }
                        }
                    }
                    updateEnchantmentDigest(local, registries, summaryEnchantments(compiled, List.of()));
                    if (compiled == null || resources.sources().hasPartialEncoding(id) || hasReloadSensitiveFunctions(compiled)) {
                        LootTableSourceSnapshot.updateDigest(local, resources.reloadSalt());
                    }
                    return local.digest();
                });
                digest.update(localDigest);
            }
            updateInjectionDigest(digest, catalog.declarations().getOrDefault(tableId, List.of()));
            hashes.put(tableId, HexFormat.of().formatHex(digest.digest()));
        }
        return hashes;
    }

    private static void updateInjectionDigest(MessageDigest digest, List<DeclaredLootInjection> declarations) {
        for (var rule : declarations) {
            LootTableSourceSnapshot.updateDigest(digest, rule.signature().toStoredKey() + "|" + rule.source()
                    + "|" + rule.mode() + "|" + rule.chance() + "|" + rule.unresolved());
            for (var condition : rule.conditions()) {
                LootTableSourceSnapshot.updateDigest(digest, ConditionIdentity.of(condition).key());
            }
        }
    }

    private static void updateLootFunctionRegistryDigest(MessageDigest digest, HolderLookup.Provider registries) {
        var enchantments = registries.lookupOrThrow(Registries.ENCHANTMENT);
        enchantments.listElements().sorted(Comparator.comparing(holder -> holder.key().location())).forEach(holder -> {
            var enchantment = holder.value();
            var definition = enchantment.definition();
            LootTableSourceSnapshot.updateDigest(digest, holder.key().location() + "|" + enchantment.getMinLevel()
                    + "|" + enchantment.getMaxLevel() + "|" + definition.minCost() + "|" + definition.maxCost());
            definition.supportedItems().stream().map(item -> BuiltInRegistries.ITEM.getKey(item.value()))
                    .sorted().forEach(id -> LootTableSourceSnapshot.updateDigest(digest, id.toString()));
            enchantment.exclusiveSet().stream().flatMap(value -> value.unwrapKey().stream())
                    .map(ResourceKey::location).sorted()
                    .forEach(id -> LootTableSourceSnapshot.updateDigest(digest, id.toString()));
        });
        for (var registry : List.of(enchantments, registries.lookupOrThrow(Registries.STRUCTURE))) {
            registry.listTags().sorted(Comparator.comparing(tag -> tag.key().location())).forEach(tag -> {
                LootTableSourceSnapshot.updateDigest(digest, tag.key().location().toString());
                tag.stream().flatMap(holder -> holder.unwrapKey().stream()).map(ResourceKey::location).sorted()
                        .forEach(id -> LootTableSourceSnapshot.updateDigest(digest, id.toString()));
            });
        }
    }

    // 与模拟参数共用本表的附魔依赖，包含实际启用的注入门槛。
    private static Set<ResourceLocation> summaryEnchantments(@Nullable CompiledLootTable compiled,
                                                             List<InjectionEdge> injections) {
        Set<ResourceLocation> enchantments = new HashSet<>();
        if (compiled != null) enchantments.addAll(compiled.referencedEnchantments());
        for (InjectionEdge edge : injections) {
            for (var condition : edge.conditions())
                ConditionTree.walkLogic(condition, leaf -> {
                    if (leaf.semantics() instanceof ConditionSemantics.EnchantedChance chance)
                        enchantments.add(chance.enchantment());
                });
        }
        return enchantments;
    }

    /** 附魔等级上限影响模拟工具和等级控件，纳入每表哈希。 */
    private static void updateEnchantmentDigest(MessageDigest digest, HolderLookup.Provider registries,
                                                Set<ResourceLocation> enchantments) {
        if (enchantments.isEmpty()) {
            LootTableSourceSnapshot.updateDigest(digest, "no_enchantment");
            return;
        }
        List<ResourceLocation> sorted = enchantments.stream()
                .sorted(Comparator.comparing(ResourceLocation::toString))
                .toList();
        HolderLookup.RegistryLookup<Enchantment> lookup = registries.lookupOrThrow(Registries.ENCHANTMENT);
        for (ResourceLocation enchantmentId : sorted) {
            LootTableSourceSnapshot.updateDigest(digest, enchantmentId.toString());
            var holder = lookup.get(ResourceKey.create(Registries.ENCHANTMENT, enchantmentId));
            if (holder.isEmpty()) {
                LootTableSourceSnapshot.updateDigest(digest, "missing_definition");
                continue;
            }
            LootTableSourceSnapshot.updateDigest(digest,
                    Integer.toString(holder.get().value().definition().maxLevel()));
        }
    }

    // 展开的物品签名使标签成员变动能改变表内容哈希。
    private static void updateCompiledProductDigest(MessageDigest digest, @Nullable TableDefinition table) {
        if (table == null) {
            LootTableSourceSnapshot.updateDigest(digest, "no_compiled_product");
            return;
        }
        List<ItemDefinition> items = table.items().stream()
                .sorted(Comparator.comparing(item -> item.signature().toStoredKey()))
                .toList();
        LootTableSourceSnapshot.updateDigest(digest, Integer.toString(items.size()));
        for (ItemDefinition item : items) {
            LootTableSourceSnapshot.updateDigest(digest, item.signature().toStoredKey());
            LootTableSourceSnapshot.updateDigest(digest, item.id().toString());
        }
    }

}
