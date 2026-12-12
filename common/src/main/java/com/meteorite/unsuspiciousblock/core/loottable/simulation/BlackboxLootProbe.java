package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 在服务端按抽次及有序修改器槽位推进隔离试抽。 */
final class BlackboxLootProbe {
    static final long TICK_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(4);
    private static final long COLD_LIMIT_NANOS = TimeUnit.MILLISECONDS.toNanos(250);
    private static final long SEVERE_CALL_NANOS = TimeUnit.MILLISECONDS.toNanos(40);
    private static final int SEVERE_CALLS = 3;
    private static final int INITIAL_EMPTY_DRAWS = 96;
    private static final int MAX_DRAWS = 1024;
    private static final int CALL_BUDGET = 2048;

    private final SimulationRequest request;
    private final Target target;
    private final List<Scenario> scenarios;
    private final BlackboxLootTrial.Session session = new BlackboxLootTrial.Session();
    private final Set<ItemStack> uncertain = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<LootResultSignature> discoveries = new HashSet<>();
    private final BlackboxConfirmation confirmation;
    private final SimulationMeasurement base;
    private final boolean completeCapture;
    private final int explorationDraws;
    private final int drawLimit;
    private boolean changed;
    private boolean confirming;
    private Set<String> prefix = Set.of();
    private final Map<ResourceLocation, Integer> slowCalls;
    private final Set<ResourceLocation> fused;
    private final Consumer<ResourceLocation> trip;
    private final Map<ResourceLocation, Step> steps = new LinkedHashMap<>();
    private final ItemStack tool;
    private final ResourceLocation query;
    private final long batchSeed;
    private int calls;
    private int draws;
    private int nextModifier;
    private @Nullable Scenario activeScenario;
    private @Nullable List<Drop> output;
    private boolean unavailable;

    @SuppressWarnings("resource") // 试抽站点借用服务端管理的世界。
    BlackboxLootProbe(SimulationRequest request, Target target, List<Region> programs,
                      SimulationMeasurement base, boolean completeCapture,
                      Map<ResourceLocation, Integer> slowCalls, Set<ResourceLocation> fused, Consumer<ResourceLocation> trip) {
        this.request = request;
        this.base = base;
        this.completeCapture = completeCapture;
        confirmation = BlackboxConfirmation.forRequest(request, target.site().level().registryAccess());
        this.target = target;
        this.slowCalls = slowCalls;
        this.fused = fused;
        this.trip = trip;
        query = request.plan().modifierTable();
        tool = request.input().params().createToolStack(target.site().level().registryAccess());
        discoveries.addAll(target.batch().candidates());
        batchSeed = LootCacheDigest.of(writer -> {
            writer.text(request.ref().address().toString());
            writer.text(request.input().key());
            writer.text(target.key().dimension().location().toString());
            writer.integer(target.batch().index());
        }).first();
        var budget = new LootProgramSampler.ReplayBudget();
        var features = target.site().level().enabledFeatures();
        var owners = new HashMap<ResourceLocation, String>();
        target.modifiers().forEach(rule -> owners.put(rule.id(), rule.owner()));
        var compiled = new LinkedHashMap<Region, Replay>();
        for (var region : programs.stream().sorted(Comparator.comparing(Region::stableKey)).toList()) {
            var program = region.program();
            var sampler = new LootProgramSampler(program, stack -> stack.isItemEnabled(features),
                    request.catalogView(), batchSeed ^ region.stableKey().hashCode(), budget);
            int slots = 0;
            for (int index = 0; index < program.modifiers().size(); index++) {
                var modifier = program.modifiers().get(index);
                String owner = owners.get(modifier.id());
                if (owner != null && modifier.provenance().tier() == Tier.OPAQUE_FALLBACK) {
                    steps.computeIfAbsent(modifier.id(), id -> new Step(owner));
                    slots++;
                }
            }
            compiled.put(region, new Replay(program.modifiers(), sampler, slots));
        }
        var dimension = target.key().dimension().location();
        var inDimension = compiled.entrySet().stream().filter(entry -> entry.getKey().matches(Axis.DIMENSION, dimension))
                .toList();
        var planned = new ArrayList<Scenario>();
        int maxSlots = 1;
        for (int biome = 0; biome < target.replayBiomes().size(); biome++) {
            var id = target.replayBiomes().get(biome).unwrapKey().orElseThrow().location();
            var matches = inDimension.stream().filter(entry -> entry.getKey().matches(Axis.BIOME, id))
                    .map(Map.Entry::getValue).toList();
            if (matches.isEmpty()) unavailable = true;
            for (int region = 0; region < matches.size(); region++) {
                var replay = matches.get(region);
                maxSlots = Math.max(maxSlots, replay.slots());
                planned.add(new Scenario(new BlackboxConfirmation.Stratum(id, region), biome, replay));
            }
        }
        // 只在已编译的合法组合内，先覆盖基准和单轴变化，再补跨群系的区域组合。
        if (!planned.isEmpty()) {
            var anchor = planned.getFirst();
            planned.sort(Comparator.comparingInt((Scenario scenario) -> scenario.distance(anchor))
                    .thenComparingInt(scenario -> scenario.stratum().region()));
        }
        scenarios = List.copyOf(planned);
        explorationDraws = Math.max(SamplingPlan.FIRST, scenarios.size());
        int capacity = Math.min(MAX_DRAWS, CALL_BUDGET / maxSlots);
        int perLayer = Math.max(0, capacity - explorationDraws) / Math.max(1, scenarios.size());
        drawLimit = perLayer == 0 ? capacity : explorationDraws + SamplingPlan.checkpoint(perLayer) * scenarios.size();
        unavailable |= scenarios.isEmpty() || steps.isEmpty();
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

    private boolean finished() {
        if (unavailable || draws >= drawLimit) return true;
        if (output != null || changed || draws < Math.max(INITIAL_EMPTY_DRAWS, explorationDraws)) return false;
        int completed = draws - explorationDraws;
        int perLayer = completed / scenarios.size();
        return !confirming || completed % scenarios.size() == 0 && perLayer >= SamplingPlan.FIRST
                && SamplingPlan.checkpoint(perLayer) == perLayer;
    }

    static long drawSeed(long batchSeed, BlackboxConfirmation.Stratum stratum, boolean confirming, int ordinal) {
        return LootCacheDigest.of(writer -> {
            writer.text(Long.toString(batchSeed));
            writer.text(confirming ? "confirmation" : "exploration");
            writer.text(stratum.biome().toString());
            writer.integer(stratum.region());
            writer.integer(ordinal);
        }).first();
    }

    private void advanceStep() {
        if (!target.site().loaded()) throw new Unavailable("site_unloaded");
        if (output == null) {
            if (draws == explorationDraws && completeCapture) {
                var strata = scenarios.stream().map(Scenario::stratum).toList();
                boolean plainPrefix = scenarios.size() == 1 && scenarios.getFirst().replay().modifiers().stream()
                        .allMatch(slot -> slot.provenance().tier() == Tier.OPAQUE_FALLBACK);
                confirming = confirmation.freeze(discoveries, strata, base, plainPrefix);
            }
            int index = confirming ? draws - explorationDraws : draws;
            var selected = scenarios.get(index % scenarios.size());
            activeScenario = selected;
            session.begin();
            uncertain.clear();
            long seed = drawSeed(batchSeed, selected.stratum(), confirming, index / scenarios.size());
            output = selected.replay().sampler().startProbeDraw(seed);
            if (confirming) prefix = confirmation.prefix(output);
        }
        var scenario = Objects.requireNonNull(activeScenario);
        var replay = scenario.replay();
        if (nextModifier == replay.modifiers().size()) {
            if (confirming) confirmation.commit(scenario.stratum(), prefix, output, uncertain);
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
        if (step == null || fused.contains(modifier.id()) || calls >= CALL_BUDGET) {
            throw new Unavailable("incomplete_chain:" + modifier.id());
        }
        run(modifier.id(), step, output, scenario);
    }

    private void run(ResourceLocation modifier, Step step, List<Drop> previous, Scenario scenario) {
        var prior = new IdentityHashMap<ItemStack, Drop>();
        var input = new ArrayList<ItemStack>(previous.size());
        var remaining = new IdentityHashMap<ItemStack, Integer>();
        var nativeItems = session.items();
        nativeItems.clear();
        for (var drop : previous) {
            var stack = drop.stack();
            var snapshot = stack.copy();
            nativeItems.add(stack);
            input.add(snapshot);
            remaining.merge(stack, 1, Integer::sum);
            prior.put(stack, new Drop(snapshot, drop.route()));
        }
        var trial = new BlackboxLootTrial(modifier, query, target.site(), scenario.biomeIndex(), tool,
                request.input().params().luck(), scenario.replay().sampler().drawRandom(), session);
        calls++;
        boolean cold = !slowCalls.containsKey(modifier);
        long start = System.nanoTime();
        List<ItemStack> result;
        try {
            var reading = Services.PLATFORM.isolatedLootReplay().flatMap(replay -> replay.apply(trial));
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
        if (Constants.LOOT_PROFILE_ENABLED) step.nanos += elapsed;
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
        changed |= delta.removed() || !delta.added().isEmpty();
        for (var item : delta.added()) {
            discoveries.add(LootResultSignature.similarInjection(item, step.owner));
        }
        // 同名旧栈全部原样留存时，额外的独立栈有确定来源；旧份额消失时保留复制歧义。
        for (var stack : result) {
            var before = prior.get(stack);
            if (before != null && stack.getItem() == before.item() && stack.getCount() >= before.stack().getCount()) {
                remaining.computeIfPresent(stack, (key, count) -> count == 1 ? null : count - 1);
            }
        }
        var displaced = new HashSet<ResourceLocation>();
        for (var stack : remaining.keySet()) displaced.add(BuiltInRegistries.ITEM.getKey(prior.get(stack).item()));
        previous.clear();
        for (var stack : result) {
            if (stack.isEmpty()) continue;
            var before = prior.get(stack);
            var item = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (before == null) {
                if (displaced.contains(item)) uncertain.add(stack);
                previous.add(new Drop(stack, CatalogTopology.Route.ROOT.enterInjection(step.owner, true)));
            } else {
                if (stack.getCount() > before.stack().getCount() || stack.getItem() != before.item()) {
                    uncertain.add(stack);
                }
                previous.add(new Drop(stack, before.route()));
            }
        }
    }

    private void fuse(ResourceLocation modifier, String reason, long nanos, @Nullable Throwable failure) {
        unavailable = true;
        trip.accept(modifier);
        Constants.LOG.warn("{}Blackbox loot probe fused: table={} modifier={} reason={} elapsed_ms={}",
                Constants.LOG_TAG, request.tableId(), modifier, reason, TimeUnit.NANOSECONDS.toMillis(nanos), failure);
    }

    BlackboxLootEvidence evidence() {
        var covered = new HashSet<>(target.key().modifiers());
        covered.removeAll(fused);
        String status = confirmation.coverage().name();
        if (unavailable || covered.size() != target.key().modifiers().size()) {
            status = "INCOMPLETE_CHAIN";
        } else if (!completeCapture) {
            status = "INCOMPLETE_CAPTURE";
        }
        var late = new HashSet<>(discoveries);
        late.removeIf(confirmation::registered);
        var batch = new BlackboxLootEvidence.Batch(target.batch().index(), status, late);
        return new BlackboxLootEvidence(discoveries, covered, confirmation.results(), batch);
    }

    void logFinished() {
        if (!Constants.LOOT_PROFILE_ENABLED) return;
        long nanos = steps.values().stream().mapToLong(step -> step.nanos).sum();
        Constants.LOG.debug("{}Blackbox loot probe completed: table={} draws={} calls={} unavailable={} strata={} confirmation={} native_us={}",
                Constants.LOG_TAG, request.tableId(), draws, calls, unavailable, scenarios.size(),
                confirming ? draws - explorationDraws : 0, TimeUnit.NANOSECONDS.toMicros(nanos));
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
    private record Replay(List<LootProgram.Modifier> modifiers, LootProgramSampler sampler, int slots) {}
    private record Scenario(BlackboxConfirmation.Stratum stratum, int biomeIndex, Replay replay) {
        int distance(Scenario anchor) {
            return (biomeIndex == anchor.biomeIndex ? 0 : 1) + (replay == anchor.replay ? 0 : 1);
        }
    }

    record Region(LootEnvironment environment, LootProgram program) {
        String stableKey() {
            return environment.domains().entrySet().stream()
                    .map(entry -> entry.getKey() + "=" + entry.getValue().stream().sorted().toList())
                    .sorted().toList().toString();
        }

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
        private long nanos;

        private Step(String owner) {
            this.owner = owner;
        }
    }
}
