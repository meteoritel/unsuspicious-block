package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet.TableRules;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGrid;
import com.meteorite.unsuspiciousblock.core.loottable.cache.BlackboxLootData;
import com.meteorite.unsuspiciousblock.core.loottable.cache.BlackboxProbeFingerprint;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootMeasurementData;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootRuntimeObservationStore;
import com.meteorite.unsuspiciousblock.core.loottable.cache.MeasurementFingerprint;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogDisplayDerivation;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.TableSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogProjection;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogQueryIndex;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.ChildGroup;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Entries;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.NormalizedRulePool;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranchCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection.ChildEntrance;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.TableDetailData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.ConditionInventory;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.ConditionReport;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress.Kind;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.NativePathReadability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultPreviewCache;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Position;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.SiteKey;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Target;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootConditionTrials;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootEnchantmentInputs;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.MeasurementInputs;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression.SizeLimitException;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.CatalogStreamCodec;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.DynamicOps;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nullable;
import static com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Kind.TABLE_DETAIL;

/**
 * 一代目录的不可变静态定义，以及随后提交的当代概率和展示快照。
 */
public final class CatalogGeneration {
    private static final int MAX_MEASUREMENTS_PER_TABLE = 8;
    private static final int MAX_PROBED_SCENARIOS = 128;
    private static final int DETAIL_CACHE_BYTES = 64 * 1024 * 1024;
    private static final int MAX_DIAGNOSTIC_KEYS = 256;

    private final LootTableAnalysisSession session;
    private final CatalogTopology topology;
    private final CatalogStructure structure;
    private final Map<ResourceLocation, List<ResourceLocation>> parents;
    private final LootSignaturePolicy itemIdentity;
    private final CatalogQueryIndex staticTables;
    private final NormalizedRulePool rulePool;
    private final Map<LootInvocationAddress, LinkedHashMap<MeasurementKey, CachedMeasurement>> measurements = new HashMap<>();
    private final LinkedHashMap<ProbeScenario, BlackboxLootEvidence> blackboxEvidence = new LinkedHashMap<>(16, 0.75F, true);
    private final Map<UUID, SyncedPosition> syncedPositions = new HashMap<>();
    private final Map<ResourceLocation, Optional<String>> observationStructures = new HashMap<>();
    private final Map<UUID, ObservationWatch> observationWatches = new HashMap<>();
    private final CatalogInvocationIndex invocations;
    private final @Nullable InvocationResources invocationResources;
    private final @Nullable LootConditionTrials conditionTrials;
    private final Map<LootInvocationAddress, BoundInvocation> invocationBindings = new HashMap<>();
    private final Map<ResourceLocation, Baseline> baselines = new ConcurrentHashMap<>();
    private final LinkedHashSet<ResourceLocation> newlyUnlockedBaselines = new LinkedHashSet<>();
    private final LinkedHashSet<ResourceLocation> pendingBaselines = new LinkedHashSet<>();
    private final Set<ResourceLocation> admittedBaselines = new HashSet<>();
    private int measurementHits;
    private int measurementBaselineHits;
    private final Map<ResourceLocation, ExpandedTable> expansions;
    private final Map<ResourceLocation, Map<ResourceLocation, NativePathReadability>> unreadableChildOutputs
            = new LinkedHashMap<>();
    private final Map<String, String> sourceNames;
    private final RegistryAccess registries;
    private final LootResultPreviewCache signaturePreviews;
    private final Map<LootResultSignature, LootResultSignature> targets = new HashMap<>();
    private final @Nullable ReloadableServerRegistries.Holder runtimeRegistries;
    private CatalogReadSnapshot readSnapshot;
    private Map<ResourceLocation, String> detailHashes = Map.of();
    private final LinkedHashMap<ResourceLocation, byte[]> frozenDetails = new LinkedHashMap<>(16, 0.75F, true);
    private long frozenDetailBytes;
    final ConditionInventory conditionInventory;
    private final Set<Object> loggedDiagnostics = new HashSet<>();

    CatalogGeneration(LootTableAnalysisSession session, CatalogTopology topology, CatalogStructure structure,
                      Map<ResourceLocation, TableDefinition> staticTables,
                      Map<ResourceLocation, ExpandedTable> expansions, NormalizedRulePool rulePool,
                      Map<String, String> sourceNames, RegistryAccess registries,
                      @Nullable ReloadableServerRegistries.Holder runtimeRegistries,
                      Map<ResourceLocation, List<ResourceLocation>> parents,
                      LootSignaturePolicy itemIdentity,
                      @Nullable InvocationResources invocationResources) {
        this.runtimeRegistries = runtimeRegistries;
        this.registries = registries;
        this.signaturePreviews = new LootResultPreviewCache(registries);
        this.expansions = Map.copyOf(expansions);
        this.sourceNames = Map.copyOf(sourceNames);
        this.session = session;
        this.topology = topology;
        this.structure = structure;
        this.parents = Map.copyOf(parents);
        this.itemIdentity = itemIdentity;
        this.invocations = new CatalogInvocationIndex(session, topology, staticTables.keySet(), this.parents,
                invocationResources == null || staticTables.isEmpty() ? Map.of() : invocationResources.analysis().entries());
        this.staticTables = new CatalogQueryIndex(staticTables, id -> {
            if (invocationResources == null || invocations.initialEntry(id) == null
                    || !this.parents.getOrDefault(id, List.of()).isEmpty()) return Set.of();
            return invocationResources.analysis().rules().permanentRemovals(id);
        });
        for (var table : staticTables.values()) {
            for (var item : table.items()) registerTarget(item.signature());
        }
        this.rulePool = rulePool;
        this.invocationResources = invocationResources;
        if (invocationResources == null) {
            conditionInventory = new ConditionInventory(List.of(), List.of(), false, Map.of());
        } else {
            var analysis = invocationResources.analysis();
            var tables = session.compiledTables().keySet().stream().sorted().toList();
            conditionInventory = ConditionInventory.capture(analysis.sources(), analysis.rules(), tables);
        }
        this.conditionTrials = invocationResources == null ? null : new LootConditionTrials(invocationResources.level());
    }

    /**
     * 一个明确的空状态——构建失败时使用，避免发布半成品。
     */
    public static CatalogGeneration empty(long generation) {
        return new CatalogGeneration(LootTableAnalysisSession.empty(generation),
                CatalogTopology.EMPTY, CatalogStructure.empty(), Map.of(), Map.of(), new NormalizedRulePool.Builder().build(), Map.of(),
                RegistryAccess.EMPTY, null, Map.of(), LootSignaturePolicy.EMPTY, null);
    }

    LootResultPreviewCache signaturePreviews() {
        return signaturePreviews;
    }

    ServerLevel simulationLevel() {
        return Objects.requireNonNull(invocationResources).level();
    }

    LootConditionTrials conditionTrials() {
        return Objects.requireNonNull(conditionTrials);
    }

    LootProbabilitySimulationWorker.RuleInputs ruleInputs() {
        var resources = Objects.requireNonNull(invocationResources).analysis();
        return new LootProbabilitySimulationWorker.RuleInputs(resources.sources(), resources.rules(), itemIdentity);
    }

    Map<ResourceLocation, NativePathReadability> unreadableChildOutputs(ResourceLocation table) {
        var expansion = expansions.get(table);
        return expansion == null ? Map.of()
                : unreadableChildOutputs.computeIfAbsent(table, ignored -> expansion.unreadableNativeOutputs());
    }

    boolean matchesResources(MinecraftServer server) {
        return this.runtimeRegistries == server.reloadableRegistries();
    }

    ScenarioMeasurementDelta delta(BoundInvocation bound, SimulationInput input, SimulationMeasurement reading, EvaluationStatus status) {
        reading.discoveredSignatures().values().forEach(this::registerTarget);
        return CatalogDisplayDerivation.delta(bound.staticProjection().table(), bound.planningTable(),
                bound.constraints(), input, withObservations(bound, input, reading), status, signaturePreviews.ops());
    }

    private void registerTarget(LootResultSignature signature) {
        if (signature.type() != LootResultSignature.SignatureType.COMPONENT_EXACT) return;
        var reference = signature.displayReference();
        var registered = targets.putIfAbsent(reference, signature);
        if (registered != null && !registered.equals(signature)) {
            throw new IllegalStateException("Ambiguous journal target for " + reference.itemId());
        }
    }

    @Nullable String resolveTarget(BoundInvocation bound, String key) {
        if (bound.ref().generation() != generation()) return null;
        var reference = LootResultSignature.fromStoredKey(key);
        if (reference == null || !reference.toStoredKey().equals(key)) return null;
        var original = reference.isDisplayReference() ? targets.get(reference) : reference;
        if (original == null) return null;
        for (var item : bound.planningTable().items()) {
            if (item.signature().equals(original) && original.displayReference().equals(reference)) {
                return original.toStoredKey();
            }
        }
        return null;
    }

    private SimulationMeasurement withObservations(BoundInvocation bound, SimulationInput input,
                                                   SimulationMeasurement reading) {
        var address = bound.ref().address();
        if (!address.equals(observationAddress(address.tableId()))) return reading;
        String structure = observationStructure(address.tableId());
        if (structure == null) return reading;
        var key = observationKey(bound, input);
        if (key == null) return reading;
        var samples = observationStore().read(key, structure);
        return samples == null ? reading : samples.apply(reading, bound.planningTable());
    }

    private @Nullable LootInvocationAddress observationAddress(ResourceLocation table) {
        var entries = entries(table, ignored -> true);
        if (entries == null || entries.defaultRef() == null) return null;
        var address = entries.defaultRef().address();
        return address.path().isEmpty() && address.mode().runsModifiers() ? address : null;
    }

    @Nullable String observationStructure(ResourceLocation table) {
        return observationStructures.computeIfAbsent(table, id -> {
            var address = observationAddress(id);
            if (address == null) return Optional.empty();
            return Optional.ofNullable(MeasurementInputs.observationStructure(simulationLevel(), ruleInputs(), address))
                    .map(LootCacheDigest::toString);
        }).orElse(null);
    }

    @SuppressWarnings("resource") // 存档属于服务端生命周期。
    LootRuntimeObservationStore observationStore() {
        return LootRuntimeObservationStore.get(simulationLevel().getServer());
    }

    @Nullable LootRuntimeObservationStore.Key observationKey(BoundInvocation bound, boolean hasEntity, ItemStack tool,
                                                             float luck) {
        DynamicOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, registries);
        var normalized = tool.isEmpty() ? ItemStack.EMPTY : tool.copyWithCount(1);
        var encoded = ItemStack.OPTIONAL_CODEC.encodeStart(ops, normalized).result().orElse(null);
        if (encoded == null) return null;
        var bucket = LootCacheDigest.of(writer -> {
            writer.text(bound.ref().address().entryId().toString());
            writer.text(bound.context().host().actor().name());
            writer.integer(hasEntity ? 1 : 0);
            writer.integer(Float.floatToIntBits(LuckGrid.quantize(luck)));
            writer.tag(encoded);
        });
        return new LootRuntimeObservationStore.Key(bound.ref().address().tableId(), bucket.toString());
    }

    @Nullable LootRuntimeObservationStore.Key observationKey(BoundInvocation bound, SimulationInput input) {
        // 真实抽取没有排除来源，也未按自选地点和额外条件分层。
        if (!input.disabledMods().isEmpty()) return null;
        var defaults = bound.constraints().baselineInput();
        boolean aggregate = input.environment() == SimulationInput.Environment.ALL && input.enabledConditions().isEmpty();
        if (!aggregate && (input.environment() != defaults.environment()
                || !input.enabledConditions().equals(defaults.enabledConditions()))) return null;
        var plan = bound.plan(input);
        var params = input.params();
        return observationKey(bound, plan.host().fact(LootContextParams.THIS_ENTITY) == LootHost.Fact.PRESENT,
                params.createToolStack(registries), params.luck());
    }

    synchronized boolean matchesDetail(ResourceLocation id, String hash) {
        readSnapshot();
        return hash.equals(detailHashes.get(id));
    }

    /** 只为已授权的请求冻结压缩块，后续连接复用当代字节。 */
    synchronized byte @Nullable [] frozenDetail(ResourceLocation id) {
        byte[] cached = frozenDetails.get(id);
        if (cached != null) return cached;
        byte[] wire;
        try {
            wire = JournalWireCompression.encode(TABLE_DETAIL.maxBytes(),
                    output -> writeDetail(output, expansions.get(id), true)).bytes();
        } catch (SizeLimitException exception) {
            Constants.LOG.warn("{}Archaeology table detail {} exceeds the encoding capacity of {} bytes",
                    Constants.LOG_TAG, id, TABLE_DETAIL.maxBytes(), exception);
            return null;
        }
        if (wire.length <= DETAIL_CACHE_BYTES) {
            while (frozenDetailBytes + wire.length > DETAIL_CACHE_BYTES) {
                frozenDetailBytes -= frozenDetails.pollFirstEntry().getValue().length;
            }
            frozenDetails.put(id, wire);
            frozenDetailBytes += wire.length;
        }
        return wire;
    }

    private void writeDetail(OutputStream output, ExpandedTable expansion, boolean recordProfile) {
        var detail = new TableDetailData(expansion.table(), expansion.nativeCoverage(), expansion.nativePathCounts());
        JournalWireCompression.writeRegistry(output, registries, buffer -> {
            if (recordProfile) {
                CatalogStreamCodec.writeDetail(buffer, detail, rulePool);
            } else {
                CatalogStreamCodec.writeDetailForHash(buffer, detail, rulePool);
            }
        });
    }

    private String detailHash(ResourceLocation id) {
        var digest = CatalogReadSnapshot.sha256();
        writeDetail(new DigestOutputStream(OutputStream.nullOutputStream(), digest), expansions.get(id), false);
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * 签发当前玩家可读的目录入口和搜索预览。
     */
    public @Nullable Entries entries(ResourceLocation table, Predicate<ResourceLocation> visible) {
        return invocations.entries(table, visible);
    }

    /**
     * 读取经过当代令牌和可见性校验的场景描述。
     */
    public @Nullable Descriptor describe(LootInvocationRef ref, Predicate<ResourceLocation> visible) {
        BoundInvocation bound = resolve(ref, visible);
        return bound == null ? null : describe(bound, visible);
    }

    Descriptor describe(BoundInvocation bound, Predicate<ResourceLocation> visible) {
        var ref = bound.ref();
        var children = invocations.children(ref.address(), visible);
        var targets = new LinkedHashSet<ResourceLocation>();
        children.forEach(child -> targets.add(child.tableId()));
        var conditions = new LinkedHashMap<ResourceLocation, List<LootConditionInfo>>();
        for (var child : bound.children()) {
            if (targets.contains(child.tableId())) conditions.put(child.tableId(), child.conditions());
        }
        boolean revalidate = LootEnchantmentInputs.needsRefresh(bound.plan(bound.constraints().baselineInput()), ruleInputs());
        boolean personal = !bound.rules().personal().isEmpty();
        return new Descriptor(ref, SimulationOptions.from(generation(), bound.constraints()), revalidate, personal,
                bound.branches().visibleBranches(targets), children,
                Objects.requireNonNull(invocations.entries(ref.address().tableId(), visible)), conditions);
    }

    /**
     * 校验同代签发地址并绑定主线程后续使用的场景约束。
     */
    public @Nullable BoundInvocation resolve(LootInvocationRef ref, Predicate<ResourceLocation> visible) {
        if (!invocations.accepts(ref, visible)) return null;
        return invocationBindings.computeIfAbsent(ref.address(), address -> bindInvocation(ref));
    }

    /**
     * 交给模拟作业的完整子调用组，玩家发布时再按可见性筛选。
     */
    public List<ChildGroup> callGroups(LootInvocationAddress address) {
        return invocations.children(address, ignored -> true);
    }

    private BoundInvocation bindInvocation(LootInvocationRef ref) {
        var resources = Objects.requireNonNull(invocationResources);
        var address = ref.address();
        var tableId = address.tableId();
        var sources = session.sourceSnapshot();
        ResourceLocation root = address.rootTable();
        LootHost rootHost;
        ResourceLocation defaultTool;
        if (address.kind() == Kind.ENTRY) {
            var entry = Objects.requireNonNull(invocations.entry(address.entryId()));
            rootHost = entry.host();
            defaultTool = entry.tool();
        } else {
            rootHost = LootHost.representative(root, staticTables.get(root).type(), sources.table(root).getParamSet());
            defaultTool = resources.defaultTools().get(root);
        }
        var rules = resources.analysis().rules();
        var context = LootInvocationPlan.bind(address, rootHost, rules, Services.PLATFORM.initialLootQueryId());
        boolean full = address.mode().runsModifiers();
        var expansion = expansions.get(tableId);
        Set<ResourceLocation> children = new LinkedHashSet<>();
        callGroups(address).forEach(group -> children.add(group.tableId()));
        var entrances = (full ? expansion.entrances() : expansion.nativeEntrances()).stream()
                .filter(entrance -> children.contains(entrance.id())).toList();
        var childProbabilities = childProbabilities(entrances, children);
        var planning = planningTable(expansion, childProbabilities, full);
        var prior = sources.invocationContextPrior(address);
        var constraint = ArchaeologyJournalServerCatalog.buildConstraintCatalog(resources.analysis(), session,
                planning, entrances, children, resources.level(), defaultTool, context.host(), prior, full);
        String branchScope = Integer.toUnsignedString(invocationBindings.size(), Character.MAX_RADIX) + ".";
        var branchPlan = ScenarioBranchCatalog.plan(planning, full ? expansion : null, sourceNames, branchScope, children, entrances);
        var modifiers = full ? rules.tableRules(context.modifierTable(tableId)) : TableRules.EMPTY;
        return new BoundInvocation(ref, constraint, expansion, childProbabilities, branchPlan, context, modifiers, registries);
    }

    private static List<ChildTableProbability> childProbabilities(List<ChildEntrance> entrances,
                                                                  Set<ResourceLocation> children) {
        var childConditions = new LinkedHashMap<ResourceLocation, List<List<LootConditionInfo>>>();
        for (var entrance : entrances) {
            childConditions.computeIfAbsent(entrance.id(), ignored -> new ArrayList<>()).add(entrance.conditions());
        }
        return children.stream().map(child -> new ChildTableProbability(child,
                Probability.unknown(UnknownReason.NOT_SIMULATED),
                CatalogProjection.commonConditions(childConditions.getOrDefault(child, List.of())), List.of())).toList();
    }

    private static TableDefinition planningTable(ExpandedTable expansion, List<ChildTableProbability> children, boolean full) {
        var table = expansion.table();
        var items = full ? table.items() : expansion.nativeItems();
        return new TableDefinition(table.id(), table.displayName(), table.type(), items, table.evaluationStatus(),
                children.stream().map(ChildTableProbability::tableId).toList(), children,
                full ? table.projectionCoverage() : expansion.nativeCoverage(), full && table.possibleUnlisted(),
                full ? table.sourceGroups() : CatalogProjection.sourceGroups(items),
                full ? table.modifierNotices() : new ModifierNotice.Summary(List.of(), 0));
    }

    /**
     * 调用地址绑定到静态投影及当前调用的入口、场景和分支。
     */
    public record BoundInvocation(LootInvocationRef ref, SimulationConstraintCatalog constraints,
                                  ExpandedTable staticProjection, List<ChildTableProbability> children,
                                  ScenarioBranchCatalog.Plan branches, LootInvocationPlan.Context context,
                                  TableRules rules, RegistryAccess registries) {
        public BoundInvocation {
            children = List.copyOf(children);
        }

        /**
         * 在调用边界合成规划视图，静态候选与规则继续共享。
         */
        public TableDefinition planningTable() {
            return CatalogGeneration.planningTable(staticProjection, children, ref.address().mode().runsModifiers());
        }

        /**
         * 从已规范化的输入构建当前物理调用的冻结前计划。
         */
        public LootInvocationPlan plan(SimulationInput input) {
            return plan(input, rules.baseline());
        }

        LootInvocationPlan personalPlan(SimulationInput input) {
            return plan(input, rules.ordered());
        }

        private LootInvocationPlan plan(SimulationInput input, List<LootModifierRule> modifiers) {
            var world = constraints.worldSelection(input);
            var profile = input.params().applyTo(constraints.baseProfile(), registries);
            var scenario = constraints.buildExecutionScenario(input, planningTable(), profile, world);
            var active = modifiers.stream().filter(rule -> !input.disabledMods().contains(rule.owner())).toList();
            return new LootInvocationPlan(ref.address(), input, scenario, context.host(), world, context.queryId(),
                    active, context.scope());
        }
    }

    private record Baseline(BoundInvocation bound, SimulationInput input, @Nullable SimulationMeasurement reading) {
        private EvaluationStatus status() {
            return reading == null ? EvaluationStatus.FAILED : EvaluationStatus.COMPLETE;
        }
    }

    record InvocationResources(ArchaeologyJournalServerCatalog.ResourceAnalysis analysis, ServerLevel level,
                               Map<ResourceLocation, ResourceLocation> defaultTools) {
        InvocationResources {
            defaultTools = Map.copyOf(defaultTools);
        }
    }

    public long generation() {
        return this.session.generation();
    }

    public LootTableAnalysisSession session() {
        return this.session;
    }

    /**
     * 目录成员、折叠宿主和求值入口使用同一份投影。
     */
    public CatalogTopology topology() {
        return this.topology;
    }

    /**
     * 当前目录中直接引用该表的父表。
     */
    public List<ResourceLocation> parents(ResourceLocation tableId) {
        return this.parents.getOrDefault(tableId, List.of());
    }

    public CatalogStructure structure() {
        return this.structure;
    }

    /**
     * 同代静态候选构成的完成资格。
     */
    List<LootModifierRule> orderedRules(ResourceLocation table) {
        return Objects.requireNonNull(invocationResources).analysis().rules().forTable(table);
    }

    public List<ItemDefinition> completionItems(ResourceLocation tableId) {
        return completion(tableId).items();
    }

    /**
     * 为奖励与索引编码提供同一静态分母和候选覆盖标记。
     */
    public CatalogQueryIndex.Completion completion(ResourceLocation tableId) {
        return staticTables.completion(tableId);
    }

    /**
     * 本代的解析态目录（概率为 "?" 占位符），不受模拟进度影响。
     */
    public Map<ResourceLocation, TableDefinition> staticTables() {
        return this.staticTables;
    }

    /**
     * 取解析态表定义；本代未收录时返回 {@code null}。
     */
    @Nullable
    public TableDefinition staticTable(ResourceLocation tableId) {
        return this.staticTables.get(tableId);
    }

    /**
     * 本代是否收录该表；不受概率模拟进度影响。
     */
    public boolean isTracked(ResourceLocation tableId) {
        return this.staticTables.containsKey(tableId);
    }

    /**
     * 返回场景请求使用的目录令牌，由已签发的表和目录代次共同校验。
     */

    @Nullable SimulationMeasurement watchedReading(UUID player) {
        var watch = observationWatches.get(player);
        if (watch == null) {
            return null;
        }
        var cached = cachedMeasurement(watch.ref().address(), watch.input(), watch.enchantments());
        return cached == null ? null : cached.reading();
    }

    @Nullable CachedMeasurement cachedMeasurement(SimulationRequest request) {
        return cachedMeasurement(request.ref().address(), request.input(), request.enchantments());
    }

    private @Nullable CachedMeasurement cachedMeasurement(LootInvocationAddress address, SimulationInput input,
                                                           LootEnchantmentInputs enchantments) {
        var byInput = measurements.get(address);
        return byInput == null ? null : byInput.get(new MeasurementKey(input, enchantments));
    }

    private record MeasurementKey(SimulationInput input, LootEnchantmentInputs enchantments) {}

    record CachedMeasurement(SimulationMeasurement reading, @Nullable MeasurementFingerprint fingerprint,
                             LootHost host) {}

    List<LootConditionTrials.Outcome> trialOutcomes() {
        return invocationResources == null ? List.of()
                : conditionTrials().outcomes(conditionInventory, generation());
    }

    List<LootInvocationAddress> boundAddresses() {
        return List.copyOf(invocationBindings.keySet());
    }

    List<ConditionReport.Measurement> conditionMeasurements() {
        var captured = new ArrayList<ConditionReport.Measurement>();
        measurements.forEach((address, byInput) -> byInput.forEach((key, cached) ->
                captured.add(new ConditionReport.Measurement(address, cached.host(), cached.reading()))));
        return List.copyOf(captured);
    }

    List<ConditionReport.Confirmation> conditionConfirmations() {
        var captured = new ArrayList<ConditionReport.Confirmation>();
        blackboxEvidence.forEach((scenario, evidence) ->
                captured.add(new ConditionReport.Confirmation(scenario.address(), evidence)));
        return List.copyOf(captured);
    }

    Target prepareBatch(Target target, LootInvocationAddress address, SimulationInput input,
                        LootEnchantmentInputs enchantments) {
        var previous = blackboxEvidence.get(new ProbeScenario(address, input, target.key(), enchantments));
        if (previous == null || previous.batch().reusable()) {
            return target;
        }
        return target.nextBatch(previous);
    }

    @Nullable BlackboxLootEvidence blackboxEvidence(MinecraftServer server, SimulationRequest request) {
        var target = request.probe();
        if (target == null) {
            return null;
        }
        var scenario = ProbeScenario.from(request);
        var remembered = blackboxEvidence.get(scenario);
        if (remembered != null) {
            return remembered.batch().reusable() ? remembered : null;
        }
        var fingerprint = BlackboxProbeFingerprint.capture(request.fingerprint(), target);
        if (fingerprint == null) {
            return null;
        }
        var evidence = BlackboxLootData.get(server).lookup(fingerprint);
        if (evidence == null || hasDifferentModifiers(evidence, target.key())) {
            return null;
        }
        rememberBlackboxEvidence(scenario, evidence);
        var worker = LootProbabilitySimulationWorker.get();
        if (worker != null) {
            worker.recordBlackboxHit(generation());
        }
        return evidence;
    }

    void recordBlackboxEvidence(MinecraftServer server, SimulationRequest request, BlackboxLootEvidence evidence, boolean converged) {
        var target = Objects.requireNonNull(request.probe());
        if (hasDifferentModifiers(evidence, target.key())) {
            // 当前任务中的熔断已清除旧证据，随后签发的目标会排除该修改器。
            return;
        }
        rememberBlackboxEvidence(ProbeScenario.from(request), evidence);
        if (converged) {
            var fingerprint = BlackboxProbeFingerprint.capture(request.fingerprint(), target);
            if (fingerprint != null) {
                BlackboxLootData.get(server).put(fingerprint, evidence);
            }
        }
    }

    private static boolean hasDifferentModifiers(BlackboxLootEvidence evidence, SiteKey target) {
        return evidence.modifiers().size() != target.modifiers().size()
                || !evidence.modifiers().containsAll(target.modifiers());
    }

    private void rememberBlackboxEvidence(ProbeScenario scenario, BlackboxLootEvidence evidence) {
        blackboxEvidence.put(scenario, evidence);
        if (blackboxEvidence.size() > MAX_PROBED_SCENARIOS) {
            blackboxEvidence.pollFirstEntry();
        }
    }

    private Set<ProbeScenario> invalidateBlackboxEvidence(ResourceLocation modifier) {
        var affected = new HashSet<ProbeScenario>();
        blackboxEvidence.entrySet().removeIf(entry -> {
            if (!entry.getValue().modifiers().contains(modifier)) return false;
            affected.add(entry.getKey());
            return true;
        });
        return affected;
    }

    Map<UUID, ObservationWatch> invalidatedWatchers(ResourceLocation modifier) {
        var affected = invalidateBlackboxEvidence(modifier);
        var watchers = new LinkedHashMap<UUID, ObservationWatch>();
        observationWatches.forEach((player, watch) -> {
            if (watch.site() != null && affected.contains(new ProbeScenario(watch.ref().address(), watch.input(), watch.site(), watch.enchantments()))) {
                watchers.put(player, watch);
            }
        });
        return watchers;
    }

    void syncPosition(UUID player, LootInvocationRef ref, SimulationInput input, Position position) {
        syncedPositions.put(player, new SyncedPosition(ref, input, position));
    }

    @Nullable Position syncedPosition(UUID player, LootInvocationRef ref, SimulationInput input) {
        var bound = syncedPositions.get(player);
        return bound != null && bound.ref().equals(ref) && bound.input().equals(input) ? bound.position() : null;
    }

    private record SyncedPosition(LootInvocationRef ref, SimulationInput input, Position position) {}

    private record ProbeScenario(LootInvocationAddress address, SimulationInput input, SiteKey site,
                                 LootEnchantmentInputs enchantments) {
        private static ProbeScenario from(SimulationRequest request) {
            return new ProbeScenario(request.ref().address(), request.input(), Objects.requireNonNull(request.probe()).key(),
                    request.enchantments());
        }
    }

    void watch(UUID player, SimulationRequest request) {
        var probe = request.probe();
        var site = probe == null ? null : probe.key();
        observationWatches.put(player, new ObservationWatch(request.ref(), request.input(), site, request.enchantments()));
    }

    Map<UUID, SimulationInput> watchers(BoundInvocation bound) {
        var watchers = new LinkedHashMap<UUID, SimulationInput>();
        observationWatches.forEach((player, watch) -> {
            if (watch.ref().equals(bound.ref())) watchers.put(player, watch.input());
        });
        return watchers;
    }

    SimulationMeasurement watchedMeasurement(UUID player, BoundInvocation bound, SimulationInput input,
                                             SimulationMeasurement reading) {
        var watch = observationWatches.get(player);
        if (watch == null || watch.site() == null) return reading;
        var evidence = blackboxEvidence.get(new ProbeScenario(bound.ref().address(), input, watch.site(), watch.enchantments()));
        return evidence == null ? reading : evidence.apply(reading);
    }

    void forgetWatcher(UUID player) {
        observationWatches.remove(player);
        syncedPositions.remove(player);
    }

    /** 记录当前代次内已输出过的有界诊断键，避免同一原因重复刷屏。 */
    synchronized boolean markDiagnosticLogged(Object key) {
        return loggedDiagnostics.size() < MAX_DIAGNOSTIC_KEYS && loggedDiagnostics.add(key);
    }

    record ObservationWatch(LootInvocationRef ref, SimulationInput input, @Nullable SiteKey site,
                            LootEnchantmentInputs enchantments) {}

    @Nullable SimulationMeasurement restoreMeasurement(MeasurementFingerprint fingerprint, BoundInvocation bound,
                                                      SimulationRequest request) {
        var level = Objects.requireNonNull(invocationResources).level();
        var reading = LootMeasurementData.get(level).lookup(fingerprint);
        if (reading == null || !reading.matchesSignatures(itemIdentity, signaturePreviews.ops())) return null;
        measurementHits++;
        if (request.baseline()) measurementBaselineHits++;
        return recordMeasurement(request, reading, bound.constraints().baselineInput());
    }

    void registerPrewarm(ResourceLocation table, boolean priority) {
        if (!isTracked(table) || admittedBaselines.contains(table) || hasBaselineOutcome(table)) return;
        if (pendingBaselines.contains(table) || newlyUnlockedBaselines.contains(table)) return;
        if (priority) newlyUnlockedBaselines.addFirst(table);
        else pendingBaselines.add(table);
    }

    void prioritizePrewarm(ResourceLocation table) {
        if (pendingBaselines.contains(table)) pendingBaselines.addFirst(table);
    }

    ResourceLocation pollPrewarm() {
        return newlyUnlockedBaselines.isEmpty() ? pendingBaselines.removeFirst() : newlyUnlockedBaselines.removeFirst();
    }

    boolean hasPendingPrewarm() {
        return !newlyUnlockedBaselines.isEmpty() || !pendingBaselines.isEmpty();
    }

    void admitBaseline(ResourceLocation table) {
        pendingBaselines.remove(table);
        newlyUnlockedBaselines.remove(table);
        admittedBaselines.add(table);
    }

    void finishBaseline(ResourceLocation table) {
        admittedBaselines.remove(table);
    }

    boolean isDefaultBaseline(BoundInvocation bound, SimulationInput input) {
        if (!input.equals(bound.constraints().baselineInput())) return false;
        var address = bound.ref().address();
        var entries = entries(address.tableId(), ignored -> true);
        return entries != null && entries.defaultRef() != null && address.equals(entries.defaultRef().address());
    }

    ArchaeologyJournalServerCatalog.PrewarmStatus prewarmStatus() {
        return new ArchaeologyJournalServerCatalog.PrewarmStatus(newlyUnlockedBaselines.size() + pendingBaselines.size(),
                admittedBaselines.size(), measurementHits, measurementBaselineHits);
    }

    SimulationMeasurement recordMeasurement(SimulationRequest request, SimulationMeasurement measured,
                                            SimulationInput baseline) {
        var input = request.input();
        var byInput = measurements.computeIfAbsent(request.ref().address(), ignored -> new LinkedHashMap<>(16, 0.75F, true));
        var key = new MeasurementKey(input, request.enchantments());
        var candidate = new CachedMeasurement(measured, request.fingerprint(), request.plan().host());
        var accepted = byInput.merge(key, candidate, (current, replacement) -> {
            if (current.reading().isExact() && !replacement.reading().isExact()) {
                return current;
            }
            return replacement;
        });
        if (byInput.size() > MAX_MEASUREMENTS_PER_TABLE) {
            var keys = byInput.keySet().iterator();
            var oldest = keys.next();
            if (oldest.input().equals(baseline) && !oldest.enchantments().dynamic()) {
                keys.next();
            }
            keys.remove();
        }
        return accepted.reading();
    }

    /**
     * 汇总当前基准输入的计算状态。
     */
    public synchronized Map<EvaluationStatus, Integer> baselineCounts() {
        Map<EvaluationStatus, Integer> counts = new EnumMap<>(EvaluationStatus.class);
        this.staticTables.forEach((id, table) -> {
            var baseline = baselines.get(id);
            counts.merge(baseline == null ? table.evaluationStatus() : baseline.status(), 1, Integer::sum);
        });
        return Map.copyOf(counts);
    }

    /**
     * 同代内的展示读取，集中 overlay 优先和静态回退。
     */
    public @Nullable TableDefinition displayTable(ResourceLocation id) {
        return displayTable(id, this.staticTables.get(id));
    }

    @Contract("_, !null -> !null")
    private @Nullable TableDefinition displayTable(ResourceLocation id, @Nullable TableDefinition fallback) {
        var baseline = baselines.get(id);
        if (baseline == null) return fallback;
        var reading = baseline.reading();
        if (reading == null) {
            return baseline.bound().planningTable().withEvaluationStatus(EvaluationStatus.FAILED, UnknownReason.SIMULATION_FAILED);
        }
        var bound = baseline.bound();
        return CatalogDisplayDerivation.derive(bound.planningTable(), bound.constraints(), baseline.input(),
                withObservations(bound, baseline.input(), reading), EvaluationStatus.COMPLETE, signaturePreviews.ops());
    }

    /**
     * 当前代次的共享基准是否已经完成或失败。
     */
    public boolean hasBaselineOutcome(ResourceLocation tableId) {
        return baselines.containsKey(tableId);
    }

    // 基准和场景 LRU 共享已接收的测量，由展示读取按需叠加。
    synchronized void publishSimulated(BoundInvocation bound, SimulationRequest request, SimulationMeasurement reading) {
        if (request.enchantments().dynamic()) {
            return;
        }
        var table = bound.ref().address().tableId();
        pendingBaselines.remove(table);
        newlyUnlockedBaselines.remove(table);
        baselines.put(table, new Baseline(bound, request.input(), reading));
    }

    // 保留已有成功基准，失败时仍能从调用读取同一份静态候选。
    synchronized void publishBaselineFailure(BoundInvocation bound, SimulationInput input) {
        baselines.compute(bound.ref().address().tableId(), (id, current) ->
                current != null && current.reading() != null ? current : new Baseline(bound, input, null));
    }

    /**
     * 按静态目录的完整成员捕获展示快照，投影与摘要一起按 revision 缓存。
     */
    public synchronized CatalogReadSnapshot readSnapshot() {
        if (this.readSnapshot == null) {
            var hashes = new LinkedHashMap<ResourceLocation, String>();
            var tables = new ArrayList<TableSummary>(staticTables.size());
            for (var id : staticTables.keySet().stream().sorted(Comparator.comparing(ResourceLocation::toString)).toList()) {
                var table = staticTables.get(id);
                var hash = detailHash(id);
                hashes.put(id, hash);
                tables.add(TableSummary.from(table, invocations.initialEntry(id), hash, completion(id)));
            }
            detailHashes = Map.copyOf(hashes);
            var index = new CatalogIndexData(tables, structure, itemIdentity.declarations());
            readSnapshot = CatalogReadSnapshot.freeze(generation(), index, registries);
        }
        return this.readSnapshot;
    }

}
