package com.meteorite.unsuspiciousblock.client.state;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTableDto;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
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
 * 当前条件勾选、计算状态和结果按输入隔离；晚到答复只入缓存，不改玩家的新选择。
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

    private record Pending(long id, ScenarioSelection selection, long started) {
    }

    private record ReceivedResult(long requestId, CatalogTableDto table) {
    }

    private State state = new State();
    private @Nullable ResourceLocation visibleTable;

    private static final class State {
        private final Map<ResourceLocation, CatalogTableDto> TABLES = new LinkedHashMap<>();
        private final Map<ResourceLocation, SimulationPreferenceStore.Selection> SELECTIONS = new HashMap<>();
        private final Map<String, ReceivedResult> RESULTS = new LinkedHashMap<>();
        private final Map<String, Pending> PENDING = new HashMap<>();
        private final Map<String, String> FAILURES = new LinkedHashMap<>();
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
    private final Map<ResourceLocation, TableDefinition> projections = new HashMap<>();
    private final Map<ResourceLocation, Map<String, ScenarioTableSnapshot.Target>> targets = new HashMap<>();
    private final Map<ResourceLocation, ScenarioTableSnapshot> snapshots = new HashMap<>();

    private void presentationChanged(ResourceLocation table) {
        if (table != null) presentationRevisions.merge(table, 1L, Long::sum);
    }

    private void projectionChanged(ResourceLocation table) {
        projections.remove(table);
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
        var structure = table(table);
        if (structure == null || structure.options() == null) return null;
        var resolved = structure.options().resolve(choice.conditions(), choice.disabledMods(), choice.params(), choice.environment());
        if (resolved.isEmpty()) return null;
        String input = resolved.get().key();
        CalculationState calculation = calculation(table, input);
        long version = presentationRevisions.getOrDefault(table, 0L);
        var old = snapshots.get(table);
        if (old != null && old.structure() == structure && old.choice().equals(choice)
                && old.revision() == version && old.calculation().equals(calculation)) return old;
        var snapshot = new ScenarioTableSnapshot(structure, choice, result(table, input), input, calculation,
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
    private final Set<ResourceLocation> recoverableSelections = new HashSet<>();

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
    public record Draft(long session, ResourceLocation table, long generation, String hash,
                        long selectionRevision, SimulationInput input) {
        /**
         * 编辑输入时沿用草稿创建时的内容与选择版本。
         */
        public Draft withInput(SimulationInput value) {
            return new Draft(session, table, generation, hash, selectionRevision, value);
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
        var dto = table(table);
        return new Draft(identity, table, dto == null || dto.options() == null ? 0 : dto.options().generation(),
                dto == null ? "" : dto.hash(), selectionRevisions.getOrDefault(table, 0L), input);
    }

    private CommitResult commit(Draft draft) {
        var dto = table(draft.table());
        if (!active || draft.session() != identity) return new CommitResult(false, text("draft.connection_changed"));
        if (dto == null || dto.options() == null) return new CommitResult(false, text("draft.unavailable"));
        if (dto.options().generation() != draft.generation() || !dto.hash().equals(draft.hash()))
            return new CommitResult(false, text("draft.content_changed"));
        if (selectionRevisions.getOrDefault(draft.table(), 0L) != draft.selectionRevision())
            return new CommitResult(false, text("draft.selection_changed"));
        if (dto.options().worldConflict(draft.input().enabledConditions(), draft.input().disabledMods(),
                draft.input().environment()))
            return new CommitResult(false, text("scope.location_conflict"));
        if (dto.options().resolve(draft.input().enabledConditions(), draft.input().disabledMods(),
                draft.input().params(), draft.input().environment()).isEmpty())
            return new CommitResult(false, text("failure.rejected_input"));
        var choice = new SimulationPreferenceStore.Selection(draft.input());
        if (!choice.equals(state.SELECTIONS.get(draft.table()))) {
            state.SELECTIONS.put(draft.table(), choice);
            recoverableSelections.remove(draft.table());
            selectionRevisions.merge(draft.table(), 1L, Long::sum);
            SimulationPreferenceStore.put(draft.table(), choice);
            cancelAssist();
            projectionChanged(draft.table());
        }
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


    public static String keyOf(ResourceLocation table, String input) {
        return table + "#" + input;
    }

    public @Nullable CatalogTableDto table(ResourceLocation id) {
        return state.TABLES.get(id);
    }

    public @Nullable SimulationPreferenceStore.Selection selection(ResourceLocation id) {
        return state.SELECTIONS.get(id);
    }

    private SimulationOptions signedOptions(ResourceLocation tableId) {
        return Objects.requireNonNull(Objects.requireNonNull(table(tableId)).options());
    }

    private SimulationInput effectiveInput(ResourceLocation table, SimulationPreferenceStore.Selection selection) {
        return signedOptions(table)
                .resolve(selection.conditions(), selection.disabledMods(), selection.params(), selection.environment()).orElseThrow();
    }

    private String inputKey(ResourceLocation table, SimulationPreferenceStore.Selection selection) {
        return effectiveInput(table, selection).key();
    }

    /**
     * 接收完整目录并初始化或校验各表的持久化选择。
     */
    public void catalog(List<CatalogTableDto> tables) {
        boolean changedGeneration = tables.stream().anyMatch(t -> {
            var old = state.TABLES.get(t.id());
            return old != null && old.options() != null && t.options() != null
                    && old.options().generation() != t.options().generation();
        });
        if (changedGeneration) {
            state.RESULTS.clear();
            state.PENDING.clear();
            state.FAILURES.clear();
            state.CACHE_QUERIES.clear();
            cancelAssist();
        }
        Set<ResourceLocation> ids = new HashSet<>();
        for (CatalogTableDto table : tables) {
            ids.add(table.id());
            var old = state.TABLES.put(table.id(), table);
            if (old != null && !old.hash().equals(table.hash())) {
                state.CACHE_QUERIES.remove(table.id());
                cancelAssist();
                String prefix = table.id() + "#";
                state.RESULTS.keySet().removeIf(k -> k.startsWith(prefix));
                state.PENDING.keySet().removeIf(k -> k.startsWith(prefix));
                state.FAILURES.keySet().removeIf(k -> k.startsWith(prefix));
            }
            var options = table.options();
            if (options == null || options.tools().isEmpty()) {
                state.SELECTIONS.remove(table.id());
                recoverableSelections.remove(table.id());
                continue;
            }
            var choice = state.SELECTIONS.get(table.id());
            if (choice == null) {
                choice = SimulationPreferenceStore.get(table.id(), options.naturalEnvironment());
                if (choice != null) recoverableSelections.add(table.id());
            }
            if (choice == null) {
                choice = new SimulationPreferenceStore.Selection(List.of(), List.of(),
                        ScenarioParams.baseline(options.tools().getFirst().id()),
                        options.naturalEnvironment() ? Environment.NATURAL : Environment.ALL);
            } else {
                var available = restoreAvailable(options, choice);
                if (!available.equals(choice)) recoverableSelections.remove(table.id());
                choice = available;
            }
            state.SELECTIONS.put(table.id(), choice);
        }
        state.TABLES.keySet().retainAll(ids);
        state.SELECTIONS.keySet().retainAll(ids);
        recoverableSelections.retainAll(ids);
        state.CACHE_QUERIES.keySet().retainAll(ids);
        state.PENDING.values().removeIf(pending -> !ids.contains(pending.selection().tableId()));
        projections.clear();
        snapshots.clear();
        projectionRevision++;
        ids.forEach(this::presentationChanged);
        targets.keySet().retainAll(ids);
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

    private static boolean isLuckAffected(CatalogTableDto table) {
        return table.items().stream()
                .flatMap(item -> item.acquisitionPaths().stream())
                .anyMatch(LootAcquisitionPath::luckAffected);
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
        var table = state.TABLES.get(payload.tableId());
        var current = selection(payload.tableId());
        CacheQuery query = state.CACHE_QUERIES.get(payload.tableId());
        if (table == null || table.options() == null || current == null || query == null
                || query.id() != payload.requestId() || !inputKey(table.id(), current).equals(query.input())
                || !table.hash().equals(payload.tableHash())
                || table.options().generation() != payload.generation()) {
            return;
        }
        if (!query.input().equals(payload.inputKey())
                && !(payload.inputKey().isEmpty() && switch (payload.outcome()) {
                    case BUSY, REJECTED_INPUT, STALE_HASH -> true;
                    case HIT, MISS -> false;
                })) return;
        state.CACHE_QUERIES.put(table.id(), new CacheQuery(
                query.id(), query.input(), query.started(), query.attempt(), payload.outcome()));
        Constants.LOG.debug(Constants.LOG_TAG + "Loot probability cache reply: table={} hash={} input={} request={} outcome={}",
                table.id(), payload.tableHash(), query.input(), query.id(), payload.outcome());
        if (payload.outcome() == CacheOutcome.STALE_HASH) {
            refreshCatalog.run();
        }
        presentationChanged(payload.tableId());
    }

    /**
     * 构造与当前选择对应的共享请求选择值。
     */
    public @Nullable ScenarioSelection requestOf(ResourceLocation table) {
        var dto = state.TABLES.get(table);
        var selection = state.SELECTIONS.get(table);
        if (dto == null || selection == null) {
            return null;
        }
        var options = Objects.requireNonNull(dto.options());
        var input = effectiveInput(table, selection);
        var p = input.params();
        return new ScenarioSelection(options.generation(), table, dto.hash(),
                input.enabledConditions(), input.disabledMods(), p.luck(), p.toolId(), p.toolEnchantments(), input.environment());
    }

    /** 跟踪可见的已解锁表，优先取回已完成输入。 */
    public void viewTable(@Nullable ResourceLocation table) {
        if (!Objects.equals(visibleTable, table) && table != null) {
            CacheQuery previous = state.CACHE_QUERIES.get(table);
            if (previous != null && (previous.outcome() == CacheOutcome.MISS
                    || previous.attempt() >= MAX_CACHE_ATTEMPTS && (previous.outcome() == null
                    || previous.outcome() == CacheOutcome.BUSY || previous.outcome() == CacheOutcome.HIT))) {
                state.CACHE_QUERIES.remove(table);
            }
        }
        visibleTable = table;
        updateVisibleTable();
    }

    private void updateVisibleTable() {
        ResourceLocation table = visibleTable;
        if (table == null) return;
        var base = state.TABLES.get(table);
        var choice = selection(table);
        if (base == null || !base.isSimulatable() || choice == null) return;

        ensureCacheQuery(table);
        CacheQuery query = state.CACHE_QUERIES.get(table);
        String input = inputKey(table, choice);
        if (query == null || !query.input().equals(input) || query.outcome() != CacheOutcome.MISS) return;
        boolean automatic = isBaselineInput(base, input) ? base.evaluationStatus() == EvaluationStatus.PENDING
                : recoverableSelections.contains(table) || choice.environment() == Environment.NATURAL
                || !selectionRevisions.containsKey(table) && choice.params().luck() == ScenarioParams.DEFAULT_LUCK
                && isLuckAffected(base);
        if (automatic) request(table, false);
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
        String key = keyOf(table, input);
        long requestId = ++sequence;
        state.PENDING.put(key, new Pending(requestId, request, clock.getAsLong()));
        state.FAILURES.remove(key);
        send.accept(new RequestScenarioSimulationPayload(requestId, request));
        presentationChanged(table);
    }

    /**
     * 返回指定表和输入键的当前状态，超时使用与 tick 相同的期限。
     */
    public CalculationState calculation(ResourceLocation table, String input) {
        String key = keyOf(table, input);
        Pending start = state.PENDING.get(key);
        if (start != null) {
            return clock.getAsLong() - start.started() <= SIMULATION_TIMEOUT_MS ? Status.PENDING : new Failed(TIMEOUT);
        }
        var measured = result(table, input);
        if (measured != null && measured.evaluationStatus() == EvaluationStatus.COMPLETE) {
            return Status.CACHED;
        }
        String failure = state.FAILURES.get(key);
        if (failure != null) return new Failed(failure);
        CacheQuery query = state.CACHE_QUERIES.get(table);
        if (query == null || !query.input().equals(input)) return Status.UNCOMPUTED;
        boolean expired = clock.getAsLong() - query.started() >= CACHE_QUERY_TIMEOUT_MS;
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
        var table = state.TABLES.get(payload.table().id());
        if (table == null || table.options() == null || table.options().generation() != payload.generation()
                || !table.hash().equals(payload.tableHash())) {
            return;
        }
        String key = keyOf(table.id(), payload.inputKey());
        Pending pending = state.PENDING.get(key);
        if (payload.simulation()) {
            if (pending == null || pending.id() != payload.requestId()) return;
        } else {
            CacheQuery query = state.CACHE_QUERIES.get(table.id());
            if (query == null || query.id() != payload.requestId() || !query.input().equals(payload.inputKey())
                    || pending != null && pending.id() > query.id()) return;
        }
        boolean complete = payload.table().evaluationStatus() == EvaluationStatus.COMPLETE;
        ReceivedResult previous = state.RESULTS.get(key);
        if (previous != null && (previous.requestId() > payload.requestId()
                || previous.requestId() == payload.requestId()
                && (previous.table().evaluationStatus() == EvaluationStatus.COMPLETE || !complete))) return;
        state.RESULTS.put(key, new ReceivedResult(payload.requestId(), payload.table()));
        while (state.RESULTS.size() > INPUT_CACHE_CAPACITY) {
            String evicted = state.RESULTS.keySet().iterator().next();
            state.RESULTS.remove(evicted);
            ResourceLocation evictedTable = ResourceLocation.parse(evicted.substring(0, evicted.indexOf('#')));
            var evictedChoice = selection(evictedTable);
            if (evictedChoice != null && evicted.equals(keyOf(evictedTable, inputKey(evictedTable, evictedChoice))))
                projectionChanged(evictedTable);
        }
        if (payload.simulation() && complete) {
            state.PENDING.remove(key);
            state.FAILURES.remove(key);
        }
        var selected = selection(table.id());
        if (selected != null && inputKey(table.id(), selected).equals(payload.inputKey()))
            projectionChanged(table.id());
        else presentationChanged(table.id());
    }

    /**
     * 接收服务端按需模拟拒绝回执。
     */
    public void receiveRejection(ScenarioRequestRejectedPayload payload) {
        var entry = state.PENDING.entrySet().stream().filter(candidate -> {
            Pending pending = candidate.getValue();
            return pending.id() == payload.requestId() && pending.selection().tableId().equals(payload.tableId())
                    && pending.selection().generation() == payload.generation()
                    && pending.selection().tableHash().equals(payload.tableHash());
        }).findFirst().orElse(null);
        if (entry == null) {
            var current = state.TABLES.get(payload.tableId());
            if (payload.reason() == ScenarioRequestRejectedPayload.Reason.STALE_HASH
                    && current != null && current.options() != null && current.hash().equals(payload.tableHash())
                    && current.options().generation() == payload.generation()) refreshCatalog.run();
            return;
        }
        String key = entry.getKey();
        state.PENDING.remove(key);
        state.FAILURES.put(key, payload.reason().name().toLowerCase(Locale.ROOT));
        while (state.FAILURES.size() > INPUT_CACHE_CAPACITY) {
            state.FAILURES.remove(state.FAILURES.keySet().iterator().next());
        }
        if (payload.reason() == ScenarioRequestRejectedPayload.Reason.STALE_HASH) {
            refreshCatalog.run();
        }
        presentationChanged(payload.tableId());
    }

    /**
     * 读取精确命中 `(table, inputKey)` 的本地结果（未勾选条件且基准参数时回落到随目录同步的基准表）。
     */
    public @Nullable CatalogTableDto result(ResourceLocation id, String input) {
        var found = state.RESULTS.get(keyOf(id, input));
        if (found != null) {
            return found.table();
        }
        var base = state.TABLES.get(id);
        return base != null && base.evaluationStatus() == EvaluationStatus.COMPLETE && isBaselineInput(base, input) ? base : null;
    }

    private static boolean isBaselineInput(CatalogTableDto table, String input) {
        var options = table.options();
        return options != null && !options.tools().isEmpty() && input.equals(new SimulationInput(List.of(),
                ScenarioParams.baseline(options.tools().getFirst().id())).key());
    }

    /**
     * 按当前各表选择覆写展示目录，未计算的输入概率保持未知占位。
     */
    public Map<ResourceLocation, TableDefinition> overlay(Map<ResourceLocation, TableDefinition> base) {
        Map<ResourceLocation, TableDefinition> output = new LinkedHashMap<>(base);
        state.SELECTIONS.forEach((id, selection) -> {
            if (!base.containsKey(id)) {
                return;
            }
            TableDefinition reused = projections.get(id);
            if (reused != null) {
                output.put(id, reused);
                return;
            }
            String input = inputKey(id, selection);
            CatalogTableDto direct = result(id, input);
            CatalogTableDto structure = state.TABLES.get(id);
            TableDefinition reading;
            if (direct != null) {
                reading = direct.toTableDefinition();
            } else {
                TableDefinition table = base.get(id);
                reading = isBaselineInput(structure, input) ? table
                        : table.withEvaluationStatus(EvaluationStatus.PENDING, UnknownReason.NOT_SIMULATED);
            }
            output.put(id, CatalogDisplayDerivation.excludeSources(reading, structure.branches(), selection.disabledMods()));
            projections.put(id, output.get(id));
        });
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
        state.assistInput = keyOf(table, inputKey(table, selection));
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
        var current = requestOf(p.tableId());
        var selection = selection(p.tableId());
        if (!active || payload.requestId() != state.assistId || !payload.target().equals(state.assistTarget)
                || current == null || selection == null
                || current.generation() != p.generation()
                || !current.tableHash().equals(p.tableHash())
                || !state.assistInput.equals(keyOf(p.tableId(), inputKey(p.tableId(), selection)))) {
            return;
        }
        if (payload.found() && !validAssist(payload)) {
            cancelAssist();
            state.notes = List.of(text("assist_invalid"));
            state.notesTable = p.tableId();
            presentationChanged(p.tableId());
            return;
        }
        state.notes = payload.notes();
        state.notesTable = p.tableId();
        state.assist = payload;
        state.assistStarted = 0;
        if (payload.recommendation() && payload.found()) {
            var merged = mergeAssist(p);
            state.recommendationDraft = Objects.requireNonNull(state.assistDraft).withInput(merged);
            var effective = effectiveInput(p.tableId(), new SimulationPreferenceStore.Selection(merged));
            var preview = new ScenarioSelection(p.generation(), p.tableId(), p.tableHash(), effective.enabledConditions(),
                    effective.disabledMods(), p.luck(), p.toolId(), p.toolEnchantments(), effective.environment());
            state.assist = new SyncSimulationAssistPayload(payload.requestId(), payload.target(), true, preview,
                    payload.outcome(), payload.witness(), payload.notes());
        }
        if (!payload.recommendation() && payload.found()) {
            List<Component> savedNotes = payload.notes().isEmpty()
                    ? List.of(text("probe_done")) : payload.notes();
            apply(payload);
            state.notes = savedNotes;
            state.notesTable = p.tableId();
        }
        presentationChanged(p.tableId());
    }

    private boolean validAssist(SyncSimulationAssistPayload payload) {
        var p = payload.selection();
        var dto = table(p.tableId());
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
                && Objects.requireNonNull(state.assist).selection().tableId().equals(table)
                && Objects.requireNonNull(state.assist).selection().generation() == current.generation()
                && Objects.requireNonNull(state.assist).selection().tableHash().equals(current.tableHash())
                && state.assistInput.equals(keyOf(table, inputKey(table, selection)));
    }

    public @Nullable ScenarioSelection recommendation(ResourceLocation table) {
        return hasRecommendation(table) ? Objects.requireNonNull(state.assist).selection() : null;
    }

    public boolean assistPending() {
        return state.assistStarted != 0;
    }

    /**
     * 客户端 tick 驱动超时清理。
     */
    public void tick() {
        long now = clock.getAsLong();
        state.PENDING.entrySet().removeIf(entry -> {
            if (now - entry.getValue().started() <= SIMULATION_TIMEOUT_MS) {
                return false;
            }
            state.FAILURES.put(entry.getKey(), TIMEOUT);
            presentationChanged(entry.getValue().selection().tableId());
            return true;
        });
        while (state.FAILURES.size() > INPUT_CACHE_CAPACITY) {
            state.FAILURES.remove(state.FAILURES.keySet().iterator().next());
        }
        if (state.assistStarted != 0 && now - state.assistStarted > ASSIST_TIMEOUT_MS) {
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
        var structure = Objects.requireNonNull(table(response.tableId()));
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
        projections.clear();
        snapshots.clear();
        targets.clear();
        presentationRevisions.clear();
        selectionRevisions.clear();
        recoverableSelections.clear();
        projectionRevision++;
    }
}
