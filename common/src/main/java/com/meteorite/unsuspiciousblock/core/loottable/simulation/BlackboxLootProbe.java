package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.ServerLootTableConfigManager;
import com.meteorite.unsuspiciousblock.core.loottable.cache.DiscoveredLootEdges.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Effect;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey.Slot;
import com.meteorite.unsuspiciousblock.core.loottable.graph.ChildCallKey;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxConfirmation.Stratum;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.Status;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootTrial.Target;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Call;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Range;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Solution;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Operation;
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 在服务端按抽次及有序修改器槽位推进隔离试抽。 */
final class BlackboxLootProbe {
    static final long TICK_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(4);
    private static final int DRAW_BUDGET = 2048;
    private static final int SCREEN_DRAWS = 128;
    private static final int CHECKPOINT = 256;
    private final ArrayDeque<Scenario> scenarios = new ArrayDeque<>();
    private final Map<Stratum, ChildProbabilityMath> histograms = new LinkedHashMap<>();
    private final SplittableRandom random;
    private final Draw draw = new Draw();
    private final BlackboxConfirmation confirmation;
    private boolean screening;
    private boolean newEdge;
    private boolean preview;
    private boolean missingLayer;
    private Status status = Status.PREVIEW;
    private @Nullable String interruption;
    private long calls;
    private int draws;

    private final SimulationRequest request;
    private final Target target;
    private final BlackboxLootTrial.Session session;
    private final Set<ResourceLocation> fused;
    private final Consumer<ResourceLocation> trip;
    private final Map<ResourceLocation, Step> steps = new LinkedHashMap<>();
    private final ResourceLocation query;
    private int nextModifier;
    private @Nullable List<Drop> output;

    @SuppressWarnings("resource") // 试抽站点借用服务端管理的世界。
    BlackboxLootProbe(SimulationRequest request, Target target, List<Region> programs,
                      SimulationMeasurement base,
                      Map<ChildCallKey, Solution> solutions, Set<ResourceLocation> fused, Consumer<ResourceLocation> trip) {
        this.request = request;
        confirmation = new BlackboxConfirmation(request, target.site().level().registryAccess(), base);
        this.target = target;
        var settings = ServerLootTableConfigManager.effectiveSettings();
        session = new BlackboxLootTrial.Session(id -> !fused.contains(id) && settings.allowsBlackboxProbe(id),
                request.rules().tables(), request.plan().scenario().profile(), draw.pendingMaps);
        this.fused = fused;
        this.trip = trip;
        query = request.plan().modifierTable();
        long batchSeed = LootCacheDigest.of(writer -> {
            writer.text(request.ref().address().toString());
            writer.text(request.input().key());
            writer.text(target.key().dimension().location().toString());
        }).first();
        random = new SplittableRandom(batchSeed);

        var features = target.site().level().enabledFeatures();
        for (var rule : target.modifiers()) {
            var step = new Step(rule);
            var slot = new Slot(request.tableId(), query, rule.id());
            for (var group : request.callGroups().values()) {
                for (var address : group) {
                    var site = address.path().getLast();
                    if (!site.discovered() || !site.source().equals(request.tableId())) continue;
                    var context = site.queriesChild() ? ChildCallKey.ChildContextKey.CHILD_QUERY
                            : ChildCallKey.ChildContextKey.INHERITED;
                    var key = new ChildCallKey(site.target(), site.kind(), context);
                    if (key.site(slot).equals(site)) step.keys.add(key);
                }
            }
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
            if (matches.isEmpty()) missingLayer = true;
            for (int region = 0; region < matches.size(); region++) {
                var stratum = new Stratum(id, region);
                var replay = matches.get(region);
                scenarios.add(new Scenario(stratum, biome, replay));
                histograms.put(stratum, factors(replay, id, solutions));
            }
        }
        screening = steps.values().stream().allMatch(step -> step.broad && step.keys.isEmpty());
        if (scenarios.isEmpty()) stop("empty_scenarios");
        if (steps.isEmpty()) stop("empty_steps");
    }

    private void stop(String reason) {
        status = Status.INTERRUPTED;
        interruption = reason;
    }

    private ChildProbabilityMath factors(Replay replay, ResourceLocation biome, Map<ChildCallKey, Solution> solutions) {
        var factors = new LinkedHashMap<Call, Map<String, Range>>();
        var filtered = new HashSet<ResourceLocation>();
        for (var modifier : replay.modifiers().reversed()) {
            var step = steps.get(modifier.id());
            if (step != null) {
                for (var key : step.keys) {
                    var solution = solutions.get(key);
                    if (solution == null) continue;
                    var candidates = new HashSet<LootResultSignature>();
                    var events = solution.factors(replay.environment(), target.key().dimension().location(), biome,
                            step.owner, filtered, candidates);
                    for (var signature : candidates) confirmation.discover(signature, key.tableId());
                    if (!events.isEmpty()) factors.put(new Call(modifier.id(), key), events);
                }
                continue;
            }
            for (var path : modifier.paths()) {
                if (path.operation() == Operation.REMOVE_ITEM && path.removedItem() != null) {
                    filtered.add(BuiltInRegistries.ITEM.getKey(path.removedItem()));
                } else if (path.operation() != Operation.APPEND && path.operation() != Operation.UNKNOWN_APPEND) {
                    return new ChildProbabilityMath(factors);
                }
            }
        }
        return new ChildProbabilityMath(factors);
    }

    private void finishDraw(Scenario scenario) {
        var stratum = scenario.stratum();
        confirmation.commit(stratum, histograms.get(stratum), Objects.requireNonNull(output), draw,
                scenario.replay().sampler().enteredChildren());
        draws++;
        nextModifier = 0;
        output = null;
        scenarios.addLast(scenarios.removeFirst());
        if (screening && draws >= SCREEN_DRAWS && draws >= scenarios.size()) {
            status = Status.UNCHANGED;
        } else if (newEdge && draws % CHECKPOINT == 0) {
            status = Status.NEW_EDGE;
        } else if (draws == DRAW_BUDGET) {
            status = Status.DRAW_LIMIT;
        } else if (draws == CHECKPOINT) {
            preview = true;
        }
    }

    boolean takePreview() {
        boolean pending = preview;
        preview = false;
        return pending;
    }

    boolean advance(long deadline, boolean lastTick) {
        if (status == Status.PREVIEW && !target.site().loaded()) stop("site_unloaded");
        while (status == Status.PREVIEW && !preview && System.nanoTime() < deadline) {
            try {
                advanceStep();
            } catch (Unavailable gap) {
                // 不可回放的环境退出轮询，同层过去完成的抽次仍有有效分母。
                missingLayer = true;
                scenarios.removeFirst();
                output = null;
                nextModifier = 0;
                if (scenarios.isEmpty()) stop("base_replay:" + gap.getMessage());
            }
        }
        if (lastTick && status == Status.PREVIEW) status = Status.TICK_LIMIT;
        return status != Status.PREVIEW;
    }

    private void advanceStep() {
        var scenario = scenarios.getFirst();
        var replay = scenario.replay();
        if (output == null) {
            session.begin();
            draw.clear();
            output = replay.sampler().startProbeDraw(random.nextLong());
        }
        if (nextModifier == replay.modifiers().size()) {
            finishDraw(scenario);
            return;
        }

        var modifier = replay.modifiers().get(nextModifier++);
        if (modifier.provenance().tier() != Tier.OPAQUE_FALLBACK) {
            replay.sampler().applyProbeModifier(modifier, output);
        } else {
            var step = steps.get(modifier.id());
            if (step == null || fused.contains(modifier.id())) {
                throw new Unavailable("incomplete_chain:" + modifier.id());
            }
            run(modifier.id(), step, output, scenario);
        }
        if (status == Status.PREVIEW && nextModifier == replay.modifiers().size()) finishDraw(scenario);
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
        boolean retained = unchanged;
        if (called || !unchanged) {
            screening = false;
            var effect = trace.classify(input, result);
            retained = effect == Effect.APPEND_VERBATIM || retainsInput(input, result);
            boolean newKey = step.seen.addAll(trace.counts().keySet());
            boolean revoked = effect != Effect.APPEND_VERBATIM && !step.invalid;
            if (revoked) {
                step.invalid = true;
                for (var histogram : histograms.values()) histogram.revoke(modifier);
            }
            // 独立追加只能否定本槽的透传。后续抽次仍需识别首次删除或改写输入的反例。
            if (!step.rewritesInput && !retained) {
                step.rewritesInput = true;
                for (var prior : scenario.replay().modifiers()) {
                    if (prior.id().equals(modifier)) break;
                    for (var histogram : histograms.values()) histogram.revoke(prior.id());
                }
            }
            if (newKey || revoked && (!step.seen.isEmpty() || !step.keys.isEmpty())) {
                newEdge |= ArchaeologyJournalServerCatalog.observeChildCalls(target.site().level().getServer(),
                        trace.slot(), step.seen, step.invalid ? Effect.NON_PASSTHROUGH : effect, Origin.PROBE, false);
            }
        }
        for (var child : trace.nonEmpty()) {
            draw.nonEmpty.add(BlackboxLootEvidence.CHILD + child.tableId());
            draw.nonEmpty.add(BlackboxLootEvidence.callKey(child.site(trace.slot())));
        }
        boolean passthrough = called && !step.invalid;
        if (passthrough) {
            trace.counts().forEach((key, count) -> draw.vector.put(new Call(modifier, key), count));
        }
        if (unchanged && sameStacks(previous, result)) return;
        draw.matchMapCopies(previous, result);
        if (retained) {
            append(previous, input, result, step, passthrough);
            return;
        }
        rewrite(previous, input, result, step);
    }

    private void rewrite(List<Drop> previous, List<ItemStack> input, List<ItemStack> result, Step step) {
        for (var item : additions(input, result)) {
            draw.candidates.add(LootResultSignature.similarInjection(item, step.owner));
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
                if (displaced.contains(item)) draw.uncertain.add(stack);
                previous.add(new Drop(stack, CatalogTopology.Route.ROOT.enterInjection(step.owner, true), false));
            } else {
                if (stack.getCount() > before.stack().getCount() || stack.getItem() != before.item()) {
                    draw.uncertain.add(stack);
                }
                previous.add(new Drop(stack, before.route(), before.approximateEnchant()));
            }
        }
    }

    /** 原列表可被复制或重排，按完整栈内容分派已有路径和新栈，保留后续修改器看到的真实顺序。 */
    private void append(List<Drop> previous, List<ItemStack> input, List<ItemStack> result, Step step,
                        boolean passthrough) {
        var injection = CatalogTopology.Route.ROOT.enterInjection(step.owner, true);
        var trace = session.calls();
        // 常见的尾部追加保留原引用，无需为已有栈分配路径队列。
        int prefix = 0;
        while (prefix < input.size() && prefix < result.size() && previous.get(prefix).stack() == result.get(prefix)
                && ItemStack.matches(input.get(prefix), result.get(prefix))) prefix++;
        var routes = new HashMap<ChildCallTrace.Stack, ArrayDeque<Drop>>();
        for (int index = prefix; index < input.size(); index++) {
            var key = new ChildCallTrace.Stack(input.get(index));
            routes.computeIfAbsent(key, ignored -> new ArrayDeque<>()).add(previous.get(index));
        }
        previous.subList(prefix, previous.size()).clear();
        for (int index = prefix; index < result.size(); index++) {
            var stack = result.get(index);
            if (stack.isEmpty()) continue;
            var key = new ChildCallTrace.Stack(stack);
            var donors = routes.get(key);
            if (donors == null || donors.isEmpty()) {
                if (passthrough) {
                    var child = trace.takeOrigin(key);
                    if (step.keys.contains(child)) draw.decomposed.put(stack, new Call(trace.slot().modifier(), child));
                } else {
                    var item = BuiltInRegistries.ITEM.getKey(stack.getItem());
                    draw.candidates.add(LootResultSignature.similarInjection(item, step.owner));
                }
                previous.add(new Drop(stack, injection, false));
            } else {
                var donor = donors.removeFirst();
                if (draw.uncertain.contains(donor.stack())) draw.uncertain.add(stack);
                var origin = draw.decomposed.get(donor.stack());
                if (origin != null) draw.decomposed.put(stack, origin);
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

    private static boolean retainsInput(List<ItemStack> input, List<ItemStack> result) {
        if (input.size() > result.size()) return false;
        if (sameOrder(input, result.subList(0, input.size()))) return true;
        var remaining = new HashMap<ChildCallTrace.Stack, Integer>();
        for (var stack : input) remaining.merge(new ChildCallTrace.Stack(stack), 1, Integer::sum);
        for (var stack : result) {
            remaining.computeIfPresent(new ChildCallTrace.Stack(stack), (key, count) -> count == 1 ? null : count - 1);
        }
        return remaining.isEmpty();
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
        boolean fullCoverage = !missingLayer && !newEdge && draws >= histograms.size();
        var batch = new BlackboxLootEvidence.Batch(status, draws, fullCoverage);
        var reads = new BlackboxLootTrial.Access();
        steps.forEach((id, step) -> {
            reads.tool |= step.access.tool;
            reads.luck |= step.access.luck;
            reads.biome |= step.access.biome;
            reads.origin |= step.access.origin;
        });
        var dependencies = new BlackboxLootEvidence.Dependencies(reads.tool, reads.luck, reads.biome, reads.origin);
        return confirmation.evidence(covered, batch, dependencies, histograms);
    }

    void logFinished() {
        if (!Constants.LOOT_PROFILE_ENABLED) return;
        long nanos = steps.values().stream().mapToLong(step -> step.nanos).sum();
        Constants.LOG.info("{}Blackbox loot probe completed: table={} input={} draws={} calls={} stop_reason={} strata={} native_us={}",
                Constants.LOG_TAG, request.tableId(), request.input().key(), draws, calls,
                interruption == null ? status : interruption, histograms.size(), TimeUnit.NANOSECONDS.toMicros(nanos));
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

    /** 单抽暂存。半抽中断时，所有候选与事件一起丢弃。 */
    static final class Draw {
        final Set<ItemStack> uncertain = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<ItemStack> pendingMaps = Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<ItemStack, Call> decomposed = new IdentityHashMap<>();
        final Map<Call, Integer> vector = new HashMap<>();
        final Set<String> nonEmpty = new HashSet<>();
        final Set<LootResultSignature> candidates = new HashSet<>();

        /** 优先保留原引用，仅将消失的占位栈按完整内容和份数匹配给新副本。 */
        private void matchMapCopies(List<Drop> previous, List<ItemStack> result) {
            if (pendingMaps.isEmpty()) return;
            var removed = new IdentityHashMap<ItemStack, Boolean>();
            for (var stack : pendingMaps) removed.put(stack, true);
            for (var stack : result) removed.remove(stack);
            if (removed.isEmpty()) return;

            var copies = new HashMap<ChildCallTrace.Stack, Integer>();
            for (var stack : removed.keySet()) {
                pendingMaps.remove(stack);
                copies.merge(new ChildCallTrace.Stack(stack), 1, Integer::sum);
            }
            var original = Collections.newSetFromMap(new IdentityHashMap<ItemStack, Boolean>());
            for (var drop : previous) original.add(drop.stack());
            for (var stack : result) {
                if (original.contains(stack) || pendingMaps.contains(stack)) continue;
                copies.computeIfPresent(new ChildCallTrace.Stack(stack), (key, count) -> {
                    pendingMaps.add(stack);
                    return count == 1 ? null : count - 1;
                });
            }
        }

        private void clear() {
            uncertain.clear();
            pendingMaps.clear();
            decomposed.clear();
            vector.clear();
            nonEmpty.clear();
            candidates.clear();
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
        private boolean invalid;
        private boolean rewritesInput;
        private long nanos;

        private Step(LootModifierRule rule) {
            owner = rule.owner();
            broad = rule.domain().scope() instanceof TableScope.Unrestricted;
        }
    }
}
