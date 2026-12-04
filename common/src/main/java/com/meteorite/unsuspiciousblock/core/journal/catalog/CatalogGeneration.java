package com.meteorite.unsuspiciousblock.core.journal.catalog;

import net.minecraft.core.RegistryAccess;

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
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final List<String> signatureExclusions;
    private final Set<ResourceLocation> itemIdentities;
    private final Map<ResourceLocation, Set<ResourceLocation>> foldedItems;
    /**
     * 解析态视图（概率为 "?" 占位符），由本代静态投影转换而来，供模拟与无需概率的查询使用。
     */
    private final Map<ResourceLocation, TableDefinition> staticTables;
    private final Map<ResourceLocation, LinkedHashMap<SimulationInput, SimulationMeasurement>> measurements = new HashMap<>();
    private final String token;
    /**
     * 已填充概率的模拟结果，随模拟完成渐进增长。
     */
    private final Map<ResourceLocation, TableDefinition> simulatedTables = new ConcurrentHashMap<>();
    private final Map<ResourceLocation, TableDefinition> failedBaselines = new ConcurrentHashMap<>();
    /**
     * 每表在当前资源代签发的场景选项，用于恢复缓存和验证玩家输入。
     */
    private final Map<ResourceLocation, SimulationConstraintCatalog> constraintCatalogs;
    private final Map<ResourceLocation, ExpandedTable> expansions;
    private final Map<String, String> sourceNames;
    private final RegistryAccess registries;
    private final @Nullable ReloadableServerRegistries.Holder runtimeRegistries;
    private final Map<ResourceLocation, ScenarioBranchCatalog.Plan> branches = new HashMap<>();
    private long overlayRevision;
    private CatalogReadSnapshot readSnapshot;

    public CatalogGeneration(LootTableAnalysisSession session, CatalogTopology topology, CatalogStructure structure,
                             Map<ResourceLocation, TableDefinition> staticTables,
                             Map<ResourceLocation, SimulationConstraintCatalog> constraintCatalogs,
                             Map<ResourceLocation, ExpandedTable> expansions,
                             Map<String, String> sourceNames, RegistryAccess registries,
                             @Nullable ReloadableServerRegistries.Holder runtimeRegistries,
                             Map<ResourceLocation, List<ResourceLocation>> parents,
                             List<String> signatureExclusions, Set<ResourceLocation> itemIdentities,
                             Map<ResourceLocation, Set<ResourceLocation>> foldedItems) {
        this.runtimeRegistries = runtimeRegistries;
        this.registries = registries;
        this.expansions = Map.copyOf(expansions);
        this.sourceNames = Map.copyOf(sourceNames);
        this.session = session;
        this.topology = topology;
        this.structure = structure;
        this.parents = Map.copyOf(parents);
        this.signatureExclusions = List.copyOf(signatureExclusions);
        this.itemIdentities = Set.copyOf(itemIdentities);
        this.foldedItems = Map.copyOf(foldedItems);
        this.staticTables = Map.copyOf(staticTables);
        this.constraintCatalogs = Map.copyOf(constraintCatalogs);
        this.token = Long.toUnsignedString(session.generation(), Character.MAX_RADIX);
        this.staticTables.forEach((id, table) -> {
            if (this.constraintCatalogs.containsKey(id)) this.branches.put(id,
                    ScenarioBranchCatalog.plan(table, this.expansions.get(id), this.sourceNames));
        });
    }

    /**
     * 一个明确的空状态——构建失败时使用，避免发布半成品。
     */
    public static CatalogGeneration empty(long generation) {
        return new CatalogGeneration(LootTableAnalysisSession.empty(generation),
                CatalogTopology.EMPTY, CatalogStructure.empty(), Map.of(), Map.of(), Map.of(), Map.of(),
                RegistryAccess.EMPTY, null, Map.of(), List.of(), Set.of(), Map.of());
    }

    boolean matchesResources(MinecraftServer server) {
        return this.runtimeRegistries == server.reloadableRegistries();
    }

    public CatalogTableDto project(TableDefinition table) {
        return CatalogTableDto.assemble(table, tableHash(table.id()), constraintCatalog(table.id()),
                this.expansions.get(table.id()), this.sourceNames, generation());
    }

    /**
     * 展开后的规划视图，复用构建时条件身份。
     */
    public @Nullable TableDefinition planningTable(ResourceLocation id) {
        ExpandedTable expansion = this.expansions.get(id);
        return expansion == null ? null : expansion.planning();
    }

    /**
     * 该表的约束描述；未收录或该表不可用时返回 {@code null}。
     */
    @Nullable
    public SimulationConstraintCatalog constraintCatalog(ResourceLocation tableId) {
        return this.constraintCatalogs.get(tableId);
    }

    /**
     * 本代展示分支与完整路径的签发索引；未收录或不可模拟时为空。
     */
    public @Nullable ScenarioBranchCatalog.Plan branches(ResourceLocation id) {
        return branches.get(id);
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

    /** 已发布目录的签名折叠来源。 */
    public Set<ResourceLocation> foldedItems(ResourceLocation tableId) {
        return CatalogQueryIndex.foldedItems(this.staticTables, this.foldedItems, tableId);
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
    public String tableHash(ResourceLocation tableId) {
        return constraintCatalogs.containsKey(tableId) ? token : "";
    }

    @Nullable SimulationMeasurement measurement(ResourceLocation tableId, SimulationInput input) {
        var byInput = measurements.get(tableId);
        return byInput == null ? null : byInput.get(input);
    }

    SimulationMeasurement recordMeasurement(ResourceLocation tableId, SimulationInput input, SimulationMeasurement measured) {
        var byInput = measurements.computeIfAbsent(tableId, ignored -> new LinkedHashMap<>(16, 0.75F, true));
        var accepted = byInput.computeIfAbsent(input, ignored -> measured);
        if (byInput.size() > MAX_MEASUREMENTS_PER_TABLE) {
            var keys = byInput.keySet().iterator();
            if (keys.next().equals(constraintCatalogs.get(tableId).baselineInput())) keys.next();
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
        this.overlayRevision++;
        this.readSnapshot = null;
    }

    /**
     * 发布基准抽样失败的展示状态，保留静态候选与获取规则。
     */
    public synchronized void publishBaselineFailure(TableDefinition table) {
        this.failedBaselines.put(table.id(), table.withEvaluationStatus(EvaluationStatus.FAILED, UnknownReason.SIMULATION_FAILED));
        this.overlayRevision++;
        this.readSnapshot = null;
    }

    /**
     * 按静态目录的完整成员捕获展示快照，投影与摘要一起按 revision 缓存。
     */
    public synchronized CatalogReadSnapshot readSnapshot() {
        if (this.readSnapshot == null) {
            List<CatalogTableDto> tables = this.staticTables.keySet().stream()
                    .sorted(Comparator.comparing(ResourceLocation::toString))
                    .map(this::displayTable)
                    .map(this::project).toList();
            this.readSnapshot = CatalogReadSnapshot.freeze(generation(), this.overlayRevision,
                    tables, this.structure, this.registries, this.signatureExclusions, this.itemIdentities, this.foldedItems);
        }
        return this.readSnapshot;
    }

}
