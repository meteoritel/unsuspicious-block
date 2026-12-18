package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager;
import java.util.ArrayDeque;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Slot;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Effect;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Call;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Range;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Solution;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Operation;
import java.util.SplittableRandom;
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
    private static final int STRATIFIED_BIOMES = 8;
    private static final double SCREEN_ERROR = 0.05;
    private static final double SCREEN_RATE = 0.025;
    private static final ResourceLocation MIXED = ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "mixed_biomes");

    private enum Phase { SCREEN, EXPLORE, CONFIRM, COMPLETE }
    private final List<Scenario> scenarios = new ArrayList<>();
    private final List<Layer> layers = new ArrayList<>();
    private final Set<LootResultSignature> candidates = new HashSet<>();
    private final SplittableRandom pilot;
    private final SplittableRandom exploration;
    private final SplittableRandom estimation;
    private final int pilotDraws;
    private Phase phase = Phase.SCREEN;
    private int cursor;
    private int round;
    private int completed;
    private boolean mixed;
    private boolean collapsed;
    private boolean preview;
    private boolean unavailable;
    private @Nullable String stopReason;
    private long calls;
    private long draws;

    private final SimulationRequest request;
    private final Target target;
    private final BlackboxLootTrial.Session session;
    private final Set<ItemStack> uncertain = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<LootResultSignature> discoveries = new HashSet<>();
    private BlackboxConfirmation confirmation;
    private final SimulationMeasurement base;
    private final boolean completeCapture;
    private Set<String> prefix = Set.of();
    private final Set<ResourceLocation> fused;
    private final Consumer<ResourceLocation> trip;
    private final Map<ResourceLocation, Step> steps = new LinkedHashMap<>();
    private final ResourceLocation query;
    private final Map<Call, Integer> vector = new HashMap<>();
    private final Set<ItemStack> decomposed = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean restart;
    private final Map<ChildCallKey, Solution> solutions;
    private int nextModifier;
    private @Nullable Scenario activeScenario;
    private @Nullable List<Drop> output;

    @SuppressWarnings("resource") // 试抽站点借用服务端管理的世界。
    BlackboxLootProbe(SimulationRequest request, Target target, List<Region> programs,
                      SimulationMeasurement base, boolean completeCapture,
                      Map<ChildCallKey, Solution> solutions, Set<ResourceLocation> fused, Consumer<ResourceLocation> trip) {
        this.request = request;
        this.solutions = solutions;
        this.base = base;
        this.completeCapture = completeCapture;
        confirmation = BlackboxConfirmation.forRequest(request, target.site().level().registryAccess());
        this.target = target;
        var settings = ServerLootTableConfigManager.effectiveSettings();
        session = new BlackboxLootTrial.Session(id -> !fused.contains(id) && settings.allowsBlackboxProbe(id));
        this.fused = fused;
        this.trip = trip;
        query = request.plan().modifierTable();
        discoveries.addAll(target.batch().candidates());
        long batchSeed = LootCacheDigest.of(writer -> {
            writer.text(request.ref().address().toString());
            writer.text(request.input().key());
            writer.text(target.key().dimension().location().toString());
            writer.integer(target.batch().index());
        }).first();
        var streams = new SplittableRandom(batchSeed);
        pilot = streams.split();
        exploration = streams.split();
        estimation = streams.split();
        pilotDraws = (int) Math.ceil(Math.log(SCREEN_ERROR / target.modifiers().size()) / Math.log1p(-SCREEN_RATE));

        var features = target.site().level().enabledFeatures();
        for (var rule : target.modifiers()) {
            var step = new Step(rule);
            var slot = new Slot(request.tableId(), query, rule.id());
            solutions.forEach((key, solution) -> {
                var site = key.site(slot);
                if (request.callGroups().get(key.tableId()).stream().anyMatch(address -> address.path().getLast().equals(site))) {
                    step.keys.add(key);
                }
            });
            steps.put(rule.id(), step);
        }
        var compiled = new LinkedHashMap<Region, Replay>();
        for (var region : programs.stream().sorted(Comparator.comparing(Region::stableKey)).toList()) {
            var program = region.program();
            var sampler = LootProgramSampler.forProbe(program, stack -> stack.isItemEnabled(features),
                    request.catalogView(), batchSeed);
            compiled.put(region, new Replay(region.environment(), program.modifiers(), sampler));
        }
        var dimension = target.key().dimension().location();
        var inDimension = compiled.entrySet().stream().filter(entry -> entry.getKey().matches(Axis.DIMENSION, dimension))
                .toList();
        for (int biome = 0; biome < target.replayBiomes().size(); biome++) {
            var id = target.replayBiomes().get(biome).unwrapKey().orElseThrow().location();
            var matches = inDimension.stream().filter(entry -> entry.getKey().matches(Axis.BIOME, id))
                    .map(Map.Entry::getValue).toList();
            if (matches.isEmpty()) stop("missing_biome_region:" + id);
            for (int region = 0; region < matches.size(); region++) {
                var replay = matches.get(region);
                scenarios.add(new Scenario(new BlackboxConfirmation.Stratum(id, region), biome, replay));
            }
        }
        if (scenarios.isEmpty()) {
            stop("empty_scenarios");
        } else if (steps.isEmpty()) {
            stop("empty_steps");
        } else if (!unavailable && screeningComplete()) {
            // 仅存在限定表域的修改器时，早筛不会剪枝任何槽位，直接进入探索以减少无效调用。
            startExploration();
        }
    }

    private boolean screeningComplete() {
        return steps.values().stream().noneMatch(step -> step.broad && !step.changed && !step.skipped);
    }

    private void stop(String reason) {
        unavailable = true;
        if (stopReason == null) {
            stopReason = reason;
        }
    }

    /** 仅在分层时按实际后缀确定能否合成终表。撤销透传后从完整后缀重新推导。 */
    private Map<Call, Map<String, Range>> factors(Scenario scenario) {
        if (solutions.isEmpty()) return Map.of();
        var factors = new LinkedHashMap<Call, Map<String, Range>>();
        var replay = scenario.replay();
        boolean survives = true;
        for (var modifier : replay.modifiers().reversed()) {
            var step = steps.get(modifier.id());
            if (step != null && !step.fallback && !step.keys.isEmpty()) {
                var slot = new Slot(request.tableId(), query, modifier.id());
                for (var key : step.keys) {
                    var events = solutions.get(key).factors(replay.environment(), target.key().dimension().location(),
                            scenario.stratum().biome(), key.site(slot), step.owner, survives);
                    if (events.isEmpty()) {
                        step.fallback = true;
                        return Map.of();
                    }
                    factors.put(new Call(modifier.id(), key), events);
                }
                continue;
            }
            survives &= modifier.paths().stream().allMatch(path -> path.operation() == Operation.APPEND
                    || path.operation() == Operation.UNKNOWN_APPEND);
        }
        return factors;
    }

    private void startExploration() {
        if (steps.values().stream().allMatch(step -> step.skipped)) {
            phase = Phase.COMPLETE;
            return;
        }
        var byScenario = new IdentityHashMap<Scenario, Map<Call, Map<String, Range>>>();
        int eligible;
        do {
            eligible = activeSlots();
            for (var scenario : scenarios) byScenario.put(scenario, factors(scenario));
        } while (eligible != activeSlots());
        boolean distinctEnvironments = byScenario.values().stream().distinct().limit(2).count() > 1;
        int biomes = target.replayBiomes().size();
        boolean readsBiome = steps.values().stream().anyMatch(step -> step.access.biome);
        collapsed = !distinctEnvironments && !readsBiome && biomes > 1 && samePrograms(biomes);
        mixed = !distinctEnvironments && !collapsed && biomes > STRATIFIED_BIOMES;
        var grouped = new LinkedHashMap<BlackboxConfirmation.Stratum, List<Scenario>>();
        for (var scenario : scenarios) {
            if (collapsed && scenario.biomeIndex() != 0) {
                continue;
            }
            var key = scenario.stratum();
            if (mixed) {
                key = new BlackboxConfirmation.Stratum(MIXED, key.region());
            }
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(scenario);
        }
        grouped.forEach((key, choices) -> {
            var factors = byScenario.get(choices.getFirst());
            layers.add(new Layer(key, choices, grouped.size(), new ChildProbabilityMath(factors)));
        });
        if (distinctEnvironments) {
            var shared = new HashSet<String>();
            for (var layer : layers) shared.addAll(layer.histogram.targets());
            for (var layer : layers) layer.histogram.includeTargets(shared);
        }
        phase = Phase.EXPLORE;
    }

    private int activeSlots() {
        return (int) steps.values().stream().filter(step -> !step.fallback && !step.keys.isEmpty()).count();
    }

    private boolean samePrograms(int biomes) {
        // 每个程序在每个群系中至多出现一次。只有程序集合完全一致才可合层。
        var coverage = new IdentityHashMap<Replay, Integer>();
        for (var scenario : scenarios) coverage.merge(scenario.replay(), 1, Integer::sum);
        return coverage.values().stream().allMatch(count -> count == biomes);
    }

    @SuppressWarnings("resource") // 世界由服务端持有。
    private void finishDraw(Scenario scenario) {
        draws++;
        nextModifier = 0;
        if (phase == Phase.SCREEN) {
            if (draws >= pilotDraws || screeningComplete()) {
                startExploration();
            }
        } else if (restart || collapsed && steps.values().stream().anyMatch(step -> step.access.biome)) {
            // 延迟到随机门控之后的首次读取使合层失效。保留候选，重新使用独立的分层样本。
            restart = false;
            layers.clear();
            completed = 0;
            cursor = 0;
            confirmation = BlackboxConfirmation.forRequest(request, target.site().level().registryAccess());
            startExploration();
        } else {
            var layer = layers.get(cursor);
            boolean done;
            if (phase == Phase.EXPLORE) {
                layer.histogram.explore(vector);
                done = layer.exploration.observe(candidates);
            } else {
                var residual = Objects.requireNonNull(output);
                if (!decomposed.isEmpty()) residual.removeIf(drop -> decomposed.contains(drop.stack()));
                done = confirmation.commit(layer.stratum, prefix, residual, uncertain, vector,
                        scenario.replay().sampler().enteredChildren());
            }
            if (done) {
                layer.finished = true;
                completed++;
            }
            if (completed == layers.size()) {
                boolean nextBatch = phase == Phase.EXPLORE
                        || discoveries.stream().anyMatch(item -> !confirmation.registered(item));
                if (steps.values().stream().anyMatch(step -> step.newEdge && !step.invalid)) {
                    // 新代次会签发子调用。当前图上继续确认叶子会丢失稀有候选，并为过期地址分配分母。
                    stop("discovered_new_child_edge");
                    output = null;
                    return;
                }
                if (completeCapture && nextBatch) {
                    var strata = new LinkedHashMap<BlackboxConfirmation.Stratum, ChildProbabilityMath>();
                    for (var entry : layers) strata.put(entry.stratum, entry.histogram);
                    boolean plain = layers.size() == 1 && !mixed && scenario.replay().modifiers().size() == 1
                            && scenario.replay().modifiers().getFirst().provenance().tier() == Tier.OPAQUE_FALLBACK;
                    confirmation.freeze(discoveries, strata, base, plain, ++round);
                    layers.forEach(entry -> entry.finished = false);
                    completed = 0;
                    preview = !discoveries.isEmpty();
                    phase = Phase.CONFIRM;
                } else {
                    phase = Phase.COMPLETE;
                }
            }
            if (phase != Phase.COMPLETE) {
                do {
                    cursor = (cursor + 1) % layers.size();
                } while (layers.get(cursor).finished);
            }
        }
        output = null;
    }

    boolean takePreview() {
        boolean pending = preview;
        preview = false;
        return pending;
    }

    boolean advance(long deadline) {
        while (System.nanoTime() < deadline && !finished()) {
            try {
                advanceStep();
            } catch (Unavailable gap) {
                stop("base_replay:" + gap.getMessage());
                Constants.LOG.debug("{}Blackbox loot probe base replay stopped: table={} draws={} reason={}",
                        Constants.LOG_TAG, request.tableId(), draws, gap.getMessage());
            }
        }
        return finished();
    }

    private boolean finished() {
        return unavailable || phase == Phase.COMPLETE;
    }

    private void advanceStep() {
        if (!target.site().loaded()) {
            throw new Unavailable("site_unloaded");
        }
        if (output == null) {
            var random = switch (phase) {
                case SCREEN -> pilot;
                case EXPLORE -> exploration;
                case CONFIRM -> estimation;
                case COMPLETE -> throw new IllegalStateException("Completed trial");
            };
            var choices = phase == Phase.SCREEN ? scenarios : layers.get(cursor).choices;
            var selected = choices.get(random.nextInt(choices.size()));
            activeScenario = selected;
            session.begin();
            uncertain.clear();
            vector.clear();
            decomposed.clear();
            candidates.clear();
            output = selected.replay().sampler().startProbeDraw(random.nextLong());
            if (phase == Phase.CONFIRM) {
                prefix = confirmation.prefix(output);
            }
        }
        var scenario = Objects.requireNonNull(activeScenario);
        var replay = scenario.replay();
        if (nextModifier == replay.modifiers().size()) {
            finishDraw(scenario);
            return;
        }

        var modifier = replay.modifiers().get(nextModifier++);
        if (modifier.provenance().tier() != Tier.OPAQUE_FALLBACK) {
            replay.sampler().applyProbeModifier(modifier, output);
            return;
        }
        var step = steps.get(modifier.id());
        if (step == null || fused.contains(modifier.id())) {
            throw new Unavailable("incomplete_chain:" + modifier.id());
        }
        if (!step.skipped) {
            run(modifier.id(), step, output, scenario);
        }
    }

    @SuppressWarnings("resource") // 试抽站点借用服务端管理的世界。
    private void run(ResourceLocation modifier, Step step, List<Drop> previous, Scenario scenario) {
        var input = new ArrayList<ItemStack>(previous.size());
        var nativeItems = session.items();
        nativeItems.clear();
        for (var drop : previous) {
            var stack = drop.stack();
            nativeItems.add(stack);
            input.add(stack.copy());
        }
        var trial = new BlackboxLootTrial(modifier, query, request.tableId(), target.site(), scenario.biomeIndex(),
                request.plan().host(), request.plan().scenario().profile(), scenario.replay().sampler().drawRandom(),
                session, step.access);
        calls++;
        long start = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
        List<ItemStack> result;
        try {
            var reading = Services.PLATFORM.isolatedLootReplay().flatMap(replay -> replay.apply(trial));
            if (reading.isEmpty()) {
                stop("replay_unavailable:" + modifier);
                Constants.LOG.debug("{}Blackbox loot probe unavailable: table={} modifier={}",
                        Constants.LOG_TAG, request.tableId(), modifier);
                return;
            }
            result = reading.get();
        } catch (ChildCallTrace.Blocked blocked) {
            stop("blocked_modifier:" + modifier);
            return;
        } catch (ChildCallTrace.Recursion cycle) {
            var trace = session.calls();
            ArchaeologyJournalServerCatalog.observeChildCalls(target.site().level().getServer(), trace.slot(),
                    trace.cyclicCalls(), Effect.NON_PASSTHROUGH, Origin.PROBE, true);
            stop("recursive_child_call:" + modifier);
            return;
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            stop("modifier_exception:" + modifier);
            trip.accept(modifier);
            Constants.LOG.warn("{}Blackbox loot probe fused: table={} modifier={}",
                    Constants.LOG_TAG, request.tableId(), modifier, failure);
            return;
        }
        if (Constants.LOOT_PROFILE_ENABLED) {
            step.nanos += System.nanoTime() - start;
        }

        boolean unchanged = sameOrder(input, result);
        var trace = session.calls();
        boolean called = !trace.counts().isEmpty();
        if (called || !unchanged) {
            var effect = trace.classify(input, result);
            boolean newKey = step.seen.addAll(trace.counts().keySet());
            boolean revoked = effect != Effect.APPEND_VERBATIM && !step.invalid;
            step.invalid |= revoked;
            if (newKey || revoked && (!step.seen.isEmpty() || !step.keys.isEmpty())) {
                boolean added = ArchaeologyJournalServerCatalog.observeChildCalls(target.site().level().getServer(),
                        trace.slot(), step.seen, step.invalid ? Effect.NON_PASSTHROUGH : effect, Origin.PROBE, false);
                step.newEdge |= added && !step.keys.containsAll(step.seen);
            }
            if (!step.fallback && (step.invalid || !step.keys.containsAll(trace.counts().keySet()))) {
                step.fallback = true;
                restart |= phase != Phase.SCREEN && !step.keys.isEmpty();
            }
        }
        boolean split = called && !step.fallback;
        if (split) {
            trace.counts().forEach((key, count) -> vector.put(new Call(modifier, key), count));
        }
        if (phase == Phase.SCREEN && step.broad) {
            step.changed |= called || !unchanged || !step.keys.isEmpty();
            step.skipped = !step.changed && ++step.attempts >= pilotDraws;
        }
        if (unchanged && sameStacks(previous, result)) return;
        if (split && (phase == Phase.SCREEN || layers.get(cursor).histogram.survives(modifier))) {
            appendChildren(previous, input, result, step);
            return;
        }
        for (var item : additions(input, result)) {
            var signature = LootResultSignature.similarInjection(item, step.owner);
            discoveries.add(signature);
            candidates.add(signature);
        }
        // 同名旧栈全部原样留存时，额外的独立栈有确定来源；旧份额消失时保留复制歧义。
        var prior = new IdentityHashMap<ItemStack, Drop>();
        var remaining = new IdentityHashMap<ItemStack, Integer>();
        for (int i = 0; i < previous.size(); i++) {
            var drop = previous.get(i);
            remaining.merge(drop.stack(), 1, Integer::sum);
            prior.put(drop.stack(), new Drop(input.get(i), drop.route(), drop.approximateEnchant()));
        }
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
                previous.add(new Drop(stack, CatalogTopology.Route.ROOT.enterInjection(step.owner, true), false));
            } else {
                if (stack.getCount() > before.stack().getCount() || stack.getItem() != before.item()) {
                    uncertain.add(stack);
                }
                previous.add(new Drop(stack, before.route(), before.approximateEnchant()));
            }
        }
    }

    /** 原列表可被复制或重排，按完整栈内容分派已有路径和新栈，保留后续修改器看到的真实顺序。 */
    private void appendChildren(List<Drop> previous, List<ItemStack> input, List<ItemStack> result, Step step) {
        var routes = new HashMap<ChildCallTrace.Stack, ArrayDeque<Drop>>();
        for (int index = 0; index < input.size(); index++) {
            var key = new ChildCallTrace.Stack(input.get(index));
            routes.computeIfAbsent(key, ignored -> new ArrayDeque<>()).add(previous.get(index));
        }
        previous.clear();
        var injection = CatalogTopology.Route.ROOT.enterInjection(step.owner, true);
        for (var stack : result) {
            if (stack.isEmpty()) continue;
            var donors = routes.get(new ChildCallTrace.Stack(stack));
            if (donors == null || donors.isEmpty()) {
                decomposed.add(stack);
                previous.add(new Drop(stack, injection, false));
            } else {
                var donor = donors.removeFirst();
                if (uncertain.contains(donor.stack())) uncertain.add(stack);
                if (decomposed.contains(donor.stack())) decomposed.add(stack);
                previous.add(new Drop(stack, donor.route(), donor.approximateEnchant()));
            }
        }
    }

    private static boolean sameStacks(List<Drop> before, List<ItemStack> after) {
        for (int i = 0; i < before.size(); i++) {
            if (before.get(i).stack() != after.get(i)) return false;
        }
        return true;
    }

    private static boolean sameOrder(List<ItemStack> before, List<ItemStack> after) {
        if (before.size() != after.size()) {
            return false;
        }
        for (int index = 0; index < before.size(); index++) {
            if (!ItemStack.matches(before.get(index), after.get(index))) {
                return false;
            }
        }
        return true;
    }

    BlackboxLootEvidence evidence() {
        var covered = new HashSet<>(target.key().modifiers());
        covered.removeAll(fused);
        String status = phase == Phase.COMPLETE ? "COMPLETE" : "EXPLORING";
        if (unavailable || covered.size() != target.key().modifiers().size()) {
            status = "INCOMPLETE_CHAIN";
        } else if (!completeCapture) {
            status = "INCOMPLETE_CAPTURE";
        }
        var late = new HashSet<>(discoveries);
        late.removeIf(confirmation::registered);
        var batch = new BlackboxLootEvidence.Batch(target.batch().index(), status, late);
        var reads = new BlackboxLootTrial.Access();
        var pruned = new HashSet<ResourceLocation>();
        steps.forEach((id, step) -> {
            reads.tool |= step.access.tool;
            reads.luck |= step.access.luck;
            reads.biome |= step.access.biome;
            reads.origin |= step.access.origin;
            if (step.skipped) {
                pruned.add(id);
            }
        });
        var dependencies = new BlackboxLootEvidence.Dependencies(reads.tool, reads.luck, reads.biome, reads.origin);
        var composition = batch.complete() ? confirmation.composition() : ChildProbabilityMath.Composition.EMPTY;
        return new BlackboxLootEvidence(discoveries, covered, confirmation.results(), batch, dependencies, mixed, pruned, composition);
    }

    void logFinished() {
        if (!Constants.LOOT_PROFILE_ENABLED) return;
        long nanos = steps.values().stream().mapToLong(step -> step.nanos).sum();
        var pruned = steps.entrySet().stream().filter(entry -> entry.getValue().skipped).map(Map.Entry::getKey).toList();
        Constants.LOG.info("{}Blackbox loot probe completed: table={} draws={} calls={} unavailable={} stop_reason={} strata={} mixed={} pruned={} native_us={}",
                Constants.LOG_TAG, request.tableId(), draws, calls, unavailable,
                stopReason == null ? "none" : stopReason, layers.size(), mixed, pruned,
                TimeUnit.NANOSECONDS.toMicros(nanos));
    }

    private static Set<ResourceLocation> additions(List<ItemStack> before, List<ItemStack> after) {
        var shares = new HashMap<StackType, Long>();
        for (var stack : before) if (!stack.isEmpty()) shares.merge(new StackType(stack), (long) stack.getCount(), Long::sum);
        for (var stack : after) if (!stack.isEmpty()) shares.merge(new StackType(stack), -(long) stack.getCount(), Long::sum);
        var added = new HashSet<ResourceLocation>();
        for (var entry : shares.entrySet()) {
            long remaining = entry.getValue();
            if (remaining < 0) added.add(BuiltInRegistries.ITEM.getKey(entry.getKey().stack().getItem()));
        }
        return added;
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

    private record Replay(LootEnvironment environment, List<LootProgram.Modifier> modifiers, LootProgramSampler sampler) {}
    private record Scenario(BlackboxConfirmation.Stratum stratum, int biomeIndex, Replay replay) {}

    private static final class Layer {
        private final BlackboxConfirmation.Stratum stratum;
        private final List<Scenario> choices;
        private final BlackboxExploration exploration;
        private final ChildProbabilityMath histogram;
        private boolean finished;

        private Layer(BlackboxConfirmation.Stratum stratum, List<Scenario> choices, int strata, ChildProbabilityMath histogram) {
            this.histogram = histogram;
            this.stratum = stratum;
            this.choices = choices;
            exploration = new BlackboxExploration(strata);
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
        private final BlackboxLootTrial.Access access = new BlackboxLootTrial.Access();
        private final boolean broad;
        private final Set<ChildCallKey> keys = new HashSet<>();
        private final Set<ChildCallKey> seen = new HashSet<>();
        private boolean fallback;
        private boolean invalid;
        private boolean newEdge;
        private int attempts;
        private boolean changed;
        private boolean skipped;
        private long nanos;

        private Step(LootModifierRule rule) {
            owner = rule.owner();
            broad = rule.domain().scope() instanceof TableScope.Unrestricted;
        }
    }
}
