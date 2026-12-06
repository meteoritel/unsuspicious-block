package com.meteorite.unsuspiciousblock.core.journal.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogProjection;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.ChildGroup;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Entries;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ChildTableProbability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.StaticTableProjection.ChildEntrance;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress.Kind;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress.Mode;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.RegistryAccess;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultPreviewCache;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.HashMap;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranchCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.CatalogStructure;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogQueryIndex;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredInjectionExpansion.ExpandedTable;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationConstraintCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationMeasurement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一代目录的不可变静态定义，以及随后提交的当代概率和展示快照。
 */
public final class CatalogGeneration {
    private static final int MAX_MEASUREMENTS_PER_TABLE = 8;

    private final LootTableAnalysisSession session;
    private final CatalogTopology topology;
    private final CatalogStructure structure;
    private final Map<ResourceLocation, List<ResourceLocation>> parents;
    private final LootSignaturePolicy itemIdentity;
    /**
     * 解析态视图（概率为 "?" 占位符），由本代静态投影转换而来，供模拟与无需概率的查询使用。
     */
    private final Map<ResourceLocation, TableDefinition> staticTables;
    private final Map<LootInvocationAddress, LinkedHashMap<SimulationInput, SimulationMeasurement>> measurements = new HashMap<>();
    private final String token;
    private final CatalogInvocationIndex invocations;
    private final @Nullable InvocationResources invocationResources;
    private final Map<LootInvocationAddress, BoundInvocation> invocationBindings = new HashMap<>();
    /**
     * 已填充概率的模拟结果，随模拟完成渐进增长。
     */
    private final Map<ResourceLocation, TableDefinition> simulatedTables = new ConcurrentHashMap<>();
    private final Map<ResourceLocation, TableDefinition> failedBaselines = new ConcurrentHashMap<>();
    private final Map<ResourceLocation, ExpandedTable> expansions;
    private final Map<String, String> sourceNames;
    private final RegistryAccess registries;
    private final LootResultPreviewCache signaturePreviews;
    private final @Nullable ReloadableServerRegistries.Holder runtimeRegistries;
    private CatalogReadSnapshot readSnapshot;

    CatalogGeneration(LootTableAnalysisSession session, CatalogTopology topology, CatalogStructure structure,
                             Map<ResourceLocation, TableDefinition> staticTables,
                             Map<ResourceLocation, ExpandedTable> expansions,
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
        this.staticTables = Map.copyOf(staticTables);
        this.token = Long.toUnsignedString(session.generation(), Character.MAX_RADIX);
        this.invocationResources = invocationResources;
        this.invocations = new CatalogInvocationIndex(session, topology, this.staticTables.keySet(), this.parents,
                invocationResources == null || this.staticTables.isEmpty() ? Map.of() : invocationResources.analysis().entries(), token);
    }

    /**
     * 一个明确的空状态——构建失败时使用，避免发布半成品。
     */
    public static CatalogGeneration empty(long generation) {
        return new CatalogGeneration(LootTableAnalysisSession.empty(generation),
                CatalogTopology.EMPTY, CatalogStructure.empty(), Map.of(), Map.of(), Map.of(),
                RegistryAccess.EMPTY, null, Map.of(), LootSignaturePolicy.EMPTY, null);
    }

    LootResultPreviewCache signaturePreviews() {
        return signaturePreviews;
    }

    LootProbabilitySimulationWorker.RuleInputs ruleInputs() {
        var resources = Objects.requireNonNull(invocationResources).analysis();
        return new LootProbabilitySimulationWorker.RuleInputs(resources.sources(), resources.rules(), itemIdentity);
    }

    boolean matchesResources(MinecraftServer server) {
        return this.runtimeRegistries == server.reloadableRegistries();
    }

    public CatalogTableDto project(TableDefinition table) {
        return CatalogTableDto.assemble(table, token, null, null, this.sourceNames, generation(),
                invocations.bootstrap(table.id()), Map.of(), Map.of(), Map.of(), false);
    }

    CatalogTableDto project(TableDefinition table, BoundInvocation bound, SimulationMeasurement reading) {
        var expansion = bound.ref().address().mode() == Mode.FULL ? this.expansions.get(table.id()) : null;
        return CatalogTableDto.assemble(table, bound.ref().token(), bound.constraints(), expansion, this.sourceNames,
                generation(), null, reading.callProbabilities(), reading.causes(),
                new LinkedHashMap<>(reading.identityProbabilities()), reading.excludedEntries());
    }

    /**
     * 展开后的规划视图，复用构建时条件身份。
     */
    public @Nullable TableDefinition planningTable(ResourceLocation id) {
        ExpandedTable expansion = this.expansions.get(id);
        return expansion == null ? null : expansion.planning();
    }

    /** 签发当前玩家可读的目录入口和搜索预览。 */
    public @Nullable Entries entries(ResourceLocation table, Predicate<ResourceLocation> visible) {
        return invocations.entries(table, visible);
    }

    /** 仅重签仍可从当前入口抵达且沿途可读的地址。 */
    public @Nullable LootInvocationRef rebind(LootInvocationAddress address, Predicate<ResourceLocation> visible) {
        return invocations.rebind(address, visible);
    }

    /** 读取经过当代令牌和可见性校验的场景描述。 */
    public @Nullable Descriptor describe(LootInvocationRef ref, Predicate<ResourceLocation> visible) {
        BoundInvocation bound = resolve(ref, visible);
        return bound == null ? null : describe(bound, visible);
    }

    Descriptor describe(BoundInvocation bound, Predicate<ResourceLocation> visible) {
        var ref = bound.ref();
        var children = invocations.children(ref.address(), visible);
        var targets = new LinkedHashSet<ResourceLocation>();
        children.forEach(child -> targets.add(child.tableId()));
        return new Descriptor(ref, SimulationOptions.from(generation(), bound.constraints()),
                bound.branches().visibleBranches(targets), children,
                Objects.requireNonNull(invocations.entries(ref.address().tableId(), visible)));
    }

    /** 校验同代签发地址并绑定主线程后续使用的场景约束。 */
    public @Nullable BoundInvocation resolve(LootInvocationRef ref, Predicate<ResourceLocation> visible) {
        if (!invocations.accepts(ref, visible)) return null;
        return invocationBindings.computeIfAbsent(ref.address(), address -> bindInvocation(ref));
    }

    /** 交给模拟作业的完整子调用组，玩家发布时再按可见性筛选。 */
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
        boolean full = address.mode() == Mode.FULL;
        var expansion = expansions.get(tableId);
        Set<ResourceLocation> children = new LinkedHashSet<>();
        callGroups(address).forEach(group -> children.add(group.tableId()));
        var entrances = (full ? expansion.entrances() : expansion.nativeEntrances()).stream()
                .filter(entrance -> children.contains(entrance.id())).toList();
        var planning = planningTable(full ? expansion.planning() : expansion.nativeTable(), entrances, children, full);
        var prior = sources.contextPrior(root);
        var constraint = ArchaeologyJournalServerCatalog.buildConstraintCatalog(resources.analysis(), session,
                planning, entrances, children, resources.level(), defaultTool, context.host(), prior, full);
        String branchScope = Integer.toUnsignedString(invocationBindings.size(), Character.MAX_RADIX) + ".";
        var branchPlan = ScenarioBranchCatalog.plan(planning, full ? expansion : null, sourceNames, branchScope, children, entrances);
        var modifiers = full ? rules.forTable(tableId) : List.<LootModifierRule>of();
        return new BoundInvocation(ref, constraint, planning, branchPlan, context, modifiers, registries);
    }

    private static TableDefinition planningTable(TableDefinition table, List<ChildEntrance> entrances,
                                                  Set<ResourceLocation> children, boolean full) {
        var childConditions = new LinkedHashMap<ResourceLocation, List<List<LootConditionInfo>>>();
        for (var entrance : entrances) {
            childConditions.computeIfAbsent(entrance.id(), ignored -> new ArrayList<>()).add(entrance.conditions());
        }
        var probabilities = children.stream().map(child -> new ChildTableProbability(child,
                Probability.unknown(UnknownReason.NOT_SIMULATED),
                CatalogProjection.commonConditions(childConditions.getOrDefault(child, List.of())), List.of())).toList();
        return new TableDefinition(table.id(), table.displayName(), table.type(), table.items(), table.evaluationStatus(),
                List.copyOf(children), probabilities, table.projectionCoverage(), full && table.possibleUnlisted(),
                full ? table.sourceGroups() : CatalogProjection.sourceGroups(table.items()),
                full ? table.modifierNotices() : new ModifierNotice.Summary(List.of(), 0));
    }

    /** 同一已签发调用的约束、规划视图和分支都使用已绑定的宿主上下文。 */
    public record BoundInvocation(LootInvocationRef ref, SimulationConstraintCatalog constraints,
                                  TableDefinition planningTable, ScenarioBranchCatalog.Plan branches,
                                  LootInvocationPlan.Context context, List<LootModifierRule> modifiers,
                                  RegistryAccess registries) {
        public BoundInvocation {
            modifiers = List.copyOf(modifiers);
        }

        /** 从已规范化的输入构建当前物理调用的冻结前计划。 */
        public LootInvocationPlan plan(SimulationInput input) {
            var world = constraints.worldSelection(input);
            var profile = input.params().applyTo(constraints.baseProfile(), registries);
            var scenario = constraints.buildExecutionScenario(input, planningTable, profile, world);
            var active = modifiers.stream().filter(rule -> !input.disabledMods().contains(rule.id().getNamespace())).toList();
            return new LootInvocationPlan(ref.address(), input, scenario, context.host(), world, context.queryId(),
                    active, context.scope());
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

    /** 目录成员、折叠宿主和求值入口使用同一份投影。 */
    public CatalogTopology topology() {
        return this.topology;
    }

    /** 当前目录中直接引用该表的父表。 */
    public List<ResourceLocation> parents(ResourceLocation tableId) {
        return this.parents.getOrDefault(tableId, List.of());
    }

    public CatalogStructure structure() {
        return this.structure;
    }

    /** 同代静态候选构成的完成资格。 */
    public List<ItemDefinition> completionItems(ResourceLocation tableId) {
        return CatalogQueryIndex.completionItems(this.staticTables, tableId);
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

    @Nullable SimulationMeasurement measurement(LootInvocationAddress address, SimulationInput input) {
        var byInput = measurements.get(address);
        return byInput == null ? null : byInput.get(input);
    }

    SimulationMeasurement recordMeasurement(LootInvocationAddress address, SimulationInput input, SimulationMeasurement measured,
                                            SimulationInput baseline) {
        var byInput = measurements.computeIfAbsent(address, ignored -> new LinkedHashMap<>(16, 0.75F, true));
        var accepted = byInput.computeIfAbsent(input, ignored -> measured);
        if (byInput.size() > MAX_MEASUREMENTS_PER_TABLE) {
            var keys = byInput.keySet().iterator();
            if (keys.next().equals(baseline)) keys.next();
            keys.remove();
        }
        return accepted;
    }

    /** 冻结当代展示定义，供使用运行时发现的管理查询。 */
    public synchronized Map<ResourceLocation, TableDefinition> displayTables() {
        Map<ResourceLocation, TableDefinition> tables = new LinkedHashMap<>();
        this.staticTables.keySet().forEach(id -> tables.put(id, displayTable(id)));
        return Map.copyOf(tables);
    }

    /** 汇总当前基准输入的计算状态。 */
    public synchronized Map<EvaluationStatus, Integer> baselineCounts() {
        Map<EvaluationStatus, Integer> counts = new EnumMap<>(EvaluationStatus.class);
        this.staticTables.forEach((id, table) -> counts.merge(displayTable(id, table).evaluationStatus(), 1, Integer::sum));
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
        TableDefinition simulated = this.simulatedTables.get(id);
        return simulated == null ? this.failedBaselines.getOrDefault(id, fallback) : simulated;
    }

    /**
     * 当前代次的共享基准是否已经完成或失败。
     */
    public boolean hasBaselineOutcome(ResourceLocation tableId) {
        return this.simulatedTables.containsKey(tableId) || this.failedBaselines.containsKey(tableId);
    }

    /**
     * 提交单表模拟结果，并失效本代目录哈希缓存。
     */
    public synchronized void publishSimulated(TableDefinition table) {
        this.simulatedTables.put(table.id(), table);
        this.failedBaselines.remove(table.id());
    }

    /**
     * 发布基准抽样失败的展示状态，保留静态候选与获取规则。
     */
    public synchronized void publishBaselineFailure(TableDefinition table) {
        this.failedBaselines.put(table.id(), table.withEvaluationStatus(EvaluationStatus.FAILED, UnknownReason.SIMULATION_FAILED));
    }

    /**
     * 按静态目录的完整成员捕获展示快照，投影与摘要一起按 revision 缓存。
     */
    public synchronized CatalogReadSnapshot readSnapshot() {
        if (this.readSnapshot == null) {
            List<CatalogTableDto> tables = this.staticTables.keySet().stream()
                    .sorted(Comparator.comparing(ResourceLocation::toString))
                    .map(this::staticTable)
                    .map(this::project).toList();
            this.readSnapshot = CatalogReadSnapshot.freeze(generation(), 0,
                    tables, this.structure, this.registries, this.itemIdentity.declarations());
        }
        return this.readSnapshot;
    }

}
