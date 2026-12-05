package com.meteorite.unsuspiciousblock.client.state;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootInvocationCatalog.Descriptor;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationRef;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestLootInvocationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncLootInvocationPayload;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.EvaluationStatus;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Recommendation.Witness;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranch;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RecommendationSolver.Outcome;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.SimulationOptions;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioConditionEvaluator;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogDisplayDerivation;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioCachePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.ScenarioSelection;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestScenarioSimulationPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestSimulationAssistPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.ScenarioRequestRejectedPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioCachePayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioCachePayload.CacheOutcome;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncScenarioResultPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncSimulationAssistPayload;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ConditionOption;

/**
 * 维护当前签发调用及其场景选择，使用调用引用、规范输入和请求票据匹配答复。
 */
public final class ScenarioSession {
    private static final long SIMULATION_TIMEOUT_MS = 120_000;
    private static final long CACHE_QUERY_TIMEOUT_MS = 15_000;
    private static final long ASSIST_TIMEOUT_MS = 15_000;
    private static final long CACHE_BUSY_RETRY_MS = 250;
    private static final int MAX_CACHE_ATTEMPTS = 3;
    private static final int INPUT_CACHE_CAPACITY = 64;
    private static final String TIMEOUT = "timeout";

    /** 结果状态及两处场景页面共用的计算按钮规则。 */
    public enum Status implements CalculationState {
        UNCOMPUTED, PENDING, CACHED, FAILED, QUERYING, RETRIEVING, QUERY_FAILED;

        @Override
        public Status status() { return this; }

        /** 语言键对应的状态标识。 */
        public String key() { return name().toLowerCase(Locale.ROOT); }

        /** 当前输入可以开始一次显式计算。 */
        public boolean canCalculate() {
            return this == UNCOMPUTED || this == FAILED || this == QUERY_FAILED;
        }
    }

    /** 只有模拟失败携带失败原因。 */
    public sealed interface CalculationState permits Status, Failed {
        Status status();
    }

    /** 当前输入的模拟失败，与缓存查询的失败独立。 */
    public record Failed(String reason) implements CalculationState {
        @Override
        public Status status() { return Status.FAILED; }
    }

    /**
     * 一次只读缓存查询的版本凭据与当前参数。
     */
    private record CacheQuery(long id, String input, long started, int attempt, @Nullable CacheOutcome outcome) {
    }

    private record Pending(long id, long started) {
    }

    private record ReceivedResult(long requestId, CatalogTableDto table) {
    }

    private record ResultKey(LootInvocationRef ref, String input) {
    }

    private record DescriptionRequest(long id, LootInvocationRef ref, long started) {
    }

    private State state = new State();
    private @Nullable LootInvocationRef visibleRef;
    private @Nullable LootInvocationAddress requestedAddress;
    private List<ResourceLocation> requestedTreePath = List.of();
    private long viewRevision;
    private @Nullable DescriptionRequest descriptionRequest;
    private @Nullable Descriptor descriptor;
    private final Set<LootInvocationRef> unavailableDescriptors = new LinkedHashSet<>();
    private final Map<LootInvocationAddress, LootInvocationRef> catalogRefs = new HashMap<>();
    private final Map<LootInvocationRef, Descriptor> descriptions = new LinkedHashMap<>();
    private long generation;
    private @Nullable ResourceLocation visibleTable;

    private static final class State {
        private final Map<ResourceLocation, CatalogTableDto> TABLES = new LinkedHashMap<>();
        private final Map<ResourceLocation, SimulationPreferenceStore.Selection> SELECTIONS = new HashMap<>();
        private final Map<ResultKey, ReceivedResult> RESULTS = new LinkedHashMap<>();
        private final Map<ResultKey, Pending> PENDING = new HashMap<>();
        private final Map<ResultKey, String> FAILURES = new LinkedHashMap<>();
        private final Map<ResourceLocation, CacheQuery> CACHE_QUERIES = new LinkedHashMap<>();
        private long assistId;
        @Nullable
        private SimulationAssistTarget assistTarget;
        @Nullable
        private Draft assistDraft;
        private Draft recommendationDraft;
        private String assistInput = "";
        @Nullable
        private ResourceLocation assistTable;
        @Nullable
        private SyncSimulationAssistPayload assist;
        private long assistStarted;
        private List<Component> notes = List.of();
        @Nullable
        private ResourceLocation notesTable;
    }

    private long projectionRevision;
    private final Map<ResourceLocation, Long> presentationRevisions = new HashMap<>();
    private @Nullable TableDefinition projection;
    private final Map<ResourceLocation, Map<String, ScenarioTableSnapshot.Target>> targets = new HashMap<>();
    private final Map<ResourceLocation, ScenarioTableSnapshot> snapshots = new HashMap<>();

    private void presentationChanged(ResourceLocation table) {
        if (table != null) presentationRevisions.merge(table, 1L, Long::sum);
    }

    private void projectionChanged(ResourceLocation table) {
        projection = null;
        projectionRevision++;
        presentationChanged(table);
    }

    /**
     * 目录消费者只观察选择或当前测值变化，提示状态拥有独立的单表版本。
     */
    public long projectionRevision() {
        return projectionRevision;
    }

    /**
     * 接收页面装配处按玩家进度派生的目标展示，供网格和场景页共用。
     */
    public void setTargets(ResourceLocation table, Map<String, ScenarioTableSnapshot.Target> value) {
        Map<String, ScenarioTableSnapshot.Target> frozen = Map.copyOf(value);
        if (!frozen.equals(targets.put(table, frozen))) presentationChanged(table);
    }

    /**
     * 读取当前已提交选择的单表快照，未变化时复用对象身份。
     */
    public @Nullable ScenarioTableSnapshot snapshot(ResourceLocation table) {
        var choice = selection(table);
        if (choice == null) return null;
        return snapshot(table, choice);
    }

    /**
     * 为独立草稿派生预览，不替换已提交选择的快照。
     */
    public @Nullable ScenarioTableSnapshot snapshot(ResourceLocation table, SimulationPreferenceStore.Selection choice) {
        var call = descriptor(table);
        if (call == null || call.options() == null) return null;
        var structure = Objects.requireNonNull(table(table));
        var resolved = call.options().resolve(choice.conditions(), choice.disabledMods(), choice.params(), choice.environment());
        if (resolved.isEmpty()) return null;
        String input = resolved.get().key();
        CalculationState calculation = calculation(table, input);
        long version = presentationRevisions.getOrDefault(table, 0L);
        var old = snapshots.get(table);
        if (old != null && old.structure() == structure && old.descriptor() == call && old.choice().equals(choice)
                && old.revision() == version && old.calculation().equals(calculation)) return old;
        var snapshot = new ScenarioTableSnapshot(structure, call, choice, result(table, input), input, calculation,
                notesFor(table), table.equals(state.assistTable) && assistPending(),
                recommendation(table), targets.getOrDefault(table, Map.of()), version);
        if (choice.equals(selection(table))) snapshots.put(table, snapshot);
        return snapshot;
    }

    private static long sequence;

    private final Consumer<CustomPacketPayload> send;
    private final LongSupplier clock;
    private final Runnable refreshCatalog;
    private final long identity = ++sequence;
    private boolean active = true;
    private final Map<ResourceLocation, Long> selectionRevisions = new HashMap<>();
    private final Set<ResourceLocation> recoverableSelections = new LinkedHashSet<>();

    /**
     * 连接负责提供发送入口与毫秒时钟，退役时停止提交动作。
     */
    public ScenarioSession(Consumer<CustomPacketPayload> send, LongSupplier clock, Runnable refreshCatalog) {
        this.send = send;
        this.clock = clock;
        this.refreshCatalog = refreshCatalog;
    }

    /**
     * 草稿携带建立时的内容与选择身份，参数浮层切换时保留同一基础版本。
     */
    public record Draft(long session, ResourceLocation table, @Nullable LootInvocationRef ref,
                        long viewRevision, long selectionRevision, SimulationInput input) {
        /**
         * 编辑输入时沿用草稿创建时的内容与选择版本。
         */
        public Draft withInput(SimulationInput value) {
            return new Draft(session, table, ref, viewRevision, selectionRevision, value);
        }

        /** 参数与条件编辑沿用草稿内的模组选择。 */
        public Draft withChoices(List<String> conditions, ScenarioParams params) {
            return withInput(new SimulationInput(conditions, input.disabledMods(), params, input.environment()));
        }
    }

    /**
     * 本地提交结果；网络拒绝属于已提交选择的请求状态。
     */
    public record CommitResult(boolean applied, @Nullable Component error) {
    }

    /**
     * 捕获当前会话、目录和选择版本，并绑定完整模拟输入。
     */
    public Draft draft(ResourceLocation table, List<String> conditions, ScenarioParams params) {
        var current = selection(table);
        return draft(table, new SimulationInput(conditions, current == null ? List.of() : current.disabledMods(), params,
                current == null ? Environment.ALL : current.environment()));
    }

    /** 以当前版本建立含本地历史勾选的草稿。 */
    public Draft draft(ResourceLocation table, SimulationInput input) {
        return new Draft(identity, table, visibleInvocation(table), viewRevision, selectionRevisions.getOrDefault(table, 0L), input);
    }

    /** 打开编辑器时优先使用经当前描述验证的该调用草稿。 */
    public Draft editorDraft(ResourceLocation table, List<String> conditions, ScenarioParams params) {
        var base = draft(table, conditions, params);
        var call = descriptor(table);
        if (call == null || call.options() == null) return base;
        var saved = SimulationPreferenceStore.getDraft(call.ref().address());
        if (saved == null) return base;
        if (call.options().resolve(saved.conditions(), saved.disabledMods(), saved.params(), saved.environment()).isEmpty()) {
            SimulationPreferenceStore.discardDraft(call.ref().address());
            return base;
        }
        return base.withInput(new SimulationInput(saved.conditions(), saved.disabledMods(), saved.params(), saved.environment()));
    }

    /** 关闭编辑面时保存有效输入，按原调用地址写入。 */
    public void preserveDraft(Draft draft) {
        if (!active || draft.session() != identity || draft.ref() == null || draft.ref().generation() != generation) return;
        var call = descriptions.get(draft.ref());
        if (call == null || call.options() == null) return;
        var input = draft.input();
        if (call.options().resolve(input.enabledConditions(), input.disabledMods(), input.params(), input.environment()).isPresent()) {
            SimulationPreferenceStore.putDraft(call.ref().address(), new SimulationPreferenceStore.Selection(input));
        }
    }

    /** 显式取消当前编辑时舍弃该地址保存的草稿。 */
    public void discardDraft(Draft draft) {
        if (active && draft.session() == identity && draft.ref() != null) {
            SimulationPreferenceStore.discardDraft(draft.ref().address());
        }
    }

    private CommitResult commit(Draft draft) {
        if (!active || draft.session() != identity) return new CommitResult(false, text("draft.connection_changed"));
        var call = descriptor(draft.table());
        if (call == null || call.options() == null) return new CommitResult(false, text("draft.unavailable"));
        if (!call.ref().equals(draft.ref()) || viewRevision != draft.viewRevision()) return new CommitResult(false, text("draft.content_changed"));
        if (selectionRevisions.getOrDefault(draft.table(), 0L) != draft.selectionRevision())
            return new CommitResult(false, text("draft.selection_changed"));
        if (call.options().worldConflict(draft.input().enabledConditions(), draft.input().disabledMods(),
                draft.input().environment()))
            return new CommitResult(false, text("scope.location_conflict"));
        var canonical = call.options().resolve(draft.input().enabledConditions(), draft.input().disabledMods(),
                draft.input().params(), draft.input().environment());
        if (canonical.isEmpty()) return new CommitResult(false, text("failure.rejected_input"));
        var choice = new SimulationPreferenceStore.Selection(draft.input());
        var previous = state.SELECTIONS.get(draft.table());
        if (!choice.equals(previous)) {
            if (previous == null || !canonical.get().key().equals(inputKey(draft.table(), previous))) {
                retireInputRequests(draft.table());
            }
            state.SELECTIONS.put(draft.table(), choice);
            recoverableSelections.remove(draft.table());
            selectionRevisions.merge(draft.table(), 1L, Long::sum);
            cancelAssist();
            projectionChanged(draft.table());
        }
        if (!choice.equals(SimulationPreferenceStore.get(call.ref().address()))) {
            SimulationPreferenceStore.put(call.ref().address(), choice);
        }
        discardDraft(draft);
        return new CommitResult(true, null);
    }

    /**
     * 校验并保存草稿，成功后查询对应输入缓存。
     */
    public CommitResult applyDraft(Draft draft) {
        CommitResult result = commit(draft);
        if (result.applied()) ensureCacheQuery(draft.table());
        return result;
    }

    /**
     * 校验并保存草稿，成功后只计算这份已提交输入。
     */
    public CommitResult applyDraftAndSimulate(Draft draft) {
        CommitResult result = commit(draft);
        if (result.applied()) request(draft.table(), true);
        return result;
    }

    /**
     * 退役会话仍可供关闭中的 UI 读取，其动作不再提交。
     */
    public void retire() {
        active = false;
        clear();
    }


    private ResultKey keyOf(ResourceLocation table, String input) {
        return new ResultKey(Objects.requireNonNull(visibleInvocation(table)), input);
    }

    /** 目录静态表，供进度、名称及候选读取使用。 */
    public @Nullable CatalogTableDto table(ResourceLocation id) {
        return state.TABLES.get(id);
    }

    /** 当前表的目录签发入口。 */
    public @Nullable LootInvocationCatalog.Entries entries(ResourceLocation table) {
        var current = descriptor(table);
        if (current != null) return current.entries();
        var dto = state.TABLES.get(table);
        return dto == null ? null : dto.invocations();
    }

    /** 当前页面已获得的签发引用。 */
    public @Nullable LootInvocationRef visibleInvocation() {
        return visibleRef;
    }

    private @Nullable LootInvocationRef visibleInvocation(ResourceLocation table) {
        return Objects.equals(visibleTable, table) ? visibleRef : null;
    }

    /** 读取对应当前页面的调用描述。 */
    public @Nullable Descriptor descriptor(ResourceLocation table) {
        return Objects.equals(visibleTable, table) ? descriptor : null;
    }

    /** 读取保存地址在当前代次得到的签发引用。 */
    public @Nullable LootInvocationRef rebind(LootInvocationAddress address) {
        return catalogRefs.get(address);
    }

    public @Nullable SimulationPreferenceStore.Selection selection(ResourceLocation id) {
        return state.SELECTIONS.get(id);
    }

    private SimulationOptions signedOptions(ResourceLocation tableId) {
        return Objects.requireNonNull(Objects.requireNonNull(descriptor(tableId)).options());
    }

    private SimulationInput effectiveInput(ResourceLocation table, SimulationPreferenceStore.Selection selection) {
        return signedOptions(table)
                .resolve(selection.conditions(), selection.disabledMods(), selection.params(), selection.environment()).orElseThrow();
    }

    private String inputKey(ResourceLocation table, SimulationPreferenceStore.Selection selection) {
        return effectiveInput(table, selection).key();
    }

    /** 每代目录重新签发页面地址，并退役属于上一代的场景票据。 */
    public void catalog(List<CatalogTableDto> tables) {
        long nextGeneration = tables.stream().map(CatalogTableDto::invocations).filter(Objects::nonNull)
                .mapToLong(entries -> entries.previewRef().generation()).findFirst().orElse(0L);
        if (generation != nextGeneration) {
            generation = nextGeneration;
            state.RESULTS.clear();
            state.FAILURES.clear();
            state.PENDING.clear();
            catalogRefs.clear();
            descriptions.clear();
            unavailableDescriptors.clear();
            setVisibleRef(null);
            descriptionRequest = null;
        }
        state.TABLES.clear();
        for (CatalogTableDto table : tables) {
            state.TABLES.put(table.id(), table);
            var entries = table.invocations();
            if (entries == null) continue;
            index(entries.previewRef());
            if (entries.defaultRef() != null) index(entries.defaultRef());
            entries.entryRefs().forEach(this::index);
        }
        projectionChanged(visibleTable);
        updateVisibleTable();
    }

    /** 子表解锁变化后刷新受影响入口的玩家可读结果。 */
    public void progressVisibilityChanged(Set<ResourceLocation> changed) {
        if (!active || changed.isEmpty()) return;
        var hosts = new HashSet<>(changed);
        for (var table : state.TABLES.values()) {
            if (!Collections.disjoint(table.childTables(), changed)) hosts.add(table.id());
        }
        descriptions.keySet().removeIf(ref -> hosts.contains(ref.address().tableId()));
        unavailableDescriptors.removeIf(ref -> hosts.contains(ref.address().tableId()));
        state.RESULTS.keySet().removeIf(key -> hosts.contains(key.ref().address().tableId()));
        state.PENDING.keySet().removeIf(key -> hosts.contains(key.ref().address().tableId()));
        state.FAILURES.keySet().removeIf(key -> hosts.contains(key.ref().address().tableId()));
        state.CACHE_QUERIES.keySet().removeAll(hosts);
        if (descriptionRequest != null && hosts.contains(descriptionRequest.ref().address().tableId())) {
            descriptionRequest = null;
        }
        if (hosts.contains(visibleTable)) {
            descriptor = null;
            cancelAssist();
            projectionChanged(visibleTable);
        }
        updateVisibleTable();
    }

    private void index(LootInvocationRef ref) {
        catalogRefs.put(ref.address(), ref);
    }

    private void restoreSelection(Descriptor call) {
        var options = call.options();
        if (options == null || options.tools().isEmpty()) return;
        var address = call.ref().address();
        var saved = SimulationPreferenceStore.get(address);
        if (Objects.equals(call.ref(), defaultInvocation(address.tableId()))) {
            var legacy = SimulationPreferenceStore.takeLegacy(address.tableId(), options.naturalEnvironment());
            if (saved == null && legacy != null && options.resolve(legacy.conditions(), legacy.disabledMods(),
                    legacy.params(), legacy.environment()).isPresent()) {
                saved = legacy;
                SimulationPreferenceStore.put(address, legacy);
            }
        }
        var fallback = new SimulationPreferenceStore.Selection(List.of(), List.of(),
                ScenarioParams.baseline(options.tools().getFirst().id()),
                options.naturalEnvironment() ? Environment.NATURAL : Environment.ALL);
        var choice = saved == null ? fallback : restoreAvailable(options, saved);
        if (options.resolve(choice.conditions(), choice.disabledMods(), choice.params(), choice.environment()).isEmpty()) {
            choice = fallback;
            if (options.resolve(choice.conditions(), choice.disabledMods(), choice.params(), choice.environment()).isEmpty()) return;
        }
        if (saved != null && saved.equals(choice)) recoverableSelections.add(address.tableId());
        state.SELECTIONS.put(address.tableId(), choice);
    }

    /** 当代目录优先提供可见实际入口，缺失时提供表内预览。 */
    public @Nullable LootInvocationRef defaultInvocation(ResourceLocation table) {
        var entries = entries(table);
        if (entries == null) return null;
        return entries.defaultRef() == null ? entries.previewRef() : entries.defaultRef();
    }

    private static SimulationPreferenceStore.Selection restoreAvailable(SimulationOptions options,
                                                                        SimulationPreferenceStore.Selection saved) {
        if (options.resolve(saved.conditions(), saved.disabledMods(), saved.params(), saved.environment()).isPresent()) {
            return saved;
        }
        var mods = saved.disabledMods().stream().filter(options.controls().mods()::containsKey).toList();
        var environment = saved.environment() == Environment.NATURAL && !options.naturalEnvironment()
                ? Environment.ALL : saved.environment();
        Set<String> conditions = new LinkedHashSet<>();
        for (ConditionOption option : options.conditions()) {
            if (!saved.conditions().contains(option.id()) || conditions.contains(ConditionOption.oppositeId(option.id())))
                continue;
            conditions.add(option.id());
            if (options.worldConflict(conditions, mods, environment)) conditions.remove(option.id());
        }
        var params = saved.params();
        if (options.tools().stream().noneMatch(tool -> tool.id().equals(saved.params().toolId()))) {
            params = new ScenarioParams(params.luck(), options.tools().getFirst().id(), Map.of());
        } else {
            Map<ResourceLocation, Integer> enchantments = new LinkedHashMap<>(params.toolEnchantments());
            enchantments.entrySet().removeIf(entry -> entry.getValue() > options.enchantments().getOrDefault(entry.getKey(), -1));
            params = new ScenarioParams(params.luck(), params.toolId(), enchantments);
        }
        return new SimulationPreferenceStore.Selection(List.copyOf(conditions), mods, params, environment);
    }

    /**
     * 基于当前版本更新选择并查询缓存；独立草稿通过 {@link #applyDraft(Draft)} 获取提交结果。
     */
    public void select(ResourceLocation table, List<String> conditions, ScenarioParams params) {
        applyDraft(draft(table, conditions, params));
    }

    /**
     * 切换单条环境条件的勾选状态。
     */
    public void toggleCondition(ResourceLocation table, String conditionId) {
        var current = selection(table);
        if (current == null) {
            return;
        }
        var options = signedOptions(table);
        for (ConditionOption option : options.conditions()) {
            if (!option.inverted() && option.id().equals(conditionId) && option.active(current.disabledMods())) {
                var next = options.cycleCondition(option, current.conditions(), current.disabledMods(), current.environment());
                if (next == null) return;
                var environment = option.location() ? Environment.SPECIFIC : current.environment();
                applyDraft(draft(table, new SimulationInput(List.copyOf(next), current.disabledMods(), current.params(), environment)));
                return;
            }
        }
    }

    /** 选择概率计算的地点模式；切至自然生成地或全部地点时清除手选地点条件。 */
    public void selectEnvironment(ResourceLocation table, Environment environment) {
        var current = selection(table);
        if (current == null || current.environment() == environment) return;
        List<String> conditions = current.conditions();
        if (environment != Environment.SPECIFIC) {
            var scoped = signedOptions(table).conditions().stream().filter(ConditionOption::location)
                    .map(ConditionOption::id).collect(Collectors.toSet());
            conditions = conditions.stream().filter(id -> !scoped.contains(id)).toList();
        }
        var next = draft(table, new SimulationInput(conditions, current.disabledMods(), current.params(), environment));
        if (environment == Environment.NATURAL) applyDraftAndSimulate(next);
        else applyDraft(next);
    }

    /** 切换单个模组的概率计算口径并保留历史选择。 */
    public void toggleMod(ResourceLocation table, String mod) {
        var current = selection(table);
        if (current == null) return;
        Set<String> next = new LinkedHashSet<>(current.disabledMods());
        if (!next.add(mod)) next.remove(mod);
        applyDraft(draft(table, new SimulationInput(current.conditions(), List.copyOf(next), current.params(), current.environment())));
    }

    /** 恢复当前表的默认场景条件与全部模组视角（保留工具、幸运与附魔参数）。 */
    public void resetControls(ResourceLocation table) {
        var current = selection(table);
        if (current == null) return;
        applyDraft(draft(table, new SimulationInput(List.of(), List.of(), current.params(),
                signedOptions(table).naturalEnvironment() ? Environment.NATURAL : Environment.ALL)));
    }

    private void ensureCacheQuery(ResourceLocation table) {
        var selected = selection(table);
        if (!active || selected == null) return;
        String input = inputKey(table, selected);
        var reading = result(table, input);
        if (state.PENDING.containsKey(keyOf(table, input))
                || reading != null && reading.evaluationStatus() == EvaluationStatus.COMPLETE) return;

        CacheQuery old = state.CACHE_QUERIES.get(table);
        long now = clock.getAsLong();
        int attempt = 1;
        if (old != null && old.input().equals(input)) {
            if (old.attempt() >= MAX_CACHE_ATTEMPTS) return;
            long elapsed = now - old.started();
            boolean retry = switch (old.outcome()) {
                case null -> elapsed >= CACHE_QUERY_TIMEOUT_MS;
                case HIT -> elapsed >= CACHE_QUERY_TIMEOUT_MS;
                case BUSY -> elapsed >= CACHE_BUSY_RETRY_MS * old.attempt();
                case MISS, STALE_HASH, REJECTED_INPUT -> false;
            };
            if (!retry) return;
            attempt = old.attempt() + 1;
        }
        long id = ++sequence;
        state.CACHE_QUERIES.put(table, new CacheQuery(id, input, now, attempt, null));
        while (state.CACHE_QUERIES.size() > INPUT_CACHE_CAPACITY) {
            state.CACHE_QUERIES.remove(state.CACHE_QUERIES.keySet().iterator().next());
        }
        send.accept(new RequestScenarioCachePayload(id, true, Objects.requireNonNull(requestOf(table))));
        presentationChanged(table);
    }

    /**
     * 接收服务端缓存可用性答复。
     */
    public void receiveCache(SyncScenarioCachePayload payload) {
        var ref = payload.ref();
        var table = ref.address().tableId();
        var current = selection(table);
        CacheQuery query = state.CACHE_QUERIES.get(table);
        if (!ref.equals(visibleRef) || current == null || query == null
                || query.id() != payload.requestId() || expired(query.started(), CACHE_QUERY_TIMEOUT_MS)
                || !inputKey(table, current).equals(query.input())) return;
        if (!query.input().equals(payload.inputKey())
                && !(payload.inputKey().isEmpty() && switch (payload.outcome()) {
                    case BUSY, REJECTED_INPUT, STALE_HASH -> true;
                    case HIT, MISS -> false;
                })) return;
        state.CACHE_QUERIES.put(table, new CacheQuery(
                query.id(), query.input(), query.started(), query.attempt(), payload.outcome()));
        Constants.LOG.debug(Constants.LOG_TAG + "Loot probability cache reply: address={} input={} request={} outcome={}",
                ref.address(), query.input(), query.id(), payload.outcome());
        if (payload.outcome() == CacheOutcome.STALE_HASH) refreshCatalog.run();
        presentationChanged(table);
    }

    /** 构造与当前调用和已提交选择对应的共享请求选择值。 */
    public @Nullable ScenarioSelection requestOf(ResourceLocation table) {
        var ref = visibleInvocation(table);
        var selection = state.SELECTIONS.get(table);
        if (ref == null || selection == null) return null;
        var input = effectiveInput(table, selection);
        var params = input.params();
        return new ScenarioSelection(ref, input.enabledConditions(), input.disabledMods(), params.luck(),
                params.toolId(), params.toolEnchantments(), input.environment());
    }

    /** 打开当前目录中的路径，跨代次使用同一地址重新定位。 */
    public void viewInvocation(@Nullable ResourceLocation table, @Nullable LootInvocationAddress address) {
        viewInvocation(table, address, List.of());
    }

    /** 从目录默认根逐层读取当前行所表示的子调用。 */
    public void viewTreeInvocation(ResourceLocation table, List<ResourceLocation> parents) {
        List<ResourceLocation> path = new ArrayList<>(parents);
        path.add(table);
        viewInvocation(table, null, List.copyOf(path));
    }

    private void viewInvocation(@Nullable ResourceLocation table, @Nullable LootInvocationAddress address,
                                List<ResourceLocation> path) {
        if (!active) return;
        if (!Objects.equals(visibleTable, table) || !Objects.equals(requestedAddress, address)
                || !requestedTreePath.equals(path)) {
            setVisibleRef(null);
            descriptionRequest = null;
            visibleTable = table;
            requestedAddress = address;
            requestedTreePath = path;
            projectionChanged(table);
        }
        updateVisibleTable();
    }

    /** 当前页面的引用描述答复，只应用仍在等待的最新票据。 */
    public void receiveInvocation(SyncLootInvocationPayload payload) {
        var pending = descriptionRequest;
        if (!active || pending == null || pending.id() != payload.requestId()
                || !pending.ref().equals(payload.ref()) || payload.ref().generation() != generation
                || expired(pending.started(), CACHE_QUERY_TIMEOUT_MS)) return;
        descriptionRequest = null;
        var call = payload.descriptor();
        if (call == null || !call.ref().equals(payload.ref())) {
            unavailableDescriptors.add(payload.ref());
        } else {
            descriptions.put(call.ref(), call);
            while (descriptions.size() > INPUT_CACHE_CAPACITY) {
                descriptions.remove(descriptions.keySet().iterator().next());
            }
            for (var child : call.children()) child.calls().forEach(this::index);
            call.entries().entryRefs().forEach(this::index);
        }
        updateVisibleTable();
    }

    private void updateVisibleTable() {
        ResourceLocation table = visibleTable;
        if (!active || table == null) return;
        var ref = requestedTreePath.isEmpty()
                ? requestedAddress == null ? defaultInvocation(table) : rebind(requestedAddress)
                : resolveTreePath(requestedTreePath);
        if (ref == null && !requestedTreePath.isEmpty() && descriptionRequest != null) return;
        if (ref == null && requestedAddress != null && requestedAddress.kind() == LootInvocationAddress.Kind.PREVIEW) {
            ref = resolvePreviewPath(requestedAddress);
            if (ref == null && descriptionRequest != null) return;
        }
        if (ref == null || unavailableDescriptors.contains(ref)) ref = defaultInvocation(table);
        if (ref != null && unavailableDescriptors.contains(ref)) ref = Objects.requireNonNull(entries(table)).previewRef();
        if (ref == null || unavailableDescriptors.contains(ref)) {
            setVisibleRef(null);
            return;
        }
        setVisibleRef(ref);
        if (descriptor == null) {
            var found = descriptions.get(ref);
            if (found == null) {
                requestDescription(ref);
                return;
            }
            descriptor = found;
            restoreSelection(found);
            projectionChanged(table);
        }

        var choice = selection(table);
        if (choice == null) return;
        ensureCacheQuery(table);
        CacheQuery query = state.CACHE_QUERIES.get(table);
        String input = inputKey(table, choice);
        if (query != null && query.input().equals(input) && query.outcome() == CacheOutcome.MISS
                && (recoverableSelections.contains(table) || !selectionRevisions.containsKey(table))) request(table, false);
    }

    private @Nullable LootInvocationRef resolveTreePath(List<ResourceLocation> path) {
        var current = defaultInvocation(path.getFirst());
        for (int index = 1; index < path.size(); index++) {
            if (current == null || unavailableDescriptors.contains(current)) return null;
            var call = descriptions.get(current);
            if (call == null) {
                requestDescription(current);
                return null;
            }
            ResourceLocation childTable = path.get(index);
            current = call.children().stream().filter(child -> child.tableId().equals(childTable))
                    .flatMap(child -> child.calls().stream()).findFirst().orElse(null);
        }
        return current;
    }

    private @Nullable LootInvocationRef resolvePreviewPath(LootInvocationAddress address) {
        var entries = entries(address.rootTable());
        if (entries == null) return null;
        var ancestor = entries.previewRef();
        while (!ancestor.address().equals(address)) {
            if (unavailableDescriptors.contains(ancestor)) return null;
            var call = descriptions.get(ancestor);
            if (call == null) {
                requestDescription(ancestor);
                return null;
            }
            ancestor = null;
            for (var group : call.children()) {
                for (var child : group.calls()) {
                    var path = child.address().path();
                    if (path.size() <= address.path().size() && path.equals(address.path().subList(0, path.size()))) {
                        ancestor = child;
                        break;
                    }
                }
                if (ancestor != null) break;
            }
            if (ancestor == null) return null;
        }
        return ancestor;
    }

    private void requestDescription(LootInvocationRef ref) {
        long now = clock.getAsLong();
        if (descriptionRequest != null && descriptionRequest.ref().equals(ref)) {
            if (now - descriptionRequest.started() < CACHE_QUERY_TIMEOUT_MS) return;
            descriptionRequest = null;
            unavailableDescriptors.add(ref);
            projectionChanged(visibleTable);
            return;
        }
        long id = ++sequence;
        descriptionRequest = new DescriptionRequest(id, ref, now);
        send.accept(new RequestLootInvocationPayload(id, ref));
    }

    private void setVisibleRef(@Nullable LootInvocationRef ref) {
        if (Objects.equals(visibleRef, ref)) return;
        if (visibleTable != null) {
            retireInputRequests(visibleTable);
            state.SELECTIONS.remove(visibleTable);
            recoverableSelections.remove(visibleTable);
            selectionRevisions.remove(visibleTable);
            snapshots.remove(visibleTable);
            targets.remove(visibleTable);
        }
        visibleRef = ref;
        viewRevision++;
        descriptor = null;
        cancelAssist();
        projectionChanged(visibleTable);
    }

    private void retireInputRequests(ResourceLocation table) {
        state.CACHE_QUERIES.remove(table);
    }

    /**
     * 触发一次按需模拟请求。
     */
    public void request(ResourceLocation table, boolean manual) {
        if (!active) return;
        var request = requestOf(table);
        var current = selection(table);
        if (request == null || current == null) {
            return;
        }
        if (manual) recoverableSelections.add(table);
        String input = inputKey(table, current);
        Status status = calculation(table, input).status();
        if (status == Status.PENDING || status == Status.CACHED || (!manual && status == Status.FAILED)) {
            return;
        }
        ResultKey key = keyOf(table, input);
        long requestId = ++sequence;
        state.PENDING.put(key, new Pending(requestId, clock.getAsLong()));
        state.FAILURES.remove(key);
        send.accept(new RequestScenarioSimulationPayload(requestId, request));
        presentationChanged(table);
    }

    /**
     * 返回指定表和输入键的当前状态，超时使用与 tick 相同的期限。
     */
    public CalculationState calculation(ResourceLocation table, String input) {
        ResultKey key = keyOf(table, input);
        Pending start = state.PENDING.get(key);
        if (start != null) {
            return expired(start.started(), SIMULATION_TIMEOUT_MS) ? new Failed(TIMEOUT) : Status.PENDING;
        }
        var measured = result(table, input);
        if (measured != null && measured.evaluationStatus() == EvaluationStatus.COMPLETE) {
            return Status.CACHED;
        }
        String failure = state.FAILURES.get(key);
        if (failure != null) return new Failed(failure);
        CacheQuery query = state.CACHE_QUERIES.get(table);
        if (query == null || !query.input().equals(input)) return Status.UNCOMPUTED;
        boolean expired = expired(query.started(), CACHE_QUERY_TIMEOUT_MS);
        return switch (query.outcome()) {
            case null -> expired ? Status.QUERY_FAILED : Status.QUERYING;
            case HIT -> expired ? Status.QUERY_FAILED : Status.RETRIEVING;
            case MISS -> Status.UNCOMPUTED;
            case BUSY -> query.attempt() < MAX_CACHE_ATTEMPTS ? Status.QUERYING : Status.QUERY_FAILED;
            case STALE_HASH, REJECTED_INPUT -> Status.QUERY_FAILED;
        };
    }

    /**
     * 接收服务端按需模拟结果并写入本地有限缓存。
     */
    public void receive(SyncScenarioResultPayload payload) {
        var ref = payload.ref();
        var table = ref.address().tableId();
        if (!active || ref.generation() != generation || !table.equals(payload.table().id())) return;
        var key = new ResultKey(ref, payload.inputKey());
        Pending pending = state.PENDING.get(key);
        if (payload.simulation()) {
            if (pending == null || pending.id() != payload.requestId() || expired(pending.started(), SIMULATION_TIMEOUT_MS)) return;
        } else {
            var selected = selection(table);
            if (!ref.equals(visibleRef) || selected == null || !inputKey(table, selected).equals(payload.inputKey())) return;
            CacheQuery query = state.CACHE_QUERIES.get(table);
            if (query == null || query.id() != payload.requestId() || !query.input().equals(payload.inputKey())
                    || expired(query.started(), CACHE_QUERY_TIMEOUT_MS) || pending != null && pending.id() > query.id()) return;
        }
        boolean complete = payload.table().evaluationStatus() == EvaluationStatus.COMPLETE;
        ReceivedResult previous = state.RESULTS.get(key);
        if (previous != null && (previous.requestId() > payload.requestId()
                || previous.requestId() == payload.requestId()
                && (previous.table().evaluationStatus() == EvaluationStatus.COMPLETE || !complete))) return;
        state.RESULTS.put(key, new ReceivedResult(payload.requestId(), payload.table()));
        while (state.RESULTS.size() > INPUT_CACHE_CAPACITY) {
            state.RESULTS.remove(state.RESULTS.keySet().iterator().next());
        }
        if (payload.simulation() && complete) {
            state.PENDING.remove(key);
            state.FAILURES.remove(key);
        }
        projectionChanged(table);
    }

    /** 接收与当前引用、规范输入及票据匹配的拒绝回执。 */
    public void receiveRejection(ScenarioRequestRejectedPayload payload) {
        var ref = payload.ref();
        var table = ref.address().tableId();
        if (!active || ref.generation() != generation) return;
        var rejected = state.PENDING.entrySet().stream().filter(entry -> entry.getKey().ref().equals(ref)
                && entry.getValue().id() == payload.requestId()).findFirst().orElse(null);
        if (rejected == null || expired(rejected.getValue().started(), SIMULATION_TIMEOUT_MS)) return;
        var key = rejected.getKey();
        if (!payload.inputKey().isEmpty() && !key.input().equals(payload.inputKey())) return;
        state.PENDING.remove(key);
        state.FAILURES.put(key, payload.reason().name().toLowerCase(Locale.ROOT));
        if (payload.currentGeneration() != generation || payload.reason() == ScenarioRequestRejectedPayload.Reason.STALE_HASH) {
            refreshCatalog.run();
        }
        presentationChanged(table);
    }

    /** 读取当前签发调用及规范输入已经发布的测量。 */
    public @Nullable CatalogTableDto result(ResourceLocation table, String input) {
        var ref = visibleInvocation(table);
        if (ref == null) return null;
        var found = state.RESULTS.get(new ResultKey(ref, input));
        return found == null ? null : found.table();
    }

    /** 当前页只展示该调用的测量，目录静态候选用于计算前的未知占位。 */
    public Map<ResourceLocation, TableDefinition> overlay(Map<ResourceLocation, TableDefinition> base) {
        ResourceLocation id = visibleTable;
        if (id == null || !base.containsKey(id)) return base;
        if (projection == null) {
            var choice = selection(id);
            CatalogTableDto measured = choice == null ? null : result(id, inputKey(id, choice));
            var table = measured == null ? Objects.requireNonNull(table(id)) : measured;
            if (measured == null && descriptor != null) table = table.visibleCalls(descriptor);
            var reading = table.toTableDefinition();
            if (measured == null) reading = reading.withEvaluationStatus(EvaluationStatus.PENDING, UnknownReason.NOT_SIMULATED);
            projection = choice == null ? reading
                    : CatalogDisplayDerivation.excludeSources(reading, Objects.requireNonNull(descriptor).branches(),
                    choice.disabledMods());
        }
        Map<ResourceLocation, TableDefinition> output = new LinkedHashMap<>(base);
        output.put(id, projection);
        return output;
    }

    /**
     * 请求服务端读取玩家当前自身状态并自动填入可勾选条件与装备参数。
     */
    public void requestPlayerProbe(ResourceLocation table) {
        requestAssist(table, new SimulationAssistTarget(SimulationAssistTarget.Kind.PLAYER_STATE, ""));
    }

    /**
     * 发起辅助推荐或状态读取请求。
     */
    public void requestAssist(ResourceLocation table, SimulationAssistTarget target) {
        if (!active) return;
        var request = requestOf(table);
        var selection = selection(table);
        if (request == null || selection == null) {
            return;
        }
        state.assistId = ++sequence;
        state.assistTarget = target;
        state.assistDraft = draft(table, selection.conditions(), selection.params());
        state.assistTable = table;
        state.assistInput = inputKey(table, selection);
        state.assistStarted = clock.getAsLong();
        state.assist = null;
        state.notes = List.of(text("assist_pending"));
        state.notesTable = table;
        send.accept(new RequestSimulationAssistPayload(state.assistId, target, request));
        presentationChanged(table);
    }

    /**
     * 接收服务端辅助/状态读取答复。
     */
    public void receiveAssist(SyncSimulationAssistPayload payload) {
        var p = payload.selection();
        var table = p.ref().address().tableId();
        var current = requestOf(table);
        var selection = selection(table);
        if (!active || !assistPending() || expired(state.assistStarted, ASSIST_TIMEOUT_MS)
                || payload.requestId() != state.assistId || !payload.target().equals(state.assistTarget)
                || current == null || selection == null
                || !current.ref().equals(p.ref())
                || !state.assistInput.equals(inputKey(table, selection))) {
            return;
        }
        if (payload.found() && !validAssist(payload)) {
            cancelAssist();
            state.notes = List.of(text("assist_invalid"));
            state.notesTable = table;
            presentationChanged(table);
            return;
        }
        state.notes = payload.notes();
        state.notesTable = table;
        state.assist = payload;
        state.assistStarted = 0;
        if (payload.recommendation() && payload.found()) {
            var merged = mergeAssist(p);
            state.recommendationDraft = Objects.requireNonNull(state.assistDraft).withInput(merged);
            var effective = effectiveInput(table, new SimulationPreferenceStore.Selection(merged));
            var preview = new ScenarioSelection(p.ref(), effective.enabledConditions(),
                    effective.disabledMods(), p.luck(), p.toolId(), p.toolEnchantments(), effective.environment());
            state.assist = new SyncSimulationAssistPayload(payload.requestId(), payload.target(), true, preview,
                    payload.outcome(), payload.witness(), payload.notes());
        }
        if (!payload.recommendation() && payload.found()) {
            List<Component> savedNotes = payload.notes().isEmpty()
                    ? List.of(text("probe_done")) : payload.notes();
            apply(payload);
            state.notes = savedNotes;
            state.notesTable = table;
        }
        presentationChanged(table);
    }

    private boolean validAssist(SyncSimulationAssistPayload payload) {
        var p = payload.selection();
        var dto = descriptor(p.ref().address().tableId());
        ScenarioParams params = new ScenarioParams(p.luck(), p.toolId(), p.toolEnchantments());
        if (dto == null || dto.options() == null
                || dto.options().resolve(p.enabledConditions(), p.disabledMods(), params, p.environment()).isEmpty()) return false;
        if (!payload.recommendation()) return payload.witness() == null;
        Witness witness = payload.witness();
        if (witness == null || witness.pathId().isBlank()
                || payload.outcome() != Outcome.FOUND) return false;
        ScenarioBranch branch = dto.branches().stream().filter(value -> value.reference().equals(witness.branchReference())).findFirst().orElse(null);
        if (branch == null) return false;
        return switch (payload.target().kind()) {
            case ITEM -> payload.target().value().equals(witness.itemSignature());
            case CHILD_TABLE ->
                    witness.targetKind().equals("table") && payload.target().value().equals(witness.target());
            case BRANCH -> branch.recommendable() && payload.target().value().equals(witness.branchReference())
                    && branch.kind().equals(witness.targetKind()) && branch.target().equals(witness.target());
            case PLAYER_STATE -> false;
        };
    }

    /**
     * 返回已验证的同代路径归属，供预览显示实际目标与路径。
     */
    public @Nullable Witness recommendationWitness(ResourceLocation table) {
        return hasRecommendation(table) ? Objects.requireNonNull(state.assist).witness() : null;
    }

    public boolean hasRecommendation(ResourceLocation table) {
        var current = requestOf(table);
        var selection = selection(table);
        return state.assist != null && state.assist.recommendation() && state.assist.found()
                && current != null && selection != null
                && Objects.requireNonNull(state.assist).selection().ref().equals(current.ref())
                && state.assistInput.equals(inputKey(table, selection));
    }

    public @Nullable ScenarioSelection recommendation(ResourceLocation table) {
        return hasRecommendation(table) ? Objects.requireNonNull(state.assist).selection() : null;
    }

    public boolean assistPending() {
        return state.assistStarted != 0;
    }

    private boolean expired(long started, long timeout) {
        return clock.getAsLong() - started >= timeout;
    }

    /**
     * 客户端 tick 驱动超时清理。
     */
    public void tick() {
        long now = clock.getAsLong();
        state.PENDING.entrySet().removeIf(entry -> {
            if (now - entry.getValue().started() < SIMULATION_TIMEOUT_MS) {
                return false;
            }
            state.FAILURES.put(entry.getKey(), TIMEOUT);
            presentationChanged(entry.getKey().ref().address().tableId());
            return true;
        });
        while (state.FAILURES.size() > INPUT_CACHE_CAPACITY) {
            state.FAILURES.remove(state.FAILURES.keySet().iterator().next());
        }
        if (assistPending() && now - state.assistStarted >= ASSIST_TIMEOUT_MS) {
            ResourceLocation table = state.assistTable;
            cancelAssist();
            state.notes = List.of(text("assist_timeout"));
            state.notesTable = table;
            presentationChanged(table);
        }
        updateVisibleTable();
    }

    /**
     * 基于推荐请求时捕获的草稿版本应用见证输入。
     */
    public CommitResult applyRecommendation(ResourceLocation table) {
        if (!hasRecommendation(table)) return new CommitResult(false, text("assist_stale"));
        return applyDraft(Objects.requireNonNull(state.recommendationDraft));
    }

    private void apply(SyncSimulationAssistPayload payload) {
        var p = payload.selection();
        applyDraft(Objects.requireNonNull(state.assistDraft).withInput(mergeAssist(p)));
    }

    private SimulationInput mergeAssist(ScenarioSelection response) {
        var original = Objects.requireNonNull(state.assistDraft).input();
        Set<String> conditions = new LinkedHashSet<>(response.enabledConditions());
        var structure = Objects.requireNonNull(descriptor(response.ref().address().tableId()));
        var options = Objects.requireNonNull(structure.options());
        var params = new ScenarioParams(response.luck(), response.toolId(), response.toolEnchantments());
        for (ConditionOption option : options.conditions()) {
            if ((!option.active(response.disabledMods())
                    || !option.inverted() && option.condition().semantics() instanceof Controlled controlled
                    && Boolean.TRUE.equals(controlled.outcome(false, false))
                    && !conditions.contains(ConditionOption.oppositeId(option.id())))
                    && original.enabledConditions().contains(option.id())) {
                conditions.add(option.id());
            }
        }
        var witness = Objects.requireNonNull(state.assist).witness();
        if (witness == null) return new SimulationInput(List.copyOf(conditions), response.disabledMods(), params, response.environment());

        Set<String> restored = new LinkedHashSet<>(conditions);
        for (ConditionOption option : options.conditions()) {
            if (!option.active(original.disabledMods()) && option.active(response.disabledMods())
                    && original.enabledConditions().contains(option.id())
                    && !restored.contains(ConditionOption.oppositeId(option.id()))) restored.add(option.id());
        }
        if (!restored.equals(conditions)) {
            var branch = structure.branches().stream()
                    .filter(value -> value.reference().equals(witness.branchReference())).findFirst().orElseThrow();
            var candidate = options.resolve(List.copyOf(restored), response.disabledMods(), params, response.environment());
            if (candidate.isPresent() && ScenarioConditionEvaluator.evaluateBranch(
                    branch, candidate.get(), options.worldSelection(candidate.get())).truth() == ConditionTree.Truth.TRUE) {
                conditions = restored;
            }
        }
        return new SimulationInput(List.copyOf(conditions), response.disabledMods(), params, response.environment());
    }

    public List<Component> notes() {
        return state.notes;
    }

    /**
     * 返回属于指定表的最新提示消息。
     */
    public List<Component> notesFor(ResourceLocation table) {
        return table.equals(state.notesTable) ? state.notes : List.of();
    }

    /**
     * 清除当前提示条。
     */
    public void clearNotes() {
        ResourceLocation table = state.notesTable;
        state.notes = List.of();
        state.notesTable = null;
        presentationChanged(table);
    }

    public void cancelAssist() {
        ResourceLocation table = state.notesTable;
        state.assistId = ++sequence;
        state.assist = null;
        state.assistTarget = null;
        state.assistDraft = null;
        state.recommendationDraft = null;
        state.assistStarted = 0;
        state.assistTable = null;
        state.assistInput = "";
        state.notes = List.of();
        state.notesTable = null;
        presentationChanged(table);
    }

    public static Component text(String key, Object... args) {
        return Component.translatable("screen.unsuspiciousblock.archaeology_journal.simulation." + key, args);
    }

    public void clear() {
        state = new State();
        visibleTable = null;
        state.assistId = ++sequence;
        projection = null;
        visibleRef = null;
        requestedAddress = null;
        requestedTreePath = List.of();
        descriptionRequest = null;
        descriptor = null;
        unavailableDescriptors.clear();
        catalogRefs.clear();
        descriptions.clear();
        generation = 0;
        snapshots.clear();
        targets.clear();
        presentationRevisions.clear();
        selectionRevisions.clear();
        recoverableSelections.clear();
        projectionRevision++;
    }
}
