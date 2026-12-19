package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.ConditionInventory;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Fact;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Values;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSet;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** 主线程分批运行已准入的原生条件，编译后向数学求值器交付经验门控。 */
public final class LootConditionTrials {
    /** 试探随机源、样本预算或判定逻辑变化时递增，以隔离持久化测量指纹。 */
    static final int ALGORITHM_VERSION = 3;
    private static final int MAX_DRAWS = 2048;
    private static final int MIN_DRAWS = 16;
    private static final int FAST_PATH_DRAWS = 2;
    private static final long CONDITION_BUDGET = TimeUnit.MILLISECONDS.toNanos(10);
    private static final long SEED = 0x74C82B26L;
    private static final long SECOND_SEED = 0x2E0BDFAFL;
    private static final List<LootContextParam<?>> SAFE_PARAMETERS = List.of(
            LootContextParams.TOOL, LootContextParams.ENCHANTMENT_ACTIVE,
            LootContextParams.ENCHANTMENT_LEVEL, LootContextParams.EXPLOSION_RADIUS);
    private static final LootContextParamSet TRIAL_PARAMETERS = trialParameters();

    private final ServerLevel level;
    private final Map<LootItemCondition, Map<Inputs, Trial>> readings = new IdentityHashMap<>();
    private final Set<LootItemCondition> failed = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<String> reported = new LinkedHashSet<>();

    /** 在目录代次的模拟维度内绑定试探环境，读写限于服务端线程。 */
    public LootConditionTrials(ServerLevel level) {
        this.level = level;
    }

    private final Map<LootItemCondition, Map<Inputs, Set<LootInvocationAddress>>> locations = new IdentityHashMap<>();

    /** 物理位置与语义输入分别登记，查询占位符不参与物理表筛选。 */
    public List<Outcome> outcomes(ConditionInventory inventory, long generation) {
        var outcomes = new ArrayList<Outcome>();
        readings.forEach((condition, values) -> {
            var sites = inventory.trialSites().getOrDefault(condition, List.of());
            values.forEach((input, trial) -> {
                if (!(trial instanceof Resolved resolved)) return;
                String query = input.query() == null ? "" : input.query().toString();
                String origin = "bound";
                if (input.unboundQuery() || input.query() == null) origin = "unbound";
                else if (input.query().equals(Services.PLATFORM.initialLootQueryId())) origin = "placeholder";
                for (var address : locations.get(condition).get(input)) {
                    for (var site : sites) {
                        if (!site.table().equals(address.tableId().toString())) continue;
                        outcomes.add(new Outcome(generation, site.table(), site.position(), site.type(), address.toString(),
                                site.digest(), query, origin, resolved.status(), resolved.hits(), resolved.draws()));
                    }
                }
            });
        });
        return List.copyOf(outcomes);
    }

    /** 有效样本只统计形成估计的抽取，失败的中间读数不参与分母。 */
    public record Outcome(long generation, String table, String position, String type, String address,
                          String digest, String query, String querySource, String status, int hits, int draws) {}

    private record Request(LootItemCondition condition, ConditionSampling contract,
                           Inputs inputs, LootInvocationAddress address) {}

    private void recordSite(Request request) {
        locations.computeIfAbsent(request.condition(), ignored -> new HashMap<>())
                .computeIfAbsent(request.inputs(), ignored -> new LinkedHashSet<>()).add(request.address());
    }

    /** 编译只登记待解条件。常量折叠可撤销子树的请求，已完成的输入由同代场景共用。 */
    final class Plan {
        private final List<Request> requests = new ArrayList<>();
        private int cursor;
        private int sites;
        private boolean readsTool;

        boolean readsTool() {
            return readsTool;
        }

        int sites() {
            return sites;
        }
        private boolean reproducible = true;

        int mark() {
            return requests.size();
        }

        void discardSince(int mark) {
            if (mark < requests.size()) {
                requests.subList(mark, requests.size()).clear();
            }
        }

        void discardBefore(int mark) {
            if (mark > 0) {
                requests.subList(0, mark).clear();
            }
        }

        boolean reproducible() {
            return reproducible;
        }

        Gate request(LootItemCondition condition, ConditionSampling contract,
                     LootInvocationAddress address, LootHost host, ItemStack stack,
                     @Nullable ResourceLocation query, boolean unboundQuery, float luck,
                     boolean unboundLuck, Gate unresolved) {
            sites++;
            if (failed.contains(condition)) {
                reproducible = false;
                return unresolved;
            }
            var provided = new LinkedHashSet<LootContextParam<?>>();
            for (var parameter : SAFE_PARAMETERS) {
                if (host.fact(parameter) == Fact.PRESENT) {
                    provided.add(parameter);
                }
            }
            ItemStack tool = provided.contains(LootContextParams.TOOL) ? stack : null;
            var inputs = new Inputs(host, Set.copyOf(provided), tool, query, unboundQuery, luck, unboundLuck);
            var request = new Request(condition, contract, inputs.freezeTool(), address);
            var candidates = readings.get(condition);
            if (candidates != null && candidates.get(inputs) instanceof Resolved resolved) {
                recordSite(request);
                reproducible &= resolved.reproducible();
                readsTool |= resolved.readsTool();
                return resolved.gate() == null ? unresolved : resolved.gate();
            }
            requests.add(request);
            return unresolved;
        }

        boolean pending() {
            return cursor < requests.size();
        }

        boolean advance(long deadline) {
            while (pending()) {
                if (System.nanoTime() >= deadline || !execute(requests.get(cursor), deadline)) {
                    return false;
                }
                cursor++;
            }
            return true;
        }
    }

    private boolean execute(Request request, long deadline) {
        var condition = request.condition();
        if (failed.contains(condition)) {
            return true;
        }
        recordSite(request);
        var inputs = request.inputs();
        var candidates = readings.computeIfAbsent(condition, ignored -> new HashMap<>());
        var trial = candidates.computeIfAbsent(inputs,
                key -> start(condition, request.contract(), key));
        if (!(trial instanceof Reading reading)) {
            return true;
        }
        if (!observe(condition, reading, deadline)) {
            return false;
        }
        candidates.put(inputs, reading.failed ? Resolved.UNREPRODUCIBLE : finish(request, reading));
        return true;
    }

    private Trial start(LootItemCondition condition, ConditionSampling contract,
                        Inputs inputs) {
        var query = inputs.query();
        if (contract.readsQuery() && inputs.unboundQuery()
                || contract.readsLuck() && inputs.unboundLuck()) {
            unavailable(condition, query, "unbound_query_or_luck");
            return Resolved.MISSING_INPUT;
        }
        var references = new LinkedHashSet<>(contract.additionalParams());
        try {
            references.addAll(condition.getReferencedContextParams());
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            fail(condition, query, failure);
            return Resolved.UNREPRODUCIBLE;
        }

        for (var parameter : references) {
            Fact fact = inputs.host().fact(parameter);
            if (!inputs.provided().contains(parameter) && fact != Fact.ABSENT) {
                unavailable(condition, query, "unbound_parameter:" + parameter);
                return Resolved.MISSING_INPUT;
            }
        }
        return new Reading(inputs, contract, Set.copyOf(references));
    }

    private static LootContextParamSet trialParameters() {
        var parameters = LootContextParamSet.builder();
        SAFE_PARAMETERS.forEach(parameters::optional);
        return parameters.build();
    }

    private Resolved finish(Request request, Reading reading) {
        var condition = request.condition();
        var query = reading.inputs.query();
        if (reading.missing != null) {
            unavailable(condition, query, reading.missing);
            return Resolved.MISSING_INPUT;
        }
        if (!reading.deterministic && reading.draws < MIN_DRAWS) {
            unavailable(condition, query, "insufficient_samples:" + reading.draws);
            return Resolved.INSUFFICIENT;
        }
        return new Resolved(Gate.estimate((double) reading.hits / reading.draws, false), true, "estimated",
                reading.hits, reading.draws, reading.access.readsTool());
    }

    private void unavailable(LootItemCondition condition, @Nullable ResourceLocation query, String reason) {
        if (Constants.LOG.isDebugEnabled()) {
            var type = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
            if (reported.add(type + "/" + query + "/" + reason)) {
                Constants.LOG.debug("{}Loot condition trial unavailable: type={} query={} reason={}",
                        Constants.LOG_TAG, type, query, reason);
            }
        }
    }

    private boolean observe(LootItemCondition condition, Reading reading, long deadline) {
        while (reading.draws < MAX_DRAWS && (reading.draws < FAST_PATH_DRAWS || reading.nanos < CONDITION_BUDGET)) {
            long start = System.nanoTime();
            if (start >= deadline) {
                return false;
            }
            if (reading.draws == FAST_PATH_DRAWS - 1) {
                reading.random.setSeed(SECOND_SEED);
            }
            var inputs = reading.inputs;
            var access = reading.access;
            var context = context(reading);
            try {
                if (access.test(condition, context)) {
                    reading.hits++;
                }
                reading.draws++;
            } catch (LootTrialAccess.UnboundInput ignored) {
                break;
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                if (access.missing() == null) {
                    reading.failed = true;
                    fail(condition, inputs.query(), failure);
                }
                break;
            } finally {
                reading.nanos += System.nanoTime() - start;
                reading.missing = access.missing();
            }
            if (reading.missing != null) {
                break;
            }
            if (reading.draws == FAST_PATH_DRAWS && reading.random.calls == 0
                    && (reading.hits == 0 || reading.hits == FAST_PATH_DRAWS)) {
                reading.deterministic = true;
                break;
            }
        }
        return true;
    }

    private void fail(LootItemCondition condition, @Nullable ResourceLocation query, Throwable failure) {
        if (failure instanceof LinkageError || failure instanceof AssertionError) {
            failed.add(condition);
        }
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        Constants.LOG.debug("{}Loot condition trial failed: type={} query={} exception={}",
                Constants.LOG_TAG, id, query, failure.getClass().getSimpleName(), failure);
    }

    private LootContext context(Reading reading) {
        var inputs = reading.inputs;
        Values values = inputs.host().values();
        ItemStack tool = inputs.tool();
        var params = new LootParams.Builder(level)
                .withLuck(inputs.unboundLuck() ? 0 : inputs.luck())
                .withOptionalParameter(LootContextParams.TOOL, tool == null ? null : LootProgram.copyForFunction(tool))
                .withOptionalParameter(LootContextParams.ENCHANTMENT_ACTIVE, values.enchantmentActive())
                .withOptionalParameter(LootContextParams.ENCHANTMENT_LEVEL, values.enchantmentLevel())
                .withOptionalParameter(LootContextParams.EXPLOSION_RADIUS, values.explosionRadius());
        var builder = new LootContext.Builder(params.create(TRIAL_PARAMETERS))
                .withOptionalRandomSource(reading.random);
        if (!inputs.unboundQuery() && inputs.query() != null) {
            Services.PLATFORM.bindLootTrialQuery(builder, inputs.query());
        }
        return builder.create(Optional.empty());
    }

    private record Inputs(LootHost host, Set<LootContextParam<?>> provided, @Nullable ItemStack tool,
                          @Nullable ResourceLocation query, boolean unboundQuery, float luck, boolean unboundLuck) {
        Inputs freezeTool() {
            return tool == null ? this
                    : new Inputs(host, provided, LootProgram.copyForFunction(tool), query, unboundQuery, luck, unboundLuck);
        }

        @Override
        public boolean equals(Object object) {
            return object instanceof Inputs(var otherHost, var otherParameters, var otherTool, var otherQuery,
                    var otherUnboundQuery, var otherLuck, var otherUnboundLuck)
                    && host.equals(otherHost) && provided.equals(otherParameters)
                    && Objects.equals(query, otherQuery) && unboundQuery == otherUnboundQuery
                    && Float.compare(luck, otherLuck) == 0 && unboundLuck == otherUnboundLuck
                    && (tool == otherTool || tool != null && otherTool != null && ItemStack.matches(tool, otherTool));
        }

        @Override
        public int hashCode() {
            int toolHash = tool == null ? 0 : 31 * ItemStack.hashItemAndComponents(tool) + tool.getCount();
            return Objects.hash(host, provided, query, unboundQuery, luck, unboundLuck, toolHash);
        }
    }

    private sealed interface Trial permits Reading, Resolved {}

    private record Resolved(@Nullable Gate gate, boolean reproducible, String status, int hits, int draws,
                            boolean readsTool) implements Trial {
        private static final Resolved MISSING_INPUT = new Resolved(new Gate(1, UnknownReason.MISSING_INPUT), false, "missing_input", 0, 0, false);
        private static final Resolved UNREPRODUCIBLE = new Resolved(null, false, "execution_failed", 0, 0, false);
        private static final Resolved INSUFFICIENT = new Resolved(null, false, "insufficient_samples", 0, 0, false);
    }

    private static final class Reading implements Trial {
        private final Inputs inputs;
        private final LootTrialAccess access;
        private final TrialRandom random = new TrialRandom();
        private int hits;
        private int draws;
        private long nanos;
        private @Nullable String missing;
        private boolean deterministic;
        private boolean failed;

        private Reading(Inputs inputs, ConditionSampling contract, Set<LootContextParam<?>> declared) {
            this.inputs = inputs;
            this.access = new LootTrialAccess(inputs.host(), inputs.provided(), declared, contract);
        }
    }

    private static final class TrialRandom extends LegacyRandomSource {
        private int calls;

        private TrialRandom() {
            super(SEED);
        }

        @Override
        public int next(int bits) {
            calls++;
            return super.next(bits);
        }
    }
}
