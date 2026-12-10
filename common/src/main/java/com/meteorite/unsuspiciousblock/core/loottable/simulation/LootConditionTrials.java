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
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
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
    private static final long CONDITION_BUDGET = TimeUnit.MILLISECONDS.toNanos(2);
    private static final long SEED = 0x74C82B26L;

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

    Gate bind(LootItemCondition condition, LootPredicateReferences predicates, LootHost host, ItemStack stack,
              @Nullable ResourceLocation query,
              boolean unboundQuery, float luck, boolean unboundLuck, Gate unresolved) {
        var contract = rules.conditionSampling(condition);
        if (contract == null) {
            return unavailable(condition, query, "no_execution_contract", unresolved);
        }
        if (contract.readsQuery() && unboundQuery || contract.readsLuck() && unboundLuck) {
            return unavailable(condition, query, "unbound_query_or_luck", unresolved);
        }

        var references = new LinkedHashSet<>(contract.additionalParams());
        if (!collectParams(condition, predicates, references)) {
            return unavailable(condition, query, "missing_predicate", unresolved);
        }
        var values = host.values();
        for (var parameter : references) {
            Fact fact = host.fact(parameter);
            if (fact == Fact.UNBOUND || fact == Fact.PRESENT && !hasTrialValue(parameter, values)) {
                return unavailable(condition, query, "unbound_parameter:" + parameter, unresolved);
            }
        }
        var selected = new Values(
                references.contains(LootContextParams.ENCHANTMENT_ACTIVE) ? values.enchantmentActive() : null,
                references.contains(LootContextParams.ENCHANTMENT_LEVEL) ? values.enchantmentLevel() : null,
                references.contains(LootContextParams.EXPLOSION_RADIUS) ? values.explosionRadius() : null);
        ItemStack tool = references.contains(LootContextParams.TOOL) && host.tool() ? stack : null;
        var inputs = new Inputs(tool, selected, contract.readsQuery() ? query : null, contract.readsLuck() ? luck : 0);
        var candidates = readings.computeIfAbsent(condition, ignored -> new ArrayList<>());
        for (Reading candidate : candidates) {
            if (candidate.inputs.equivalent(inputs)) {
                return measure(condition, candidate, unresolved);
            }
        }
        var parameterSet = LootContextParamSet.builder();
        references.forEach(parameterSet::optional);
        var reading = new Reading(inputs, parameterSet.build());
        candidates.add(reading);
        return measure(condition, reading, unresolved);
    }

    private static boolean hasTrialValue(LootContextParam<?> param, Values values) {
        return param == LootContextParams.TOOL
                || param == LootContextParams.ENCHANTMENT_ACTIVE && values.enchantmentActive() != null
                || param == LootContextParams.ENCHANTMENT_LEVEL && values.enchantmentLevel() != null
                || param == LootContextParams.EXPLOSION_RADIUS && values.explosionRadius() != null;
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
        if (reading.failed || reading.draws < MIN_DRAWS) {
            return unavailable(condition, reading.inputs.query(), reading.failed ? "condition_failed" : "insufficient_samples",
                    unresolved);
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
        while (reading.draws < MAX_DRAWS && reading.nanos < CONDITION_BUDGET) {
            if (System.nanoTime() >= deadline) {
                throw new Yield();
            }
            long start = System.nanoTime();
            try {
                if (condition.test(context(reading))) {
                    reading.hits++;
                }
                reading.draws++;
            } catch (RuntimeException | LinkageError | AssertionError failure) {
                var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
                Constants.LOG.debug("{}Loot condition trial failed for {}", Constants.LOG_TAG, id, failure);
                reading.failed = true;
                break;
            } finally {
                reading.nanos += System.nanoTime() - start;
            }
        }
        reading.done = true;
    }

    private LootContext context(Reading reading) {
        var inputs = reading.inputs;
        var values = inputs.values();
        ItemStack tool = inputs.tool();
        var params = new LootParams.Builder(level)
                .withLuck(inputs.luck())
                .withOptionalParameter(LootContextParams.TOOL, tool == null ? null : tool.copy())
                .withOptionalParameter(LootContextParams.ENCHANTMENT_ACTIVE, values.enchantmentActive())
                .withOptionalParameter(LootContextParams.ENCHANTMENT_LEVEL, values.enchantmentLevel())
                .withOptionalParameter(LootContextParams.EXPLOSION_RADIUS, values.explosionRadius());
        var builder = new LootContext.Builder(params.create(reading.parameters))
                .withOptionalRandomSource(reading.random);
        if (inputs.query() != null) {
            Services.PLATFORM.bindLootTrialQuery(builder, inputs.query());
        }
        return builder.create(Optional.empty());
    }

    private record Inputs(@Nullable ItemStack tool, Values values, @Nullable ResourceLocation query, float luck) {
        boolean equivalent(Inputs other) {
            return Objects.equals(query, other.query) && luck == other.luck && values.equals(other.values)
                    && (tool == null ? other.tool == null : other.tool != null && ItemStack.matches(tool, other.tool));
        }
    }

    private static final class Reading {
        private final Inputs inputs;
        private final LootContextParamSet parameters;
        private final RandomSource random = RandomSource.create(SEED);
        private int hits;
        private int draws;
        private long nanos;
        private boolean failed;
        private boolean done;

        private Reading(Inputs inputs, LootContextParamSet parameters) {
            this.inputs = inputs;
            this.parameters = parameters;
        }
    }

    static final class Yield extends RuntimeException {
        Yield() {
            super(null, null, false, false);
        }
    }
}
