package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Target;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramSampler.Drop;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramSampler.Unavailable;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleProvenance.Tier;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** 在服务端按抽次及有序修改器槽位推进隔离试抽。 */
final class BlackboxLootProbe {
    static final long TICK_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(4);
    private static final long COLD_LIMIT_NANOS = TimeUnit.MILLISECONDS.toNanos(250);
    private static final long SEVERE_CALL_NANOS = TimeUnit.MILLISECONDS.toNanos(40);
    private static final int SEVERE_CALLS = 3;
    private static final int INITIAL_EMPTY_DRAWS = 96;
    private static final int PREVIEW_DRAWS = 128;
    private static final int MAX_DRAWS = 1024;
    private static final int CALL_BUDGET = 2048;

    private final SimulationRequest request;
    private final Target target;
    private final List<List<Replay>> replays;
    private final Map<ResourceLocation, Integer> slowCalls;
    private final Set<ResourceLocation> fused;
    private final Consumer<ResourceLocation> trip;
    private final Map<ResourceLocation, Step> steps = new LinkedHashMap<>();
    private final ItemStack tool;
    private final ResourceLocation query;
    private final Random seeds;
    private int calls;
    private int draws;
    private int nextModifier;
    private @Nullable Replay activeReplay;
    private @Nullable List<Drop> output;
    private boolean previewSent;
    private boolean unavailable;

    @SuppressWarnings("resource") // 试抽站点借用服务端管理的世界。
    BlackboxLootProbe(SimulationRequest request, Target target, List<Region> programs,
                      Map<ResourceLocation, Integer> slowCalls, Set<ResourceLocation> fused, Consumer<ResourceLocation> trip) {
        this.request = request;
        this.target = target;
        this.slowCalls = slowCalls;
        this.fused = fused;
        this.trip = trip;
        query = request.plan().modifierTable();
        tool = request.input().params().createToolStack(target.site().level().registryAccess());
        seeds = new Random(31L * request.tableId().hashCode() + request.input().hashCode());
        var budget = new LootProgramSampler.ReplayBudget();
        var features = target.site().level().enabledFeatures();
        var compiled = new LinkedHashMap<Region, Replay>();
        for (var region : programs) {
            var program = region.program();
            var sampler = new LootProgramSampler(program, stack -> stack.isItemEnabled(features),
                    request.catalogView(), seeds.nextLong(), budget);
            int stop = 0;
            for (int index = 0; index < program.modifiers().size(); index++) {
                var modifier = program.modifiers().get(index);
                String owner = target.owners().get(modifier.id());
                if (owner != null && modifier.provenance().tier() == Tier.OPAQUE_FALLBACK) {
                    steps.computeIfAbsent(modifier.id(), id -> new Step(owner));
                    stop = index + 1;
                }
            }
            compiled.put(region, new Replay(program.modifiers().subList(0, stop), sampler));
        }
        var dimension = target.key().dimension().location();
        var inDimension = compiled.entrySet().stream().filter(entry -> entry.getKey().matches(Axis.DIMENSION, dimension))
                .toList();
        replays = target.key().biomes().stream().map(biome -> {
            var key = biome.unwrapKey().orElseThrow().location();
            var inBiome = inDimension.stream().filter(entry -> entry.getKey().matches(Axis.BIOME, key))
                    .map(Map.Entry::getValue).toList();
            // 同步位置以实地群系执行，冻结的前序规则能提供的是所选场景的代表列表。
            return inBiome.isEmpty() && target.site().biomes().isEmpty()
                    ? compiled.values().stream().toList() : inBiome;
        }).toList();
        unavailable = replays.stream().anyMatch(List::isEmpty);
    }

    boolean advance(long deadline) {
        while (System.nanoTime() < deadline && !finished()) {
            try {
                advanceStep();
            } catch (Unavailable gap) {
                unavailable = true;
                Constants.LOG.debug("{}Blackbox loot probe base replay stopped: table={} draws={} reason={}",
                        Constants.LOG_TAG, request.tableId(), draws, gap.getMessage());
            }
        }
        return finished();
    }

    boolean previewReady() {
        if (previewSent || draws < PREVIEW_DRAWS || steps.values().stream().allMatch(step -> step.items.isEmpty())) {
            return false;
        }
        previewSent = true;
        return true;
    }

    private boolean finished() {
        return unavailable || draws >= MAX_DRAWS || output == null && (calls >= CALL_BUDGET
                || steps.entrySet().stream().noneMatch(entry -> !entry.getValue().empty && !fused.contains(entry.getKey())));
    }

    private void advanceStep() {
        if (output == null) {
            var candidates = replays.get(draws % replays.size());
            activeReplay = candidates.get(draws / replays.size() % candidates.size());
            output = activeReplay.sampler().startProbeDraw();
        }
        var replay = Objects.requireNonNull(activeReplay);
        if (nextModifier == replay.modifiers().size()) {
            draws++;
            nextModifier = 0;
            output = null;
            return;
        }
        var modifier = replay.modifiers().get(nextModifier++);
        if (modifier.provenance().tier() != Tier.OPAQUE_FALLBACK) {
            replay.sampler().applyProbeModifier(modifier, output);
            return;
        }
        var step = steps.get(modifier.id());
        if (step == null || step.empty || fused.contains(modifier.id())) return;
        if (calls >= CALL_BUDGET) {
            output = null;
            return;
        }
        run(modifier.id(), step, output);
    }

    private void run(ResourceLocation modifier, Step step, List<Drop> previous) {
        var input = previous.stream().map(Drop::stack).toList();
        var trial = new BlackboxLootTrial(modifier, query, target.site(), draws, tool,
                request.input().params().luck(), seeds.nextLong(), input);
        boolean cold = !slowCalls.containsKey(modifier);
        long start = System.nanoTime();
        List<ItemStack> result;
        try {
            var reading = Services.PLATFORM.probeBlackboxLoot(trial);
            if (reading.isEmpty()) {
                unavailable = true;
                Constants.LOG.debug("{}Blackbox loot probe unavailable: table={} modifier={}",
                        Constants.LOG_TAG, request.tableId(), modifier);
                return;
            }
            result = reading.get();
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            fuse(modifier, "exception", System.nanoTime() - start, failure);
            return;
        }
        long elapsed = System.nanoTime() - start;
        calls++;
        step.calls++;
        if (cold) {
            slowCalls.put(modifier, 0);
            if (elapsed > COLD_LIMIT_NANOS) {
                Constants.LOG.warn("{}Slow blackbox loot probe cold start: table={} modifier={} elapsed_ms={}",
                        Constants.LOG_TAG, request.tableId(), modifier, TimeUnit.NANOSECONDS.toMillis(elapsed));
            }
        } else {
            int consecutive = elapsed > SEVERE_CALL_NANOS ? slowCalls.get(modifier) + 1 : 0;
            slowCalls.put(modifier, consecutive);
            if (consecutive >= SEVERE_CALLS) {
                fuse(modifier, "sustained_blocking", elapsed, null);
                return;
            }
        }

        var delta = difference(input, result);
        delta.added().forEach(id -> step.items.computeIfAbsent(id, ignored -> new BitSet()).set(draws));
        if (delta.removed() && !step.removals) {
            step.removals = true;
            Constants.LOG.info("{}Blackbox loot probe observed removal: table={} modifier={}",
                    Constants.LOG_TAG, request.tableId(), modifier);
        }
        if (delta.added().isEmpty() && !step.removals && step.items.isEmpty()
                && step.calls >= Math.max(INITIAL_EMPTY_DRAWS, target.site().biomes().size())) {
            step.empty = true;
            Constants.LOG.info("{}Blackbox loot probe stopped after empty draws: table={} modifier={} draws={}",
                    Constants.LOG_TAG, request.tableId(), modifier, step.calls);
        }
        previous.clear();
        for (var stack : result) {
            if (!stack.isEmpty()) previous.add(new Drop(stack, CatalogTopology.Route.ROOT));
        }
    }

    private void fuse(ResourceLocation modifier, String reason, long nanos, @Nullable Throwable failure) {
        trip.accept(modifier);
        Constants.LOG.warn("{}Blackbox loot probe fused: table={} modifier={} reason={} elapsed_ms={}",
                Constants.LOG_TAG, request.tableId(), modifier, reason, TimeUnit.NANOSECONDS.toMillis(nanos), failure);
    }

    BlackboxLootEvidence evidence() {
        var itemDraws = new HashMap<LootResultSignature, BitSet>();
        var groupDraws = new HashMap<String, BitSet>();
        steps.forEach((id, step) -> {
            if (fused.contains(id)) return;
            step.items.forEach((item, hits) -> {
                var signature = LootResultSignature.similarInjection(item, step.owner);
                itemDraws.computeIfAbsent(signature, ignored -> new BitSet()).or(hits);
                groupDraws.computeIfAbsent(step.owner, ignored -> new BitSet()).or(hits);
            });
        });
        return new BlackboxLootEvidence(sampled(itemDraws), sampled(groupDraws), steps.keySet().stream()
                .filter(id -> !fused.contains(id)).collect(Collectors.toUnmodifiableSet()));
    }

    private <K> Map<K, Probability.Sampled> sampled(Map<K, BitSet> entries) {
        var result = new LinkedHashMap<K, Probability.Sampled>();
        entries.forEach((key, hits) -> {
            int completedHits = hits.get(0, draws).cardinality();
            if (completedHits > 0) result.put(key, new Probability.Sampled(completedHits, draws));
        });
        return result;
    }

    void logFinished() {
        Constants.LOG.debug("{}Blackbox loot probe completed: table={} draws={} calls={} unavailable={}",
                Constants.LOG_TAG, request.tableId(), draws, calls, unavailable);
    }

    private static Difference difference(List<ItemStack> before, List<ItemStack> after) {
        var shares = new HashMap<StackType, Long>();
        for (var stack : before) if (!stack.isEmpty()) shares.merge(new StackType(stack), (long) stack.getCount(), Long::sum);
        for (var stack : after) if (!stack.isEmpty()) shares.merge(new StackType(stack), -(long) stack.getCount(), Long::sum);
        var added = new HashSet<ResourceLocation>();
        boolean removed = false;
        for (var entry : shares.entrySet()) {
            long remaining = entry.getValue();
            if (remaining < 0) added.add(BuiltInRegistries.ITEM.getKey(entry.getKey().stack().getItem()));
            if (remaining > 0) removed = true;
        }
        return new Difference(added, removed);
    }

    private record StackType(ItemStack stack) {
        @Override
        public boolean equals(Object other) {
            return other instanceof StackType(var candidate) && ItemStack.isSameItemSameComponents(stack, candidate);
        }

        @Override
        public int hashCode() {
            return ItemStack.hashItemAndComponents(stack);
        }
    }

    private record Difference(Set<ResourceLocation> added, boolean removed) {}
    private record Replay(List<LootProgram.Modifier> modifiers, LootProgramSampler sampler) {}

    record Region(LootEnvironment environment, LootProgram program) {
        boolean matches(Axis axis, ResourceLocation value) {
            return environment.domains().entrySet().stream().noneMatch(entry -> {
                var read = entry.getKey();
                return read.kind() == axis && read.offset().equals(BlockPos.ZERO)
                        && (read.entity().isEmpty() || read.entity().get() == EntityTarget.THIS)
                        && !entry.getValue().contains(value);
            });
        }
    }

    private static final class Step {
        private final String owner;
        private final Map<ResourceLocation, BitSet> items = new LinkedHashMap<>();
        private int calls;
        private boolean removals;
        private boolean empty;

        private Step(String owner) {
            this.owner = owner;
        }
    }
}
