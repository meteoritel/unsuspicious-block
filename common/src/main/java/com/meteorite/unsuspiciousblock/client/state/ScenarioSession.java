package com.meteorite.unsuspiciousblock.client.state;

import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload.Calculate;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload.Watch;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestPersonalScenarioPayload.Close;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncPersonalScenarioPayload;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.client.ui.support.ArchaeologyJournalClientState;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalClientConnection;
import com.meteorite.unsuspiciousblock.client.ui.support.JournalTransferAssembly;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogIndexData.ItemSummary;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootOriginKind;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioMeasurementDelta;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.TableDetailData;
import com.meteorite.unsuspiciousblock.core.network.payload.c2s.RequestTableDetailPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.SyncTableDetailPayload;
import com.meteorite.unsuspiciousblock.core.network.journal.JournalWireCompression;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Cancel;
import com.meteorite.unsuspiciousblock.core.network.payload.s2c.JournalTransferPayload.Stream;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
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
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RecommendationSolver.Outcome;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationAssistTarget;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGrid;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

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
    private static final int DETAIL_CACHE_CAPACITY = 32;
    private static final String TIMEOUT = "timeout";
    private static final SimulationAssistTarget PLAYER_STATE = new SimulationAssistTarget(
            SimulationAssistTarget.Kind.PLAYER_STATE, "");

    /** 结果状态及两处场景页面共用的计算按钮规则。 */
    public enum Status implements CalculationState {
        UNCOMPUTED, PENDING, CACHED, FAILED, QUERYING, RETRIEVING, QUERY_FAILED;

        @Override
        public Status status() { return this; }

        /** 语言键对应的状态标识。 */
        public String key() { return name().toLowerCase(Locale.ROOT); }

        /** 顶栏、场景页和工作台共享同一动作或等待状态。 */
        public String actionKey() {
            return switch (this) {
                case CACHED -> "view_drops_ready";
                case UNCOMPUTED -> "calculate";
                case FAILED -> "retry";
                case QUERY_FAILED -> "calculate_direct";
                default -> "results.status." + key();
            };
        }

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

    private record ReceivedResult(long requestId, ScenarioMeasurementDelta delta) {
    }

    private record ResultKey(LootInvocationRef ref, String input) {
    }

    private record DescriptionRequest(long id, LootInvocationRef ref, long started, boolean openScenario, boolean retried) {
    }

    private record DraftProbe(long id, Draft draft, long started, Consumer<DraftProbeResult> complete) {
    }

    private State state = new State();
    private @Nullable LootInvocationRef visibleRef;
    private long personalSubscription;
    private @Nullable SyncPersonalScenarioPayload personal;
    private boolean showingPersonal;
    private @Nullable Pending personalPending;
    private @Nullable ScenarioMeasurementDelta personalReading;
    private @Nullable Failed personalFailure;
    private @Nullable LootInvocationAddress requestedAddress;
    private List<ResourceLocation> requestedTreePath = List.of();
    private long viewRevision;
    private @Nullable DescriptionRequest descriptionRequest;
    private final JournalTransferAssembly invocationAssembly = new JournalTransferAssembly();
    private final List<CustomPacketPayload> earlyInvocationOutcomes = new ArrayList<>(2);
    private @Nullable Descriptor descriptor;
    private final Set<LootInvocationRef> unavailableDescriptors = new LinkedHashSet<>();
    private final Map<LootInvocationAddress, LootInvocationRef> catalogRefs = new HashMap<>();
    private final Map<LootInvocationRef, Descriptor> descriptions = new LinkedHashMap<>();
    private long generation;
    private boolean catalogPending;
    private @Nullable ResourceLocation visibleTable;
    private @Nullable DetailLookup detailLookup;
    private @Nullable DetailRequest detailRequest;
    private final JournalTransferAssembly detailAssembly = new JournalTransferAssembly();
    private @Nullable ResourceLocation unavailableDetail;

    private record DetailRequest(long ticket, ResourceLocation table, String hash, long started, boolean retried) {}

    private record DetailLookup(ResourceLocation table, String hash, CompletableFuture<@Nullable TableDetailData> result) {}

    /** 区分待交付与终态，以便右页保留阅读目标和分页。 */
    public enum DetailStatus { NONE, LOADING, READY, UNAVAILABLE }

    private static final class State {
        private final LinkedHashMap<ResourceLocation, TableDetailData> DETAILS = new LinkedHashMap<>(16, 0.75F, true);
        private final Map<ResourceLocation, SimulationPreferenceStore.Selection> SELECTIONS = new HashMap<>();
        private final LinkedHashMap<ResultKey, ReceivedResult> RESULTS = new LinkedHashMap<>(16, 0.75F, true);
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
        private @Nullable DraftProbe draftProbe;
        private List<Component> notes = List.of();
        @Nullable
        private ResourceLocation notesTable;
    }

    private long projectionRevision;
    private final Map<ResourceLocation, Long> presentationRevisions = new HashMap<>();
    private @Nullable TableDefinition projection;
    private @Nullable ScenarioMeasurementDelta indexedMeasurement;
    private @Nullable RuntimeCandidates runtimeCandidates;
    private long indexedProjectionRevision = -1;
    private final Map<ResourceLocation, Map<String, ScenarioTableSnapshot.Target>> targets = new HashMap<>();
    private @Nullable ScenarioTableSnapshot snapshot;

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
    public @Nullable ScenarioTableSnapshot snapshot(@Nullable ResourceLocation table) {
        if (table == null) return null;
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
        var detail = state.DETAILS.get(table);
        if (detail == null) return null;
        var resolved = call.options().resolve(choice.conditions(), choice.disabledMods(), choice.params(), choice.environment());
        if (resolved.isEmpty()) return null;
        String input = resolved.get().key();
        CalculationState calculation = calculation(table, input);
        long version = presentationRevisions.getOrDefault(table, 0L);
        var old = snapshot;
        if (old != null && old.detail() == detail && old.descriptor() == call && old.choice().equals(choice)
                && old.revision() == version && old.calculation().equals(calculation)) return old;
        var snapshot = new ScenarioTableSnapshot(detail, call, choice, result(table, input), input, calculation,
                notesFor(table), table.equals(state.assistTable) && assistPending(),
                recommendation(table), targets.getOrDefault(table, Map.of()), version);
        if (choice.equals(selection(table))) this.snapshot = snapshot;
        return snapshot;
    }

    private static long sequence;

    private final Consumer<CustomPacketPayload> send;
    private final LongSupplier clock;
    private final Runnable refreshCatalog;
    private final Supplier<RegistryAccess> registries;

    /** 提供场景条件构造完整工具栈所需的同步注册表。 */
    public @Nullable RegistryAccess conditionRegistries() {
        return registries.get();
    }

    private final long identity = ++sequence;
    private boolean active = true;
    private final Map<ResourceLocation, Long> selectionRevisions = new HashMap<>();
    private final Set<ResourceLocation> recoverableSelections = new LinkedHashSet<>();

    /**
     * 连接负责提供发送入口与毫秒时钟，退役时停止提交动作。
     */
    public ScenarioSession(Consumer<CustomPacketPayload> send, LongSupplier clock, Runnable refreshCatalog,
                           Supplier<RegistryAccess> registries) {
        this.send = send;
        this.clock = clock;
        this.refreshCatalog = refreshCatalog;
        this.registries = registries;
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
        var restored = call.options().restore(saved.input());
        return restored == null ? base : base.withInput(restored.selection());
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

    private @Nullable Component draftVersionError(Draft draft) {
        if (!active || draft.session() != identity) return text("draft.connection_changed");
        var call = descriptor(draft.table());
        if (call == null || call.options() == null) return text("draft.unavailable");
        if (!call.ref().equals(draft.ref()) || viewRevision != draft.viewRevision()) return text("draft.content_changed");
        if (selectionRevisions.getOrDefault(draft.table(), 0L) != draft.selectionRevision())
            return text("draft.selection_changed");
        return null;
    }

    private CommitResult commit(Draft draft) {
        Component versionError = draftVersionError(draft);
        if (versionError != null) return new CommitResult(false, versionError);
        var call = Objects.requireNonNull(descriptor(draft.table()));
        var options = signedOptions(draft.table());
        if (options.worldConflict(draft.input().enabledConditions(), draft.input().disabledMods(),
                draft.input().environment()))
            return new CommitResult(false, text("scope.location_conflict"));
        var canonical = options.resolve(draft.input().enabledConditions(), draft.input().disabledMods(),
                draft.input().params(), draft.input().environment());
        if (canonical.isEmpty()) return new CommitResult(false, text("failure.rejected_input"));
        var choice = new SimulationPreferenceStore.Selection(draft.input());
        var previous = state.SELECTIONS.get(draft.table());
        if (!choice.equals(previous)) {
            if (previous == null || !canonical.get().key().equals(inputKey(draft.table(), previous))) {
                retireInputRequests(draft.table());
                closePersonal();
            }
            state.SELECTIONS.put(draft.table(), choice);
            watchPersonal();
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
        if (result.applied()) {
            if (descriptor != null && descriptor.revalidate()) {
                request(draft.table(), true);
            } else {
                ensureCacheQuery(draft.table());
            }
        }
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

    /** 查询当前版本草稿的计算状态，供编辑器选择应用动作。 */
    public CalculationState draftCalculation(Draft draft) {
        if (draftVersionError(draft) != null) return Status.UNCOMPUTED;
        var input = draft.input();
        return signedOptions(draft.table()).resolve(
                        input.enabledConditions(), input.disabledMods(), input.params(), input.environment())
                .map(resolved -> calculation(draft.table(), resolved.key()))
                .orElse(Status.UNCOMPUTED);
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
    public @Nullable TableDefinition table(ResourceLocation id) {
        var detail = state.DETAILS.get(id);
        return detail == null ? null : detail.definition();
    }

    /** 右页等待该表的静态详情，概率测量拥有独立生命周期。 */
    public DetailStatus detailStatus(ResourceLocation table) {
        if (!table.equals(visibleTable) || !ArchaeologyJournalClientState.catalogTables().containsKey(table)
                || !ArchaeologyJournalClientState.canReadTableDetail(table)) return DetailStatus.NONE;
        if (state.DETAILS.containsKey(table)) return DetailStatus.READY;
        if (table.equals(unavailableDetail)) return DetailStatus.UNAVAILABLE;
        return DetailStatus.LOADING;
    }

    /** 当前表的目录签发入口。 */
    public @Nullable LootInvocationCatalog.Entries entries(ResourceLocation table) {
        var current = descriptor(table);
        if (current != null) return current.entries();
        var dto = ArchaeologyJournalClientState.catalogTables().get(table);
        return dto == null ? null : dto.invocations(generation);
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
        var known = catalogRefs.get(address);
        if (known != null) return known;
        var summary = ArchaeologyJournalClientState.catalogTables().get(address.tableId());
        if (summary == null) return null;
        var initial = summary.invocations(generation);
        if (initial.previewRef().address().equals(address)) return initial.previewRef();
        var defaultRef = Objects.requireNonNull(initial.defaultRef());
        return defaultRef.address().equals(address) ? defaultRef : null;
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

    /** 新公告一到就退役旧票据，目录查询完成后再恢复当前阅读地址。 */
    public void awaitCatalog() {
        closePersonal();
        catalogPending = true;
        cancelDetail();
        cancelDescription();
    }

    /** 每代目录重新签发页面地址，并按当代详情摘要恢复当前表。 */
    public void catalog(long nextGeneration) {
        if (catalogPending || generation != nextGeneration) {
            generation = nextGeneration;
            state.DETAILS.clear();
            snapshot = null;
            cancelDetail();
            unavailableDetail = null;
            state.RESULTS.clear();
            state.FAILURES.clear();
            state.PENDING.clear();
            catalogRefs.clear();
            descriptions.clear();
            unavailableDescriptors.clear();
            setVisibleRef(null);
            cancelDescription();
        }
        catalogPending = false;
        projectionChanged(visibleTable);
        updateVisibleTable();
    }

    /** 子表解锁变化后刷新受影响入口的玩家可读结果。 */
    public void progressVisibilityChanged(Set<ResourceLocation> changed) {
        if (!active || changed.isEmpty()) return;
        var hosts = new HashSet<>(changed);
        for (var table : ArchaeologyJournalClientState.catalogTables().values()) {
            if (!Collections.disjoint(table.childTables(), changed)) hosts.add(table.id());
        }
        descriptions.keySet().removeIf(ref -> hosts.contains(ref.address().tableId()));
        unavailableDescriptors.removeIf(ref -> hosts.contains(ref.address().tableId()));
        state.RESULTS.keySet().removeIf(key -> hosts.contains(key.ref().address().tableId()));
        state.PENDING.keySet().removeIf(key -> hosts.contains(key.ref().address().tableId()));
        state.FAILURES.keySet().removeIf(key -> hosts.contains(key.ref().address().tableId()));
        state.CACHE_QUERIES.keySet().removeAll(hosts);
        if (descriptionRequest != null && hosts.contains(descriptionRequest.ref().address().tableId())) {
            cancelDescription();
        }
        if (hosts.contains(visibleTable)) {
            unavailableDetail = null;
            // 已提交输入依赖签发描述，刷新期间一起退役，再按原地址恢复选择。
            setVisibleRef(null);
        }
        for (var table : changed) {
            if (ArchaeologyJournalClientState.canReadTableDetail(table)) continue;
            state.DETAILS.remove(table);
            if (table.equals(visibleTable)) {
                cancelDetail();
                projectionChanged(table);
            }
        }
        updateVisibleTable();
    }

    private void index(LootInvocationRef ref) {
        catalogRefs.put(ref.address(), ref);
    }

    private @Nullable SimulationInput restoreSelection(Descriptor call) {
        var options = call.options();
        if (options == null) return null;
        var address = call.ref().address();
        var saved = SimulationPreferenceStore.get(address);
        var restored = options.restore(saved == null ? null : saved.input());
        if (restored == null) return null;
        var choice = new SimulationPreferenceStore.Selection(restored.selection());
        if (saved != null) {
            if (saved.equals(choice)) recoverableSelections.add(address.tableId());
            else SimulationPreferenceStore.put(address, choice);
        }
        state.SELECTIONS.put(address.tableId(), choice);
        return restored.input();
    }

    /** 当代目录优先提供可见实际入口，缺失时提供表内预览。 */
    public @Nullable LootInvocationRef defaultInvocation(ResourceLocation table) {
        var entries = entries(table);
        if (entries == null) return null;
        return entries.defaultRef() == null ? entries.previewRef() : entries.defaultRef();
    }

    /**
     * 基于当前版本更新选择并查询缓存；独立草稿通过 {@link #applyDraft(Draft)} 获取提交结果。
     */
    public void select(ResourceLocation table, List<String> conditions, ScenarioParams params) {
        applyDraft(draft(table, conditions, params));
    }

    /** 循环切换单条条件，并在地点冲突可消解时替换冲突地点。 */
    public void toggleCondition(ResourceLocation table, String conditionId) {
        editCondition(table, conditionId, true, null);
    }

    /** 撤销指定条件的显式选择，使其回到签发的默认状态。 */
    public void resetCondition(ResourceLocation table, String conditionId) {
        setCondition(table, conditionId, null);
    }

    /** 设置正向条件的目标真值，传入 {@code null} 时撤销显式选择。 */
    public void setCondition(ResourceLocation table, String conditionId, @Nullable Boolean value) {
        editCondition(table, conditionId, false, value);
    }

    private void editCondition(ResourceLocation table, String conditionId, boolean cycle, @Nullable Boolean value) {
        var current = selection(table);
        if (current == null) return;
        var options = signedOptions(table);
        for (ConditionOption option : options.conditions()) {
            if (option.inverted() || !option.id().equals(conditionId)) continue;
            var change = cycle
                    ? options.cycleConditionChange(option, current.conditions(), current.disabledMods(), current.environment())
                    : options.setCondition(option, current.conditions(), current.disabledMods(), current.environment(), value);
            if (change == null || change.enabled().size() == current.conditions().size()
                    && change.enabled().containsAll(current.conditions())) return;
            var environment = options.conditionEnvironment(option, current.environment());
            applyDraft(draft(table, new SimulationInput(List.copyOf(change.enabled()), current.disabledMods(),
                    current.params(), environment)));
            return;
        }
    }

    /** 选择已签发的单选组成员，并查询该具体场景的缓存。 */
    public void selectGroup(ResourceLocation table, String groupId, String optionId) {
        var current = selection(table);
        if (current == null) return;
        signedOptions(table).selectGroup(current.input(), groupId, optionId)
                .ifPresent(input -> applyDraft(draft(table, input)));
    }

    /** 按有限的 {@code delta} 增减当前幸运，裁剪至幸运范围后查询对应缓存。 */
    public void adjustLuck(ResourceLocation table, float delta) {
        var current = selection(table);
        if (current == null) return;
        var params = current.params();
        float luck = (float) Math.clamp(params.luck() + (double) delta, LuckGrid.MIN_LUCK, LuckGrid.MAX_LUCK);
        var next = new ScenarioParams(luck, params.toolId(), params.toolEnchantments());
        if (!next.equals(params)) applyDraft(draft(table, current.conditions(), next));
    }

    /** 切换计算地点口径，自然生成地以表签发的预设接管地点范围。 */
    public void selectEnvironment(ResourceLocation table, Environment environment) {
        var current = selection(table);
        if (current == null || current.environment() == environment) return;
        var next = draft(table, signedOptions(table).withEnvironment(current.input(), environment));
        if (environment == Environment.NATURAL) applyDraftAndSimulate(next);
        else applyDraft(next);
    }

    /** 切换单个模组是否参与计算，并移除随之停用的单选组选择。 */
    public void toggleMod(ResourceLocation table, String mod) {
        var current = selection(table);
        if (current == null) return;
        var options = signedOptions(table);
        Set<String> next = new LinkedHashSet<>(current.disabledMods());
        if (!next.add(mod)) next.remove(mod);
        var edited = new SimulationInput(current.conditions(), List.copyOf(next), current.params(), current.environment());
        applyDraft(draft(table, withoutInactiveGroupSelections(options, edited)));
    }

    /** 模组开关变更后，清除已停用单选组的显式选项，重新启用时由组默认值接管。 */
    public static SimulationInput withoutInactiveGroupSelections(SimulationOptions options, SimulationInput input) {
        var enabled = new LinkedHashSet<>(input.enabledConditions());
        for (var group : options.groups()) {
            if (group.active(input.disabledMods(), input.enabledConditions())) continue;
            group.options().forEach(option -> enabled.remove(option.id()));
        }
        return enabled.size() == input.enabledConditions().size() ? input
                : new SimulationInput(List.copyOf(enabled), input.disabledMods(), input.params(), input.environment());
    }

    /** 恢复当前表的默认场景条件与全部模组视角（保留工具、幸运与附魔参数）。 */
    public void resetControls(ResourceLocation table) {
        var current = selection(table);
        if (current == null) return;
        applyDraft(draft(table, signedOptions(table).defaultInput(current.params())));
    }

    private void ensureCacheQuery(ResourceLocation table) {
        var selected = selection(table);
        if (!active || selected == null) return;
        String input = inputKey(table, selected);
        if (showingPersonal) return;
        var reading = result(table, input);
        if (state.FAILURES.containsKey(keyOf(table, input)) || state.PENDING.containsKey(keyOf(table, input))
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
        return new ScenarioSelection(ref, input);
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
            cancelDescription();
            if (!Objects.equals(visibleTable, table)) {
                cancelDetail();
                unavailableDetail = null;
            }
            visibleTable = table;
            requestedAddress = address;
            requestedTreePath = path;
            projectionChanged(table);
        }
        updateVisibleTable();
    }

    /** 两种交付路径都以同一票据提交调用说明，早到的测量等待说明完成。 */
    public void receiveInvocationTransfer(JournalTransferPayload piece, RegistryAccess registries) {
        var pending = descriptionRequest;
        if (pending == null || pending.id() != piece.ticket() || piece.revision() != generation) return;
        if (piece.total() == 0) {
            failDescription(pending);
            return;
        }
        SyncLootInvocationPayload.Reply reply;
        try {
            byte[] wire = invocationAssembly.accept(piece, clock.getAsLong());
            if (wire == null) return;
            reply = SyncLootInvocationPayload.decode(wire, registries);
            if (!pending.ref().equals(reply.ref())) throw new DecoderException("Archaeology invocation reference mismatch");
        } catch (RuntimeException exception) {
            Constants.LOG.warn("{}Failed to decode archaeology invocation: ref={} ticket={}",
                    Constants.LOG_TAG, pending.ref(), pending.id(), exception);
            recoverDescription(pending);
            return;
        }
        if (reply.descriptor() == null) {
            failDescription(pending);
            return;
        }
        descriptionRequest = null;
        var outcomes = List.copyOf(earlyInvocationOutcomes);
        earlyInvocationOutcomes.clear();
        var call = reply.descriptor();
        descriptions.put(call.ref(), call);
        while (descriptions.size() > INPUT_CACHE_CAPACITY) {
            descriptions.remove(descriptions.keySet().iterator().next());
        }
        for (var child : call.children()) child.calls().forEach(this::index);
        call.entries().entryRefs().forEach(this::index);
        if (call.ref().equals(visibleRef)) {
            var input = activateDescriptor(call);
            String accepted = reply.inputKey();
            if (accepted != null && input != null && accepted.equals(input.key())) {
                beginMeasurement(new ResultKey(call.ref(), accepted), pending.id());
                for (var outcome : outcomes) {
                    if (outcome instanceof SyncScenarioResultPayload result) receive(result);
                    else if (outcome instanceof ScenarioRequestRejectedPayload rejection) receiveRejection(rejection);
                }
            }
        }
        updateVisibleTable();
    }

    private @Nullable SimulationInput activateDescriptor(Descriptor call) {
        descriptor = call;
        var input = restoreSelection(call);
        watchPersonal();
        projectionChanged(call.ref().address().tableId());
        return input;
    }

    private void updateVisibleTable() {
        ResourceLocation table = visibleTable;
        if (!active || catalogPending || table == null) return;
        requestDetail(table);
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
                requestDescription(ref, true);
                return;
            }
            activateDescriptor(found);
        }

        if (recoverableSelections.contains(table) || !selectionRevisions.containsKey(table)) {
            request(table, false);
        } else {
            ensureCacheQuery(table);
        }
    }

    private void requestDetail(ResourceLocation id) {
        var summary = ArchaeologyJournalClientState.catalogTables().get(id);
        if (summary == null || !ArchaeologyJournalClientState.canReadTableDetail(id)
                || state.DETAILS.containsKey(id) || id.equals(unavailableDetail)
                || detailLookup != null || detailRequest != null) return;
        String hash = summary.detailHash();
        detailLookup = new DetailLookup(id, hash, JournalClientConnection.contentCache().readDetail(id, hash, registries.get()));
    }

    private void applyDetailLookup() {
        var lookup = detailLookup;
        if (lookup == null || !lookup.result().isDone()) return;
        detailLookup = null;
        var detail = lookup.result().getNow(null);
        if (detail == null) {
            startDetail(lookup.table(), lookup.hash(), false);
        } else {
            if (Constants.LOOT_PROFILE_ENABLED) {
                Constants.LOG.info("{}Archaeology table detail disk cache hit: table={} generation={} sha256={}",
                        Constants.LOG_TAG, lookup.table(), generation, lookup.hash());
            }
            commitDetail(lookup.table(), detail);
        }
    }

    private void startDetail(ResourceLocation table, String hash, boolean retried) {
        long ticket = ++sequence;
        detailRequest = new DetailRequest(ticket, table, hash, clock.getAsLong(), retried);
        send.accept(new RequestTableDetailPayload(ticket, generation, table, hash));
    }

    /** 详情只有在同代票据、索引摘要和表身份匹配后才进入本连接的内存。 */
    public void receiveDetailTransfer(JournalTransferPayload piece, RegistryAccess registries) {
        var request = detailRequest;
        if (request == null || request.ticket() != piece.ticket() || piece.revision() != generation) return;
        var id = request.table();
        if (piece.total() == 0) {
            failDetail(request);
            return;
        }
        byte[] wire;
        TableDetailData detail;
        try {
            wire = detailAssembly.accept(piece, clock.getAsLong());
            if (wire == null) return;
            byte[] body = JournalWireCompression.decode(wire, piece.kind().maxBytes());
            detail = SyncTableDetailPayload.decodeCanonical(body, id, request.hash(), registries);
        } catch (RuntimeException exception) {
            Constants.LOG.warn("{}Failed to decode archaeology table detail: table={} generation={} ticket={}",
                    Constants.LOG_TAG, id, generation, request.ticket(), exception);
            recoverDetail(request);
            return;
        }
        detailRequest = null;
        commitDetail(id, detail);
        JournalClientConnection.contentCache().storeDetail(request.hash(), wire);
    }

    private void commitDetail(ResourceLocation id, TableDetailData detail) {
        state.DETAILS.put(id, detail);
        if (state.DETAILS.size() > DETAIL_CACHE_CAPACITY) state.DETAILS.pollFirstEntry();
        projectionChanged(id);
    }

    private void recoverDetail(DetailRequest request) {
        if (request.retried()) {
            failDetail(request);
            return;
        }
        detailAssembly.clear();
        startDetail(request.table(), request.hash(), true);
    }

    private void failDetail(DetailRequest request) {
        cancelDetail();
        unavailableDetail = request.table();
        projectionChanged(request.table());
    }

    private void cancelDetail() {
        cancelDetailLookup();
        if (detailRequest != null) send.accept(new Cancel(Stream.DETAIL, detailRequest.ticket()));
        detailAssembly.clear();
        detailRequest = null;
    }

    private void cancelDetailLookup() {
        if (detailLookup != null) {
            detailLookup.result().cancel(false);
            detailLookup = null;
        }
    }

    private @Nullable LootInvocationRef resolveTreePath(List<ResourceLocation> path) {
        var current = defaultInvocation(path.getFirst());
        for (int index = 1; index < path.size(); index++) {
            if (current == null || unavailableDescriptors.contains(current)) return null;
            var call = descriptions.get(current);
            if (call == null) {
                requestDescription(current, false);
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
                requestDescription(ancestor, false);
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

    private void requestDescription(LootInvocationRef ref, boolean openScenario) {
        if (descriptionRequest != null && descriptionRequest.ref().equals(ref)) return;
        cancelDescription();
        startDescription(ref, openScenario, false);
    }

    private void startDescription(LootInvocationRef ref, boolean openScenario, boolean retried) {
        long id = ++sequence;
        descriptionRequest = new DescriptionRequest(id, ref, clock.getAsLong(), openScenario, retried);
        if (openScenario) {
            var saved = SimulationPreferenceStore.get(ref.address());
            send.accept(RequestLootInvocationPayload.open(id, ref,
                    saved == null ? null : new ScenarioSelection(ref, saved.input())));
            return;
        }
        send.accept(new RequestLootInvocationPayload(id, ref, null));
    }

    private void recoverDescription(DescriptionRequest request) {
        if (request.retried()) {
            failDescription(request);
            return;
        }
        invocationAssembly.clear();
        earlyInvocationOutcomes.clear();
        startDescription(request.ref(), request.openScenario(), true);
    }

    private void failDescription(DescriptionRequest request) {
        cancelDescription();
        unavailableDescriptors.add(request.ref());
        updateVisibleTable();
    }

    private void cancelDescription() {
        if (descriptionRequest != null) send.accept(new Cancel(Stream.INVOCATION, descriptionRequest.id()));
        invocationAssembly.clear();
        earlyInvocationOutcomes.clear();
        descriptionRequest = null;
    }

    private boolean awaitingInvocation(long ticket, LootInvocationRef ref) {
        return descriptionRequest != null && descriptionRequest.openScenario()
                && descriptionRequest.id() == ticket && descriptionRequest.ref().equals(ref);
    }

    private void setVisibleRef(@Nullable LootInvocationRef ref) {
        if (Objects.equals(visibleRef, ref)) return;
        closePersonal();
        if (descriptor != null && descriptor.revalidate()) {
            state.RESULTS.keySet().removeIf(key -> key.ref().equals(visibleRef));
        }
        if (visibleTable != null) {
            retireInputRequests(visibleTable);
            state.SELECTIONS.remove(visibleTable);
            recoverableSelections.remove(visibleTable);
            selectionRevisions.remove(visibleTable);
            snapshot = null;
            targets.remove(visibleTable);
        }
        visibleRef = ref;
        viewRevision++;
        descriptor = null;
        cancelAssist();
        projectionChanged(visibleTable);
    }

    private void watchPersonal() {
        if (personalSubscription != 0 || descriptor == null || !descriptor.personal() || visibleTable == null) {
            return;
        }
        var selection = requestOf(visibleTable);
        if (selection != null) {
            personalSubscription = ++sequence;
            send.accept(new RequestPersonalScenarioPayload(new Watch(personalSubscription, selection)));
        }
    }

    private void closePersonal() {
        if (personalSubscription == 0) {
            return;
        }
        if (active) {
            send.accept(new RequestPersonalScenarioPayload(new Close(personalSubscription)));
        }
        personalSubscription = 0;
        personal = null;
        resetPersonalReading();
        projectionChanged(visibleTable);
    }

    private void resetPersonalReading() {
        showingPersonal = false;
        personalPending = null;
        personalFailure = null;
        personalReading = null;
    }

    /** 只接受当前订阅和规范输入的新修订。撤销消息同样保留修订号，拦截迟到的旧条目。 */
    public void receivePersonal(SyncPersonalScenarioPayload payload) {
        if (!active || personalSubscription == 0 || payload.subscription() != personalSubscription
                || payload.ref().generation() != generation || !payload.ref().equals(visibleRef)
                || personal != null && payload.revision() <= personal.revision()) {
            return;
        }
        var table = payload.ref().address().tableId();
        var choice = selection(table);
        if (choice == null || !payload.inputKey().equals(inputKey(table, choice))) {
            return;
        }
        boolean refresh = showingPersonal && payload.canCalculate();
        resetPersonalReading();
        personal = payload;
        if (refresh) {
            requestPersonal();
        } else {
            projectionChanged(table);
        }
    }

    /** 个人态条只属于当前正在阅读的表。 */
    public @Nullable SyncPersonalScenarioPayload personal(@Nullable ResourceLocation table) {
        return personal != null && !personal.entries().isEmpty() && personal.ref().address().tableId().equals(table)
                ? personal : null;
    }

    /** 当前是否使用本人装备的独立测量。 */
    public boolean showingPersonal() {
        return showingPersonal;
    }

    /** 切换不会改写场景偏好或公共测量。 */
    public void togglePersonal() {
        if (personal == null || !personal.canCalculate()) {
            return;
        }
        if (showingPersonal) {
            resetPersonalReading();
            projectionChanged(visibleTable);
        } else {
            requestPersonal();
        }
    }

    private boolean personalSelected(ResourceLocation table, String input) {
        return showingPersonal && personal != null && table.equals(visibleTable) && personal.inputKey().equals(input);
    }

    private void requestPersonal() {
        var current = Objects.requireNonNull(personal);
        showingPersonal = true;
        personalFailure = null;
        personalReading = null;
        personalPending = new Pending(++sequence, clock.getAsLong());
        projectionChanged(visibleTable);
        send.accept(new RequestPersonalScenarioPayload(new Calculate(personalPending.id(), current.revision())));
    }

    private void receivePersonalResult(SyncScenarioResultPayload payload) {
        if (personal == null || personalPending == null || personalPending.id() != payload.requestId()
                || payload.personalRevision() != personal.revision() || !personal.ref().equals(payload.ref())
                || !personal.inputKey().equals(payload.inputKey()) || expired(personalPending.started(), SIMULATION_TIMEOUT_MS)) {
            return;
        }
        if (payload.confirmsPreview()) {
            if (personalReading == null || personalReading.evaluationStatus() != EvaluationStatus.PENDING) {
                return;
            }
            personalReading = personalReading.withEvaluationStatus(EvaluationStatus.COMPLETE);
        } else {
            personalReading = decodeMeasurement(payload);
            if (personalReading == null) {
                failPersonal("simulation_failed");
                return;
            }
        }
        if (personalReading.evaluationStatus() == EvaluationStatus.COMPLETE) {
            personalPending = null;
        }
        projectionChanged(visibleTable);
    }

    private void failPersonal(String reason) {
        personalPending = null;
        personalReading = null;
        personalFailure = new Failed(reason);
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
        var ref = visibleInvocation(table);
        var current = selection(table);
        if (ref == null || current == null) {
            return;
        }
        if (showingPersonal) {
            if (manual && personalPending == null) {
                requestPersonal();
            }
            return;
        }
        if (manual) recoverableSelections.add(table);
        var input = effectiveInput(table, current);
        String inputKey = input.key();
        Status status = calculation(table, inputKey).status();
        boolean refresh = manual && descriptor != null && descriptor.revalidate();
        if (status == Status.PENDING || status == Status.CACHED && !refresh || (!manual && status == Status.FAILED)) {
            return;
        }
        long requestId = ++sequence;
        beginMeasurement(new ResultKey(ref, inputKey), requestId);
        send.accept(new RequestScenarioSimulationPayload(requestId, new ScenarioSelection(ref, input)));
    }

    private void beginMeasurement(ResultKey key, long requestId) {
        state.CACHE_QUERIES.remove(key.ref().address().tableId());
        if (descriptor != null && descriptor.revalidate()) {
            publishMeasurement(key, null);
        }
        state.PENDING.put(key, new Pending(requestId, clock.getAsLong()));
        state.FAILURES.remove(key);
        presentationChanged(key.ref().address().tableId());
    }

    /**
     * 返回指定表和输入键的当前状态，超时使用与 tick 相同的期限。
     */
    public CalculationState calculation(ResourceLocation table, String input) {
        if (personalSelected(table, input)) {
            CalculationState status = personalPending == null ? Status.CACHED : Status.PENDING;
            return personalFailure != null ? personalFailure : status;
        }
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
        boolean observation = !payload.simulation() && payload.requestId() == SyncScenarioResultPayload.OBSERVATION_UPDATE;
        if (!active || ref.generation() != generation) {
            if (observation && Constants.LOOT_TRACE_ENABLED) {
                Constants.LOG.info("{}Client observation ignored: ref={} reason=inactive_or_generation active={} generation={}",
                        Constants.LOG_TAG, ref, active, generation);
            }
            return;
        }
        if (payload.personalRevision() != 0) {
            receivePersonalResult(payload);
            return;
        }
        if (payload.simulation() && awaitingInvocation(payload.requestId(), ref)) {
            earlyInvocationOutcomes.add(payload);
            return;
        }
        var key = new ResultKey(ref, payload.inputKey());
        Pending pending = state.PENDING.get(key);
        if (observation) {
            var selected = selection(table);
            if (!ref.equals(visibleRef) || selected == null || !inputKey(table, selected).equals(payload.inputKey())) {
                logObservationIgnored(ref, payload.inputKey(), "selection_mismatch", null);
                return;
            }
            var previous = state.RESULTS.get(key);
            if (previous != null && previous.delta().evaluationStatus() == EvaluationStatus.COMPLETE) {
                var delta = decodeMeasurement(payload);
                if (delta != null && !previous.delta().equals(delta)) {
                    publishMeasurement(key, new ReceivedResult(previous.requestId(), delta));
                    if (Constants.LOOT_TRACE_ENABLED) {
                        Constants.LOG.info("{}Client observation committed: ref={} input={}",
                                Constants.LOG_TAG, ref, payload.inputKey());
                    }
                } else {
                    logObservationIgnored(ref, payload.inputKey(), delta == null ? "decode_failed" : "unchanged", null);
                }
            } else {
                logObservationIgnored(ref, payload.inputKey(), "awaiting_measurement",
                        previous == null ? null : previous.delta().evaluationStatus());
            }
            return;
        }
        if (payload.simulation()) {
            if (pending == null || pending.id() != payload.requestId() || expired(pending.started(), SIMULATION_TIMEOUT_MS)) return;
        } else {
            var selected = selection(table);
            if (!ref.equals(visibleRef) || selected == null || !inputKey(table, selected).equals(payload.inputKey())) return;
            CacheQuery query = state.CACHE_QUERIES.get(table);
            if (query == null || query.id() != payload.requestId() || !query.input().equals(payload.inputKey())
                    || expired(query.started(), CACHE_QUERY_TIMEOUT_MS) || pending != null && pending.id() > query.id()) return;
        }
        ReceivedResult previous = state.RESULTS.get(key);
        if (previous != null && (previous.requestId() > payload.requestId()
                || previous.requestId() == payload.requestId()
                && previous.delta().evaluationStatus() == EvaluationStatus.COMPLETE)) return;
        ScenarioMeasurementDelta delta;
        if (payload.confirmsPreview()) {
            if (previous == null || previous.requestId() != payload.requestId()
                    || previous.delta().evaluationStatus() != EvaluationStatus.PENDING) {
                return;
            }
            delta = previous.delta().withEvaluationStatus(EvaluationStatus.COMPLETE);
        } else {
            delta = decodeMeasurement(payload);
            if (delta == null) return;
        }
        boolean complete = delta.evaluationStatus() == EvaluationStatus.COMPLETE;
        publishMeasurement(key, new ReceivedResult(payload.requestId(), delta));
        if (payload.simulation() && complete) {
            state.PENDING.remove(key);
            state.FAILURES.remove(key);
        }
    }

    /** 写入、撤销和容量淘汰都以活动读数的身份变化为准，后台输入只更新缓存。 */
    private void publishMeasurement(ResultKey key, @Nullable ReceivedResult result) {
        var table = visibleTable;
        var before = table == null ? null : activeMeasurement(table);
        if (result == null) {
            state.RESULTS.remove(key);
        } else {
            state.RESULTS.put(key, result);
            if (state.RESULTS.size() > INPUT_CACHE_CAPACITY) {
                state.RESULTS.pollFirstEntry();
            }
        }
        if (table != null && before != activeMeasurement(table)) {
            projectionChanged(table);
        }
    }

    private static void logObservationIgnored(LootInvocationRef ref, String input, String reason,
                                              @Nullable EvaluationStatus previousStatus) {
        if (!Constants.LOOT_TRACE_ENABLED) return;
        Constants.LOG.info("{}Client observation ignored: ref={} input={} reason={} previous_status={}",
                Constants.LOG_TAG, ref, input, reason, previousStatus);
    }

    private @Nullable ScenarioMeasurementDelta decodeMeasurement(SyncScenarioResultPayload payload) {
        try {
            return payload.decodeMeasurement(registries.get());
        } catch (RuntimeException exception) {
            Constants.LOG.warn("{}Failed to decode archaeology scenario measurement: ref={} ticket={}",
                    Constants.LOG_TAG, payload.ref(), payload.requestId(), exception);
            return null;
        }
    }

    /** 接收与当前引用、规范输入及票据匹配的拒绝回执。 */
    public void receiveRejection(ScenarioRequestRejectedPayload payload) {
        var ref = payload.ref();
        var table = ref.address().tableId();
        if (!active || ref.generation() != generation) return;
        String failure = payload.reason().name().toLowerCase(Locale.ROOT);
        if (personalPending != null && personalPending.id() == payload.requestId() && personal != null
                && personal.ref().equals(ref) && personal.inputKey().equals(payload.inputKey())) {
            failPersonal(failure);
            return;
        }
        if (awaitingInvocation(payload.requestId(), ref)) {
            earlyInvocationOutcomes.add(payload);
            return;
        }
        var rejected = state.PENDING.entrySet().stream().filter(entry -> entry.getKey().ref().equals(ref)
                && entry.getValue().id() == payload.requestId()).findFirst().orElse(null);
        if (rejected == null || expired(rejected.getValue().started(), SIMULATION_TIMEOUT_MS)) return;
        var key = rejected.getKey();
        if (!payload.inputKey().isEmpty() && !key.input().equals(payload.inputKey())) return;
        state.PENDING.remove(key);
        publishMeasurement(key, null);
        state.FAILURES.put(key, failure);
        if (payload.currentGeneration() != generation || payload.reason() == ScenarioRequestRejectedPayload.Reason.STALE_HASH) {
            refreshCatalog.run();
        }
        presentationChanged(table);
    }

    /** 读取当前签发调用及规范输入已经发布的测量。 */
    public @Nullable ScenarioMeasurementDelta result(ResourceLocation table, String input) {
        var ref = visibleInvocation(table);
        if (ref == null) return null;
        if (personalSelected(table, input)) {
            return personalReading;
        }
        var found = state.RESULTS.get(new ResultKey(ref, input));
        return found == null ? null : found.delta();
    }

    /** 仅合成当前表的路径和测量，详情到达即允许展示静态内容。 */
    public @Nullable TableDefinition presentation(ResourceLocation table) {
        if (!table.equals(visibleTable)) return null;
        var detail = state.DETAILS.get(table);
        if (detail == null) return null;
        if (projection == null) {
            var choice = selection(table);
            projection = CatalogDisplayDerivation.overlay(detail, descriptor, activeMeasurement(table),
                    choice == null ? List.of() : choice.disabledMods());
        }
        return projection;
    }

    private @Nullable ScenarioMeasurementDelta activeMeasurement(ResourceLocation table) {
        if (!table.equals(visibleTable)) return null;
        var choice = selection(table);
        return choice == null ? null : result(table, inputKey(table, choice));
    }

    /** 当前输入的新发现只扩展该表的候选，完成度仍使用静态索引。 */
    public record RuntimeCandidates(ResourceLocation table, List<ItemSummary> items,
                                    Map<ResourceLocation, List<ItemSummary>> directByItem) {}

    /** 从当前测量提取新发现，在切表和切输入时随测量一起更新。 */
    public @Nullable RuntimeCandidates runtimeCandidates() {
        if (indexedProjectionRevision == projectionRevision) return runtimeCandidates;
        indexedProjectionRevision = projectionRevision;
        var table = visibleTable;
        if (table == null) {
            indexedMeasurement = null;
            runtimeCandidates = null;
            return null;
        }
        var measurement = activeMeasurement(table);
        if (indexedMeasurement == measurement) return runtimeCandidates;
        indexedMeasurement = measurement;
        if (measurement == null) {
            runtimeCandidates = null;
            return null;
        }
        var items = new ArrayList<ItemSummary>();
        var direct = new LinkedHashMap<ResourceLocation, List<ItemSummary>>();
        for (var entry : measurement.items().entrySet()) {
            var reading = entry.getValue();
            var discovery = reading.discovery();
            if (discovery == null) continue;
            var signature = entry.getKey();
            boolean directSource = signature.similarInjectionSource() != null || reading.direct()
                    || !reading.inlineSources().isEmpty() || reading.childSources().isEmpty();
            var item = new ItemSummary(signature, directSource, false, Set.of(LootOriginKind.UNKNOWN_RUNTIME),
                    discovery.customName());
            items.add(item);
            if (directSource) direct.computeIfAbsent(item.itemId(), ignored -> new ArrayList<>()).add(item);
        }
        items.sort(Comparator.comparing(item -> item.signature().toStoredKey()));
        direct.replaceAll((id, candidates) -> List.copyOf(candidates));
        runtimeCandidates = items.isEmpty() ? null : new RuntimeCandidates(table, List.copyOf(items), Map.copyOf(direct));
        return runtimeCandidates;
    }

    /**
     * 请求服务端读取玩家当前自身状态并自动填入可勾选条件与装备参数。
     */
    public void requestPlayerProbe(ResourceLocation table) {
        requestAssist(table, PLAYER_STATE);
    }

    /** 草稿同步的结果；输入为空时提示说明未能回填的原因。 */
    public record DraftProbeResult(@Nullable SimulationInput input, List<Component> notes) {
        /** 固化回包提示，供编辑器在后续帧展示。 */
        public DraftProbeResult {
            notes = List.copyOf(notes);
        }
    }

    /**
     * 以当前草稿为基准读取玩家状态，通过客户端线程回调交还输入与提示。
     * 返回该请求的取消动作；请求未发出时同步交还错误并返回 {@code null}。
     */
    public @Nullable Runnable requestPlayerProbeForDraft(Draft draft, Consumer<DraftProbeResult> complete) {
        Component error = draftVersionError(draft);
        if (error != null) {
            complete.accept(new DraftProbeResult(null, List.of(error)));
            return null;
        }
        var input = draft.input();
        var resolved = signedOptions(draft.table()).resolve(
                input.enabledConditions(), input.disabledMods(), input.params(), input.environment());
        if (resolved.isEmpty() || state.draftProbe != null) {
            String key = resolved.isEmpty() ? "assist_invalid" : "assist_busy";
            complete.accept(new DraftProbeResult(null, List.of(text(key))));
            return null;
        }
        var pending = new DraftProbe(++sequence, draft, clock.getAsLong(), complete);
        state.draftProbe = pending;
        send.accept(new RequestSimulationAssistPayload(pending.id(), PLAYER_STATE,
                new ScenarioSelection(Objects.requireNonNull(draft.ref()), resolved.get())));
        return () -> {
            if (state.draftProbe == pending) state.draftProbe = null;
        };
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
        var pending = state.draftProbe;
        if (pending != null && pending.id() == payload.requestId()) {
            receiveDraftProbe(pending, payload);
            return;
        }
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
            var merged = mergeAssist(p, Objects.requireNonNull(state.assistDraft).input(), payload.witness());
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

    private void receiveDraftProbe(DraftProbe pending, SyncSimulationAssistPayload payload) {
        if (!payload.target().equals(PLAYER_STATE)
                || !payload.selection().ref().equals(pending.draft().ref())) return;
        Component error = draftProbeError(pending);
        if (error != null) {
            finishDraftProbe(pending, null, List.of(error));
        } else if (payload.found() && validAssist(payload)) {
            var input = mergeAssist(payload.selection(), pending.draft().input(), null);
            var notes = payload.notes().isEmpty() ? List.of(text("probe_done")) : payload.notes();
            finishDraftProbe(pending, input, notes);
        } else {
            var notes = payload.found() || payload.notes().isEmpty() ? List.of(text("assist_invalid")) : payload.notes();
            finishDraftProbe(pending, null, notes);
        }
    }

    private @Nullable Component draftProbeError(DraftProbe pending) {
        Component error = draftVersionError(pending.draft());
        if (error != null) return error;
        return expired(pending.started(), ASSIST_TIMEOUT_MS) ? text("assist_timeout") : null;
    }

    private void finishDraftProbe(DraftProbe pending, @Nullable SimulationInput input, List<Component> notes) {
        state.draftProbe = null;
        pending.complete().accept(new DraftProbeResult(input, notes));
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
        applyDetailLookup();
        if (personalPending != null && expired(personalPending.started(), SIMULATION_TIMEOUT_MS)) {
            failPersonal(TIMEOUT);
        }
        long now = clock.getAsLong();
        if (detailRequest != null && detailAssembly.expired(now, detailRequest.started())) recoverDetail(detailRequest);
        if (descriptionRequest != null && invocationAssembly.expired(now, descriptionRequest.started())) {
            recoverDescription(descriptionRequest);
        }
        state.PENDING.entrySet().removeIf(entry -> {
            if (now - entry.getValue().started() < SIMULATION_TIMEOUT_MS) {
                return false;
            }
            publishMeasurement(entry.getKey(), null);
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
        var draftProbe = state.draftProbe;
        if (draftProbe != null) {
            Component error = draftProbeError(draftProbe);
            if (error != null) finishDraftProbe(draftProbe, null, List.of(error));
        }
    }

    /**
     * 基于推荐请求时捕获的草稿版本应用见证输入。
     */
    public CommitResult applyRecommendation(ResourceLocation table) {
        if (!hasRecommendation(table)) return new CommitResult(false, text("assist_stale"));
        return applyDraft(Objects.requireNonNull(state.recommendationDraft));
    }

    /** 应用当前推荐草稿并直接计算该输入。 */
    public CommitResult applyRecommendationAndSimulate(ResourceLocation table) {
        if (!hasRecommendation(table)) return new CommitResult(false, text("assist_stale"));
        return applyDraftAndSimulate(Objects.requireNonNull(state.recommendationDraft));
    }

    private void apply(SyncSimulationAssistPayload payload) {
        var p = payload.selection();
        var original = Objects.requireNonNull(state.assistDraft);
        var draft = original.withInput(mergeAssist(p, original.input(), payload.witness()));
        var committed = commit(draft);
        if (committed.applied()) {
            var key = keyOf(draft.table(), inputKey(draft.table(), Objects.requireNonNull(selection(draft.table()))));
            publishMeasurement(key, null);
            state.PENDING.remove(key);
            request(draft.table(), true);
        }
    }

    private SimulationInput mergeAssist(ScenarioSelection response, SimulationInput original, @Nullable Witness witness) {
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
                    branch, candidate.get(), options.worldSelection(candidate.get()), conditionRegistries()).truth() == ConditionTree.Truth.TRUE) {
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
        closePersonal();
        state = new State();
        visibleTable = null;
        indexedMeasurement = null;
        runtimeCandidates = null;
        cancelDetailLookup();
        detailRequest = null;
        detailAssembly.clear();
        unavailableDetail = null;
        state.assistId = ++sequence;
        projection = null;
        visibleRef = null;
        requestedAddress = null;
        requestedTreePath = List.of();
        descriptionRequest = null;
        invocationAssembly.clear();
        earlyInvocationOutcomes.clear();
        descriptor = null;
        unavailableDescriptors.clear();
        catalogRefs.clear();
        descriptions.clear();
        generation = 0;
        catalogPending = false;
        snapshot = null;
        targets.clear();
        presentationRevisions.clear();
        selectionRevisions.clear();
        recoverableSelections.clear();
        projectionRevision++;
    }
}
