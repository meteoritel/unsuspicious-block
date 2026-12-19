package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootMeasurementData;
import com.meteorite.unsuspiciousblock.core.loottable.cache.MeasurementFingerprint;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ObservationCause;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.RuleInputs;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulator.SimResult;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * 单个场景的概率任务。主线程负责捕获规则，后台只读取已移交的规则与场景。
 */
final class LootProbabilitySimulationJob {
    // 测量概率、候选或抽样语义发生变化时，用新版本隔离已落盘的证据。
    static final int MEASUREMENT_ALGORITHM_VERSION = 14;
    private static final int MAX_SAMPLES = 10_000;
    private static final long CAPTURE_WARN_NANOS = TimeUnit.MILLISECONDS.toNanos(80);
    /** 后台提交后在当前 tick 剩余预算内的短时等待上限，消除轻量表的整 tick 空等。 */
    private static final long SHORT_COMPUTATION_WAIT_NANOS = TimeUnit.MICROSECONDS.toNanos(1_500);
    private static final Evidence UNKNOWN = new Probability.Unknown(UnknownReason.UNSUPPORTED_EXECUTION);
    private final ResourceLocation tableId;
    private final TableDefinition rawTable;
    private final CatalogTopology.View catalogView;
    private final ServerLevel level;
    private final RuleInputs ruleInputs;
    private final LootInvocationPlan invocation;
    private final Map<ResourceLocation, List<LootInvocationAddress>> callGroups;
    private final SimulationInput input;
    private final SimulationRequest request;
    private final LootStackEnchantmentQueries stackEnchantments;
    private final @Nullable MeasurementFingerprint fingerprint;
    private final long storageGeneration;
    private final @Nullable SimulationMeasurement cachedMeasurement;
    enum Output { MEASUREMENT, REPLAY, CHILD }
    private final Output output;
    private boolean capturedAll;
    private boolean unreproducibleTrial;
    private SimResult result;
    private SimResult preview;
    private @Nullable Preparation preparation;
    // 跨区域共享的已编译表只在首次编译时读取输入，各轮条件试探也共用这份读集。
    private final List<BlackboxLootProbe.Region> probePrograms = new ArrayList<>();
    private final List<ChildProbabilityMath.Distribution> distributions = new ArrayList<>();
    private FutureTask<Evaluation> computation;
    private FutureTask<SimulationMeasurement> sampling;
    private long captureNanos;
    private long planNanos;
    private long compileNanos;
    private long evaluationNanos;
    private long samplingNanos;
    private int samples;
    private long sampleSeed;
    private int weightLimits;
    private int peakWeightStates;
    private long peakStateWeightSpan;
    private int evaluationLimits;
    private String samplingStatus = "not_requested";
    private boolean samplingBudgetReached;

    LootProbabilitySimulationJob(ServerLevel level, SimulationRequest request,
                                 @Nullable SimulationMeasurement cachedMeasurement, Output output) {
        var invocation = request.plan();
        this.tableId = invocation.address().tableId();
        this.rawTable = request.rawTable();
        this.catalogView = request.catalogView();
        this.level = level;
        this.ruleInputs = request.rules();
        this.invocation = invocation;
        this.input = invocation.input();
        this.request = request;
        this.stackEnchantments = new LootStackEnchantmentQueries(level.getServer());
        this.fingerprint = request.fingerprint();
        this.cachedMeasurement = cachedMeasurement;
        this.output = output;
        this.storageGeneration = LootMeasurementData.get(level).generation();
        this.callGroups = request.callGroups();
    }

    boolean advance(Executor executor, long deadlineNanos, LootProbabilitySimulationWorker worker) {
        if (this.result != null) return true;
        stackEnchantments.advance(deadlineNanos);
        try {
            boolean justSubmitted = false;
            if (this.computation == null) {
                long sliceStart = System.nanoTime();
                boolean ready;
                try {
                    ready = prepareStep(deadlineNanos);
                } finally {
                    long sliceNanos = System.nanoTime() - sliceStart;
                    if (Constants.LOOT_PROFILE_ENABLED) {
                        this.captureNanos += sliceNanos;
                    }
                    if (sliceNanos >= CAPTURE_WARN_NANOS && worker.firstSlowCapture(request)) {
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
                if (result != null) return true;
                executor.execute(this.computation);
                justSubmitted = true;
            }
            if (this.sampling != null) {
                if (!this.sampling.isDone()) return false;
                this.result = result(this.sampling.get());
                return true;
            }
            Evaluation evaluation;
            if (this.computation.isDone()) {
                evaluation = this.computation.get();
            } else if (justSubmitted) {
                long waitNanos = Math.min(SHORT_COMPUTATION_WAIT_NANOS, deadlineNanos - System.nanoTime());
                if (waitNanos <= 0L) return false;
                try {
                    evaluation = this.computation.get(waitNanos, TimeUnit.NANOSECONDS);
                } catch (TimeoutException pending) {
                    return false;
                }
            } else {
                return false;
            }
            if (evaluation.sample() == null) {
                this.result = result(evaluation.measurement());
                return true;
            }
            this.preview = new SimResult(this.tableId, this.input, evaluation.measurement(), true, false);
            this.sampling = new FutureTask<>(() -> {
                long started = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
                try {
                    return evaluation.sample().apply(MAX_SAMPLES);
                } finally {
                    if (Constants.LOOT_PROFILE_ENABLED) {
                        samplingNanos = System.nanoTime() - started;
                    }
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
            long started = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
            try {
                this.preparation = planPreparation();
            } finally {
                if (Constants.LOOT_PROFILE_ENABLED) {
                    this.planNanos += System.nanoTime() - started;
                }
            }
            // 保留就绪的规划，避免冷启动规划和首区域编译叠在同一个超预算切片内。
            if (System.nanoTime() >= deadlineNanos) {
                return false;
            }
        }

        var state = this.preparation;
        var regions = state.plan.regions();
        long compileStarted = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
        try {
            if (!compileRegions(state, deadlineNanos)) {
                return false;
            }
        } finally {
            if (Constants.LOOT_PROFILE_ENABLED) {
                this.compileNanos += System.nanoTime() - compileStarted;
            }
        }

        boolean missingProgram = state.programs.size() != regions.size();
        capturedAll = state.complete && !missingProgram;
        this.preparation = null;
        if (cachedMeasurement != null) {
            this.result = result(cachedMeasurement);
            return true;
        }
        boolean samplingAllowed = state.complete && state.programs.size() == 1;
        var frozen = List.copyOf(state.programs);
        var gap = regions.isEmpty() ? UnknownReason.NO_REACHABLE_ENVIRONMENT
                : missingProgram ? UnknownReason.BUDGET_EXHAUSTED : null;
        this.computation = new FutureTask<>(() -> {
            long started = Constants.LOOT_PROFILE_ENABLED ? System.nanoTime() : 0L;
            try {
                return measure(frozen, gap, samplingAllowed, state.candidates, state.exclusions, state.features,
                        state.signatureOps);
            } finally {
                if (Constants.LOOT_PROFILE_ENABLED) {
                    evaluationNanos = System.nanoTime() - started;
                }
            }
        });
        return true;
    }

    private Preparation planPreparation() {
        var tables = ruleInputs.tables();
        var rules = ruleInputs.modifiers();
        var profile = invocation.scenario().profile();
        var host = invocation.host();
        var plan = LootEnvironment.plan(invocation, profile, tables, rules);
        Map<Item, List<LootResultSignature>> candidates = new HashMap<>();
        for (ItemDefinition item : rawTable.items()) {
            var signature = item.signature();
            candidates.computeIfAbsent(BuiltInRegistries.ITEM.get(signature.itemId()), ignored -> new ArrayList<>())
                    .add(signature);
        }
        var signatureOps = RegistryOps.create(JsonOps.INSTANCE, level.registryAccess());
        return new Preparation(tables, rules, profile, host, plan, candidates, ruleInputs.identity(),
                level.enabledFeatures(), signatureOps);
    }

    private boolean compileRegions(Preparation state, long deadlineNanos) {
        var regions = state.plan.regions();
        var trials = request.conditionTrials();
        boolean compiledAny = false;
        while (state.nextRegion < regions.size()) {
            if (compiledAny && System.nanoTime() >= deadlineNanos) {
                return false;
            }
            var region = regions.get(state.nextRegion);
            compiledAny = true;
            try {
                if (state.pendingTrials != null) {
                    if (!state.pendingTrials.advance(deadlineNanos) || System.nanoTime() >= deadlineNanos) {
                        return false;
                    }
                    state.pendingTrials = null;
                }
                var plan = trials.new Plan();
                var programReads = new BlackboxLootTrial.Access();
                programReads.biome = state.plan.readsBiome();
                var compiler = new LootProgramCompiler(level, state.profile, state.host,
                        state.tables, state.rules, region, state.sharedTables, state.plan.sensitiveTables(),
                        request.enchantments(), stackEnchantments, plan, programReads);
                boolean observeHistory = output != Output.MEASUREMENT || !callGroups.isEmpty() || !rawTable.childTables().isEmpty();
                var program = compiler.compile(invocation, observeHistory);
                if (plan.pending()) {
                    state.pendingTrials = plan;
                    continue;
                }
                unreproducibleTrial |= !plan.reproducible();
                state.programs.add(program);
                if (output != Output.MEASUREMENT) {
                    programReads.tool |= plan.readsTool();
                    probePrograms.add(new BlackboxLootProbe.Region(region, program, programReads.snapshot()));
                }
            } catch (LootProgramCompiler.UnsupportedRule failure) {
                state.complete = false;
            }
            state.nextRegion++;
        }
        return true;
    }

    long planMicros() {
        return TimeUnit.NANOSECONDS.toMicros(planNanos);
    }

    long compileMicros() {
        return TimeUnit.NANOSECONDS.toMicros(compileNanos);
    }

    private static final class Preparation {
        private final LootTableSourceSnapshot tables;
        private final LootRuleSet rules;
        private final SimulationProfile profile;
        private final LootHost host;
        private final LootEnvironment.Plan plan;
        private final Map<Item, List<LootResultSignature>> candidates;
        private final LootSignaturePolicy exclusions;
        private final FeatureFlagSet features;
        private final DynamicOps<JsonElement> signatureOps;
        private final Map<LootProgramCompiler.TableCall, LootProgramCompiler.CompiledTable> sharedTables = new LinkedHashMap<>();
        private final List<LootProgram> programs = new ArrayList<>();
        private @Nullable LootConditionTrials.Plan pendingTrials;
        private int nextRegion;
        private boolean complete = true;

        private Preparation(LootTableSourceSnapshot tables, LootRuleSet rules, SimulationProfile profile,
                            LootHost host, LootEnvironment.Plan plan,
                            Map<Item, List<LootResultSignature>> candidates, LootSignaturePolicy exclusions,
                            FeatureFlagSet features, DynamicOps<JsonElement> signatureOps) {
            this.tables = tables;
            this.rules = rules;
            this.profile = profile;
            this.host = host;
            this.plan = plan;
            this.candidates = candidates;
            this.exclusions = exclusions;
            this.features = features;
            this.signatureOps = signatureOps;
        }
    }

    private Evaluation measure(List<LootProgram> programs,
                               @Nullable UnknownReason gap, boolean samplingAllowed,
                               Map<Item, List<LootResultSignature>> candidates, LootSignaturePolicy exclusions,
                               FeatureFlagSet features, DynamicOps<JsonElement> signatureOps) {
        // 子作业只需逐区域的单表分布，FULL 的未建模部分保留为参考基线。
        if (output == Output.CHILD) {
            return evaluate(programs, gap, false, candidates, exclusions, features, signatureOps, null);
        }
        var full = evaluate(programs, gap, samplingAllowed, candidates, exclusions, features, signatureOps, null);
        if (!LootReferenceBaseline.needsReference(full.measurement())) {
            return full;
        }
        var excluded = new LinkedHashSet<ResourceLocation>();
        var projected = programs.stream().map(program -> LootReferenceBaseline.project(program, excluded)).toList();
        if (excluded.isEmpty()) {
            return full;
        }

        var reference = evaluate(projected, gap, samplingAllowed, candidates, exclusions, features,
                signatureOps, full.measurement());
        var ruleIds = excluded.stream().sorted().toList();
        var preview = LootReferenceBaseline.merge(full.measurement(), reference.measurement(), ruleIds);
        if (full.sample() == null && reference.sample() == null) {
            return new Evaluation(preview, null);
        }
        return new Evaluation(preview, limit -> {
            int fullLimit = reference.sample() == null ? limit : limit / 2;
            var finalFull = full.sample() == null ? full.measurement() : full.sample().apply(fullLimit);
            var finalReference = reference.sample() == null ? reference.measurement() : reference.sample().apply(limit);
            return LootReferenceBaseline.merge(finalFull, finalReference, ruleIds);
        });
    }

    private Evaluation evaluate(List<LootProgram> programs, @Nullable UnknownReason gap, boolean samplingAllowed,
                                Map<Item, List<LootResultSignature>> candidates, LootSignaturePolicy exclusions,
                                FeatureFlagSet features, DynamicOps<JsonElement> signatureOps,
                                @Nullable SimulationMeasurement full) {
        Predicate<ItemStack> enabled = stack -> stack.isItemEnabled(features);
        Map<String, LootResultSignature> signatures = new LinkedHashMap<>();
        Map<LootResultSignature, ItemStack> previews = new HashMap<>();
        Function<LootResultSignature, ItemStack> preview = signature ->
                previews.computeIfAbsent(signature, key -> key.createPreviewStack(signatureOps));
        for (ItemDefinition item : rawTable.items()) {
            LootResultSignature signature = item.signature();
            signatures.put(signature.toStoredKey(), signature);
        }

        Map<String, LootResultSignature> discovered = new LinkedHashMap<>();
        Consumer<LootResultSignature> rememberDiscovery = signature -> {
            String key = signature.toStoredKey();
            if (!signatures.containsKey(key)) discovered.putIfAbsent(key, signature);
        };
        Function<ItemStack, LootResultSignature> classify = stack -> exclusions.identify(stack, signatureOps);
        var relativeGroups = new LinkedHashMap<ResourceLocation, List<List<LootCallSite>>>();
        int parentDepth = invocation.address().path().size();
        callGroups.forEach((table, calls) -> relativeGroups.put(table, calls.stream()
                .map(call -> call.path().subList(parentDepth, call.path().size())).toList()));
        LootProgramEvaluator.Result combined = gap == null ? null : LootProgramEvaluator.Result.unsupported(gap);
        for (var program : programs) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            var evaluator = new LootProgramEvaluator(classify, rememberDiscovery, item -> candidates.getOrDefault(item, List.of()), preview,
                    enabled, this.catalogView, rawTable.sourceGroups().keySet(), exclusions);
            var excluded = new LinkedHashSet<ResourceLocation>();
            var evaluated = output == Output.CHILD ? LootReferenceBaseline.project(program, excluded) : program;
            var region = evaluator.evaluate(evaluated, relativeGroups);
            if (output == Output.CHILD) {
                var probabilities = new LinkedHashMap<ResourceLocation, Evidence>();
                signatures.values().forEach(item -> probabilities.computeIfAbsent(item.itemId(), region::itemIdentity));
                discovered.values().forEach(item -> probabilities.computeIfAbsent(item.itemId(), region::itemIdentity));
                distributions.add(new ChildProbabilityMath.Distribution(probePrograms.get(distributions.size()),
                        region.nonEmpty(), Map.copyOf(probabilities), Set.copyOf(excluded)));
            }
            weightLimits += evaluator.weightLimits();
            if (evaluator.peakWeightStates() > peakWeightStates) {
                peakWeightStates = evaluator.peakWeightStates();
                peakStateWeightSpan = evaluator.peakStateWeightSpan();
            }
            if (evaluator.workLimitReached()) evaluationLimits++;
            combined = combined == null ? region : combined.across(region);
        }
        var result = Objects.requireNonNull(combined);
        Map<String, Evidence> items = new LinkedHashMap<>();
        signatures.keySet().forEach(key -> items.put(key, result.item(key)));
        discovered.entrySet().removeIf(entry -> !result.possibleItem(entry.getKey()));
        discovered.keySet().forEach(key -> items.put(key, result.item(key)));
        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>();
        rawTable.childTables().forEach(child -> children.put(child, result.child(child)));
        Map<String, Evidence> groups = new LinkedHashMap<>();
        rawTable.sourceGroups().keySet().forEach(source -> groups.put(source, result.group(source)));
        Set<String> direct = new HashSet<>();
        Map<String, List<ResourceLocation>> sources = new LinkedHashMap<>();
        Map<String, List<String>> inlineSources = new LinkedHashMap<>();
        var origins = result.survivingOrigins();
        items.keySet().forEach(key -> {
            var known = origins.getOrDefault(key, Set.of());
            if (known.stream().anyMatch(origin -> origin.site() == null && origin.inlineSource() == null))
                direct.add(key);
            var ids = known.stream().filter(origin -> origin.site() != null)
                    .map(origin -> origin.site().target()).distinct().sorted().toList();
            if (!ids.isEmpty()) sources.put(key, ids);
            var inline = known.stream().map(LootListProjection.Origin::inlineSource)
                    .filter(Objects::nonNull).distinct().sorted().toList();
            if (!inline.isEmpty()) inlineSources.put(key, inline);
        });
        var identities = new LinkedHashMap<ResourceLocation, Evidence>();
        signatures.values().forEach(signature -> identities.computeIfAbsent(signature.itemId(), result::itemIdentity));
        discovered.values().forEach(signature -> identities.computeIfAbsent(signature.itemId(), result::itemIdentity));
        var calls = new LinkedHashMap<ResourceLocation, Map<LootInvocationAddress, Probability>>();
        var causes = new LinkedHashMap<String, List<ObservationCause>>();
        items.keySet().forEach(key -> addCauses(causes, key, result.causes(key)));
        identities.keySet().forEach(id -> addCauses(causes, "identity:" + id, result.identityCauses(id)));
        callGroups.forEach((target, addresses) -> {
            var probabilities = new LinkedHashMap<LootInvocationAddress, Probability>();
            var affected = new LinkedHashSet<LootObservation.Cause>();
            for (var address : addresses) {
                var path = address.path().subList(parentDepth, address.path().size());
                if (path.getLast().discovered()) {
                    var pending = Probability.unknown(UnknownReason.UNMODELED_MODIFIER);
                    probabilities.put(address, pending);
                    children.put(target, pending);
                } else {
                    probabilities.put(address, result.call(path));
                }
                affected.addAll(result.callCauses(path));
            }
            calls.put(target, Map.copyOf(probabilities));
            addCauses(causes, target.toString(), affected);
        });
        var removals = new LinkedHashMap<>(result.removals());
        if (invocation.address().mode() != LootInvocationAddress.Mode.FULL || full != null || result.excludedEntries()) {
            removals.clear();
        }
        removals.keySet().removeIf(key -> !(items.get(key) instanceof Probability.Exact(double chance) && chance == 0));
        var exact = new SimulationMeasurement(items, children, groups, discovered, direct, sources, inlineSources,
                result.unlisted(), identities, calls, causes, removals, result.excludedEntries());
        if (!samplingAllowed) return new Evaluation(exact, null);
        var program = programs.getFirst();
        var batches = new LinkedHashMap<LootProgram, ReplayTargets>();
        items.forEach((key, evidence) -> {
            if (replayable(evidence) && (full == null || LootReferenceBaseline.needsReference(full.itemProbabilities().get(key)))) {
                var slice = LootListProjection.replayOutput(program, LootListProjection.Query.signature(key));
                batches.computeIfAbsent(slice, ignored -> new ReplayTargets()).items.add(key);
            }
        });
        identities.forEach((id, evidence) -> {
            if (replayable(evidence) && (full == null || LootReferenceBaseline.needsReference(full.identityProbabilities().get(id)))) {
                var item = BuiltInRegistries.ITEM.get(id);
                var slice = LootListProjection.replayOutput(program, LootListProjection.Query.identity(item, null));
                batches.computeIfAbsent(slice, ignored -> new ReplayTargets()).identities.add(id);
            }
        });
        groups.forEach((source, evidence) -> {
            if (replayable(evidence) && (full == null || LootReferenceBaseline.needsReference(full.groupProbabilities().get(source)))) {
                var slice = LootListProjection.replayOutput(program, LootListProjection.Query.group(source));
                batches.computeIfAbsent(slice, ignored -> new ReplayTargets()).groups.add(source);
            }
        });
        boolean unlisted = full == null && exact.possibleUnlisted() && !exact.excludedEntries();
        if (unlisted) batches.computeIfAbsent(program, ignored -> new ReplayTargets()).discover = true;

        var childBatches = new LinkedHashMap<LootProgram, Set<ResourceLocation>>();
        calls.forEach((target, readings) -> {
            if (full != null && !LootReferenceBaseline.needsReference(full.childProbabilities().get(target))
                    && full.callProbabilities().getOrDefault(target, Map.of()).values().stream()
                    .noneMatch(LootReferenceBaseline::needsReference)) {
                return;
            }
            if (replayable(children.get(target)) || readings.values().stream().anyMatch(LootProbabilitySimulationJob::replayable)) {
                var paths = new LinkedHashSet<List<LootCallSite>>();
                readings.keySet().forEach(address -> paths.add(address.path().subList(parentDepth, address.path().size())));
                var slice = LootListProjection.replayCalls(program, paths);
                childBatches.computeIfAbsent(slice, ignored -> new LinkedHashSet<>()).add(target);
            }
        });
        if (batches.isEmpty() && childBatches.isEmpty()) {
            this.samplingStatus = "no_replayable_target";
            return new Evaluation(exact, null);
        }
        int units = items.size() + identities.size() + groups.size() + children.size();
        for (var readings : calls.values()) {
            units += readings.size();
        }
        var confirmation = new SamplingPlan(Math.max(1, units));
        long seed = fingerprint == null ? ThreadLocalRandom.current().nextLong() : fingerprint.digest().first();
        return new Evaluation(exact, limit -> {
            var partial = exact;
            var budget = new LootProgramSampler.ReplayBudget();
            this.sampleSeed = seed;
            int requested = Math.max(1, (limit - this.samples) / (batches.size() + childBatches.size()));
            for (var batch : batches.entrySet()) {
                var targets = batch.getValue();
                var sampler = new LootProgramSampler(batch.getKey(), enabled, this.catalogView, seed, budget);
                int draws = SamplingPlan.checkpoint(sampler.batchSize(Math.min(requested, limit - this.samples)));
                if (draws == 0) samplingUnavailable(sampler.unavailableReason());
                else partial = sample(sampler, draws, partial, classify, targets, confirmation);
            }
            for (var batch : childBatches.entrySet()) {
                var sampler = new LootProgramSampler(batch.getKey(), enabled, this.catalogView, seed, budget);
                int draws = SamplingPlan.checkpoint(sampler.batchSize(Math.min(requested, limit - this.samples)));
                partial = sampleCalls(sampler, partial, parentDepth, batch.getValue(), draws, confirmation);
            }
            return partial;
        });
    }

    private static boolean replayable(@Nullable Probability evidence) {
        return evidence instanceof Probability.Unknown(var reason) && switch (reason) {
            case UNMODELED_MODIFIER, WORLD_FACT, PLAYER_STATE, NO_REACHABLE_ENVIRONMENT, MISSING_INPUT, STEP_ONLY -> false;
            default -> true;
        };
    }

    private static final class ReplayTargets {
        private final Set<String> items = new LinkedHashSet<>();
        private final Set<String> groups = new LinkedHashSet<>();
        private final Set<ResourceLocation> identities = new LinkedHashSet<>();
        private boolean discover;
    }

    private static void addCauses(Map<String, List<ObservationCause>> output, String key,
                                  Collection<LootObservation.Cause> causes) {
        if (!causes.isEmpty()) output.put(key, causes.stream().map(cause ->
                new ObservationCause(cause.reason(), cause.stage().name(), cause.path(), cause.operation())).toList());
    }

    private SimulationMeasurement sample(LootProgramSampler sampler, int draws, SimulationMeasurement partial,
                                         Function<ItemStack, LootResultSignature> match, ReplayTargets targets,
                                         SamplingPlan confirmation) {
        Map<String, Integer> hits = new HashMap<>();
        Map<String, Integer> groupHits = new HashMap<>();
        Map<ResourceLocation, Integer> identityHits = new HashMap<>();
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
                Set<ResourceLocation> seenIdentities = new HashSet<>();
                for (var drop : roll.items()) {
                    ItemStack stack = drop.stack();
                    if (stack.isEmpty()) continue;
                    String source = drop.source();
                    if (targets.groups.contains(source) && seenGroups.add(source)) {
                        groupHits.merge(source, 1, Integer::sum);
                    }
                    var itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
                    var signature = drop.route().similarSignature(itemId);
                    if (signature == null) {
                        signature = match.apply(stack);
                    }
                    ResourceLocation identity = signature.itemId();
                    if (targets.identities.contains(identity) && seenIdentities.add(identity)) {
                        identityHits.merge(identity, 1, Integer::sum);
                    }
                    String key = signature.toStoredKey();
                    Evidence evidence = partial.itemProbabilities().get(key);
                    if (evidence == null) {
                        if (!targets.discover) continue;
                        discovered.putIfAbsent(key, signature);
                    } else if (!targets.items.contains(key)) {
                        continue;
                    }
                    if (discovered.containsKey(key)) {
                        if (source != null) inline.computeIfAbsent(key, ignored -> new HashSet<>()).add(source);
                        else if (drop.child() != null)
                            childSources.computeIfAbsent(key, ignored -> new HashSet<>()).add(drop.child());
                        else direct.add(key);
                    }
                    if (seen.add(key)) hits.merge(key, 1, Integer::sum);
                }
            }
        } catch (LootProgramSampler.Unavailable unavailable) {
            samplingUnavailable(unavailable.getMessage());
            return partial;
        }
        this.samplingStatus = "complete";
        this.samples += draws;
        Map<String, Evidence> items = new LinkedHashMap<>(partial.itemProbabilities());
        items.replaceAll((key, value) -> targets.items.contains(key)
                ? confirmation.reading(hits.getOrDefault(key, 0), draws) : value);
        discovered.forEach((key, signature) -> items.computeIfAbsent(key,
                ignored -> new Probability.Sampled(hits.getOrDefault(key, 0), draws, null)));
        Map<String, Evidence> groups = new LinkedHashMap<>(partial.groupProbabilities());
        groups.replaceAll((source, value) -> targets.groups.contains(source)
                ? confirmation.reading(groupHits.getOrDefault(source, 0), draws) : value);
        Map<ResourceLocation, Evidence> identities = new LinkedHashMap<>(partial.identityProbabilities());
        identities.replaceAll((id, evidence) -> targets.identities.contains(id)
                ? confirmation.reading(identityHits.getOrDefault(id, 0), draws) : evidence);
        Map<String, List<String>> discoveredSources = new LinkedHashMap<>();
        inline.forEach((key, sources) -> discoveredSources.put(key, sources.stream().sorted().toList()));
        Map<String, List<ResourceLocation>> discoveredChildren = new LinkedHashMap<>();
        childSources.forEach((key, sources) -> discoveredChildren.put(key, sources.stream().sorted().toList()));
        return new SimulationMeasurement(items, partial.childProbabilities(), groups, discovered, direct, discoveredChildren,
                discoveredSources, partial.possibleUnlisted(), identities,
                partial.callProbabilities(), partial.causes(), partial.removals(), partial.excludedEntries());
    }

    private SimulationMeasurement sampleCalls(LootProgramSampler sampler, SimulationMeasurement partial, int parentDepth,
                                              Set<ResourceLocation> targetsToRead, int draws,
                                              SamplingPlan confirmation) {
        if (draws == 0) {
            samplingUnavailable(sampler.unavailableReason());
            return partial;
        }
        var paths = new LinkedHashMap<List<LootCallSite>, Set<ResourceLocation>>();
        partial.callProbabilities().forEach((target, calls) -> {
            if (!targetsToRead.contains(target)) return;
            calls.keySet().forEach(address -> {
                var path = address.path().subList(parentDepth, address.path().size());
                paths.computeIfAbsent(path, ignored -> new HashSet<>()).add(target);
            });
        });
        var hits = new HashMap<List<LootCallSite>, Integer>();
        var groupHits = new HashMap<ResourceLocation, Integer>();
        try {
            for (int draw = 0; draw < draws; draw++) {
                var groups = new HashSet<ResourceLocation>();
                for (var path : sampler.roll().calls()) {
                    var targets = paths.get(path);
                    if (targets == null) continue;
                    hits.merge(path, 1, Integer::sum);
                    groups.addAll(targets);
                }
                groups.forEach(target -> groupHits.merge(target, 1, Integer::sum));
            }
        } catch (LootProgramSampler.Unavailable unavailable) {
            samplingUnavailable(unavailable.getMessage());
            return partial;
        }
        this.samples += draws;
        this.samplingStatus = "complete";
        var calls = new LinkedHashMap<ResourceLocation, Map<LootInvocationAddress, Probability>>();
        partial.callProbabilities().forEach((target, values) -> {
            var readings = new LinkedHashMap<>(values);
            readings.replaceAll((address, value) -> targetsToRead.contains(target) && replayable(value)
                    ? confirmation.reading(hits.getOrDefault(address.path().subList(parentDepth, address.path().size()), 0), draws)
                    : value);
            calls.put(target, Map.copyOf(readings));
        });
        var children = new LinkedHashMap<>(partial.childProbabilities());
        children.replaceAll((target, value) -> targetsToRead.contains(target) && replayable(value) && calls.containsKey(target)
                ? confirmation.reading(groupHits.getOrDefault(target, 0), draws) : value);
        return new SimulationMeasurement(partial.itemProbabilities(), children, partial.groupProbabilities(),
                partial.discoveredSignatures(), partial.discoveredDirectly(), partial.discoveredChildSources(),
                partial.discoveredInlineSources(), partial.possibleUnlisted(), partial.identityProbabilities(),
                calls, partial.causes(), partial.removals(), partial.excludedEntries());
    }

    private SimulationMeasurement unknownMeasurement() {
        Map<String, Evidence> items = new LinkedHashMap<>();
        for (ItemDefinition item : this.rawTable.items()) items.put(item.signature().toStoredKey(), UNKNOWN);
        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>();
        for (var child : this.rawTable.childTables()) children.put(child, UNKNOWN);
        Map<String, Evidence> groups = new LinkedHashMap<>();
        this.rawTable.sourceGroups().keySet().forEach(source -> groups.put(source, UNKNOWN));
        return new SimulationMeasurement(items, children, groups, Map.of(), Set.of(), Map.of(), Map.of(), true,
                Map.of(), Map.of(), Map.of(), Map.of(), false);
    }

    private void samplingUnavailable(@Nullable String reason) {
        this.samplingStatus = reason;
        this.samplingBudgetReached |= "operation_budget_exhausted".equals(reason);
    }

    void cancel() {
        this.preparation = null;
        if (this.computation != null) this.computation.cancel(true);
        if (this.sampling != null) this.sampling.cancel(true);
    }

    boolean completeCapture() {
        return capturedAll;
    }

    boolean replayReproducible() {
        return capturedAll && !unreproducibleTrial && !request.enchantments().requestScoped();
    }

    List<ChildProbabilityMath.Distribution> distributions() {
        return distributions;
    }

    List<BlackboxLootProbe.Region> probePrograms() {
        return probePrograms;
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

    private record Evaluation(SimulationMeasurement measurement, @Nullable IntFunction<SimulationMeasurement> sample) {
    }

    void commitMeasurement(boolean baseline, SimulationMeasurement reading) {
        if (cachedMeasurement != null || fingerprint == null || !capturedAll || unreproducibleTrial
                || evaluationLimits != 0 || weightLimits != 0 || samplingBudgetReached) return;
        LootMeasurementData.get(level).put(fingerprint, reading, baseline, storageGeneration);
    }

    String evaluationDiagnostics() {
        return "evaluation_us=" + TimeUnit.NANOSECONDS.toMicros(evaluationNanos)
                + " sampling_us=" + TimeUnit.NANOSECONDS.toMicros(samplingNanos);
    }
}
