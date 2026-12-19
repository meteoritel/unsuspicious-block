package com.meteorite.tools.probe.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.meteorite.tools.probe.journal.JournalSnapshot;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog.OnDemandOutcome;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogGeneration.BoundInvocation;
import com.meteorite.unsuspiciousblock.core.journal.catalog.CatalogReadSnapshot;
import com.meteorite.unsuspiciousblock.core.journal.state.ArchaeologyJournalStateHolder;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.ToolAbility;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.NormalizedRulePool.Builder;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootRuntimeObservationStore;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ContextRequirement;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationTicket;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleCapture;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootRuleSet;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.PlayerStateProbe;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleBranch;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** 在服务端主线程采集目录和战利品的诊断数据。 */
public final class LootCatalogProbe {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();

    private LootCatalogProbe() {}

    /** 以玩家身份解析控制台专用命令，检查权限门槛，不发起导出。 */
    public static boolean canExport(ServerPlayer player) {
        var dispatcher = player.serverLevel().getServer().getCommands().getDispatcher();
        var parse = dispatcher.parse("usb journal catalog conditions report", player.createCommandSourceStack().withPermission(4));
        return !parse.getReader().canRead() && parse.getContext().getCommand() != null;
    }

    /** 专服主线程只读统计指定表已登记的运行期见证签名数，不触发存储的读取、淘汰或失效。 */
    public static String observationDraws(MinecraftServer server, ResourceLocation table) throws ReflectiveOperationException {
        var field = LootRuntimeObservationStore.class.getDeclaredField("entries");
        field.setAccessible(true);
        var entries = (Map<?, ?>) field.get(LootRuntimeObservationStore.get(server));
        int observed = 0;
        for (var entry : entries.entrySet()) {
            if (!(entry.getKey() instanceof List<?> route) || route.isEmpty() || !table.equals(route.getLast())) {
                continue;
            }
            var signatures = entry.getValue().getClass().getDeclaredMethod("signatures");
            signatures.setAccessible(true);
            observed += ((Set<?>) signatures.invoke(entry.getValue())).size();
        }
        return JSON.toJson(Map.of("observed", observed));
    }

    /** 恢复代用相同地址及覆盖代票据提交场景，返回正式入口的受理决定。 */
    public static String staleRequest(ServerPlayer player, ResourceLocation id, String generation) {
        var context = requireInvocation(player, id);
        var old = LootInvocationRef.forGeneration(Long.parseLong(generation), context.ref().address());
        var input = context.constraints().baselineInput();
        return ArchaeologyJournalServerCatalog.requestSimulation(player, old, input.enabledConditions(),
                input.disabledMods(), input.params(), input.environment(), new SimulationTicket(2, old)).outcome().name();
    }

    /** 专服主线程只读检查发布版本、包序与夹具玩家状态。未解锁的表保留 false。 */
    public static String compatibilityState(ServerPlayer player, List<ResourceLocation> ids) {
        var identity = ArchaeologyJournalServerCatalog.readSnapshot().identity();
        var unlocked = new LinkedHashMap<String, Boolean>();
        for (var id : ids) unlocked.put(id.toString(), unlocked(player, id));
        var server = player.serverLevel().getServer();
        return JSON.toJson(Map.of("generation", Long.toString(identity.generation()),
                "revision", Long.toString(identity.revision()), "hash", String.valueOf(identity.hash()),
                "packs", server.getPackRepository().getSelectedIds(), "unlocked", unlocked,
                "busy", simulationBusy(), "ready", ArchaeologyJournalServerCatalog.canExecute(server),
                "health", player.getHealth(), "hand", player.getMainHandItem().toString()));
    }

    /** 读取当前冻结索引的身份及同代目录成员，详情摘要由客户端提交的索引提供。 */
    public static String catalogIndexSummary() {
        var identity = ArchaeologyJournalServerCatalog.readSnapshot().identity();
        return JSON.toJson(Map.of("generation", Long.toString(identity.generation()),
                "revision", Long.toString(identity.revision()), "hash", identity.hash(),
                "tables", ArchaeologyJournalServerCatalog.staticTables().keySet().stream()
                        .map(ResourceLocation::toString).sorted().toList(),
                "rootCount", ArchaeologyJournalServerCatalog.rootTableIds().size()));
    }

    /** 返回当前代次能写入玩家考古进度的追踪表 ID。 */
    public static String listTrackedTables() {
        return JSON.toJson(ArchaeologyJournalServerCatalog.staticTables().keySet().stream()
                .filter(ArchaeologyJournalServerCatalog::tracked).map(ResourceLocation::toString).sorted().toList());
    }

    /** 为独立投影样本提供新的规则池，避免基准样本间复用投影状态。 */
    public static Builder projectionRules() {
        return new Builder();
    }

    /** 为独立图投影样本创建空规则集，避免基准测试触发全局修改器捕获。 */
    public static LootRuleSet emptyRuleSet(HolderLookup.Provider registries, LootTableSourceSnapshot sources,
                                           LootConditionDescriptions descriptions) {
        return new LootRuleSet(new LootRuleCapture(List.of()), registries, descriptions, sources);
    }

    private static EffectiveLoot effectiveLoot(MinecraftServer server, ResourceLocation table) {
        var evidence = ArchaeologyJournalServerCatalog.inspectEffectiveLoot(server, table);
        var calls = evidence.calls().stream().map(Call::from).toList();
        var rules = evidence.modifiers().stream().map(rule -> inspectRule(rule, table)).toList();
        return new EffectiveLoot(calls, rules);
    }

    /** 返回已发布的表结构、第一条获取路径以及基准状态，供 UI 用例与实际开奖对照。 */
    public static String uiCatalog(MinecraftServer server, List<ResourceLocation> ids) {
        ArchaeologyJournalServerCatalog.ensureLoaded(server);
        var tables = new LinkedHashMap<String, Object>();
        for (var id : ids) {
            var table = displayOrStatic(id);
            if (table == null) {
                tables.put(id.toString(), null);
                continue;
            }
            var data = new LinkedHashMap<String, Object>();
            var category = ArchaeologyJournalServerCatalog.catalogCategory(id);
            data.put("category", category == null ? null : category.toString());
            data.put("evaluationStatus", table.evaluationStatus().toString());
            data.put("possibleUnlisted", table.possibleUnlisted());
            data.put("tracked", ArchaeologyJournalServerCatalog.tracked(id));
            data.put("children", table.childTables().stream().map(ResourceLocation::toString).toList());
            data.put("items", table.items().stream().map(LootCatalogProbe::uiItem).toList());
            tables.put(id.toString(), data);
        }
        var failures = new LinkedHashMap<String, String>();
        ArchaeologyJournalServerCatalog.compileFailures().forEach((id, error) -> failures.put(id.toString(), error.toString()));
        return JSON.toJson(Map.of("generation", ArchaeologyJournalServerCatalog.currentGenerationId(),
                "busy", simulationBusy(), "baselineCounts",
                ArchaeologyJournalServerCatalog.baselineCounts(), "compileFailures", failures, "tables", tables));
    }

    /** 读取服务端本代签发的根调用和自然地点约束，无签发入口时保留空值。 */
    public static String naturalPresets(ServerPlayer player, List<ResourceLocation> ids, boolean preview) {
        var tables = new LinkedHashMap<String, Object>();
        for (var id : ids) {
            var entries = ArchaeologyJournalServerCatalog.invocations(player, id);
            var ref = entries == null ? null : preview ? entries.previewRef() : entries.defaultRef();
            var bound = ref == null ? null : ArchaeologyJournalServerCatalog.simulationContext(player, ref);
            if (bound == null) {
                tables.put(id.toString(), null);
                continue;
            }
            var constraints = bound.constraints();
            var world = constraints.worldConstraints();
            var address = bound.ref().address();
            tables.put(id.toString(), Map.of("entry", address.entryId().toString(),
                    "kind", address.kind().name(), "root", address.rootTable().toString(),
                    "naturalEnvironment", world.naturalEnvironment(),
                    "naturalDimensions", world.naturalDimensions().stream().map(ResourceLocation::toString).toList(),
                    "naturalBiomes", world.naturalBiomes().stream().map(ResourceLocation::toString).toList(),
                    "environment", constraints.baselineInput().environment().name()));
        }
        return JSON.toJson(tables);
    }

    private static Map<String, Object> uiItem(ItemDefinition item) {
        var paths = item.acquisitionPaths();
        var first = paths.isEmpty() ? null : paths.getFirst();
        var gate = first == null ? null : first.luckGate();
        var result = new LinkedHashMap<String, Object>();
        result.put("id", item.id().toString());
        result.put("signature", item.signature().toStoredKey());
        result.put("sigKind", item.signature().type().toString());
        result.put("probability", JournalSnapshot.probability(item.probability()));
        result.put("luckTrend", gate == null ? "NONE" : gate.trend().toString());
        result.put("luckMin", gate == null || gate.minLuck().isEmpty() ? null : gate.minLuck().getAsDouble());
        result.put("bonusRollsGate", gate == null || gate.bonusRollsGate().isEmpty() ? null : gate.bonusRollsGate().getAsDouble());
        result.put("pathCount", paths.size());
        result.put("conditions", first == null ? List.of() : first.allConditions().stream().map(condition ->
                Map.of("type", String.valueOf(condition.conditionType()), "kind", condition.kind().toString())).toList());
        return result;
    }

    private static @Nullable TableDefinition displayOrStatic(ResourceLocation id) {
        var display = ArchaeologyJournalServerCatalog.displayTable(id);
        return display == null ? ArchaeologyJournalServerCatalog.staticTable(id) : display;
    }

    /** 读取指定表的发布证据，供架构用例与独立开奖路径比较。 */
    public static String architectureTable(ResourceLocation id) {
        var table = requireTable(id);
        var staticItems = new LinkedHashMap<String, Object>();
        for (var item : table.items()) {
            var path = item.acquisitionPaths().getFirst();
            var probability = item.probability();
            var gating = path.allConditions().stream().map(condition -> condition.kind().name()).toList();
            staticItems.put(item.id().toString(), Map.of("blockedByWeight", path.luckImpossible(),
                    "gating", gating.toString(), "probabilityKind", probability.getClass().getSimpleName(),
                    "lower", probability.lowerBound(), "upper", probability.upperBound(), "exact", probability instanceof Probability.Exact));
        }
        return JSON.toJson(Map.of("staticItems", staticItems,
                "child", table.childTables().contains(ResourceLocation.fromNamespaceAndPath("usb_probe", "archaeology/architecture_leaf"))));
    }

    /** 投影实际发布的目录结构，供编译图专项独立比较。 */
    public static String publishedGraph(ResourceLocation id) {
        var table = requireTable(id);
        return JSON.toJson(Map.of("items", table.items().stream().map(item -> item.id().toString()).sorted().toList(),
                "paths", table.items().isEmpty() ? 0 : table.items().getFirst().acquisitionPaths().size()));
    }

    private static TableDefinition requireTable(ResourceLocation id) {
        var table = displayOrStatic(id);
        if (table == null) throw new IllegalStateException("Missing published table: " + id);
        return table;
    }

    /** 返回当前目录身份、执行资格、缓存与工作器状态。 */
    public static String architectureState(MinecraftServer server, ResourceLocation id) {
        var identity = ArchaeologyJournalServerCatalog.readSnapshot().identity();
        var table = ArchaeologyJournalServerCatalog.displayTable(id);
        return JSON.toJson(Map.of("generation", identity.generation(), "hash", identity.hash(),
                "canExecute", ArchaeologyJournalServerCatalog.canExecute(server),
                "failed", ArchaeologyJournalServerCatalog.hasRebuildFailed(),
                "cached", table != null && table.evaluationStatus() == EvaluationStatus.COMPLETE,
                "busy", simulationBusy()));
    }

    /** 返回已发布目录的代次，脚本可根据既有字段类型转换。 */
    public static String generation() {
        return Long.toString(ArchaeologyJournalServerCatalog.currentGenerationId());
    }

    /** 返回最近一次目录重建是否失败。 */
    public static boolean rebuildFailed() {
        return ArchaeologyJournalServerCatalog.hasRebuildFailed();
    }

    /** 解码当前冻结目录快照的实际线路字节，供编解码基准复用同版目录对象。 */
    public static CatalogIndexData decodeSnapshot(CatalogReadSnapshot snapshot, RegistryAccess registries)
            throws ReflectiveOperationException {
        var field = CatalogReadSnapshot.class.getDeclaredField("wire");
        field.setAccessible(true);
        var bytes = (byte[]) field.get(snapshot);
        if (bytes == null) throw new IllegalStateException("目录快照无可交付的线路内容");
        return CatalogReadSnapshot.decode(bytes, snapshot.identity(), registries, () -> {});
    }

    /** 查询服务端当前目录的表注册状态和代次。 */
    public static String ready(ResourceLocation id) {
        return JSON.toJson(Map.of("tracked", ArchaeologyJournalServerCatalog.tracked(id),
                "exists", ArchaeologyJournalServerCatalog.staticTable(id) != null,
                "generation", ArchaeologyJournalServerCatalog.currentGenerationId()));
    }

    /** 查询指定表的基准计算状态。 */
    public static String progress(ResourceLocation id) {
        var table = ArchaeologyJournalServerCatalog.displayTable(id);
        var prewarm = ArchaeologyJournalServerCatalog.prewarmStatus();
        return JSON.toJson(Map.of("generation", ArchaeologyJournalServerCatalog.currentGenerationId(),
                "busy", simulationBusy(), "prewarm", prewarm,
                "measured", table != null && table.evaluationStatus() == EvaluationStatus.COMPLETE));
    }

    private static boolean simulationBusy() {
        var worker = LootProbabilitySimulationWorker.get();
        var prewarm = ArchaeologyJournalServerCatalog.prewarmStatus();
        return prewarm.pending() > 0 || prewarm.queued() > 0 || worker != null && worker.isBusy();
    }

    /** 返回当前代次的夹具目录结构和指定表的展示状态。 */
    public static String snapshot(ResourceLocation id) {
        var tables = ArchaeologyJournalServerCatalog.staticTables();
        var table = ArchaeologyJournalServerCatalog.displayTable(id);
        Map<String, List<String>> members = new LinkedHashMap<>();
        for (var member : tables.values()) {
            if (member.id().getNamespace().equals("usb_probe")) {
                members.put(member.id().toString(), member.childTables().stream().map(ResourceLocation::toString).sorted().toList());
            }
        }
        Map<String, String> roots = new LinkedHashMap<>();
        for (var root : ArchaeologyJournalServerCatalog.rootTableIds()) {
            if (root.getNamespace().equals("usb_probe")) {
                roots.put(root.toString(), String.valueOf(ArchaeologyJournalServerCatalog.catalogCategory(root)));
            }
        }
        return JSON.toJson(new Snapshot(ArchaeologyJournalServerCatalog.currentGenerationId(),
                table == null ? null : table.evaluationStatus().toString(), new Fixtures(members, roots),
                simulationBusy()));
    }

    /** 按目录签发的默认调用提交指定幸运值的场景，返回请求结果。 */
    public static String requestLuck(ServerPlayer player, ResourceLocation id, float luck) {
        if (!ArchaeologyJournalServerCatalog.canReadProbability(player, id)) {
            return OnDemandOutcome.UNKNOWN_TABLE.toString();
        }
        var context = requireInvocation(player, id);
        var input = context.constraints().baselineInput();
        var params = new ScenarioParams(luck, input.params().toolId(), input.params().toolEnchantments());
        return ArchaeologyJournalServerCatalog.requestSimulation(player, context.ref(), input.enabledConditions(),
                input.disabledMods(), params, input.environment(), new SimulationTicket(1, context.ref())).outcome().toString();
    }

    /** 读取指定幸运值场景的苹果概率，场景尚无缓存时返回 JSON null。 */
    public static String inspectLuck(ServerPlayer player, ResourceLocation id, float luck) {
        var context = requireInvocation(player, id);
        var input = context.constraints().baselineInput();
        var params = new ScenarioParams(luck, input.params().toolId(), input.params().toolEnchantments());
        var status = ArchaeologyJournalServerCatalog.cachedStatus(player, context.ref(), input.enabledConditions(),
                input.disabledMods(), params, input.environment(), true);
        var cached = status.selected();
        if (cached == null) return "null";
        var apple = ResourceLocation.withDefaultNamespace("apple");
        var probability = cached.delta().identities().get(apple);
        return JSON.toJson(Map.of("luck", luck, "apple", probability.lowerBound(),
                "generation", Long.toString(context.ref().generation()), "table", id.toString(),
                "inputKey", String.valueOf(status.inputKey())));
    }

    /** 读取玩家实际场景的测量，或按夹具要求在缓存缺失时发起计算。 */
    public static String frequencyInput(ServerPlayer player, ResourceLocation id, String assumptionsJson,
                                        String exclusionsJson, boolean prepare) {
        var context = requireInvocation(player, id);
        var ref = context.ref();
        var constraints = context.constraints();
        var captured = PlayerStateProbe.probe(player, constraints, constraints.baselineInput(), context.context().host()).input();
        if (captured.environment() != Environment.CONCRETE) {
            throw new IllegalStateException("当前位置未签发具体场景: " + id);
        }
        var conditions = new ArrayList<>(captured.enabledConditions());
        var assumptions = JsonParser.parseString(assumptionsJson).getAsJsonObject();
        var disabledMods = JsonParser.parseString(exclusionsJson).getAsJsonArray().asList().stream()
                .map(value -> value.getAsString()).toList();
        for (var option : constraints.conditions()) {
            if (option.inverted()) continue;
            var key = option.id();
            for (var assumption : assumptions.entrySet()) {
                if (!key.contains("|assumption|" + assumption.getKey() + "|")) continue;
                var negative = ConditionOption.negativeId(key);
                conditions.remove(key);
                conditions.remove(negative);
                conditions.add(assumption.getValue().getAsBoolean() ? key : negative);
            }
        }
        var selected = ArchaeologyJournalServerCatalog.cachedStatus(player, ref, conditions, disabledMods,
                captured.params(), captured.environment(), true);
        if (selected.selected() == null) {
            if (!prepare) return "null";
            var request = ArchaeologyJournalServerCatalog.requestSimulation(player, ref, conditions, disabledMods,
                    captured.params(), captured.environment(), new SimulationTicket(1, ref));
            return JSON.toJson(Map.of("outcome", request.outcome().toString()));
        }
        var input = constraints.resolve(conditions, disabledMods, captured.params(), captured.environment()).orElseThrow();
        var delta = selected.selected().delta();
        Map<String, Map<String, ?>> items = new LinkedHashMap<>();
        Map<String, Map<String, ?>> groups = new LinkedHashMap<>();
        delta.identities().forEach((item, probability) -> items.put(item.toString(), measured(probability)));
        delta.sourceGroups().forEach((source, probability) -> groups.put(source, measured(probability)));
        return JSON.toJson(Map.of("generation", ref.generation(), "items", items, "groups", groups,
                "excludedEntries", delta.excludedEntries(), "input", Map.of("key", selected.inputKey(),
                        "environment", input.environment().toString(), "conditions", input.enabledConditions())));
    }

    private static Map<String, ?> measured(Probability probability) {
        var kind = probability.getClass().getSimpleName();
        if (probability instanceof Probability.Sampled sampled) {
            return Map.of("kind", kind, "value", sampled.lowerBound(), "upper", sampled.upperBound(),
                    "hits", sampled.hits(), "draws", sampled.draws());
        }
        return Map.of("kind", kind, "value", probability.lowerBound(), "upper", probability.upperBound());
    }

    /** 判断该玩家是否已解锁指定表。 */
    public static boolean unlocked(ServerPlayer player, ResourceLocation id) {
        return ArchaeologyJournalStateHolder.getState(player).isTableUnlocked(id);
    }

    /** 将夹具已解锁的表交给常规惰性预热。 */
    public static void registerPrewarm(ServerPlayer player, List<ResourceLocation> tables) {
        ArchaeologyJournalServerCatalog.registerPrewarm(player, tables, true);
    }

    /** 返回已发布目录的概率证据与同轮生效资源的调用和规则，包含未收录表的资源诊断。 */
    public static String inspectLoot(ServerPlayer player, ResourceLocation id) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("busy", simulationBusy());
        result.put("generation", ArchaeologyJournalServerCatalog.currentGenerationId());
        var table = ArchaeologyJournalServerCatalog.displayTable(id);
        result.put("status", table == null ? null : table.evaluationStatus().toString());
        var items = new ProbabilityRows();
        var children = new ProbabilityRows();
        var groups = new ProbabilityRows();
        Map<String, List<String>> signatures = new LinkedHashMap<>();
        if (table != null) {
            var context = defaultInvocation(player, id);
            var options = context == null ? List.of() : context.constraints().conditions().stream()
                    .map(option -> Map.of("id", option.id(), "type", String.valueOf(option.condition().conditionType())))
                    .toList();
            var notices = table.modifierNotices().notices().stream()
                    .map(notice -> Map.of("id", notice.id().toString(), "impact", notice.impact().toString(),
                            "worldDependent", notice.worldDependent(), "diagnostic", String.valueOf(notice.diagnostic()),
                            "conditions", notice.conditions().size())).toList();
            result.put("notices", notices);
            result.put("possibleUnlisted", table.possibleUnlisted());
            result.put("excludedEntries", table.evaluationStatus() == EvaluationStatus.COMPLETE
                    && hasBaselineExclusions(player, context));
            result.put("completionItems", ArchaeologyJournalServerCatalog.completionItems(id).stream()
                    .map(item -> item.id().toString()).sorted().toList());
            result.put("options", options);
            table.items().forEach(entry -> {
                var key = entry.id().toString();
                items.add(key, entry.probability());
                signatures.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry.signature().toStoredKey());
            });
            table.childTableProbabilities().forEach(entry -> children.add(entry.tableId().toString(), entry.probability()));
            table.sourceGroups().forEach(groups::add);
        }
        result.put("items", items.bounds);
        result.put("itemIds", items.bounds.keySet().stream().sorted().toList());
        result.put("evidence", items.evidence);
        result.put("signatures", signatures);
        result.put("children", children.bounds);
        result.put("childEvidence", children.evidence);
        result.put("groups", groups.bounds);
        result.put("groupEvidence", groups.evidence);
        var effective = effectiveLoot(player.serverLevel().getServer(), id);
        result.put("calls", effective.calls());
        result.put("rules", effective.rules());
        return JSON.toJson(result);
    }

    /** 服务端目录就绪后对照场景规则与静态获取路径。无能力时集合为空，缺少默认调用时报告错误。 */
    public static String toolBindings(ServerPlayer player, ResourceLocation id) throws ReflectiveOperationException {
        var invocation = requireInvocation(player, id);
        var host = invocation.context().host();
        var constraints = invocation.constraints();

        // 签发工具会合并路径和规则两路能力，单独读取生效规则才能发现其中一路漏收。
        var analysisField = ArchaeologyJournalServerCatalog.class.getDeclaredField("resourceAnalysis");
        analysisField.setAccessible(true);
        var analysis = analysisField.get(null);
        var rulesField = analysis.getClass().getDeclaredField("rules");
        rulesField.setAccessible(true);
        var rules = (LootRuleSet) rulesField.get(analysis);
        var abilities = rules.toolAbilities(id, host).stream().map(ToolAbility::name).sorted().toList();

        var paths = new LinkedHashMap<String, List<String>>();
        for (var item : invocation.planningTable().items()) {
            var names = new TreeSet<String>();
            for (var path : item.acquisitionPaths()) {
                for (var condition : path.allConditions()) {
                    ConditionTree.walkLogic(condition, node -> {
                        if (node.semantics() instanceof ToolAbility ability) {
                            names.add(ability.name());
                        }
                    });
                }
            }
            if (!names.isEmpty()) {
                paths.put(item.id().toString(), List.copyOf(names));
            }
        }
        return JSON.toJson(Map.of("fact", host.toolFact().name(), "tool", constraints.baselineParams().toolId().toString(),
                "selectable", constraints.toolSelectionAllowed(), "abilities", abilities, "paths", paths));
    }

    private static boolean hasBaselineExclusions(ServerPlayer player, @Nullable BoundInvocation context) {
        if (context == null) return false;
        var input = context.constraints().baselineInput();
        var cached = ArchaeologyJournalServerCatalog.cachedStatus(player, context.ref(), input.enabledConditions(),
                input.disabledMods(), input.params(), input.environment(), true).selected();
        return cached != null && cached.delta().excludedEntries();
    }

    private static final class ProbabilityRows {
        private final Map<String, double[]> bounds = new LinkedHashMap<>();
        private final Map<String, Map<String, ?>> evidence = new LinkedHashMap<>();

        private void add(String key, Probability probability) {
            bounds.put(key, new double[]{probability.lowerBound(), probability.upperBound()});
            evidence.put(key, switch (probability) {
                case Probability.Sampled sampled -> Map.of("kind", "Sampled", "hits", sampled.hits(), "draws", sampled.draws());
                case Probability.SampleMiss ignored -> Map.of("kind", "SampleMiss");
                case Probability.Witness ignored -> Map.of("kind", "Witness");
                case Probability.Estimated estimated -> Map.of("kind", "Estimated", "lower", estimated.lower(), "upper", estimated.upper());
                case Probability.Exact ignored -> Map.of("kind", "Exact");
                case Probability.Interval interval -> Map.of("kind", "Interval", "reason", interval.reason().toString());
                case Probability.Baseline baseline -> Map.of("kind", "Baseline", "lower", baseline.lower(), "upper", baseline.upper(),
                        "reason", baseline.reason().toString(), "estimated", baseline.estimated(), "excludedRules",
                        baseline.excludedRules().stream().map(Object::toString).sorted().toList());
                case Probability.Unknown unknown -> Map.of("kind", "Unknown", "reason", unknown.reason().toString());
                case Probability.Excluded(var owners) -> owners.isEmpty() ? Map.of("kind", "Excluded")
                        : Map.of("kind", "Excluded", "owners", owners);
                default -> Map.of("kind", "NeedsCondition");
            });
        }
    }

    private static @Nullable BoundInvocation defaultInvocation(ServerPlayer player, ResourceLocation id) {
        var entries = ArchaeologyJournalServerCatalog.invocations(player, id);
        return entries == null || entries.defaultRef() == null ? null
                : ArchaeologyJournalServerCatalog.simulationContext(player, entries.defaultRef());
    }

    private static BoundInvocation requireInvocation(ServerPlayer player, ResourceLocation id) {
        var invocation = defaultInvocation(player, id);
        if (invocation == null) throw new IllegalStateException("目录未签发默认调用 " + id);
        return invocation;
    }

    private static Rule inspectRule(LootModifierRule rule, ResourceLocation table) {
        var domain = rule.domain();
        var paths = domain.branches().branches().stream()
                .filter(branch -> branch.trigger().maximum() > 0 && branch.scope().includes(table))
                .map(LootCatalogProbe::inspectBranch)
                .toList();
        String operation = paths.isEmpty() ? "NO_OP" : paths.getFirst().operation();
        String child = paths.size() == 1 ? paths.getFirst().child() : null;
        var provenance = domain.provenance();
        return new Rule(rule.id().toString(), provenance.tier().name(), provenance.sourceId(),
                provenance.semanticVersion(), domain.cacheable(),
                rule.diagnostics().stream().map(diagnostic -> diagnostic.stage()).toList(), operation, child,
                rule.conditions().stream().map(LootCatalogProbe::conditionSummary).toList(), paths);
    }

    private static RulePath inspectBranch(RuleBranch branch) {
        var tests = branch.inputTests().stream().map(test -> new InputTest(itemId(test.item()), test.present())).toList();
        var requirements = branch.requirements().stream().map(LootCatalogProbe::requirementSummary).toList();
        var effect = branch.effect();
        String operation = effectName(effect);
        var draws = effect instanceof RuleEffect.InvokeTable invoke
                ? List.of(new Draw(invoke.table().toString(), invoke.kind().name())) : List.<Draw>of();
        String child = effect instanceof RuleEffect.InvokeTable invoke ? invoke.table().toString() : null;
        String removedItem = effect instanceof RuleEffect.RemoveItem remove ? itemId(remove.item()) : null;
        return new RulePath(tests, requirements, operation, branch.trigger().maximum(), child, draws,
                removedItem, scopeSummary(branch.scope()), branch.conditions().stream()
                .map(LootCatalogProbe::conditionSummary).toList());
    }

    private static String effectName(RuleEffect effect) {
        return switch (effect) {
            case RuleEffect.NoOp ignored -> "NO_OP";
            case RuleEffect.AppendItems ignored -> "APPEND_ITEMS";
            case RuleEffect.ReplaceAll ignored -> "REPLACE_ALL";
            case RuleEffect.RemoveItem ignored -> "REMOVE_ITEM";
            case RuleEffect.WeightedSelect ignored -> "WEIGHTED_SELECT";
            case RuleEffect.InvokeTable ignored -> "INVOKE_TABLE";
            case RuleEffect.OpaqueEffect opaque -> "OPAQUE_" + opaque.mutation().name();
        };
    }

    private static String requirementSummary(ContextRequirement requirement) {
        return switch (requirement) {
            case ContextRequirement.RequiresOrigin ignored -> "requires_origin";
            case ContextRequirement.RequiresEntity(var role) -> "entity_role=" + role.name();
            case ContextRequirement.RequiresPlayer(var role) -> "player_role=" + role.name();
            case ContextRequirement.RequiresBlockState ignored -> "requires_block_state";
            case ContextRequirement.RequiresTool ignored -> "requires_tool";
            case ContextRequirement.RequiresEquipment(var equipment) -> equipment.toString();
        };
    }

    private static String conditionSummary(LootItemCondition condition) {
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        return (id == null ? "unknown" : id.toString()) + " " + condition;
    }

    private static String scopeSummary(TableScope scope) {
        return switch (scope) {
            case TableScope.Unrestricted ignored -> "*";
            case TableScope.ExactTables exact -> exact.ids().stream().map(ResourceLocation::toString).sorted().toList().toString();
            case TableScope.PrefixTables prefixes -> prefixes.prefixes().stream().map(Object::toString).sorted().toList().toString();
            case TableScope.Union union -> union.exact().ids().stream().map(ResourceLocation::toString).sorted().toList()
                    + " + " + union.prefixes().prefixes().stream().map(Object::toString).sorted().toList();
        };
    }

    private static @Nullable String itemId(@Nullable Item item) {
        return item == null ? null : BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private record EffectiveLoot(List<Call> calls, List<Rule> rules) {}

    private record Call(String source, String target, String position, String kind) {
        private static Call from(LootCallSite call) {
            return new Call(call.source().toString(), call.target().toString(), call.position(), call.kind().name());
        }
    }

    private record Rule(String id, String tier, String sourceId, String semanticVersion, boolean cacheable,
                        List<String> diagnosticStages,
                        String operation, @Nullable String child, List<String> outerConditions, List<RulePath> paths) {}

    private record RulePath(List<InputTest> tests, List<String> requirements, String operation, double chance,
                            @Nullable String child, List<Draw> draws, @Nullable String removedItem,
                            String scope, List<String> conditions) {}

    private record InputTest(@Nullable String item, boolean present) {}

    private record Draw(String table, String kind) {}

    private record Fixtures(Map<String, List<String>> members, Map<String, String> roots) {}

    private record Snapshot(long generation, @Nullable String measured, Fixtures fixtures, boolean busy) {}
}
