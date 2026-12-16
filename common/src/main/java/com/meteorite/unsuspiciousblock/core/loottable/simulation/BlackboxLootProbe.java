package com.meteorite.unsuspiciousblock.core.loottable.simulation;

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
    private long calls;
    private long draws;

    private final SimulationRequest request;
    private final Target target;
    private final BlackboxLootTrial.Session session = new BlackboxLootTrial.Session();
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
    private int nextModifier;
    private @Nullable Scenario activeScenario;
    private @Nullable List<Drop> output;

    @SuppressWarnings("resource") // 试抽站点借用服务端管理的世界。
    BlackboxLootProbe(SimulationRequest request, Target target, List<Region> programs,
                      SimulationMeasurement base, boolean completeCapture,
                      Set<ResourceLocation> fused, Consumer<ResourceLocation> trip) {
        this.request = request;
        this.base = base;
        this.completeCapture = completeCapture;
        confirmation = BlackboxConfirmation.forRequest(request, target.site().level().registryAccess());
        this.target = target;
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
            steps.put(rule.id(), new Step(rule));
        }
        var compiled = new LinkedHashMap<Region, Replay>();
        for (var region : programs.stream().sorted(Comparator.comparing(Region::stableKey)).toList()) {
            var program = region.program();
            var sampler = new LootProgramSampler(program, stack -> stack.isItemEnabled(features),
                    request.catalogView(), batchSeed, null);
            compiled.put(region, new Replay(program.modifiers(), sampler));
        }
        var dimension = target.key().dimension().location();
        var inDimension = compiled.entrySet().stream().filter(entry -> entry.getKey().matches(Axis.DIMENSION, dimension))
                .toList();
        for (int biome = 0; biome < target.replayBiomes().size(); biome++) {
            var id = target.replayBiomes().get(biome).unwrapKey().orElseThrow().location();
            var matches = inDimension.stream().filter(entry -> entry.getKey().matches(Axis.BIOME, id))
                    .map(Map.Entry::getValue).toList();
            if (matches.isEmpty()) unavailable = true;
            for (int region = 0; region < matches.size(); region++) {
                var replay = matches.get(region);
                scenarios.add(new Scenario(new BlackboxConfirmation.Stratum(id, region), biome, replay));
            }
        }
        unavailable |= scenarios.isEmpty() || steps.isEmpty();
    }

    private void startExploration() {
        if (steps.values().stream().allMatch(step -> step.skipped)) {
            phase = Phase.COMPLETE;
            return;
        }
        int biomes = target.replayBiomes().size();
        boolean readsBiome = steps.values().stream().anyMatch(step -> step.access.biome);
        collapsed = !readsBiome && biomes > 1 && samePrograms(biomes);
        mixed = !collapsed && biomes > STRATIFIED_BIOMES;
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
        grouped.forEach((key, choices) -> layers.add(new Layer(key, choices, grouped.size())));
        phase = Phase.EXPLORE;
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
            if (draws >= pilotDraws) {
                startExploration();
            }
        } else if (collapsed && steps.values().stream().anyMatch(step -> step.access.biome)) {
            // 延迟到随机门控之后的首次读取使合层失效。保留候选，重新使用独立的分层样本。
            layers.clear();
            completed = 0;
            cursor = 0;
            confirmation = BlackboxConfirmation.forRequest(request, target.site().level().registryAccess());
            startExploration();
        } else {
            var layer = layers.get(cursor);
            boolean done = phase == Phase.EXPLORE ? layer.exploration.observe(candidates)
                    : confirmation.commit(layer.stratum, prefix, Objects.requireNonNull(output), uncertain);
            if (done) {
                layer.finished = true;
                completed++;
            }
            if (completed == layers.size()) {
                boolean nextBatch = phase == Phase.EXPLORE
                        || discoveries.stream().anyMatch(item -> !confirmation.registered(item));
                if (completeCapture && nextBatch) {
                    var strata = layers.stream().map(entry -> entry.stratum).toList();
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
                unavailable = true;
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

    private void run(ResourceLocation modifier, Step step, List<Drop> previous, Scenario scenario) {
        var input = new ArrayList<ItemStack>(previous.size());
        var nativeItems = session.items();
        nativeItems.clear();
        for (var drop : previous) {
            var stack = drop.stack();
            nativeItems.add(stack);
            input.add(stack.copy());
        }
        var trial = new BlackboxLootTrial(modifier, query, target.site(), scenario.biomeIndex(),
                request.plan().host(), request.plan().scenario().profile(), scenario.replay().sampler().drawRandom(),
                session, step.access);
        calls++;
        long start = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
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
            unavailable = true;
            trip.accept(modifier);
            Constants.LOG.warn("{}Blackbox loot probe fused: table={} modifier={}",
                    Constants.LOG_TAG, request.tableId(), modifier, failure);
            return;
        }
        if (Constants.LOOT_PROFILE_ENABLED) {
            step.nanos += System.nanoTime() - start;
        }

        boolean unchanged = sameOrder(input, result);
        if (phase == Phase.SCREEN && step.broad) {
            step.changed |= !unchanged;
            step.skipped = !step.changed && ++step.attempts >= pilotDraws;
        }
        if (unchanged && sameStacks(previous, result)) return;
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
            prior.put(drop.stack(), new Drop(input.get(i), drop.route()));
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
                previous.add(new Drop(stack, CatalogTopology.Route.ROOT.enterInjection(step.owner, true)));
            } else {
                if (stack.getCount() > before.stack().getCount() || stack.getItem() != before.item()) {
                    uncertain.add(stack);
                }
                previous.add(new Drop(stack, before.route()));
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
        return new BlackboxLootEvidence(discoveries, covered, confirmation.results(), batch, dependencies, mixed, pruned);
    }

    void logFinished() {
        if (!Constants.LOOT_PROFILE_ENABLED) return;
        long nanos = steps.values().stream().mapToLong(step -> step.nanos).sum();
        var pruned = steps.entrySet().stream().filter(entry -> entry.getValue().skipped).map(Map.Entry::getKey).toList();
        Constants.LOG.info("{}Blackbox loot probe completed: table={} draws={} calls={} unavailable={} strata={} mixed={} pruned={} native_us={}",
                Constants.LOG_TAG, request.tableId(), draws, calls, unavailable, layers.size(), mixed, pruned,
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

    private record Replay(List<LootProgram.Modifier> modifiers, LootProgramSampler sampler) {}
    private record Scenario(BlackboxConfirmation.Stratum stratum, int biomeIndex, Replay replay) {}

    private static final class Layer {
        private final BlackboxConfirmation.Stratum stratum;
        private final List<Scenario> choices;
        private final BlackboxExploration exploration;
        private boolean finished;

        private Layer(BlackboxConfirmation.Stratum stratum, List<Scenario> choices, int strata) {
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
