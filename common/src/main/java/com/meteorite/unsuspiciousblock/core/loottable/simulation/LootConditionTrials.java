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

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** 主线程分批运行已准入的原生条件，编译后向数学求值器交付经验门控。 */
final class LootConditionTrials {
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
    private final LootRuleSet rules;
    private final Map<LootItemCondition, List<Reading>> readings = new IdentityHashMap<>();
    private final Set<String> reported = new LinkedHashSet<>();
    private long deadline;

    LootConditionTrials(ServerLevel level, LootRuleSet rules) {
        this.level = level;
        this.rules = rules;
    }

    void startRegion(long deadline) {
        this.deadline = deadline;
    }

    Gate bind(LootItemCondition condition, @Nullable ConditionSampling contract, LootPredicateReferences predicates,
              LootHost host, ItemStack stack, @Nullable ResourceLocation query,
              boolean unboundQuery, float luck, boolean unboundLuck, Gate unresolved) {
        if (rules.conditionTrialFailed(condition)) {
            return unresolved;
        }
        if (contract != null && (contract.readsQuery() && unboundQuery || contract.readsLuck() && unboundLuck)) {
            return unavailable(condition, query, "unbound_query_or_luck", unresolved);
        }

        var references = new LinkedHashSet<LootContextParam<?>>();
        if (contract != null) {
            references.addAll(contract.additionalParams());
        }
        try {
            if (!collectParams(condition, predicates, references)) {
                return unavailable(condition, query, "missing_predicate", unresolved);
            }
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            fail(condition, query, failure);
            return unresolved;
        }

        var provided = new LinkedHashSet<LootContextParam<?>>();
        for (var parameter : SAFE_PARAMETERS) {
            if (host.fact(parameter) == Fact.PRESENT) {
                provided.add(parameter);
            }
        }
        for (var parameter : references) {
            Fact fact = host.fact(parameter);
            boolean needsUnavailableValue = fact != Fact.ABSENT
                    || contract == null && !SAFE_PARAMETERS.contains(parameter);
            if (!provided.contains(parameter) && needsUnavailableValue) {
                return unavailable(condition, query, "unbound_parameter:" + parameter, unresolved);
            }
        }

        ItemStack tool = provided.contains(LootContextParams.TOOL) ? stack : null;
        var inputs = new Inputs(host, Set.copyOf(provided), tool, query, unboundQuery, luck, unboundLuck);
        var candidates = readings.computeIfAbsent(condition, ignored -> new ArrayList<>());
        for (Reading candidate : candidates) {
            if (candidate.inputs.equivalent(inputs)) {
                return measure(condition, candidate, unresolved);
            }
        }
        var reading = new Reading(inputs);
        candidates.add(reading);
        return measure(condition, reading, unresolved);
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

    private Gate measure(LootItemCondition condition, Reading reading, Gate unresolved) {
        if (!reading.done) {
            observe(condition, reading);
        }
        if (reading.missing != null) {
            return unavailable(condition, reading.inputs.query(), reading.missing, unresolved);
        }
        if (rules.conditionTrialFailed(condition)) {
            return unresolved;
        }
        if (!reading.deterministic && reading.draws < MIN_DRAWS) {
            return unavailable(condition, reading.inputs.query(), "insufficient_samples:" + reading.draws, unresolved);
        }
        return Gate.estimate((double) reading.hits / reading.draws);
    }

    private Gate unavailable(LootItemCondition condition, @Nullable ResourceLocation query, String reason, Gate unresolved) {
        if (Constants.LOG.isDebugEnabled()) {
            var type = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
            if (reported.add(type + "/" + query + "/" + reason)) {
                Constants.LOG.debug("{}Loot condition trial unavailable: type={} query={} reason={}",
                        Constants.LOG_TAG, type, query, reason);
            }
        }
        return unresolved;
    }

    private void observe(LootItemCondition condition, Reading reading) {
        while (reading.draws < MAX_DRAWS && (reading.draws < FAST_PATH_DRAWS || reading.nanos < CONDITION_BUDGET)) {
            if (System.nanoTime() >= deadline) {
                throw new Yield();
            }
            if (reading.draws == FAST_PATH_DRAWS - 1) {
                reading.random.setSeed(SECOND_SEED);
            }
            var inputs = reading.inputs;
            var access = reading.access;
            var context = context(reading);
            long start = System.nanoTime();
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
        reading.done = true;
    }

    private void fail(LootItemCondition condition, @Nullable ResourceLocation query, Throwable failure) {
        rules.recordConditionTrialFailure(condition);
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
        boolean equivalent(Inputs other) {
            return host.equals(other.host) && Objects.equals(query, other.query) && unboundQuery == other.unboundQuery
                    && luck == other.luck && unboundLuck == other.unboundLuck
                    && (tool == null ? other.tool == null : other.tool != null && ItemStack.matches(tool, other.tool));
        }
    }

    private static final class Reading {
        private final Inputs inputs;
        private final LootTrialAccess access;
        private final TrialRandom random = new TrialRandom();
        private int hits;
        private int draws;
        private long nanos;
        private @Nullable String missing;
        private boolean deterministic;
        private boolean done;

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
        Yield() {
            super(null, null, false, false);
        }
    }
}
