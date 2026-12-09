package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** 主线程按实际输入积累条件样本，编译后只保留门控。 */
final class LootConditionTrials {
    private static final int MAX_DRAWS = 2048;
    private static final int MIN_DRAWS = 16;
    private static final long CONDITION_BUDGET = TimeUnit.MILLISECONDS.toNanos(2);
    private static final long SEED = 0x74C82B26L;
    private final LootRuleSet rules;
    private final Map<LootItemCondition, List<Reading>> readings = new IdentityHashMap<>();
    private long deadline;

    LootConditionTrials(LootRuleSet rules) {
        this.rules = rules;
    }

    void startRegion(long deadline) {
        this.deadline = deadline;
    }

    Gate bind(LootItemCondition condition, LootHost host, ItemStack stack, @Nullable ResourceLocation query,
              boolean unboundQuery, float luck, boolean unboundLuck) {
        var contract = rules.conditionSampling(condition);
        if (contract == null) return Gate.OPAQUE;
        if (condition.getReferencedContextParams().stream()
                .anyMatch(param -> param != LootContextParams.TOOL || !contract.readsTool())) return Gate.OPAQUE;
        if (contract.readsTool() && host.toolFact() == LootHost.Fact.UNBOUND
                || contract.readsQuery() && unboundQuery || contract.readsLuck() && unboundLuck) return Gate.OPAQUE;
        var tool = contract.readsTool() && host.tool() ? stack : null;
        var inputs = new Inputs(tool, contract.readsQuery() ? query : null, contract.readsLuck() ? luck : 0);
        var candidates = readings.computeIfAbsent(condition, ignored -> new ArrayList<>());
        var reading = candidates.stream().filter(candidate -> candidate.inputs.equivalent(inputs)).findFirst().orElse(null);
        if (reading == null) {
            reading = new Reading(inputs);
            candidates.add(reading);
        }
        if (!reading.done) observe(condition, contract, reading);
        if (reading.failed || reading.draws < MIN_DRAWS) return Gate.OPAQUE;
        return Gate.estimate((double) reading.hits / reading.draws);
    }

    private void observe(LootItemCondition condition, ConditionSampling contract, Reading reading) {
        var inputs = reading.inputs;
        while (reading.draws < MAX_DRAWS && reading.nanos < CONDITION_BUDGET) {
            if (System.nanoTime() >= deadline) throw new Yield();
            long start = System.nanoTime();
            try {
                if (contract.trial().test(reading.random, inputs.tool == null ? null : inputs.tool.copy(),
                        inputs.query, inputs.luck)) reading.hits++;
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

    private record Inputs(@Nullable ItemStack tool, @Nullable ResourceLocation query, float luck) {
        boolean equivalent(Inputs other) {
            return Objects.equals(query, other.query) && luck == other.luck
                    && (tool == null ? other.tool == null : other.tool != null && ItemStack.matches(tool, other.tool));
        }
    }

    private static final class Reading {
        private final Inputs inputs;
        private final RandomSource random = RandomSource.create(SEED);
        private int hits;
        private int draws;
        private long nanos;
        private boolean failed;
        private boolean done;

        private Reading(Inputs inputs) {
            this.inputs = inputs;
        }
    }

    static final class Yield extends RuntimeException {
        Yield() {
            super(null, null, false, false);
        }
    }
}
