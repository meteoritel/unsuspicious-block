package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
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
    static final int ALGORITHM_VERSION = 1;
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
    private long deadline;

    /** 在目录代次的模拟维度内绑定试探环境，读写限于服务端线程。 */
    public LootConditionTrials(ServerLevel level) {
        this.level = level;
    }

    void startSlice(long deadline) {
        this.deadline = deadline;
    }

    record Binding(Gate gate, boolean reproducible) {}

    Binding bind(LootItemCondition condition, @Nullable ConditionSampling contract, LootPredicateReferences predicates,
                 LootHost host, ItemStack stack, @Nullable ResourceLocation query,
                 boolean unboundQuery, float luck, boolean unboundLuck, Gate unresolved) {
        if (failed.contains(condition)) {
            return new Binding(unresolved, false);
        }
        var provided = new LinkedHashSet<LootContextParam<?>>();
        for (var parameter : SAFE_PARAMETERS) {
            if (host.fact(parameter) == Fact.PRESENT) {
                provided.add(parameter);
            }
        }
        ItemStack tool = provided.contains(LootContextParams.TOOL) ? stack : null;
        var inputs = new Inputs(host, Set.copyOf(provided), tool, query, unboundQuery, luck, unboundLuck);
        var candidates = readings.computeIfAbsent(condition, ignored -> new HashMap<>());
        var trial = candidates.get(inputs);
        if (trial instanceof Resolved(var estimate, boolean reproducible)) {
            return new Binding(estimate == null ? unresolved : estimate, reproducible);
        }
        var reading = trial instanceof Reading pending ? pending : start(condition, contract, predicates, inputs);
        if (reading == null) {
            boolean failedCondition = failed.contains(condition);
            if (!failedCondition) {
                candidates.put(inputs.freezeTool(), Resolved.UNAVAILABLE);
            }
            return new Binding(unresolved, !failedCondition);
        }

        var result = resolve(condition, reading, candidates);
        if (System.nanoTime() >= deadline) {
            throw new Yield(condition, reading.inputs);
        }
        return new Binding(result.estimate() == null ? unresolved : result.estimate(), result.reproducible());
    }

    // 先续完已挂起的试探，避免重新编译区域时在抵达同一条件之前再次用完预算。
    void resume(Yield pending) {
        var candidates = readings.get(pending.condition);
        if (candidates != null && candidates.get(pending.inputs) instanceof Reading reading) {
            resolve(pending.condition, reading, candidates);
        }
    }

    private Resolved resolve(LootItemCondition condition, Reading reading, Map<Inputs, Trial> candidates) {
        try {
            observe(condition, reading);
        } catch (Yield pending) {
            candidates.put(reading.inputs, reading);
            throw pending;
        }
        if (failed.contains(condition)) {
            return Resolved.UNREPRODUCIBLE;
        }
        var result = finish(condition, reading);
        candidates.put(reading.inputs, result);
        return result;
    }

    private @Nullable Reading start(LootItemCondition condition, @Nullable ConditionSampling contract,
                                    LootPredicateReferences predicates, Inputs inputs) {
        var query = inputs.query();
        if (contract != null && (contract.readsQuery() && inputs.unboundQuery()
                || contract.readsLuck() && inputs.unboundLuck())) {
            unavailable(condition, query, "unbound_query_or_luck");
            return null;
        }
        var references = new LinkedHashSet<LootContextParam<?>>();
        if (contract != null) {
            references.addAll(contract.additionalParams());
        }
        try {
            if (!collectParams(condition, predicates, references)) {
                unavailable(condition, query, "missing_predicate");
                return null;
            }
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            fail(condition, query, failure);
            return null;
        }

        for (var parameter : references) {
            Fact fact = inputs.host().fact(parameter);
            boolean needsUnavailableValue = fact != Fact.ABSENT
                    || contract == null && !SAFE_PARAMETERS.contains(parameter);
            if (!inputs.provided().contains(parameter) && needsUnavailableValue) {
                unavailable(condition, query, "unbound_parameter:" + parameter);
                return null;
            }
        }
        return new Reading(inputs.freezeTool());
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

    private Resolved finish(LootItemCondition condition, Reading reading) {
        var query = reading.inputs.query();
        if (reading.missing != null) {
            unavailable(condition, query, reading.missing);
            return Resolved.UNAVAILABLE;
        }
        if (!reading.deterministic && reading.draws < MIN_DRAWS) {
            unavailable(condition, query, "insufficient_samples:" + reading.draws);
            return Resolved.UNREPRODUCIBLE;
        }
        return new Resolved(Gate.estimate((double) reading.hits / reading.draws), true);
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

    private void observe(LootItemCondition condition, Reading reading) {
        while (reading.draws < MAX_DRAWS && (reading.draws < FAST_PATH_DRAWS || reading.nanos < CONDITION_BUDGET)) {
            long start = System.nanoTime();
            if (start >= deadline) {
                throw new Yield(condition, reading.inputs);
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
    }

    private void fail(LootItemCondition condition, @Nullable ResourceLocation query, Throwable failure) {
        failed.add(condition);
        readings.remove(condition);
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

    private record Resolved(@Nullable Gate estimate, boolean reproducible) implements Trial {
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

    static final class Yield extends RuntimeException {
        private final LootItemCondition condition;
        private final Inputs inputs;

        private Yield(LootItemCondition condition, Inputs inputs) {
            super(null, null, false, false);
            this.condition = condition;
            this.inputs = inputs;
        }
    }
}
