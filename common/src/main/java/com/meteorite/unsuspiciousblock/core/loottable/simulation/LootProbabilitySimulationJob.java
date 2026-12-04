package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootObservationData;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultMatcher;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulator.SimResult;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 单个场景的概率任务。主线程负责捕获规则，后台只读取已移交的规则与场景。 */
final class LootProbabilitySimulationJob {
    private static final int MAX_SAMPLES = 10_000;
    private static final long CAPTURE_WARN_NANOS = TimeUnit.MILLISECONDS.toNanos(80);
    private static final Evidence UNKNOWN = new Probability.Unknown(UnknownReason.UNSUPPORTED_EXECUTION);
    private final ResourceLocation tableId;
    private final TableDefinition rawTable;
    private final CatalogTopology.View catalogView;
    private final ServerLevel level;
    private final LootInvocationPlan invocation;
    private final Map<ResourceLocation, List<LootInvocationAddress>> callGroups;
    private final SimulationInput input;
    private SimResult result;
    private SimResult preview;
    private @Nullable Preparation preparation;
    private FutureTask<Evaluation> computation;
    private FutureTask<SimulationMeasurement> sampling;
    private LootProgramEvaluator.ObservationCache observations;
    private long captureNanos;
    private long evaluationNanos;
    private long samplingNanos;
    private int samples;
    private long sampleSeed;
    private int weightLimits;
    private int peakWeightStates;
    private long peakStateWeightSpan;
    private int evaluationLimits;
    private String samplingStatus = "not_requested";

    LootProbabilitySimulationJob(TableDefinition rawTable, CatalogTopology.View catalogView,
                                 ServerLevel level, LootInvocationPlan invocation,
                                 Map<ResourceLocation, List<LootInvocationAddress>> callGroups) {
        this.tableId = invocation.address().tableId();
        this.rawTable = rawTable;
        this.catalogView = catalogView;
        this.level = level;
        this.invocation = invocation;
        this.input = invocation.input();
        this.callGroups = callGroups;
    }

    boolean advance(Executor executor, long deadlineNanos) {
        if (this.result != null) return true;
        try {
            if (this.computation == null) {
                long sliceStart = System.nanoTime();
                boolean ready;
                try {
                    ready = prepareStep(deadlineNanos);
                } finally {
                    long sliceNanos = System.nanoTime() - sliceStart;
                    this.captureNanos += sliceNanos;
                    if (sliceNanos >= CAPTURE_WARN_NANOS) {
                        Constants.LOG.warn(Constants.LOG_TAG + "Slow loot rule capture: table={} environment={} capture_us={} warn_threshold_us={}",
                                this.tableId, this.input.environment(), TimeUnit.NANOSECONDS.toMicros(sliceNanos),
                                TimeUnit.NANOSECONDS.toMicros(CAPTURE_WARN_NANOS));
                    } else if (sliceNanos >= LootProbabilitySimulationWorker.TICK_BUDGET_NANOS) {
                        Constants.LOG.debug(Constants.LOG_TAG + "Loot rule capture reached the server tick budget: table={} environment={} capture_us={} budget_us={}",
                                this.tableId, this.input.environment(), TimeUnit.NANOSECONDS.toMicros(sliceNanos),
                                TimeUnit.NANOSECONDS.toMicros(LootProbabilitySimulationWorker.TICK_BUDGET_NANOS));
                    }
                }
                if (!ready) return false;
                executor.execute(this.computation);
            }
            if (this.sampling != null) {
                if (!this.sampling.isDone()) return false;
                this.result = result(this.sampling.get());
                return true;
            }
            if (!this.computation.isDone()) return false;
            Evaluation evaluation = this.computation.get();
            if (evaluation.sample() == null) {
                this.result = result(evaluation.measurement());
                return true;
            }
            this.preview = new SimResult(this.tableId, this.input, evaluation.measurement(), true, false);
            this.sampling = new FutureTask<>(() -> {
                long started = System.nanoTime();
                try {
                    return evaluation.sample().get();
                } finally {
                    samplingNanos = System.nanoTime() - started;
                }
            });
            return false;
        } catch (LootProgramCompiler.UnsupportedRule rule) {
            Constants.LOG.debug(Constants.LOG_TAG + "Loot rule capture has no evaluable program: table={} input={} reason={}",
                    this.tableId, this.input.key(), rule.getMessage());
            this.result = result(unknownMeasurement());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            cancel();
        } catch (CancellationException exception) {
            cancel();
        } catch (ExecutionException | RuntimeException exception) {
            Throwable failure = exception instanceof ExecutionException ? exception.getCause() : exception;
            if (failure instanceof CancellationException) {
                cancel();
                return true;
            }
            Constants.LOG.warn(Constants.LOG_TAG + "Loot simulation failed: table={} input={}", this.tableId,
                    this.input.key(), failure);
            this.result = SimResult.failure(this.tableId, this.input);
        }
        return true;
    }

    @Nullable SimResult takePreview() {
        SimResult evidence = this.preview;
        this.preview = null;
        return evidence;
    }

    void startSampling(Executor executor) {
        executor.execute(this.sampling);
    }

    private SimResult result(SimulationMeasurement measurement) {
        return new SimResult(this.tableId, this.input, measurement, true, true);
    }

    private boolean prepareStep(long deadlineNanos) {
        if (this.preparation == null) {
            var server = this.level.getServer();
            var tables = ArchaeologyJournalServerCatalog.effectiveTables(server);
            var rules = ArchaeologyJournalServerCatalog.effectiveRules(server);
            var profile = this.input.params().applyTo(this.invocation.scenario().profile(), this.level.registryAccess());
            var host = this.invocation.host();
            var plan = LootEnvironment.plan(this.tableId, this.input, profile, host, tables, rules);
            LootSignaturePolicy exclusions = ArchaeologyJournalServerCatalog.signatureExclusions();
            FeatureFlagSet features = level.enabledFeatures();
            Map<Item, List<LootResultSignature>> candidates = new HashMap<>();
            for (ItemDefinition item : rawTable.items()) {
                var signature = item.signature();
                candidates.computeIfAbsent(BuiltInRegistries.ITEM.get(signature.itemId()), ignored -> new ArrayList<>())
                        .add(signature);
            }
            var reads = new LootObservationInputs(level.registryAccess(), features, exclusions, candidates);
            this.observations = new LootProgramEvaluator.ObservationCache(LootObservationData.get(level), reads);
            this.preparation = new Preparation(tables, rules, profile, host, plan, reads, candidates, exclusions, features);
        }
        var state = this.preparation;
        var regions = state.plan.regions();
        // 每个 tick 至少推进一个区域避免饿死；剩余区域逼近单 tick 预算时暂存并留给下一 tick 续跑。
        boolean compiledAny = false;
        while (state.nextRegion < regions.size()) {
            if (compiledAny && System.nanoTime() >= deadlineNanos) return false;
            var region = regions.get(state.nextRegion++);
            compiledAny = true;
            try {
                var program = new LootProgramCompiler(this.level, state.profile, state.host,
                        state.tables, state.rules, region, state.sharedTables, state.plan.sensitiveTables())
                        .compile(this.invocation);
                state.reads.capture(program);
                state.programs.add(program);
            } catch (LootProgramCompiler.UnsupportedRule failure) {
                state.complete = false;
            }
        }
        boolean missingProgram = state.programs.size() != regions.size();
        boolean samplingAllowed = state.complete && state.programs.size() == 1;
        var frozen = List.copyOf(state.programs);
        var gap = regions.isEmpty() ? UnknownReason.NO_REACHABLE_ENVIRONMENT
                : missingProgram ? UnknownReason.BUDGET_EXHAUSTED : null;
        this.preparation = null;
        this.computation = new FutureTask<>(() -> {
            long started = System.nanoTime();
            try {
                return measure(frozen, gap, samplingAllowed, state.candidates, state.exclusions, state.features);
            } finally {
                evaluationNanos = System.nanoTime() - started;
            }
        });
        return true;
    }

    private static final class Preparation {
        private final LootTableSourceSnapshot tables;
        private final LootRuleSet rules;
        private final SimulationProfile profile;
        private final LootHost host;
        private final LootEnvironment.Plan plan;
        private final LootObservationInputs reads;
        private final Map<Item, List<LootResultSignature>> candidates;
        private final LootSignaturePolicy exclusions;
        private final FeatureFlagSet features;
        private final Map<LootProgramCompiler.TableCall, LootProgram.Table> sharedTables = new LinkedHashMap<>();
        private final List<LootProgram> programs = new ArrayList<>();
        private int nextRegion;
        private boolean complete;

        private Preparation(LootTableSourceSnapshot tables, LootRuleSet rules, SimulationProfile profile,
                            LootHost host, LootEnvironment.Plan plan, LootObservationInputs reads,
                            Map<Item, List<LootResultSignature>> candidates, LootSignaturePolicy exclusions,
                            FeatureFlagSet features) {
            this.tables = tables;
            this.rules = rules;
            this.profile = profile;
            this.host = host;
            this.plan = plan;
            this.reads = reads;
            this.candidates = candidates;
            this.exclusions = exclusions;
            this.features = features;
            this.complete = plan.complete();
        }
    }

    private Evaluation measure(List<LootProgram> programs, @Nullable UnknownReason gap, boolean samplingAllowed,
                               Map<Item, List<LootResultSignature>> candidates, LootSignaturePolicy exclusions,
                               FeatureFlagSet features) {
        Predicate<ItemStack> enabled = stack -> stack.isItemEnabled(features);
        Map<String, LootResultSignature> signatures = new LinkedHashMap<>();
        Map<LootResultSignature, ItemStack> previews = new HashMap<>();
        for (ItemDefinition item : rawTable.items()) {
            LootResultSignature signature = item.signature();
            signatures.put(signature.toStoredKey(), signature);
        }

        Map<String, LootResultSignature> discovered = new LinkedHashMap<>();
        Consumer<LootResultSignature> rememberDiscovery = signature -> {
            String key = signature.toStoredKey();
            if (!signatures.containsKey(key)) discovered.putIfAbsent(key, signature);
        };
        Function<ItemStack, LootResultSignature> classify = stack -> {
            var options = candidates.getOrDefault(stack.getItem(), List.of());
            LootResultSignature known = LootResultMatcher.resolve(stack, options,
                    signature -> previews.computeIfAbsent(signature, LootResultSignature::createPreviewStack));
            if (known != null) return known;
            return LootResultSignature.isActuallyEnchanted(stack)
                    ? exclusions.normalize(LootResultSignature.enchantedApprox(BuiltInRegistries.ITEM.getKey(stack.getItem())))
                    : LootResultSignature.componentExact(stack, exclusions);
        };
        LootProgramEvaluator.Result combined = gap == null ? null : LootProgramEvaluator.Result.unsupported(gap);
        for (var program : programs) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            var evaluator = new LootProgramEvaluator(classify, rememberDiscovery, item -> candidates.getOrDefault(item, List.of()),
                    enabled, this.catalogView, rawTable.sourceGroups().keySet(), exclusions.itemIds(), observations);
            var region = evaluator.evaluate(program);
            weightLimits += evaluator.weightLimits();
            if (evaluator.peakWeightStates() > peakWeightStates) {
                peakWeightStates = evaluator.peakWeightStates();
                peakStateWeightSpan = evaluator.peakStateWeightSpan();
            }
            if (evaluator.workLimitReached()) evaluationLimits++;
            combined = combined == null ? region : combined.across(region);
        }
        var result = Objects.requireNonNull(combined);
        boolean all = this.input.environment() == SimulationInput.Environment.ALL;
        Map<String, Evidence> items = new LinkedHashMap<>();
        signatures.keySet().forEach(key -> items.put(key, result.item(key, all)));
        discovered.entrySet().removeIf(entry -> !result.possibleItem(entry.getKey()));
        discovered.keySet().forEach(key -> items.put(key, result.item(key, all)));
        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>();
        rawTable.childTables().forEach(child -> children.put(child, result.child(child, all)));
        Map<String, Evidence> groups = new LinkedHashMap<>();
        rawTable.sourceGroups().keySet().forEach(source -> groups.put(source, result.group(source, all)));
        Set<String> direct = new HashSet<>();
        Map<String, List<ResourceLocation>> sources = new LinkedHashMap<>();
        Map<String, List<String>> inlineSources = new LinkedHashMap<>();
        var origins = result.survivingOrigins();
        discovered.keySet().forEach(key -> {
            var known = origins.getOrDefault(key, Set.of());
            if (known.stream().anyMatch(origin -> origin.site() == null && origin.inlineSource() == null)) direct.add(key);
            var ids = known.stream().filter(origin -> origin.site() != null)
                    .map(origin -> origin.site().target()).distinct().sorted().toList();
            if (!ids.isEmpty()) sources.put(key, ids);
            var inline = known.stream().map(LootListProjection.Origin::inlineSource)
                    .filter(Objects::nonNull).distinct().sorted().toList();
            if (!inline.isEmpty()) inlineSources.put(key, inline);
        });
        var exact = new SimulationMeasurement(items, children, groups, discovered, direct, sources, inlineSources, result.unlisted());
        if (exact.isExact() || !samplingAllowed) return new Evaluation(exact, null);
        var projection = LootListProjection.sampling(programs.getFirst());
        var itemTargets = new HashSet<String>();
        items.forEach((key, evidence) -> {
            var signature = discovered.containsKey(key) ? discovered.get(key) : signatures.get(key);
            if (projection.item(evidence, BuiltInRegistries.ITEM.get(signature.itemId()))) itemTargets.add(key);
        });
        var groupTargets = new HashSet<String>();
        groups.forEach((source, evidence) -> {
            if (projection.group(evidence, source)) groupTargets.add(source);
        });
        boolean unlisted = projection.complete() && exact.possibleUnlisted();
        if (!unlisted && itemTargets.isEmpty() && groupTargets.isEmpty()
                && children.values().stream().noneMatch(Probability.Unknown.class::isInstance)) {
            this.samplingStatus = "no_replayable_target";
            return new Evaluation(exact, null);
        }
        this.sampleSeed = ThreadLocalRandom.current().nextLong();
        var sampler = new LootProgramSampler(projection.program(), enabled, this.catalogView, this.sampleSeed);
        int draws = sampler.batchSize(MAX_SAMPLES);
        if (draws == 0) this.samplingStatus = "unavailable";
        return draws == 0 ? new Evaluation(exact, null)
                : new Evaluation(exact, () -> sample(sampler, draws, exact, classify, exclusions.itemIds(),
                        itemTargets, groupTargets, unlisted));
    }

    private SimulationMeasurement sample(LootProgramSampler sampler, int draws, SimulationMeasurement partial,
                                         Function<ItemStack, LootResultSignature> match, Set<ResourceLocation> normalizedItems, Set<String> itemTargets,
                                         Set<String> groupTargets, boolean unlisted) {
        Map<String, Integer> hits = new HashMap<>();
        Map<ResourceLocation, Integer> childHits = new HashMap<>();
        Map<String, Integer> groupHits = new HashMap<>();
        Map<String, LootResultSignature> discovered = new LinkedHashMap<>(partial.discoveredSignatures());
        Set<String> direct = new HashSet<>(partial.discoveredDirectly());
        Map<String, Set<String>> inline = new LinkedHashMap<>();
        partial.discoveredInlineSources().forEach((key, sources) -> inline.put(key, new HashSet<>(sources)));
        Map<String, Set<ResourceLocation>> childSources = new LinkedHashMap<>();
        partial.discoveredChildSources().forEach((key, sources) -> childSources.put(key, new HashSet<>(sources)));
        try {
            for (int sample = 0; sample < draws; sample++) {
                var roll = sampler.roll();
                Set<String> seen = new HashSet<>();
                Set<String> seenGroups = new HashSet<>();
                for (var drop : roll.items()) {
                    ItemStack stack = drop.stack();
                    if (drop.identity() == null && stack.isEmpty()) continue;
                    String source = drop.source();
                    if (groupTargets.contains(source) && seenGroups.add(source)) {
                        groupHits.merge(source, 1, Integer::sum);
                    }
                    LootResultSignature signature;
                    if (drop.identity() == null) {
                        signature = match.apply(stack);
                    } else {
                        var id = BuiltInRegistries.ITEM.getKey(drop.identity());
                        if (!normalizedItems.contains(id)) continue;
                        signature = LootResultSignature.plain(id);
                    }
                    String key = signature.toStoredKey();
                    Evidence evidence = partial.itemProbabilities().get(key);
                    if (evidence == null) {
                        if (!unlisted) continue;
                        discovered.putIfAbsent(key, signature);
                    } else if (!itemTargets.contains(key)) {
                        continue;
                    }
                    if (discovered.containsKey(key)) {
                        if (source != null) inline.computeIfAbsent(key, ignored -> new HashSet<>()).add(source);
                        else if (drop.child() != null) childSources.computeIfAbsent(key, ignored -> new HashSet<>()).add(drop.child());
                        else direct.add(key);
                    }
                    if (seen.add(key)) hits.merge(key, 1, Integer::sum);
                }
                for (ResourceLocation child : roll.children()) {
                    if (partial.childProbabilities().get(child) instanceof Probability.Unknown) {
                        childHits.merge(child, 1, Integer::sum);
                    }
                }
            }
        } catch (LootProgramSampler.Unavailable unavailable) {
            this.samplingStatus = "operation_budget_exhausted";
            return partial;
        }
        this.samplingStatus = "complete";
        this.samples = draws;
        Map<String, Evidence> items = new LinkedHashMap<>(partial.itemProbabilities());
        items.replaceAll((key, value) -> itemTargets.contains(key)
                ? new Probability.Sampled(hits.getOrDefault(key, 0), draws) : value);
        discovered.forEach((key, signature) -> items.putIfAbsent(key,
                new Probability.Sampled(hits.getOrDefault(key, 0), draws)));
        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>(partial.childProbabilities());
        children.replaceAll((child, value) -> value instanceof Probability.Unknown
                ? new Probability.Sampled(childHits.getOrDefault(child, 0), draws) : value);
        Map<String, Evidence> groups = new LinkedHashMap<>(partial.groupProbabilities());
        groups.replaceAll((source, value) -> groupTargets.contains(source)
                ? new Probability.Sampled(groupHits.getOrDefault(source, 0), draws) : value);
        Map<String, List<String>> discoveredSources = new LinkedHashMap<>();
        inline.forEach((key, sources) -> discoveredSources.put(key, sources.stream().sorted().toList()));
        Map<String, List<ResourceLocation>> discoveredChildren = new LinkedHashMap<>();
        childSources.forEach((key, sources) -> discoveredChildren.put(key, sources.stream().sorted().toList()));
        return new SimulationMeasurement(items, children, groups, discovered, direct, discoveredChildren,
                discoveredSources, partial.possibleUnlisted());
    }

    private SimulationMeasurement unknownMeasurement() {
        Map<String, Evidence> items = new LinkedHashMap<>();
        for (ItemDefinition item : this.rawTable.items()) items.put(item.signature().toStoredKey(), UNKNOWN);
        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>();
        for (var child : this.rawTable.childTables()) children.put(child, UNKNOWN);
        Map<String, Evidence> groups = new LinkedHashMap<>();
        this.rawTable.sourceGroups().keySet().forEach(source -> groups.put(source, UNKNOWN));
        return new SimulationMeasurement(items, children, groups, Map.of(), Set.of(), Map.of(), Map.of(), true);
    }

    void cancel() {
        this.preparation = null;
        if (this.computation != null) this.computation.cancel(true);
        if (this.sampling != null) this.sampling.cancel(true);
    }

    @Nullable SimResult result() {
        return this.result;
    }

    long captureMicros() {
        return this.captureNanos / 1_000;
    }

    int samples() {
        return this.samples;
    }

    String samplingSummary() {
        return "sampling=" + this.samplingStatus + (this.samples == 0 ? "" : " sample_seed=" + this.sampleSeed)
                + " evaluation_limits=" + evaluationLimits + " weight_limits=" + weightLimits
                + " peak_weight_states=" + peakWeightStates + " peak_state_weight_span=" + peakStateWeightSpan;
    }

    private record Evaluation(SimulationMeasurement measurement, @Nullable Supplier<SimulationMeasurement> sample) {}

    void commitObservations(boolean baseline) {
        if (observations != null) observations.commit(baseline);
    }

    String observationDiagnostics() {
        return observations == null ? "" : observations.diagnostics() + " assembly_us="
                + TimeUnit.NANOSECONDS.toMicros(Math.max(0L, evaluationNanos - observations.accountedNanos()))
                + " sampling_us=" + TimeUnit.NANOSECONDS.toMicros(samplingNanos);
    }
}
