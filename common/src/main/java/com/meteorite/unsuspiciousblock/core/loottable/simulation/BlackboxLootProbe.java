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
import java.util.Arrays;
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
            var baseline = LootProgramSampler.forProbe(program, stack -> stack.isItemEnabled(features),
                    request.catalogView(), batchSeed);
            compiled.put(region, new Replay(region.environment(), program.modifiers(), sampler, baseline));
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
            replay.sampler().applyProbeModifier(modifier, output, draw.reference, replay.baseline());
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
        if (unchanged && !called && sameStacks(previous, result)) return;
        var matching = new Matching(previous, input, result);
        if (called || !unchanged) {
            screening = false;
            var effect = trace.classify(input, result);
            boolean newKey = step.seen.addAll(trace.counts().keySet());
            boolean revoked = effect != Effect.APPEND_VERBATIM && !step.invalid;
            if (revoked) {
                step.invalid = true;
                for (var histogram : histograms.values()) histogram.revoke(modifier);
            }
            // 独立追加只能否定本槽的透传。后续抽次仍需识别首次删除或改写输入的反例。
            if (!step.rewritesInput && matching.lostInput()) {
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
        if (!unchanged && draw.reference == null) {
            draw.reference = new ArrayList<>(input.size());
            for (int i = 0; i < input.size(); i++) {
                var drop = previous.get(i);
                var snapshot = input.get(i);
                if (draw.pendingMaps.contains(drop.stack())) draw.pendingMaps.add(snapshot);
                draw.reference.add(new Drop(snapshot, drop.route(), drop.approximateEnchant()));
            }
        }
        reconcile(previous, input, result, matching, step, passthrough);
    }

    private void reconcile(List<Drop> previous, List<ItemStack> input, List<ItemStack> result, Matching matching,
                           Step step, boolean passthrough) {
        var injection = CatalogTopology.Route.ROOT.enterInjection(step.owner, true);
        var trace = session.calls();
        var displaced = new HashMap<StackType, Set<String>>();
        var lostCopies = new HashMap<ChildCallTrace.Stack, Set<String>>();
        var shrunk = new IdentityHashMap<ItemStack, Drop>();
        if (matching.lostInput()) {
            for (int index = 0; index < input.size(); index++) {
                if (matching.kept[index]) continue;
                var old = previous.get(index);
                var snapshot = new Drop(input.get(index), old.route(), old.approximateEnchant());
                if (old.stack().getCount() < snapshot.stack().getCount()
                        && ItemStack.isSameItemSameComponents(old.stack(), snapshot.stack())) {
                    shrunk.put(old.stack(), old);
                }
                var keys = lostCopies.computeIfAbsent(new ChildCallTrace.Stack(snapshot.stack()), ignored -> new HashSet<>());
                confirmation.collectOrigins(keys, snapshot, draw, old.stack());
                displaced.computeIfAbsent(new StackType(snapshot.stack()), ignored -> new HashSet<>()).addAll(keys);
            }
            resolveCopies(previous, input, result, matching, lostCopies);
            for (var item : additions(input, result)) {
                draw.candidates.add(LootResultSignature.similarInjection(item, step.owner));
            }
        }
        var next = new ArrayList<Drop>(result.size());
        for (int index = 0; index < result.size(); index++) {
            var stack = result.get(index);
            if (stack.isEmpty()) continue;
            int donor = matching.donors[index];
            if (donor >= 0) {
                var old = previous.get(donor);
                draw.inherit(old.stack(), stack);
                if (old.stack() != stack && !lostCopies.isEmpty()) {
                    var possible = lostCopies.get(new ChildCallTrace.Stack(stack));
                    if (possible != null) draw.uncertain.put(stack, possible);
                }
                next.add(new Drop(stack, old.route(), old.approximateEnchant()));
                continue;
            }
            var remainder = shrunk.remove(stack);
            if (remainder != null) {
                next.add(remainder);
                continue;
            }
            var item = BuiltInRegistries.ITEM.getKey(stack.getItem());
            var signature = LootResultSignature.similarInjection(item, step.owner);
            if (passthrough) {
                var child = trace.takeOrigin(new ChildCallTrace.Stack(stack));
                if (step.keys.contains(child)) draw.decomposed.put(stack, new Call(trace.slot().modifier(), child));
            } else {
                var origins = displaced.get(new StackType(stack));
                if (origins == null) {
                    draw.candidates.add(signature);
                } else {
                    var possible = new HashSet<>(origins);
                    possible.add(BlackboxLootEvidence.GROUP + step.owner);
                    possible.add(BlackboxLootEvidence.ITEM + signature.toStoredKey());
                    draw.uncertain.put(stack, possible);
                }
            }
            next.add(new Drop(stack, injection, false));
        }
        previous.clear();
        previous.addAll(next);
    }

    /** 部分同值副本消失时，只有无法按原引用区分的不同来源参与歧义。 */
    private void resolveCopies(List<Drop> previous, List<ItemStack> input, List<ItemStack> result, Matching matching,
                               Map<ChildCallTrace.Stack, Set<String>> lostCopies) {
        var ambiguous = new HashSet<ChildCallTrace.Stack>();
        for (int i = 0; i < result.size(); i++) {
            int donor = matching.donors[i];
            if (donor < 0 || previous.get(donor).stack() == result.get(i)) continue;
            var key = new ChildCallTrace.Stack(input.get(donor));
            var lost = lostCopies.get(key);
            if (lost == null) continue;

            var old = previous.get(donor);
            var retained = new HashSet<String>();
            var snapshot = new Drop(input.get(donor), old.route(), old.approximateEnchant());
            confirmation.collectOrigins(retained, snapshot, draw, old.stack());
            if (!lost.equals(retained)) {
                ambiguous.add(key);
                lost.addAll(retained);
            }
        }
        lostCopies.keySet().retainAll(ambiguous);
    }

    private static boolean sameStacks(List<Drop> before, List<ItemStack> after) {
        for (int i = 0; i < before.size(); i++) {
            if (before.get(i).stack() != after.get(i)) return false;
        }
        return true;
    }

    /** 先为所有原引用保留槽位，避免前置的同值副本抢占后面的原栈。 */
    private static final class Matching {
        private final int[] donors;
        private final boolean[] kept;
        private int retained;

        private Matching(List<Drop> previous, List<ItemStack> input, List<ItemStack> result) {
            donors = new int[result.size()];
            Arrays.fill(donors, -1);
            kept = new boolean[input.size()];
            var references = new IdentityHashMap<ItemStack, ArrayDeque<Integer>>();
            for (int i = 0; i < input.size(); i++) {
                var original = previous.get(i).stack();
                if (ItemStack.matches(original, input.get(i))) {
                    references.computeIfAbsent(original, ignored -> new ArrayDeque<>()).add(i);
                }
            }
            for (int i = 0; i < result.size(); i++) match(i, references.get(result.get(i)));
            if (!lostInput()) return;

            var copies = new HashMap<ChildCallTrace.Stack, ArrayDeque<Integer>>();
            for (int i = 0; i < input.size(); i++) {
                if (!kept[i]) copies.computeIfAbsent(new ChildCallTrace.Stack(input.get(i)), ignored -> new ArrayDeque<>()).add(i);
            }
            for (int i = 0; i < result.size(); i++) {
                if (donors[i] < 0) match(i, copies.get(new ChildCallTrace.Stack(result.get(i))));
            }
        }

        private void match(int index, @Nullable ArrayDeque<Integer> candidates) {
            if (candidates == null || candidates.isEmpty()) return;
            int donor = candidates.removeFirst();
            donors[index] = donor;
            kept[donor] = true;
            retained++;
        }

        private boolean lostInput() {
            return retained < kept.length;
        }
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

    private record Replay(LootEnvironment environment, List<LootProgram.Modifier> modifiers, LootProgramSampler sampler,
                          LootProgramSampler baseline) {}
    private record Scenario(BlackboxConfirmation.Stratum stratum, int biomeIndex, Replay replay) {}

    /** 单抽暂存。半抽中断时，所有候选与事件一起丢弃。 */
    static final class Draw {
        @Nullable List<Drop> reference;
        final Map<ItemStack, Set<String>> uncertain = new IdentityHashMap<>();
        final Set<ItemStack> pendingMaps = Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<ItemStack, Call> decomposed = new IdentityHashMap<>();
        final Map<Call, Integer> vector = new HashMap<>();
        final Set<String> nonEmpty = new HashSet<>();
        final Set<LootResultSignature> candidates = new HashSet<>();

        private void inherit(ItemStack donor, ItemStack copy) {
            if (donor == copy) return;
            if (pendingMaps.contains(donor)) pendingMaps.add(copy);
            var origins = uncertain.get(donor);
            if (origins != null) uncertain.put(copy, origins);
            var call = decomposed.get(donor);
            if (call != null) decomposed.put(copy, call);
        }

        private void clear() {
            reference = null;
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
