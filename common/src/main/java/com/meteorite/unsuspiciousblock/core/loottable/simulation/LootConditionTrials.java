package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Fact;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Values;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootPredicateReferences;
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
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.ConditionReference;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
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
    static final int ALGORITHM_VERSION = 2;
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

    private record Request(LootItemCondition condition, @Nullable ConditionSampling contract,
                           LootPredicateReferences predicates, Inputs inputs) {}

    /** 编译只登记待解条件。常量折叠可撤销子树的请求，已完成的输入由同代场景共用。 */
    final class Plan {
        private final List<Request> requests = new ArrayList<>();
        private int cursor;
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

        Gate request(LootItemCondition condition, @Nullable ConditionSampling contract,
                     LootPredicateReferences predicates, LootHost host, ItemStack stack,
                     @Nullable ResourceLocation query, boolean unboundQuery, float luck,
                     boolean unboundLuck, Gate unresolved) {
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
            var candidates = readings.get(condition);
            if (candidates != null && candidates.get(inputs) instanceof Resolved(var gate, var stable)) {
                reproducible &= contract != null && stable;
                return gate == null ? unresolved : gate;
            }
            requests.add(new Request(condition, contract, predicates, inputs.freezeTool()));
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
        var inputs = request.inputs();
        var candidates = readings.computeIfAbsent(condition, ignored -> new HashMap<>());
        var trial = candidates.computeIfAbsent(inputs,
                key -> start(condition, request.contract(), request.predicates(), key));
        if (!(trial instanceof Reading reading)) {
            return true;
        }
        if (!observe(condition, reading, deadline)) {
            return false;
        }
        candidates.put(inputs, reading.failed ? Resolved.UNREPRODUCIBLE : finish(request, reading));
        return true;
    }

    private Trial start(LootItemCondition condition, @Nullable ConditionSampling contract,
                        LootPredicateReferences predicates, Inputs inputs) {
        var query = inputs.query();
        if (contract != null && (contract.readsQuery() && inputs.unboundQuery()
                || contract.readsLuck() && inputs.unboundLuck())) {
            unavailable(condition, query, "unbound_query_or_luck");
            return Resolved.MISSING_INPUT;
        }
        var references = new LinkedHashSet<LootContextParam<?>>();
        if (contract != null) {
            references.addAll(contract.additionalParams());
        }
        try {
            if (!collectParams(condition, predicates, references)) {
                unavailable(condition, query, "missing_predicate");
                return Resolved.UNAVAILABLE;
            }
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            fail(condition, query, failure);
            return Resolved.UNREPRODUCIBLE;
        }

        for (var parameter : references) {
            Fact fact = inputs.host().fact(parameter);
            boolean needsUnavailableValue = fact != Fact.ABSENT
                    || contract == null && !SAFE_PARAMETERS.contains(parameter);
            if (!inputs.provided().contains(parameter) && needsUnavailableValue) {
                unavailable(condition, query, "unbound_parameter:" + parameter);
                return Resolved.MISSING_INPUT;
            }
        }
        return new Reading(inputs);
    }

    private static LootContextParamSet trialParameters() {
        var parameters = LootContextParamSet.builder();
        SAFE_PARAMETERS.forEach(parameters::optional);
        return parameters.build();
    }

    private static boolean collectParams(LootItemCondition condition, LootPredicateReferences predicates,
                                         Set<LootContextParam<?>> output) {
        output.addAll(condition.getReferencedContextParams());
        return switch (condition) {
            case AllOfCondition all -> all.terms.stream().allMatch(term -> collectParams(term, predicates, output));
            case AnyOfCondition any -> any.terms.stream().allMatch(term -> collectParams(term, predicates, output));
            case InvertedLootItemCondition(var term) -> collectParams(term, predicates, output);
            case ConditionReference(var id) -> predicates.expand(id.location(),
                    target -> collectParams(target, predicates, output), false);
            default -> true;
        };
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
            return Resolved.UNREPRODUCIBLE;
        }
        return new Resolved(Gate.estimate((double) reading.hits / reading.draws, request.contract() == null), true);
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

    private record Resolved(@Nullable Gate gate, boolean reproducible) implements Trial {
        private static final Resolved MISSING_INPUT = new Resolved(new Gate(1, UnknownReason.MISSING_INPUT), false);
        private static final Resolved UNAVAILABLE = new Resolved(null, true);
        private static final Resolved UNREPRODUCIBLE = new Resolved(null, false);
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

        private Reading(Inputs inputs) {
            this.inputs = inputs;
            this.access = new LootTrialAccess(inputs.host(), inputs.provided(), inputs.unboundLuck(), inputs.unboundQuery());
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
