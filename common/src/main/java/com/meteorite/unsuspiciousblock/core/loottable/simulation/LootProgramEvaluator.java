package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest.Writer;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootObservationData;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootObservationData.Address;
import com.meteorite.unsuspiciousblock.core.loottable.cache.ObservationDigestKey;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultMatcher;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.Bounds.IntervalProof;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Query;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Cause;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Stage;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationInputs.ReadKey;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationCodec.StoredEvidence;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.*;

/**
 * 在同一次抽取中求值各阶段的联合事件，按总权重合并候选组的随机状态。
 */
final class LootProgramEvaluator {
    private static final ReadKey CALL_ROUTES = new ReadKey(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_observation"), "call_routes");
    private static final ReadKey OUTER_FUNCTIONS = new ReadKey(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_observation"), "outer_functions");
    private static final ReadKey SHARED_FACTS = new ReadKey(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_observation"), "shared_facts");
    private static final int MAX_WORK = 262_144;
    private static final int MAX_POOL_WEIGHT_WORK = MAX_WORK / 4;
    private static final int MAX_STACK_WORK = MAX_POOL_WEIGHT_WORK / 4;
    private static final int MAX_POOL_CONDITION_RANGES = 4;
    private static final int MAX_SHARED_FACTS = 5;
    private static final Event RAW = new Event(null, null, true);
    private static final Event NONEMPTY = new Event(null, null, false);
    private static final Event UNCERTAIN_OUTPUT = new Event(null, null, true, Query.NONE);
    private static final Event UNRESOLVED_VARIANT = new Event(null, null, false, Query.NONE);
    private final Function<ItemStack, LootResultSignature> classify;
    private final Consumer<LootResultSignature> discovered;
    private final Function<Item, List<LootResultSignature>> known;
    private final Function<LootResultSignature, ItemStack> preview;
    private final Predicate<ItemStack> enabled;
    private final CatalogTopology.View catalogView;
    private final Set<String> groups;
    private final Map<String, Set<Event>> groupObservations = new HashMap<>();
    private final LootSignaturePolicy signaturePolicy;
    private final Map<String, Item> signatureItems = new HashMap<>();
    private final Map<Item, Set<Event>> itemObservations = new HashMap<>();
    private final Map<String, Set<Event>> signatureObservations = new HashMap<>();
    private final Set<Event> rawObservations = new LinkedHashSet<>();
    private final Map<ResourceLocation, Set<Event>> entranceObservations = new HashMap<>();
    private final Set<Event> additionalObservations = new LinkedHashSet<>();
    private final Map<ResourceLocation, Query> childQueries = new LinkedHashMap<>();
    private final Map<List<LootCallSite>, Query> callQueries = new LinkedHashMap<>();
    private Map<Query, Set<LootObservation.Cause>> projectionCauses = Map.of();
    private final ObservationCache observations;
    private @Nullable ObservedOutputs observing;
    private Set<Event> requestedObservations = Set.of();
    private boolean collectSignatureItems;
    private final Map<LootProgram.Table, TableFacts> tableFacts = new IdentityHashMap<>();
    private int work = MAX_WORK;
    private int stackWork = MAX_STACK_WORK;
    private boolean evaluatingStack;
    private Map<ConditionIdentity, Boolean> facts = Map.of();
    private int weightLimits;
    private int peakWeightStates;
    private long peakStateWeightSpan;
    private boolean workLimitReached;

    LootProgramEvaluator(Function<ItemStack, LootResultSignature> classify, Consumer<LootResultSignature> discovered,
                         Function<Item, List<LootResultSignature>> known, Function<LootResultSignature, ItemStack> preview,
                         Predicate<ItemStack> enabled,
                         CatalogTopology.View catalogView, Set<String> groups, LootSignaturePolicy signaturePolicy,
                         ObservationCache observations) {
        this.classify = classify;
        this.discovered = discovered;
        this.known = known;
        this.preview = preview;
        this.enabled = enabled;
        this.catalogView = catalogView;
        this.groups = groups;
        this.signaturePolicy = signaturePolicy;
        this.observations = observations;
    }

    /**
     * 同一任务内共享已经绑定的原始表观测，持久化观测随最终结果提交。
     */
    static final class ObservationCache {
        private static final int MAX_OBSERVATIONS = 4096;
        private static final int MAX_WRITE_BYTES = 4 * 1024 * 1024;
        private final Map<LootProgram.Table, Map<ObservationQuery, Observation>> entries = new IdentityHashMap<>();
        private final LootObservationData.Snapshot saved;
        private final LootObservationInputs inputs;
        private final ResourceLocation rootTable;
        private final Map<Address, StoredEvidence> writes = new LinkedHashMap<>();
        private final Set<Address> savedHits = new LinkedHashSet<>();
        private long stagedBytes;
        private int size;
        private int diskHits;
        private int misses;
        private int differentDependencies;
        private int uncacheable;
        private int evidenceEncodingFailures;
        private int oversized;
        private int stagingRefusals;
        private int recursions;
        private long lookupNanos;
        private long nativeNanos;

        ObservationCache(LootObservationData.Snapshot saved, LootObservationInputs inputs, ResourceLocation rootTable) {
            this.saved = saved;
            this.inputs = inputs;
            this.rootTable = rootTable;
        }

        private @Nullable Observation get(LootProgram.Table table, ObservationQuery key) {
            var variants = entries.get(table);
            return variants == null ? null : variants.get(key);
        }

        private void put(LootProgram.Table table, ObservationQuery key, Observation value) {
            if (size >= MAX_OBSERVATIONS) return;
            entries.computeIfAbsent(table, ignored -> new HashMap<>()).put(key, value);
            size++;
        }

        private @Nullable Observation restore(@Nullable Address address) {
            if (address == null) return null;
            var stored = writes.get(address);
            if (stored == null) {
                var reading = saved.lookup(address);
                if (reading.otherDependencies()) differentDependencies++;
                stored = reading.evidence();
                if (stored == null) {
                    misses++;
                    return null;
                }
                diskHits++;
                if (savedHits.size() < MAX_OBSERVATIONS) savedHits.add(address);
            }
            var evidence = stored.evidence();
            var events = new LinkedHashMap<Event, Bounds>();
            evidence.values().forEach(value -> events.put(value.event(), value.bounds()));
            var outputs = new ObservedOutputs(List.of());
            outputs.signatures.addAll(evidence.discoveries());
            evidence.signatureItems().forEach(item -> outputs.items.put(item.signature(), item.item()));
            evidence.causes().forEach(target -> outputs.causes.put(target.query(), Set.copyOf(target.causes())));
            var unavailable = new LinkedHashMap<Event, UnknownReason>();
            evidence.unavailable().forEach(value -> unavailable.put(value.event(), value.reason()));
            var gaps = Gaps.of(unavailable, evidence.excludedEntries());
            return new Observation(new Vector(events, evidence.items(), evidence.children(), gaps), outputs);
        }

        private void stage(@Nullable Address address, Observation observed) {
            if (address == null || writes.containsKey(address)) return;
            var result = observed.result();
            var values = result.events().entrySet().stream()
                    .map(entry -> new LootObservationCodec.Value(entry.getKey(), entry.getValue())).toList();
            var signatures = observed.outputs().items.entrySet().stream()
                    .map(entry -> new LootObservationCodec.SignatureItem(entry.getKey(), entry.getValue())).toList();
            var causes = observed.outputs().causes.entrySet().stream()
                    .map(entry -> new LootObservationCodec.TargetCauses(entry.getKey(), List.copyOf(entry.getValue()))).toList();
            var unavailable = result.gaps().targets().entrySet().stream()
                    .map(entry -> new LootObservationCodec.UnavailableTarget(entry.getKey(), entry.getValue())).toList();
            var evidence = new LootObservationCodec.Evidence(values, result.items(), result.children(),
                    List.copyOf(observed.outputs().signatures), signatures, causes, unavailable, result.gaps().excluded());
            var encoded = LootObservationCodec.encode(evidence);
            var stored = encoded.result().orElse(null);
            if (stored == null) {
                evidenceEncodingFailures++;
                Constants.LOG.atLevel(Constants.LOOT_PROFILE_LEVEL)
                        .log("{}Loot observation encoding failure: stage=evidence_codec table={} reason={}",
                                Constants.LOG_TAG, address.table(),
                                encoded.error().orElseThrow().message());
                return;
            }
            int bytes = stored.bytes();
            if (LootObservationData.exceedsEvidenceLimit(bytes)) {
                oversized++;
                Constants.LOG.atLevel(Constants.LOOT_PROFILE_LEVEL)
                        .log("{}Loot observation oversized: table={} query={} evidence_bytes={}",
                                Constants.LOG_TAG, address.table(), address.key().queryDigest(), bytes);
                return;
            }
            if (writes.size() >= MAX_OBSERVATIONS || stagedBytes + bytes > MAX_WRITE_BYTES) {
                stagingRefusals++;
                return;
            }
            writes.put(address, stored);
            stagedBytes += bytes;
        }

        private @Nullable Address uncacheable(LootProgram.Table table, String reason) {
            uncacheable++;
            Constants.LOG.atLevel(Constants.LOOT_PROFILE_LEVEL)
                    .log("{}Loot observation has uncaptured inputs: address={} reason={}",
                            Constants.LOG_TAG, table.address(), reason);
            return null;
        }

        void commit(LootObservationData data, boolean baseline) {
            data.commit(saved, writes, savedHits, baseline);
        }

        int reusedObservationCount() {
            return recursions == 0 && misses == 0 ? diskHits : 0;
        }

        String diagnostics() {
            return "observation_hits=" + diskHits + " observation_misses=" + misses
                    + " observation_read_mismatch=" + differentDependencies
                    + " observation_uncacheable=" + uncacheable
                    + " observation_encoding_failures=" + evidenceEncodingFailures
                    + " observation_evidence_codec_failures=" + evidenceEncodingFailures
                    + " observation_oversized=" + oversized + " observation_staging_refusals=" + stagingRefusals
                    + " observation_staged_bytes=" + stagedBytes
                    + " native_evaluations=" + recursions + " observation_lookup_us=" + lookupNanos / 1_000
                    + " native_evaluation_us=" + nativeNanos / 1_000;
        }

        long accountedNanos() {
            return lookupNanos + nativeNanos;
        }
    }

    private record ObservationQuery(TableUse use, Set<Event> events, boolean collectSignatureItems,
                                    Map<ConditionIdentity, Boolean> factReads) {
    }

    private record Observation(Vector result, ObservedOutputs outputs) {
    }

    private static final class ObservedOutputs {
        private final List<LootCallSite> path;
        private final Set<LootResultSignature> signatures = new LinkedHashSet<>();
        private final Map<String, Item> items = new LinkedHashMap<>();
        private final Map<Query, Set<Cause>> causes = new LinkedHashMap<>();

        ObservedOutputs(List<LootCallSite> path) {
            this.path = path;
        }

        void add(ObservedOutputs outputs, List<LootCallSite> prefix) {
            signatures.addAll(outputs.signatures);
            outputs.items.forEach(items::putIfAbsent);
            addCauses(outputs, prefix);
        }

        void addCauses(ObservedOutputs outputs, List<LootCallSite> prefix) {
            outputs.causes.forEach((query, reasons) -> {
                var combined = causes.computeIfAbsent(query, ignored -> new LinkedHashSet<>());
                for (var reason : reasons) {
                    combined.add(new Cause(reason.reason(), reason.stage(), join(prefix, reason.path()), reason.operation()));
                }
            });
        }

        void component(Query query, DataComponentType<?> component, UnknownReason reason) {
            causes.computeIfAbsent(query, ignored -> new LinkedHashSet<>())
                    .add(new Cause(reason, Stage.RAW_CALLBACK, List.of(), component.toString()));
        }
    }

    int weightLimits() {
        return weightLimits;
    }

    int peakWeightStates() {
        return peakWeightStates;
    }

    long peakStateWeightSpan() {
        return peakStateWeightSpan;
    }

    boolean workLimitReached() {
        return workLimitReached;
    }

    Result evaluate(LootProgram program, Map<ResourceLocation, List<List<LootCallSite>>> childPaths) {
        childPaths.forEach((id, paths) -> {
            var group = Query.entrances(id, Set.copyOf(paths));
            childQueries.put(id, group);
            observeQuery(group);
            for (var path : paths) {
                var call = Query.entrances(id, Set.of(path));
                callQueries.put(path, call);
                observeQuery(call);
            }
        });
        Vector values;
        try {
            values = evaluateChain(program);
        } catch (BudgetExceeded exceeded) {
            values = Vector.opaque(UnknownReason.BUDGET_EXHAUSTED);
        }
        return new Result(values, childQueries, callQueries, projectionCauses);
    }

    private Vector evaluateChain(LootProgram program) {
        projectionCauses = Map.of();
        prepareModifiers(program.modifiers());
        return evaluateChain(program, new TableUse(List.of(), program.splitRoot(), Route.ROOT, null));
    }

    private Vector evaluateChain(LootProgram program, TableUse use) {
        return withFacts(program, () -> evaluateBoundChain(program, use));
    }

    private void prepareModifiers(List<LootProgram.Modifier> modifiers) {
        for (var step : modifiers) {
            for (var path : step.paths()) {
                collectSignatureItems |= path.removedItem() != null;
                for (var test : path.tests()) observeQuery(Query.NONE.with(test));
                for (var draw : path.draws()) prepareModifiers(draw.modifiers());
            }
        }
    }

    private Vector evaluateBoundChain(LootProgram program, TableUse use) {
        requestedObservations = Set.copyOf(additionalObservations);
        Vector result = table(program.root(), use);
        var retained = new ArrayList<LootProgram.Modifier>();
        for (var modifier : program.modifiers()) {
            Gate outer = gate(modifier.outer());
            if (outer.impossible()) continue;
            var paths = modifier.paths().stream().filter(path -> !gate(path.gate()).impossible()).toList();
            if (paths.isEmpty()) continue;

            var outputs = new IdentityHashMap<LootProgram.Effect, Vector>();
            var step = modifier.withPaths(paths);
            retained.add(step);
            var changed = modify(result, step, outputs, use);
            result = outer.known() || outer.conditionRange()
                    ? result.combine(changed, (before, after) -> before.mix(after, outer))
                    : result.combine(changed, (before, after) -> before.envelope(after, outer.reason()));
        }
        if (!retained.isEmpty()) {
            result = projectListReads(new LootProgram(program.root(), retained, program.splitRoot()), result, use);
        }
        return result;
    }

    private Vector modify(Vector before, LootProgram.Modifier modifier, Map<LootProgram.Effect, Vector> outputs, TableUse use) {
        var paths = modifier.paths();
        if (modifier.sequential()) {
            var after = before;
            for (var effect : paths) {
                var selected = selectedGate(after, effect);
                if (selected.impossible()) continue;
                after = apply(after, effect, selected, outputs.computeIfAbsent(effect, path -> generatedSafely(path, use)),
                        modifier, use);
            }
            return after;
        }
        if (paths.size() == 1 && modifier.noOpMass() == 0) {
            var path = paths.getFirst();
            Gate gate = selectedGate(before, path);
            if (gate.impossible()) return before;
            return apply(before, path, gate, outputs.computeIfAbsent(path, effect -> generatedSafely(effect, use)),
                    modifier, use);
        }
        Vector proved = before.scale(modifier.noOpMass());
        double residualMass = 1 - modifier.noOpMass();
        var unresolved = new ArrayList<LootProgram.Effect>();
        for (var path : paths) {
            Gate gate = gate(path.gate());
            if (gate.impossible()) continue;
            if (!modifier.disjoint() || !path.tests().isEmpty() || !gate.known()) {
                unresolved.add(path);
                continue;
            }
            double mass = gate.chance();
            var extra = outputs.computeIfAbsent(path, effect -> generatedSafely(effect, use));
            proved = proved.plus(apply(before, path, Gate.ALWAYS, extra, modifier, use).scale(mass));
            residualMass -= mass;
        }
        residualMass = Math.max(0, residualMass);
        if (residualMass == 0) return proved;
        // 剩余执行路径的触发率可能相关，列表测试仍读取同一份输入。
        Vector residual = before;
        for (var path : unresolved) {
            Gate selected = selectedGate(before, path);
            if (selected.impossible()) continue;
            UnknownReason reason = selected.known() ? UnknownReason.UNSUPPORTED_EXECUTION : selected.reason();
            double conditionalUpper = Math.min(1, selected.chance() / residualMass);
            var extra = outputs.computeIfAbsent(path, effect -> generatedSafely(effect, use));
            Vector changed = apply(before, path, new Gate(conditionalUpper, reason), extra, modifier, use);
            residual = residual.withChanges(before, changed);
        }
        return proved.plus(residual.scale(residualMass));
    }

    private Gate selectedGate(Vector before, LootProgram.Effect effect) {
        Gate gate = gate(effect.gate());
        double upper = 1;
        boolean certain = true;
        for (var test : effect.tests()) {
            Bounds observed = before.get(Event.forQuery(Query.NONE.with(test)));
            upper = Math.min(upper, test.present() ? observed.upper() : 1 - observed.lower());
            certain &= test.present() ? observed.lower() >= 1 : observed.upper() == 0;
        }
        if (upper <= 0) return Gate.NEVER;
        if (certain) return gate;
        return gate.and(new Gate(upper, UnknownReason.UNSUPPORTED_EXECUTION));
    }

    private Vector generatedSafely(LootProgram.Effect rule, TableUse parent) {
        var use = new TableUse(List.of(), false, modifierRoute(parent, rule), List.of(), parent.path());
        try {
            return generated(rule, use);
        } catch (BudgetExceeded exceeded) {
            return opaqueOutput(use, UnknownReason.BUDGET_EXHAUSTED).isolate(UnknownReason.BUDGET_EXHAUSTED);
        }
    }

    private static Route<LootCallSite> modifierRoute(TableUse parent, LootProgram.Effect effect) {
        return effect.route(parent.route());
    }

    private Vector apply(Vector old, LootProgram.Effect rule, Gate gate, Vector extra,
                         LootProgram.Modifier modifier, TableUse use) {
        if (rule.opaqueEffect() instanceof RuleEffect.OpaqueEffect opaque) {
            var route = modifierRoute(use, rule);
            var reason = UnknownReason.limitingCause(gate.reason(), modifier.opaqueReason());
            return opaqueChange(old, extra, opaque, gate, route, reason);
        }
        return switch (rule.operation()) {
            case REPLACE, UNKNOWN_REPLACE, UNKNOWN -> old.replaceItems(extra, gate, false);
            case REPLACE_IF_NONEMPTY -> old.replaceItems(extra, gate, true);
            case APPEND, UNKNOWN_APPEND ->
                    gate.known() ? old.union(extra.gate(gate))
                            : gate.conditionRange() ? old.union(extra.gate(gate)) : old.unionConservative(extra.gate(gate));
            case REMOVE_ITEM -> {
                var result = remove(old, Objects.requireNonNull(rule.removedItem()), gate);
                yield extra == Vector.ZERO ? result : result.unionConservative(extra.gate(gate));
            }
        };
    }

    private Vector opaqueChange(Vector before, Vector candidates, RuleEffect.OpaqueEffect effect, Gate gate,
                                Route<LootCallSite> route, UnknownReason reason) {
        var targets = new LinkedHashSet<>(before.events().keySet());
        targets.addAll(candidates.events().keySet());
        targets.addAll(requestedObservations);
        targets.add(RAW);
        targets.add(NONEMPTY);
        targets.add(UNRESOLVED_VARIANT);
        if (route.inlineSource() != null && groups.contains(route.inlineSource())) {
            targets.add(Event.forQuery(Query.group(route.inlineSource())));
        }

        Map<Event, Bounds> values = new LinkedHashMap<>();
        for (Event event : targets) {
            var previous = before.get(event);
            var query = outputQuery(event);
            boolean canAdd = query.acceptsOpaqueOutput(effect.outputScope(), route);
            boolean canRemove = !effect.preservesInput() && !event.persistent();
            double low = canRemove ? Math.max(0, previous.lower() - gate.chance()) : previous.lower();
            double high = canAdd ? Math.min(1, previous.upper() + gate.chance()) : previous.upper();
            values.put(event, low == previous.lower() && high == previous.upper()
                    ? previous : new Bounds(low, high, UnknownReason.limitingCause(previous.reason(), reason)));
        }
        return new Vector(values, before.items(), before.children(), before.gaps());
    }

    private static Query outputQuery(Event event) {
        if (event.equals(NONEMPTY) || event.equals(UNRESOLVED_VARIANT)) return Query.NONEMPTY;
        if (event.query() != null) return event.query();
        if (event.item() != null) return Query.signature(event.item());
        return event.raw() ? Query.RAW : Query.NONE;
    }

    private Vector remove(Vector old, Item removed, Gate gate) {
        Map<Event, Bounds> retained = new LinkedHashMap<>(old.events());
        retained.replaceAll((event, bound) -> {
            if (event.persistent() || bound.impossible()) return bound;
            String signature = event.query() == null ? event.item() : event.query().signature();
            Item identity = queryIdentity(event);
            if (identity == null && signature == null)
                return new Bounds(0, bound.upper(), UnknownReason.UNSUPPORTED_EXECUTION);
            if ((identity == null ? signatureItems.get(signature) : identity) != removed) return bound;
            return gate.known() || gate.conditionRange() ? bound.multiply(gate.not())
                    : new Bounds(Math.max(0, bound.lower() - gate.chance()), bound.upper(),
                    UnknownReason.limitingCause(gate.reason(), bound.reason()));
        });
        var gaps = gate.equals(Gate.ALWAYS) ? old.gaps().retain(event -> {
            var item = queryIdentity(event);
            String signature = event.query() == null ? event.item() : event.query().signature();
            return event.persistent() || (item == null ? signatureItems.get(signature) : item) != removed;
        }) : old.gaps();
        return new Vector(retained, old.items(), old.children(), gaps);
    }

    private static @Nullable Item queryIdentity(Event event) {
        return event.query() == null ? null : event.query().identity();
    }

    private Vector generated(LootProgram.Effect rule, TableUse use) {
        Vector extra = Vector.ZERO;
        for (ItemStack item : rule.items()) {
            Vector observed = stack(item, use).scale(rule.itemChance());
            extra = extra.union(observed);
        }
        for (var draw : rule.weightedDraws()) {
            extra = extra.union(weightedDraw(draw, use));
        }
        for (Item item : rule.possibleItems()) {
            extra = extra.unionConservative(unknownSignatures(item, use.route()));
        }
        for (var call : rule.draws()) {
            extra = extra.union(call(call, use));
        }
        return extra;
    }

    private Vector weightedDraw(LootProgram.WeightedDraw draw, TableUse use) {
        var options = new ArrayList<EligibleOutput>();
        var guaranteed = new Sum();
        double fixedWeight = 0;
        UnknownReason unknown = null;
        for (var choice : draw.choices()) {
            charge(1);
            var gate = gate(choice.gate());
            if (gate.impossible()) continue;
            Vector output = Vector.ZERO;
            var choiceUse = use.withUnreadableCondition(choice.gate().unreadableCondition());
            for (var item : choice.items()) output = output.union(stack(item, choiceUse));
            if (gate.equals(Gate.ALWAYS)) {
                fixedWeight += choice.weight();
                guaranteed.add(output, choice.weight());
            } else {
                options.add(new EligibleOutput(gate, choice.weight(), output));
                unknown = UnknownReason.limitingCause(unknown, gate.reason());
            }
        }

        var fixed = guaranteed.finish();
        if (unknown != null) {
            var possible = fixed;
            for (var option : options) possible = possible.unionConservative(option.output());
            return possible.isolate(unknown);
        }
        if (options.size() >= Integer.numberOfTrailingZeros(MAX_POOL_WEIGHT_WORK)) {
            var possible = fixed;
            for (var option : options) possible = possible.unionConservative(option.output());
            weightLimits++;
            return possible.isolate(UnknownReason.BUDGET_EXHAUSTED);
        }
        return selectEligible(options, 0, fixedWeight, fixed);
    }

    private Vector selectEligible(List<EligibleOutput> options, int index, double weight, Vector hits) {
        charge(1);
        if (index == options.size()) {
            return weight == 0 ? Vector.ZERO : hits.map(value -> value.divide(weight));
        }
        var option = options.get(index);
        var missed = selectEligible(options, index + 1, weight, hits);
        var selected = hits.plus(option.output().scale(option.weight()));
        var hit = selectEligible(options, index + 1, weight + option.weight(), selected);
        return applyGate(option.gate(), missed, hit);
    }

    private record EligibleOutput(Gate gate, double weight, Vector output) {}

    private Vector unknownSignatures(Item item, Route<LootCallSite> route) {
        var itemId = BuiltInRegistries.ITEM.getKey(item);
        var similar = route.similarSignature(itemId);
        var signatures = similar == null ? Set.of(LootResultSignature.plain(itemId)) : Set.of(similar);
        Vector output = Vector.ZERO;
        for (var signature : signatures) {
            charge(1);
            output = output.union(observeOutput(item, signature.toStoredKey(), route.child(), route.inlineSource()));
        }
        return output.map(bound -> bound.upper() == 0 ? Bounds.ZERO : Bounds.unknown(UnknownReason.UNSUPPORTED_EXECUTION));
    }

    private Vector projectListReads(LootProgram program, Vector fallback, TableUse use) {
        Set<Query> goals = new LinkedHashSet<>(childQueries.values());
        goals.addAll(callQueries.values());
        goals.add(Query.RAW);
        goals.add(Query.NONEMPTY);
        groups.forEach(source -> goals.add(Query.group(source)));
        for (Event event : fallback.events().keySet()) {
            if (event.item() != null) goals.add(Query.signature(event.item()));
            if (event.query() != null) goals.add(event.query());
            if (event.child() != null) goals.add(Query.entrance(event.child(), null));
        }
        try {
            var projection = new LootListProjection(program.modifiers(), goals);
            for (Query query : projection.observations()) observeQuery(query);
            requestedObservations = Set.copyOf(additionalObservations);
            Vector root = table(program.root(), use);
            var additions = new IdentityHashMap<LootProgram.Effect, Vector>();
            var exact = projection.evaluate(query -> hits(root, query), effect -> query ->
                    hits(additions.computeIfAbsent(effect, path -> generatedSafely(path, use)), query),
                    this::gate, effect -> modifierRoute(use, effect));
            projectionCauses = mergeCauses(projectionCauses, exact.causes());
            Map<Event, Bounds> values = new LinkedHashMap<>(fallback.events());
            exact.probabilities().forEach((query, bounds) -> {
                if (!query.equals(Query.NONE)) values.put(Event.forQuery(query), bounds);
            });
            return new Vector(values, fallback.items(), fallback.children(), fallback.gaps());
        } catch (BudgetExceeded | LootListProjection.LimitExceeded exceeded) {
            return fallback;
        }
    }

    private void observeQuery(Query query) {
        if (!query.synthetic() && (query.entrance() == null || query.entrance().paths().isEmpty())) return;
        var event = Event.projection(query);
        if (!additionalObservations.add(event)) return;
        for (Item item : query.items()) {
            itemObservations.computeIfAbsent(item, ignored -> new LinkedHashSet<>()).add(event);
        }
        if (query.identity() != null) {
            itemObservations.computeIfAbsent(query.identity(), ignored -> new LinkedHashSet<>()).add(event);
        }
        if (query.signature() != null) {
            signatureObservations.computeIfAbsent(query.signature(), ignored -> new LinkedHashSet<>()).add(event);
        }
        if (query.group() != null)
            groupObservations.computeIfAbsent(query.group(), ignored -> new LinkedHashSet<>()).add(event);
        if (query.raw() || query.nonEmpty()) rawObservations.add(event);
        if (query.entrance() != null) entranceObservations.computeIfAbsent(query.entrance().target(),
                ignored -> new LinkedHashSet<>()).add(event);
    }

    private static Bounds hits(Vector result, Query query) {
        if (query.equals(Query.NONE)) return Bounds.ZERO;
        return result.get(Event.forQuery(query));
    }

    private Vector withFacts(LootProgram program, Supplier<Vector> calculate) {
        if (program.modifiers().isEmpty()) return calculate.get();
        var local = new LinkedHashSet<ConditionIdentity>();
        var shared = new LinkedHashSet<ConditionIdentity>();
        var seen = new LinkedHashSet<>(tableFacts(program.root()).reads());
        for (var modifier : program.modifiers()) {
            local.addAll(modifier.outer().facts());
            for (var effect : modifier.paths()) {
                local.addAll(effect.gate().facts());
                for (var draw : effect.draws()) {
                    collectShared(tableFacts(draw.table()).reads(), seen, shared);
                }
            }
        }
        return withFacts(local, shared, calculate);
    }

    private Vector withFacts(Set<ConditionIdentity> local, Set<ConditionIdentity> shared, Supplier<Vector> calculate) {
        var names = new LinkedHashSet<>(local);
        names.addAll(shared);
        // 子表之间的共享事实可收紧产出边界，本池候选的互斥事实优先占用枚举预算。
        return withFacts(fitsFactBudget(names) ? names : local, calculate);
    }

    private boolean fitsFactBudget(Set<ConditionIdentity> names) {
        return names.stream().filter(name -> !facts.containsKey(name)).limit(MAX_SHARED_FACTS + 1).count()
                <= MAX_SHARED_FACTS;
    }

    private Vector withFacts(Set<ConditionIdentity> names, Supplier<Vector> calculate) {
        var inherited = facts;
        var keys = names.stream().filter(name -> !inherited.containsKey(name)).toList();
        if (keys.isEmpty() || keys.size() > MAX_SHARED_FACTS) return calculate.get();
        Vector result = null;
        try {
            for (int mask = 0; mask < 1 << keys.size(); mask++) {
                var assignment = new LinkedHashMap<>(inherited);
                for (int index = 0; index < keys.size(); index++) {
                    assignment.put(keys.get(index), (mask & 1 << index) != 0);
                }
                facts = assignment;
                var conditional = calculate.get();
                result = result == null ? conditional : result.envelope(conditional, UnknownReason.WORLD_FACT);
            }
            return Objects.requireNonNull(result);
        } finally {
            facts = inherited;
        }
    }

    private TableFacts tableFacts(LootProgram.Table table) {
        var cached = tableFacts.get(table);
        if (cached != null) return cached;
        var reads = new LinkedHashSet<ConditionIdentity>();
        var functions = new LinkedHashSet<ConditionIdentity>();
        collectFunctionFacts(table.functions(), functions);
        var pools = new ArrayList<PoolFacts>();
        var sharedLocal = new LinkedHashSet<ConditionIdentity>();
        var sharedReads = new LinkedHashSet<ConditionIdentity>();
        var seenLocal = new LinkedHashSet<ConditionIdentity>();
        for (var pool : table.pools()) {
            var local = new LinkedHashSet<>(functions);
            var sharedChildren = new LinkedHashSet<ConditionIdentity>();
            var childReads = new LinkedHashSet<ConditionIdentity>();
            var controls = new LinkedHashSet<>(pool.gate().facts());
            var seenControls = new LinkedHashSet<>(controls);
            collectFunctionFacts(pool.functions(), local);
            for (var entry : pool.entries()) {
                var eligibility = new LinkedHashSet<ConditionIdentity>();
                collectEntryFacts(entry, eligibility, local, childReads, sharedChildren);
                collectShared(eligibility, seenControls, controls);
            }
            local.addAll(seenControls);
            pools.add(new PoolFacts(local, controls, sharedChildren));
            collectShared(local, seenLocal, sharedLocal);
            childReads.addAll(local);
            collectShared(childReads, reads, sharedReads);
        }
        var result = new TableFacts(reads, sharedLocal, sharedReads, List.copyOf(pools));
        tableFacts.put(table, result);
        return result;
    }

    private void collectEntryFacts(LootProgram.Entry entry, Set<ConditionIdentity> eligibility,
                                   Set<ConditionIdentity> functions, Set<ConditionIdentity> childReads,
                                   Set<ConditionIdentity> sharedChildren) {
        eligibility.addAll(entry.gate().facts());
        for (var ticket : entry.tickets()) {
            collectFunctionFacts(ticket.functions(), functions);
            if (ticket.child() != null) {
                collectShared(tableFacts(ticket.child().table()).reads(), childReads, sharedChildren);
            }
        }
        for (var child : entry.children()) {
            collectEntryFacts(child, eligibility, functions, childReads, sharedChildren);
        }
    }

    private static void collectShared(Set<ConditionIdentity> reads, Set<ConditionIdentity> seen,
                                      Set<ConditionIdentity> shared) {
        for (var name : reads) {
            if (!seen.add(name)) shared.add(name);
        }
    }

    private static void collectFunctionFacts(List<LootProgram.Function> functions, Set<ConditionIdentity> names) {
        for (var function : functions) {
            names.addAll(function.gate().facts());
            if (function.group() != null) collectFunctionFacts(function.group().steps(), names);
        }
    }

    private Gate gate(Gate gate) {
        return facts.isEmpty() ? gate : gate.resolve(facts);
    }

    private Vector table(LootProgram.Table table, TableUse use) {
        var query = new ObservationQuery(use, requestedObservations, collectSignatureItems, factReads(table, use));
        Observation cached = observations.get(table, query);
        Address durable = null;
        if (cached == null) {
            long started = System.nanoTime();
            durable = observationKey(table, query);
            cached = observations.restore(durable);
            observations.lookupNanos += System.nanoTime() - started;
            if (cached != null) observations.put(table, query, cached);
        }
        var caller = observing;
        if (cached != null) {
            var outputs = cached.outputs();
            outputs.signatures.forEach(discovered);
            outputs.items.forEach(signatureItems::putIfAbsent);
            collectObservations(caller, use, outputs);
            return cached.result();
        }
        var outputs = new ObservedOutputs(use.path());
        int previousLimits = weightLimits;
        Vector result;
        long started = caller == null ? System.nanoTime() : 0;
        long previousLookup = observations.lookupNanos;
        observing = outputs;
        observations.recursions++;
        try {
            result = evaluateTable(table, use);
        } finally {
            observing = caller;
            if (caller == null) {
                observations.nativeNanos += System.nanoTime() - started - (observations.lookupNanos - previousLookup);
            }
        }
        collectObservations(caller, use, outputs);
        if (!workLimitReached && weightLimits == previousLimits) {
            var observed = new Observation(result, outputs);
            observations.put(table, query, observed);
            observations.stage(durable, observed);
        }
        return result;
    }

    private void collectObservations(@Nullable ObservedOutputs caller, TableUse use, ObservedOutputs outputs) {
        if (caller == null) {
            if (outputs.causes.isEmpty()) return;
            if (use.path().isEmpty()) {
                projectionCauses = mergeCauses(projectionCauses, outputs.causes);
            } else {
                var causes = new ObservedOutputs(List.of());
                causes.addCauses(outputs, use.path());
                projectionCauses = mergeCauses(projectionCauses, causes.causes);
            }
        } else {
            caller.add(outputs, use.path().subList(caller.path.size(), use.path().size()));
        }
    }

    private @Nullable Address observationKey(LootProgram.Table table, ObservationQuery query) {
        var inputs = observations.inputs.table(table);
        if (inputs == null) return observations.uncacheable(table, "table rules");

        var address = table.address();
        var tableId = address == null ? observations.rootTable : address.table();
        var use = query.use();
        var reads = new LootObservationInputs.Reads();
        reads.include(inputs);
        var outer = LootObservationInputs.functions(use.functions(), reads);
        if (!reads.complete) return observations.uncacheable(table, "outer functions");

        boolean split = use.split() || use.probes().stream().anyMatch(EntranceProbe::split);
        var dependencies = new LinkedHashMap<ReadKey, LootCacheDigest>();
        dependencies.put(LootObservationInputs.tableRead(tableId), inputs.rules());
        if (!observations.inputs.appendItemReads(dependencies, reads, split)) {
            return observations.uncacheable(table, "item defaults");
        }
        if (!outer.isEmpty()) dependencies.put(OUTER_FUNCTIONS, LootCacheDigest.of(outer));
        if (!query.factReads().isEmpty()) {
            var values = new CompoundTag();
            query.factReads().forEach((identity, selected) ->
                    values.putBoolean((identity.semantic() ? "semantic:" : "opaque:") + identity.key(), selected));
            dependencies.put(SHARED_FACTS, LootCacheDigest.of(values));
        }
        dependencies.put(CALL_ROUTES, LootCacheDigest.of(writer ->
                appendRouteReads(table, use.route(), writer, new IdentityHashMap<>())));
        return new Address(tableId, new ObservationDigestKey(queryDigest(tableId, query),
                LootObservationInputs.dependencies(dependencies)));
    }

    private LootCacheDigest queryDigest(ResourceLocation tableId, ObservationQuery query) {
        var use = query.use();
        boolean hasPath = query.events().stream().anyMatch(LootProgramEvaluator::needsCallPath)
                || use.probes().stream().flatMap(probe -> probe.observations().stream())
                .anyMatch(LootProgramEvaluator::needsCallPath);
        return LootCacheDigest.of(writer -> {
            writer.text(tableId.toString());
            writer.tag(observingRoute(use.route()));
            writer.integer(use.split() ? 1 : 0);
            writer.integer(query.collectSignatureItems() ? 1 : 0);
            writer.tag(LootObservationCodec.orderedEvents(query.events()));
            writer.integer(hasPath ? 1 : 0);
            if (hasPath) writer.tag(LootObservationCodec.encodePath(use.path()));
            writer.integer(use.probes().size());
            for (var probe : use.probes()) {
                writer.integer(probe.outerFunctions());
                writer.integer(probe.split() ? 1 : 0);
                writer.tag(LootObservationCodec.orderedEvents(probe.observations()));
            }
        });
    }

    private Map<ConditionIdentity, Boolean> factReads(LootProgram.Table table, TableUse use) {
        if (facts.isEmpty()) return Map.of();
        var names = new LinkedHashSet<>(tableFacts(table).reads());
        collectFunctionFacts(use.functions(), names);
        var reads = new LinkedHashMap<ConditionIdentity, Boolean>();
        facts.forEach((name, value) -> {
            if (names.contains(name)) reads.put(name, value);
        });
        return Map.copyOf(reads);
    }

    private static boolean needsCallPath(Event event) {
        var query = event.query();
        return query != null && query.entrance() != null && !query.entrance().paths().isEmpty();
    }

    private void appendRouteReads(LootProgram.Table table, Route<LootCallSite> parent, Writer reads,
                                  Map<LootProgram.Table, Set<Route<LootCallSite>>> visited) {
        if (!parent.open() || !visited.computeIfAbsent(table, ignored -> new LinkedHashSet<>()).add(parent)) return;
        for (var pool : table.pools()) {
            if (pool.gate().impossible()) continue;
            appendRouteReads(pool.entries(), parent, reads, visited);
        }
    }

    private void appendRouteReads(List<LootProgram.Entry> entries, Route<LootCallSite> parent, Writer reads,
                                  Map<LootProgram.Table, Set<Route<LootCallSite>>> visited) {
        for (var entry : entries) {
            if (entry.gate().impossible()) continue;
            for (var ticket : entry.tickets()) {
                var call = ticket.child();
                if (call == null) continue;
                var site = call.site();
                var route = site == null ? parent : catalogView.follow(parent, site);
                if (site != null) {
                    var resolved = observingRoute(route);
                    resolved.put("site", LootObservationInputs.site(site));
                    reads.tag(resolved);
                }
                appendRouteReads(call.table(), route, reads, visited);
            }
            appendRouteReads(entry.children(), parent, reads, visited);
        }
    }

    private CompoundTag observingRoute(Route<LootCallSite> route) {
        var value = new CompoundTag();
        value.putBoolean("open", route.open());
        if (route.child() != null) value.put("child", LootObservationInputs.site(route.child()));
        if (route.inlineSource() != null) {
            value.putString("inline", route.inlineSource());
            value.putBoolean("group", groups.contains(route.inlineSource()));
        }
        if (route.injectionOwner() != null) {
            value.putString("injection_owner", route.injectionOwner());
            value.putBoolean("unreadable_condition", route.unreadableCondition());
        }
        return value;
    }

    private Vector evaluateTable(LootProgram.Table table, TableUse use) {
        var outer = join(table.functions(), use.functions());
        var scopes = tableFacts(table);
        var functionFacts = new LinkedHashSet<ConditionIdentity>();
        collectFunctionFacts(use.functions(), functionFacts);
        var shared = new LinkedHashSet<>(scopes.sharedLocal());
        if (table.pools().size() > 1) shared.addAll(functionFacts);

        return withFacts(shared, scopes.sharedReads(), () -> {
            Vector result = Vector.ZERO;
            for (int index = 0; index < table.pools().size(); index++) {
                var pool = table.pools().get(index);
                var current = use.withFunctions(join(pool.functions(), outer));
                var scope = scopes.pools().get(index);
                var local = new LinkedHashSet<>(scope.local());
                local.addAll(functionFacts);
                var evaluated = fitsFactBudget(local)
                        ? withFacts(local, scope.sharedChildren(), () -> evaluatePool(pool, current))
                        : withFacts(scope.controls(), () -> evaluatePool(pool, current));
                result = result == Vector.ZERO || evaluated == Vector.ZERO
                        || scopes.sharedReads().stream().allMatch(facts::containsKey)
                        ? result.union(evaluated) : result.unionConservative(evaluated);
            }
            return result;
        });
    }

    private record TableFacts(Set<ConditionIdentity> reads, Set<ConditionIdentity> sharedLocal,
                              Set<ConditionIdentity> sharedReads, List<PoolFacts> pools) {}

    private record PoolFacts(Set<ConditionIdentity> local, Set<ConditionIdentity> controls,
                             Set<ConditionIdentity> sharedChildren) {}

    private Vector evaluatePool(LootProgram.Pool pool, TableUse use) {
        var gate = gate(pool.gate());
        if (gate.impossible()) return Vector.ZERO;
        var poolUse = use.withUnreadableCondition(pool.gate().unreadableCondition());
        Vector perRoll;
        try {
            charge(1);
            perRoll = pool(pool, poolUse);
        } catch (WeightWorkLimit exceeded) {
            weightLimits++;
            var reason = UnknownReason.BUDGET_EXHAUSTED;
            Vector affected = Vector.ZERO;
            for (var entry : pool.entries()) affected = affected.union(potentialOutputs(entry, poolUse, reason));
            return affected.isolate(reason);
        } catch (BudgetExceeded exceeded) {
            return Vector.opaque(UnknownReason.BUDGET_EXHAUSTED);
        }
        if (pool.opaque()) return perRoll.isolate(UnknownReason.UNSUPPORTED_EXECUTION);
        if (!gate.known() && !gate.conditionRange()) return perRoll.isolate(gate.reason());
        return perRoll.map(value -> value.repeat(pool.rolls())).gate(gate);
    }

    private Vector pool(LootProgram.Pool pool, TableUse use) {
        var bounded = new IdentityHashMap<LootProgram.Entry, Integer>();
        for (var entry : pool.entries()) collectRanges(entry, bounded);
        if (bounded.isEmpty() || bounded.size() > MAX_POOL_CONDITION_RANGES) return poolAt(pool, use);

        Vector result = null;
        for (int choices = 0; choices < 1 << bounded.size(); choices++) {
            int mask = choices;
            var entries = pool.entries().stream().map(entry -> bindRanges(entry, bounded, mask)).toList();
            var endpoints = poolAt(new LootProgram.Pool(pool.gate(), pool.rolls(), entries, pool.functions(), pool.opaque()), use);
            result = result == null ? endpoints : result.combine(endpoints, Bounds::acrossCondition);
        }
        return Objects.requireNonNull(result);
    }

    private void collectRanges(LootProgram.Entry entry, Map<LootProgram.Entry, Integer> bounded) {
        if (gate(entry.gate()).conditionRange()) bounded.computeIfAbsent(entry, ignored -> bounded.size());
        entry.children().forEach(child -> collectRanges(child, bounded));
    }

    private LootProgram.Entry bindRanges(LootProgram.Entry entry, Map<LootProgram.Entry, Integer> bounded, int mask) {
        Integer index = bounded.get(entry);
        Gate gate = gate(entry.gate());
        if (index != null) {
            gate = Gate.probability((mask & 1 << index) == 0 ? gate.lower() : gate.chance())
                    .withEstimate(gate.estimated()).withUnreadableCondition(gate.unreadableCondition());
        }
        return new LootProgram.Entry(gate, entry.mode(),
                entry.children().stream().map(child -> bindRanges(child, bounded, mask)).toList(), entry.tickets());
    }

    private Vector poolAt(LootProgram.Pool pool, TableUse use) {
        if (pool.opaque() && pool.entries().isEmpty()) return opaqueOutput(use, UnknownReason.UNSUPPORTED_EXECUTION);
        List<Expansion> groups = new ArrayList<>();
        Vector excluded = Vector.ZERO;
        boolean fixed = true;
        UnknownReason competition = null;
        for (var entry : pool.entries()) {
            Expansion group;
            try {
                group = expand(entry, use, new WeightWork());
            } catch (WeightWorkLimit exceeded) {
                weightLimits++;
                var reason = UnknownReason.BUDGET_EXHAUSTED;
                excluded = excluded.union(potentialOutputs(entry, use, reason).isolate(reason));
                competition = UnknownReason.limitingCause(competition, reason);
                continue;
            }
            if (group.reason() != null) {
                excluded = excluded.union(exclude(group));
                competition = UnknownReason.limitingCause(competition, group.reason());
                continue;
            }
            excluded = excluded.union(group.excluded());
            groups.add(group);
            fixed &= group.branches().size() == 1;
        }
        Vector selected;
        if (fixed) {
            long total = 0;
            Sum hits = new Sum();
            for (Expansion group : groups) {
                Branch branch = group.branches().getFirst();
                total += branch.state().weight();
                hits.add(branch.hits(), 1);
            }
            selected = total == 0 ? Vector.ZERO : hits.finish().scale(1.0 / total);
        } else {
            var weightWork = new WeightWork();
            Vector certainHits = equalCertainHits(groups, weightWork);
            selected = certainHits == null ? weightedPool(groups, weightWork) : certainHits;
        }
        if (competition != null) selected = selected.isolate(competition);
        return selected.union(excluded);
    }

    private static Vector exclude(Expansion group) {
        Vector excluded = group.excluded();
        for (var branch : group.branches()) {
            if (!branch.chance().impossible()) excluded = excluded.union(branch.hits().isolate(group.reason()));
        }
        return excluded;
    }

    private Vector weightedPool(List<Expansion> groups, WeightWork weightWork) {
        List<Map<Long, Bounds>> prefixes = new ArrayList<>(groups.size() + 1);
        Map<Long, Bounds> weights = Map.of(0L, Bounds.ONE);
        prefixes.add(weights);
        for (Expansion group : groups) {
            Map<Long, Bounds> next = new LinkedHashMap<>();
            long minimum = Long.MAX_VALUE;
            long maximum = 0;
            for (var state : weights.entrySet()) {
                for (Branch branch : group.branches()) {
                    if (branch.chance().impossible()) continue;
                    weightWork.charge(1);
                    long weight = state.getKey() + branch.state().weight();
                    next.merge(weight, state.getValue().product(branch.chance()), Bounds::plus);
                    minimum = Math.min(minimum, weight);
                    maximum = Math.max(maximum, weight);
                }
            }
            if (next.size() > peakWeightStates) {
                peakWeightStates = next.size();
                peakStateWeightSpan = maximum - minimum;
            }
            weights = next;
            prefixes.add(weights);
        }

        Map<Long, Bounds> reciprocal = new LinkedHashMap<>();
        for (long weight : weights.keySet()) {
            reciprocal.put(weight, Bounds.mass(weight == 0 ? 0 : 1.0 / weight));
        }
        // 回代每个前缀状态在剩余候选下的期望倒数，前缀质量用于同一分支的全部产出观测。
        Sum hits = new Sum();
        for (int group = groups.size() - 1; group >= 0; group--) {
            List<Branch> branches = groups.get(group).branches();
            var factors = new ArrayList<>(Collections.nCopies(branches.size(), Bounds.ZERO));
            Map<Long, Bounds> previous = new LinkedHashMap<>();
            for (var state : prefixes.get(group).entrySet()) {
                Bounds expected = Bounds.ZERO;
                Bounds commonFactor = null;
                boolean sameFactor = true;
                for (int index = 0; index < branches.size(); index++) {
                    Branch branch = branches.get(index);
                    if (branch.chance().impossible()) continue;
                    weightWork.charge(1);
                    var inverseWeight = reciprocal.get(state.getKey() + branch.state().weight());
                    if (commonFactor == null) commonFactor = inverseWeight;
                    else sameFactor &= commonFactor.equals(inverseWeight);
                    expected = expected.plus(inverseWeight.product(branch.chance()));
                    factors.set(index, factors.get(index).plus(state.getValue().product(inverseWeight)));
                }
                previous.put(state.getKey(), sameFactor && commonFactor != null ? commonFactor : expected);
            }
            for (int index = 0; index < branches.size(); index++) {
                Vector observed = branches.get(index).hits();
                weightWork.charge(observed.size());
                hits.add(observed, factors.get(index));
            }
            reciprocal = previous;
        }
        return hits.finish();
    }

    private @Nullable Vector equalCertainHits(List<Expansion> groups, WeightWork weightWork) {
        Vector outcome = null;
        Bounds nonempty = Bounds.ZERO;
        for (Expansion group : groups) {
            Bounds available = Bounds.ZERO;
            boolean canBeEmpty = false;
            for (Branch branch : group.branches()) {
                if (branch.chance().impossible()) continue;
                if (branch.state().weight() == 0) {
                    canBeEmpty = true;
                    continue;
                }
                Vector hits = branch.hits();
                weightWork.charge(hits.size() + 1);
                var mass = branch.chance().scale(branch.state().weight());
                if (hits.gaps() != Gaps.NONE || !hits.items().equals(Bounds.ZERO) || !hits.children().equals(Bounds.ZERO)
                        || hits.events().values().stream().anyMatch(value -> !value.equals(mass))) return null;
                if (outcome == null) {
                    Map<Event, Bounds> present = new LinkedHashMap<>();
                    hits.events().keySet().forEach(event -> present.put(event, Bounds.ONE));
                    outcome = new Vector(present, Bounds.ZERO, Bounds.ZERO);
                } else if (!outcome.events().keySet().equals(hits.events().keySet())) return null;
                available = available.plus(branch.chance());
            }
            nonempty = nonempty.union(canBeEmpty ? available : Bounds.ONE);
        }
        // 所有可选分支命中同一组观测，只有候选池为空会改变这些概率。
        return outcome == null ? Vector.ZERO : outcome.scale(nonempty);
    }

    private Expansion expand(LootProgram.Entry entry, TableUse use, WeightWork weightWork) {
        charge(1);
        Gate gate = gate(entry.gate());
        if (gate.impossible()) return new Expansion(List.of(Branch.FAILED), null);
        UnknownReason reason = gate.reason();
        var entryUse = use.withUnreadableCondition(entry.gate().unreadableCondition());
        List<Branch> inner;
        Vector excluded = Vector.ZERO;
        switch (entry.mode()) {
            case OPAQUE -> {
                var unavailable = UnknownReason.limitingCause(reason, UnknownReason.UNSUPPORTED_EXECUTION);
                var output = potentialOutputs(entry, entryUse, unavailable);
                return new Expansion(List.of(new Branch(new State(0, true), Bounds.ONE, output), Branch.FAILED), unavailable);
            }
            case LEAF -> {
                long weight = 0;
                Sum hits = new Sum();
                for (var ticket : entry.tickets()) {
                    charge(1);
                    TableUse applied = entryUse.withFunctions(join(ticket.functions(), use.functions()));
                    Vector vector = Vector.ZERO;
                    if (ticket.opaqueOutput() != null) {
                        vector = opaqueOutput(applied, ticket.opaqueOutput());
                    } else if (ticket.child() != null) {
                        vector = call(ticket.child(), applied);
                    }
                    UnknownReason failed = null;
                    for (ItemStack item : ticket.items()) {
                        var output = stack(item, applied);
                        var nonempty = output.get(NONEMPTY);
                        if (nonempty.proof() == IntervalProof.NONE) {
                            failed = UnknownReason.limitingCause(failed, nonempty.reason());
                        }
                        failed = UnknownReason.limitingCause(failed, output.get(UNCERTAIN_OUTPUT).reason());
                        vector = vector.union(output);
                    }
                    if (ticket.weight() == 0) {
                        // 未绑定幸运时，候选仍保留可定位的产物和调用地址。
                        excluded = excluded.union(vector.isolate(reason));
                        continue;
                    }
                    if (failed != null) {
                        excluded = excluded.union(vector.isolate(failed));
                    } else {
                        hits.add(vector, ticket.weight());
                    }
                    weight += ticket.weight();
                }
                inner = List.of(new Branch(new State(weight, true), Bounds.ONE, hits.finish()));
            }
            default -> {
                var composite = composite(entry, entryUse, weightWork);
                inner = composite.branches();
                reason = UnknownReason.limitingCause(reason, composite.reason());
                excluded = composite.excluded();
            }
        }
        if (gate.equals(Gate.ALWAYS)) return new Expansion(inner, reason, excluded);
        List<Branch> branches = new ArrayList<>();
        // 未知资格的两个出口保留可能产物和组合短路的影响。
        var chance = gate.known() ? Bounds.chance(gate) : Bounds.ONE;
        branches.add(Branch.FAILED.scale(gate.known() ? chance.complement() : Bounds.ONE));
        for (Branch branch : inner) branches.add(branch.scale(chance));
        return new Expansion(branches, reason, excluded);
    }

    private Expansion composite(LootProgram.Entry entry, TableUse use, WeightWork weightWork) {
        LootExpansion mode = entry.mode();
        List<Branch> branches = List.of(mode == LootExpansion.ALTERNATIVES ? Branch.FAILED : Branch.PASSED);
        UnknownReason reason = null;
        Vector excluded = Vector.ZERO;
        var prefixUse = use;
        for (var child : entry.children()) {
            Map<State, Mass> next = new LinkedHashMap<>();
            Expansion childBranches = null;
            for (Branch branch : branches) {
                State state = branch.state();
                if (!mode.continuesAfter(state.success())) {
                    weightWork.charge(branch.hits().size() + 1);
                    var mass = next.computeIfAbsent(state, ignored -> new Mass());
                    mass.chance = mass.chance.plus(branch.chance());
                    mass.hits.add(branch.hits(), 1);
                    continue;
                }
                if (childBranches == null) {
                    childBranches = expand(child, prefixUse, weightWork);
                    excluded = excluded.union(childBranches.excluded());
                    reason = UnknownReason.limitingCause(reason, childBranches.reason());
                }
                for (Branch outcome : childBranches.branches()) {
                    weightWork.charge(branch.hits().size() + outcome.hits().size() + 1);
                    var combined = new State(state.weight() + outcome.state().weight(), outcome.state().success());
                    accumulate(next.computeIfAbsent(combined, ignored -> new Mass()), branch.chance(), branch.hits(), outcome);
                }
            }
            branches = next.entrySet().stream().map(value -> new Branch(value.getKey(), value.getValue().chance,
                    value.getValue().hits.finish())).toList();
            if (mode != LootExpansion.GROUP) {
                prefixUse = prefixUse.withUnreadableCondition(child.unreadableExpansion());
            }
        }
        if (mode == LootExpansion.GROUP)
            branches = branches.stream().map(branch -> new Branch(new State(branch.state().weight(), true),
                    branch.chance(), branch.hits())).toList();
        return new Expansion(branches, reason, excluded);
    }

    private static void accumulate(Mass result, Bounds first, Vector before, Branch second) {
        result.chance = result.chance.plus(first.product(second.chance()));
        result.hits.add(before, second.chance());
        result.hits.add(second.hits(), first);
    }

    private Vector call(LootProgram.Call call, TableUse use) {
        var child = childUse(call, use);
        if (!call.full()) return table(call.table(), child);
        var output = evaluateChain(new LootProgram(call.table(), call.modifiers(), true), child);
        var observed = entranceEvents(call, use, child.route(), child.path());
        if (observed.isEmpty()) return output;
        var nonempty = output.get(NONEMPTY);
        var events = new LinkedHashMap<>(output.events());
        for (var event : observed) events.merge(event, nonempty, Bounds::conservativeUnion);
        var gaps = output.gaps();
        var missing = gaps.targets().get(NONEMPTY);
        if (missing != null) {
            var targets = new LinkedHashMap<Event, UnknownReason>();
            for (var event : observed) targets.put(event, missing);
            gaps = gaps.merge(new Gaps(targets, gaps.excluded()));
        }
        return new Vector(events, output.items(), output.children(), gaps);
    }

    private TableUse childUse(LootProgram.Call call, TableUse use) {
        LootCallSite site = call.site();
        var route = this.catalogView.follow(use.route(), site);
        var path = site == null ? use.path() : join(use.path(), List.of(site));
        var probes = use.probes();
        if (site != null && !call.full()) {
            var observed = entranceEvents(call, use, route, path);
            if (!observed.isEmpty()) {
                probes = join(List.of(new EntranceProbe(use.functions().size(), call.split(), List.copyOf(observed))), probes);
            }
        }
        return new TableUse(use.functions(), use.split() || call.split(), route, probes, path);
    }

    private Set<Event> entranceEvents(LootProgram.Call call, TableUse parent, Route<LootCallSite> route,
                                      List<LootCallSite> path) {
        boolean entry = parent.route().open() && route.child() != null;
        var observed = new LinkedHashSet<Event>();
        for (var event : entranceObservations.getOrDefault(call.id(), Set.of())) {
            if (Objects.requireNonNull(event.query().entrance()).matches(path, entry ? route.child() : null)) {
                observed.add(event);
            }
        }
        if (entry) {
            observed.add(new Event(null, call.id(), false));
            observed.add(Event.projection(Query.entrance(call.id(), call.site())));
        }
        return observed;
    }

    private Vector stack(ItemStack stack, TableUse use) {
        stackWork = MAX_STACK_WORK;
        evaluatingStack = true;
        try {
            return stack(stack, use, 0, Map.of(), false);
        } catch (StackWorkLimit exceeded) {
            weightLimits++;
            evaluatingStack = false;
            return opaqueStack(stack, use, 0, UnknownReason.BUDGET_EXHAUSTED);
        } finally {
            evaluatingStack = false;
        }
    }

    @SuppressWarnings("deprecation")
    private Vector stack(ItemStack stack, TableUse use, int index, Map<DataComponentType<?>, UnknownReason> unknown,
                         boolean looseCount) {
        charge(1);
        var functions = use.functions();
        var matching = use.probes().stream().filter(probe -> index == functions.size() - probe.outerFunctions()).toList();
        if (!matching.isEmpty()) {
            var later = use.probes().stream().filter(probe -> index != functions.size() - probe.outerFunctions()).toList();
            var withoutProbe = new TableUse(functions, use.split(), use.route(), later, use.path());
            var output = stack(stack, withoutProbe, index, unknown, looseCount);
            if (stack.isEmpty()) return output;
            var events = new LinkedHashMap<>(output.events());
            for (var probe : matching) {
                if (probe.split() && !enabled.test(stack)) continue;
                charge(probe.observations().size());
                for (var event : probe.observations()) events.put(event, Bounds.ONE);
            }
            return new Vector(events, output.items(), output.children(), output.gaps());
        }
        if (index == functions.size()) return stackOutput(stack, use, unknown);

        var function = functions.get(index);
        var gate = gate(function.gate());
        if (gate.impossible()) return stack(stack, use, index + 1, unknown, looseCount);
        var remaining = functions.subList(index + 1, functions.size());
        var retained = stackReads(stack.item, remaining);
        var effect = function.effect();
        if (!effect.writes().isEmpty() && retained != null && Collections.disjoint(retained, effect.writes())
                && (effect.transfer() == null || stack.item != Items.BOOK)) {
            return stack(stack, use, index + 1, unknown, looseCount);
        }
        var missed = gate.equals(Gate.ALWAYS) ? Vector.ZERO : stack(stack, use, index + 1, unknown, looseCount);
        var group = function.group();
        if (group != null) {
            var next = join(functions.subList(0, index), join(group.steps(), remaining));
            Vector hit;
            var predicate = group.predicate();
            boolean predicateKnown = predicate == null
                    || (!looseCount || predicate.count().isAny()) && (unknown.isEmpty()
                    || predicate.subPredicates().isEmpty() && predicate.components().asPatch().entrySet().stream()
                    .noneMatch(entry -> unknown.containsKey(entry.getKey())));
            if (predicate == null || predicateKnown && predicate.test(stack)) {
                hit = stack(stack, use.withFunctions(next), index, unknown, looseCount);
            } else if (predicateKnown) {
                return stack(stack, use, index + 1, unknown, looseCount);
            } else {
                hit = stack(stack, use.withFunctions(next), index, unknown, looseCount)
                        .envelope(stack(stack, use, index + 1, unknown, looseCount), uncertainty(unknown));
            }
            return applyGate(gate, missed, hit);
        }
        List<LootProgram.Outcome> outcomes;
        var reason = function.uncertainty();
        try {
            outcomes = function.outcomes(stack);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException exception) {
            if (exception instanceof LootProgramCompiler.UnsupportedRule
                    && function.input() instanceof CompoundTag tag
                    && LootNativeFunctions.EXPLOSION_COUNT.equals(tag.getString("kind"))) {
                return applyGate(gate, missed, countAlternatives(stack, use, index + 1, unknown,
                        UnknownReason.BUDGET_EXHAUSTED));
            }
            if (!(exception instanceof LootProgramCompiler.UnsupportedRule)) {
                Constants.LOG.debug("{}Could not resolve loot function outcomes", Constants.LOG_TAG, exception);
            }
            return applyGate(gate, missed, opaqueStack(stack, use, index, UnknownReason.UNSUPPORTED_EXECUTION));
        }
        for (var read : effect.reads()) reason = UnknownReason.limitingCause(reason, unknown.get(read));
        Vector hit;
        if (outcomes.isEmpty()) {
            if (reason == null) reason = UnknownReason.UNSUPPORTED_EXECUTION;
            var writes = function.effect().writes();
            if (!writes.isEmpty()) {
                // 有界组件效果保留当前物品、计数和其他组件。
                hit = stack(stack, use, index + 1, updateUnknown(unknown, function, reason), looseCount);
            } else if (function.uncertainReplacement() == Items.AIR) {
                hit = countAlternatives(stack, use, index + 1, unknown, reason);
            } else {
                hit = opaqueStack(stack, use, index, reason);
                if (function.uncertainReplacement() != null) {
                    hit = hit.union(affectedItem(function.uncertainReplacement(), use));
                }
            }
        } else {
            var states = new LinkedHashMap<StackState, WeightedStack>();
            boolean readsCount = remaining.stream().anyMatch(LootProgramEvaluator::readsCount);
            for (var outcome : outcomes) {
                charge(1);
                ItemStack transformed;
                try {
                    transformed = outcome.transform().apply(LootProgram.copyForFunction(stack));
                } catch (CancellationException cancelled) {
                    throw cancelled;
                } catch (RuntimeException exception) {
                    Constants.LOG.debug("{}Could not apply loot function", Constants.LOG_TAG, exception);
                    return applyGate(gate, missed, opaqueStack(stack, use, index, UnknownReason.UNSUPPORTED_EXECUTION));
                }
                var affected = reason == UnknownReason.ENCHANTMENT_LEVELS && !outcome.approximate() ? null : reason;
                if (looseCount && componentValidationReadsCount(function)) {
                    affected = UnknownReason.limitingCause(affected, UnknownReason.UNSUPPORTED_EXECUTION);
                }
                var nextUnknown = updateUnknown(unknown, function, affected);
                var live = transformed.item == stack.item ? retained : stackReads(transformed.item, remaining);
                var patch = live != null && live.isEmpty() ? DataComponentPatch.EMPTY : transformed.components.asPatch();
                if (live != null) {
                    patch = patch.forget(type -> !live.contains(type));
                    if (live.isEmpty()) {
                        nextUnknown = Map.of();
                    } else if (!nextUnknown.isEmpty()) {
                        var knownUnknown = new LinkedHashMap<>(nextUnknown);
                        knownUnknown.keySet().retainAll(live);
                        nextUnknown = Map.copyOf(knownUnknown);
                    }
                }
                int count = readsCount ? transformed.getCount() : transformed.isEmpty() ? 0 : 1;
                var countCanChange = looseCount && outcome.count().dependsOnInput()
                        && (outcome.count().value() != 0 || isCountLimit(function));
                var key = new StackState(transformed.item, count, patch, nextUnknown,
                        looseCount && outcome.count().dependsOnInput(), countCanChange);
                states.compute(key, (ignored, previous) -> new WeightedStack(transformed,
                        outcome.chance() + (previous == null ? 0 : previous.mass())));
            }
            Sum result = new Sum();
            Vector alternatives = null;
            boolean boundedReplacement = reason != null && effect.writes().isEmpty() && outcomes.size() > 1;
            for (var state : states.entrySet()) {
                var weighted = state.getValue();
                var key = state.getKey();
                var next = key.countCanChange()
                        ? countAlternatives(weighted.stack(), use, index + 1, key.unknown(), UnknownReason.UNSUPPORTED_EXECUTION)
                        : stack(weighted.stack(), use, index + 1, key.unknown(), key.looseCount());
                if (boundedReplacement) {
                    alternatives = alternatives == null ? next : alternatives.envelope(next, reason);
                } else {
                    result.add(next, weighted.mass());
                }
            }
            hit = alternatives == null ? result.finish() : alternatives;
            if (boundedReplacement && alternatives != null && alternatives.events().values().stream().anyMatch(Bounds::hasRange)) {
                hit = hit.withUncertainOutput(reason);
            }
        }
        return applyGate(gate, missed, hit);
    }

    private Vector countAlternatives(ItemStack stack, TableUse use, int index,
                                     Map<DataComponentType<?>, UnknownReason> unknown, UnknownReason reason) {
        var empty = LootProgram.copyForFunction(stack);
        empty.setCount(0);
        var nonempty = LootProgram.copyForFunction(stack);
        nonempty.setCount(Math.max(1, stack.getCount()));
        return stack(empty, use, index, unknown, false).envelope(stack(nonempty, use, index, unknown, true), reason);
    }

    private static Vector applyGate(Gate gate, Vector missed, Vector hit) {
        if (gate.conditionRange() || gate.estimated() && gate.known()) return missed.combine(hit, (before, after) -> before.mix(after, gate));
        if (!gate.known()) {
            var result = missed.envelope(hit, gate.reason());
            return result.events().entrySet().stream().anyMatch(entry ->
                    (entry.getKey().item() != null || entry.getKey().equals(NONEMPTY)) && entry.getValue().hasRange())
                    ? result.withUncertainOutput(gate.reason()) : result;
        }
        return missed.scale(1 - gate.chance()).plus(hit.scale(gate.chance()));
    }

    private @Nullable Set<DataComponentType<?>> stackReads(@Nullable Item item, List<LootProgram.Function> remaining) {
        Set<DataComponentType<?>> retained = new LinkedHashSet<>();
        Set<Item> reachable = new LinkedHashSet<>();
        if (item != null) reachable.add(item);
        if (hasUnboundedStackReads(remaining, reachable, retained)) return null;
        for (var candidate : reachable) retained.addAll(signaturePolicy.components(BuiltInRegistries.ITEM.getKey(candidate)));
        return retained;
    }

    private static boolean hasUnboundedStackReads(List<LootProgram.Function> remaining, Set<Item> reachable,
                                             Set<DataComponentType<?>> retained) {
        for (var function : remaining) {
            var group = function.group();
            if (group != null) {
                var predicate = group.predicate();
                if (predicate != null) {
                    if (!predicate.subPredicates().isEmpty()) return true;
                    predicate.components().asPatch().entrySet().forEach(entry -> retained.add(entry.getKey()));
                }
                if (hasUnboundedStackReads(group.steps(), reachable, retained)) return true;
            } else {
                if (function.input() == null && function.effect().writes().isEmpty()
                        && function.uncertainReplacement() != Items.AIR) return true;
                var transfer = function.effect().transfer();
                if (transfer != null) reachable.add(transfer);
                retained.addAll(function.effect().reads());
            }
        }
        return false;
    }

    private static boolean readsCount(LootProgram.Function function) {
        var group = function.group();
        if (group != null)
            return group.predicate() != null && !group.predicate().count().isAny()
                    || group.steps().stream().anyMatch(LootProgramEvaluator::readsCount);
        return function.input() == null && function.effect().writes().isEmpty()
                || function.outcomes().stream().anyMatch(outcome -> outcome.count().dependsOnInput() && outcome.count().value() != 0)
                || isCountLimit(function) || componentValidationReadsCount(function)
                || function.input() instanceof CompoundTag tag && switch (tag.getString("kind")) {
                    case LootNativeFunctions.SMELTING, LootNativeFunctions.COUNT_MULTIPLIER,
                         LootNativeFunctions.EXPLOSION_COUNT -> true;
                    default -> false;
                };
    }

    private static boolean isCountLimit(LootProgram.Function function) {
        return function.input() instanceof CompoundTag tag && tag.getString("kind").equals(LootNativeFunctions.COUNT_LIMIT);
    }

    private static boolean componentValidationReadsCount(LootProgram.Function function) {
        return function.input() instanceof CompoundTag tag && tag.getString("kind").equals("component_patch");
    }

    private Vector opaqueOutput(TableUse use, UnknownReason reason) {
        var values = new LinkedHashMap<Event, Bounds>();
        var unknown = Bounds.unknown(reason);
        values.put(RAW, unknown);
        values.put(NONEMPTY, unknown);
        values.put(UNRESOLVED_VARIANT, unknown);
        for (var probe : use.probes()) {
            for (var event : probe.observations()) values.put(event, unknown);
        }
        String source = use.route().inlineSource();
        if (source != null && groups.contains(source)) {
            var group = Event.projection(Query.group(source));
            values.put(group, unknown);
        }
        return new Vector(values, Bounds.ZERO, Bounds.ZERO);
    }

    private Vector potentialOutputs(LootProgram.Entry entry, TableUse use, UnknownReason reason) {
        if (gate(entry.gate()).impossible()) return Vector.ZERO;
        use = use.withUnreadableCondition(entry.gate().unreadableCondition());
        Vector result = opaqueOutput(use, reason);
        if (work <= 0) return result;
        charge(1);
        for (var ticket : entry.tickets()) {
            for (var item : ticket.items()) {
                result = result.union(affectedItem(item.getItem(), use));
            }
            if (ticket.child() != null) {
                var child = ticket.child();
                var applied = childUse(child, use);
                for (var pool : child.table().pools()) {
                    if (gate(pool.gate()).impossible()) continue;
                    for (var candidate : pool.entries()) {
                        var poolUse = applied.withUnreadableCondition(pool.gate().unreadableCondition());
                        result = result.union(potentialOutputs(candidate, poolUse, reason));
                    }
                }
                result = result.union(opaqueOutput(applied, reason));
            }
        }
        for (var child : entry.children()) result = result.union(potentialOutputs(child, use, reason));
        return result;
    }

    private Vector affectedItem(Item item, TableUse use) {
        var similar = use.route().similarSignature(BuiltInRegistries.ITEM.getKey(item));
        var keys = similar == null ? known.apply(item).stream()
                .filter(candidate -> candidate.similarInjectionSource() == null).toList() : List.of(similar);
        Vector output = Vector.ZERO;
        for (var signature : keys) {
            var key = signature.toStoredKey();
            rememberItem(key, item);
            var route = use.route();
            var events = Map.of(new Event(key, null, false), Bounds.ONE,
                    Event.projection(Query.signature(key, new Origin(route.child(), route.inlineSource()))), Bounds.ONE);
            output = output.union(observe(events, item, key, route.child(), route.inlineSource()));
        }
        if (keys.isEmpty()) {
            var route = use.route();
            output = observe(Map.of(), item, null, route.child(), route.inlineSource());
        }
        return output;
    }

    private Vector opaqueStack(ItemStack stack, TableUse use, int index, UnknownReason reason) {
        var remaining = use.probes().stream()
                .filter(probe -> probe.outerFunctions() < use.functions().size() - index).toList();
        var affected = new TableUse(use.functions(), use.split(), use.route(), remaining, use.path());
        var output = opaqueOutput(affected, reason).union(affectedItem(stack.getItem(), use));
        return output.withUncertainOutput(reason);
    }

    private static Map<DataComponentType<?>, UnknownReason> updateUnknown(
            Map<DataComponentType<?>, UnknownReason> previous, LootProgram.Function function, @Nullable UnknownReason reason) {
        var effect = function.effect();
        if (previous.isEmpty() && reason == null || effect.writes().isEmpty()) return previous;
        var result = new LinkedHashMap<>(previous);
        effect.overwrites().forEach(result::remove);
        effect.writes().forEach(component -> {
            if (reason != null) result.put(component, reason);
            else if (result.get(component) == UnknownReason.ENCHANTMENT_LEVELS) {
                result.put(component, UnknownReason.UNSUPPORTED_EXECUTION);
            }
        });
        return Map.copyOf(result);
    }

    private Vector stackOutput(ItemStack stack, TableUse use, Map<DataComponentType<?>, UnknownReason> unknown) {
        if (use.split() && !enabled.test(stack)) return Vector.ZERO;
        var source = use.route().child();
        var group = use.route().inlineSource();
        if (stack.isEmpty()) return observe(Map.of(RAW, Bounds.ONE), stack.getItem(), null, source, null, true);
        LootResultSignature signature = use.route().similarSignature(BuiltInRegistries.ITEM.getKey(stack.getItem()));
        if (signature == null) {
            signature = provenSignature(stack, unknown);
        }
        if (signature != null) {
            discovered.accept(signature);
            if (observing != null) observing.signatures.add(signature);
            return observeOutput(stack.getItem(), signature.toStoredKey(), source, group);
        }

        var values = new LinkedHashMap<>(observe(Map.of(RAW, Bounds.ONE, NONEMPTY, Bounds.ONE), stack.getItem(),
                null, source, group).events());
        if (group != null && groups.contains(group)) values.put(Event.projection(Query.group(group)), Bounds.ONE);
        var unresolved = Bounds.unknown(uncertainty(unknown));
        values.put(UNRESOLVED_VARIANT, unresolved);
        for (var candidate : known.apply(stack.getItem())) {
            if (!LootResultMatcher.couldMatch(stack, candidate, unknown.keySet(), preview, signaturePolicy)) continue;
            String key = candidate.toStoredKey();
            rememberItem(key, stack.getItem());
            values.put(new Event(key, null, false), unresolved);
            values.put(Event.projection(Query.signature(key, new Origin(source, group))), unresolved);
            var outputs = observing;
            if (outputs != null) {
                var query = Query.signature(key);
                unknown.forEach((component, reason) -> outputs.component(query, component, reason));
            }
            var additional = signatureObservations.get(key);
            if (additional == null) continue;
            for (var event : additional) {
                if (event.query().matches(stack.getItem(), key, source, group, false))
                    values.putIfAbsent(event, unresolved);
            }
        }
        return new Vector(values, Bounds.ZERO, Bounds.ZERO);
    }

    private @Nullable LootResultSignature provenSignature(ItemStack stack, Map<DataComponentType<?>, UnknownReason> unknown) {
        if (Collections.disjoint(unknown.keySet(), signaturePolicy.components(BuiltInRegistries.ITEM.getKey(stack.getItem())))) {
            return classify.apply(stack);
        }
        return null;
    }

    private static UnknownReason uncertainty(Map<DataComponentType<?>, UnknownReason> unknown) {
        UnknownReason limiting = null;
        for (UnknownReason reason : unknown.values()) {
            limiting = UnknownReason.limitingCause(limiting, reason);
        }
        return limiting == null ? UnknownReason.UNSUPPORTED_EXECUTION : limiting;
    }

    private record WeightedStack(ItemStack stack, double mass) {
    }

    private record StackState(@Nullable Item item, int count, DataComponentPatch patch,
                              Map<DataComponentType<?>, UnknownReason> unknown, boolean looseCount, boolean countCanChange) {
    }

    private void charge(int amount) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (evaluatingStack && (stackWork -= amount) < 0) throw new StackWorkLimit();
        work -= amount;
        if (work < 0) {
            workLimitReached = true;
            throw new BudgetExceeded();
        }
    }

    private static <T> List<T> join(List<T> first, List<T> second) {
        if (first.isEmpty()) return second;
        if (second.isEmpty()) return first;
        List<T> result = new ArrayList<>(first.size() + second.size());
        result.addAll(first);
        result.addAll(second);
        return List.copyOf(result);
    }

    private static Map<Query, Set<LootObservation.Cause>> mergeCauses(
            Map<Query, Set<LootObservation.Cause>> first, Map<Query, Set<LootObservation.Cause>> second) {
        var causes = new LinkedHashMap<>(first);
        second.forEach((query, incoming) -> causes.merge(query, incoming, (left, right) -> {
            var merged = new LinkedHashSet<>(left);
            merged.addAll(right);
            return Set.copyOf(merged);
        }));
        return causes;
    }

    record Result(Vector values, Map<ResourceLocation, Query> childQueries, Map<List<LootCallSite>, Query> callQueries,
                  Map<Query, Set<LootObservation.Cause>> targetCauses) {
        static Result unsupported(UnknownReason reason) {
            return new Result(Vector.opaque(reason), Map.of(), Map.of(), Map.of());
        }

        Result across(Result other) {
            var children = new LinkedHashMap<>(childQueries);
            children.putAll(other.childQueries);
            var calls = new LinkedHashMap<>(callQueries);
            calls.putAll(other.callQueries);
            return new Result(values.combine(other.values, Bounds::across), children, calls,
                    mergeCauses(targetCauses, other.targetCauses));
        }

        Probability.Evidence item(String key) {
            return evidence(new Event(key, null, false));
        }

        Probability.Evidence child(ResourceLocation id) {
            return evidence(Event.forQuery(childQueries.getOrDefault(id, Query.entrance(id, null))));
        }

        Probability.Evidence call(List<LootCallSite> path) {
            Query query = callQueries.get(path);
            return query == null ? new Probability.Unknown(UnknownReason.UNSUPPORTED_EXECUTION)
                    : evidence(Event.forQuery(query));
        }

        Probability.Evidence itemIdentity(ResourceLocation item) {
            return evidence(Event.forQuery(Query.identity(BuiltInRegistries.ITEM.get(item), null)));
        }

        Set<LootObservation.Cause> causes(String signature) {
            return causes(Query.signature(signature));
        }

        Set<LootObservation.Cause> callCauses(List<LootCallSite> path) {
            var query = callQueries.get(path);
            return query == null ? Set.of() : causes(query);
        }

        Set<LootObservation.Cause> identityCauses(ResourceLocation item) {
            return causes(Query.identity(BuiltInRegistries.ITEM.get(item), null));
        }

        private Set<LootObservation.Cause> causes(Query query) {
            var event = Event.forQuery(query);
            var reason = values.gaps().targets().getOrDefault(event, values.get(event).reason());
            if (reason == null) return Set.of();
            var result = new LinkedHashSet<>(targetCauses.getOrDefault(query, Set.of()));
            if (result.stream().noneMatch(cause -> cause.reason() == reason)) {
                if (query.entrance() == null) {
                    result.add(new LootObservation.Cause(reason, Stage.FINAL_LIST, List.of(), "output"));
                } else {
                    for (var path : query.entrance().paths()) {
                        result.add(new LootObservation.Cause(reason, Stage.CALL_OUTPUT, path, "call"));
                    }
                }
            }
            return Set.copyOf(result);
        }

        Probability.Evidence group(String source) {
            return evidence(Event.projection(Query.group(source)));
        }

        boolean possibleItem(String key) {
            var event = new Event(key, null, false);
            return values.get(event).upper() > 0 || values.gaps().targets().containsKey(event);
        }

        boolean unlisted() {
            return values.items().upper() > 0 || values.get(UNRESOLVED_VARIANT).upper() > 0
                    || values.gaps().targets().containsKey(UNRESOLVED_VARIANT);
        }

        boolean excludedEntries() {
            return values.gaps().excluded()
                    || values.events().values().stream().anyMatch(bound -> bound.reason() == UnknownReason.UNMODELED_MODIFIER);
        }

        private Probability.Evidence evidence(Event event) {
            var bounds = values.get(event);
            var unavailable = values.gaps().targets().get(event);
            if (unavailable != null && !bounds.equals(Bounds.ONE)) return Probability.unknown(unavailable);
            if (bounds.lower() == 0 && bounds.reason() == UnknownReason.UNSUPPORTED_EXECUTION
                    && (event.persistent() || event.query() != null && event.query().group() != null)) {
                return Probability.unknown(bounds.reason());
            }
            return bounds.evidence();
        }

        Map<String, Set<Origin>> survivingOrigins() {
            Map<String, Set<Origin>> origins = new LinkedHashMap<>();
            values.events().forEach((event, probability) -> {
                Query query = event.query();
                if (query != null && query.signature() != null && query.origin() != null && probability.upper() > 0) {
                    origins.computeIfAbsent(query.signature(), ignored -> new LinkedHashSet<>()).add(query.origin());
                }
            });
            return origins;
        }
    }

    private Vector observe(Map<Event, Bounds> events, Item item, @Nullable String signature,
                           @Nullable LootCallSite source, @Nullable String group) {
        return observe(events, item, signature, source, group, false);
    }

    private Vector observe(Map<Event, Bounds> events, Item item, @Nullable String signature,
                           @Nullable LootCallSite source, @Nullable String group, boolean empty) {
        var observed = new LinkedHashMap<>(events);
        if (!empty) {
            observed.put(Event.forQuery(Query.identity(item, null)), Bounds.ONE);
            observed.put(Event.forQuery(Query.identity(item, new Origin(source, group))), Bounds.ONE);
        }
        var matchingItems = itemObservations.get(item);
        var matchingSignatures = signature == null ? null : signatureObservations.get(signature);
        var matchingGroups = group == null ? null : groupObservations.get(group);
        addObservations(observed, matchingItems, item, signature, source, group, empty);
        addObservations(observed, matchingSignatures, item, signature, source, group, empty);
        addObservations(observed, matchingGroups, item, signature, source, group, empty);
        addObservations(observed, rawObservations, item, signature, source, group, empty);
        return new Vector(observed, Bounds.ZERO, Bounds.ZERO);
    }

    private Vector observeOutput(Item item, String key, @Nullable LootCallSite source, @Nullable String group) {
        rememberItem(key, item);
        var events = Map.of(RAW, Bounds.ONE, NONEMPTY, Bounds.ONE, new Event(key, null, false), Bounds.ONE,
                Event.projection(Query.signature(key, new Origin(source, group))), Bounds.ONE);
        var result = observe(events, item, key, source, group);
        return group != null && groups.contains(group) ? result.withHit(Event.projection(Query.group(group))) : result;
    }

    private void rememberItem(String signature, Item item) {
        if (!collectSignatureItems) return;
        signatureItems.putIfAbsent(signature, item);
        if (observing != null) observing.items.putIfAbsent(signature, item);
    }

    private void addObservations(Map<Event, Bounds> values, @Nullable Set<Event> observations,
                                 Item item, @Nullable String signature, @Nullable LootCallSite source, @Nullable String group,
                                 boolean empty) {
        if (observations == null) return;
        charge(observations.size());
        for (Event event : observations) {
            if (event.query().matches(item, signature, source, group, empty)) values.put(event, Bounds.ONE);
        }
    }

    record Event(String item, ResourceLocation child, boolean raw, Query query) {
        Event(String item, ResourceLocation child, boolean raw) {
            this(item, child, raw, null);
        }

        static Event projection(Query query) {
            return new Event(null, null, false, query);
        }

        static Event forQuery(Query query) {
            if (query.equals(Query.NONEMPTY)) return NONEMPTY;
            if (query.synthetic() || query.identity() != null || query.origin() != null || query.group() != null)
                return projection(query);
            if (query.entrance() != null) return query.entrance().site() == null && query.entrance().paths().isEmpty()
                    ? new Event(null, query.entrance().target(), false) : projection(query);
            return query.raw() ? RAW : new Event(query.signature(), null, false);
        }

        boolean persistent() {
            return child != null || query != null && query.entrance() != null && !query.synthetic();
        }
    }

    private record EntranceProbe(int outerFunctions, boolean split, List<Event> observations) {
    }

    private record TableUse(List<LootProgram.Function> functions, boolean split, Route<LootCallSite> route,
                            List<EntranceProbe> probes, List<LootCallSite> path) {
        TableUse(List<LootProgram.Function> functions, boolean split, Route<LootCallSite> route, @Nullable EntranceProbe probe) {
            this(functions, split, route, probe == null ? List.of() : List.of(probe), List.of());
        }

        TableUse withFunctions(List<LootProgram.Function> applied) {
            return new TableUse(applied, split, route, probes, path);
        }

        TableUse withUnreadableCondition(boolean unreadable) {
            var selected = route.withUnreadableCondition(unreadable);
            return selected == route ? this : new TableUse(functions, split, selected, probes, path);
        }
    }

    private record State(long weight, boolean success) {
    }

    private record Expansion(List<Branch> branches, @Nullable UnknownReason reason, Vector excluded) {
        Expansion(List<Branch> branches, @Nullable UnknownReason reason) {
            this(branches, reason, Vector.ZERO);
        }
    }

    private record Branch(State state, Bounds chance, Vector hits) {
        static final Branch FAILED = new Branch(new State(0, false), Bounds.ONE, Vector.ZERO);
        static final Branch PASSED = new Branch(new State(0, true), Bounds.ONE, Vector.ZERO);

        Branch scale(Bounds factor) {
            return new Branch(state, chance.product(factor), hits.scale(factor));
        }
    }

    private static final class Mass {
        Bounds chance = Bounds.ZERO;
        final Sum hits = new Sum();
    }

    // 缺口只影响发布证据。后续列表操作继续使用实际参与求值的产出。
    private record Gaps(Map<Event, UnknownReason> targets, boolean excluded) {
        static final Gaps NONE = new Gaps(Map.of(), false);

        static Gaps of(Map<Event, UnknownReason> targets, boolean excluded) {
            return targets.isEmpty() && !excluded ? NONE : new Gaps(Map.copyOf(targets), excluded);
        }

        Gaps retain(Predicate<Event> test) {
            if (targets.isEmpty()) return this;
            var kept = new LinkedHashMap<>(targets);
            kept.keySet().removeIf(test.negate());
            return of(kept, excluded);
        }

        Gaps merge(Gaps other) {
            if (this == NONE) return other;
            if (other == NONE) return this;
            var reasons = new LinkedHashMap<>(targets);
            other.targets.forEach((event, reason) -> reasons.merge(event, reason, UnknownReason::limitingCause));
            return of(reasons, excluded || other.excluded);
        }
    }

    private record Vector(Map<Event, Bounds> events, Bounds items, Bounds children, Gaps gaps) {
        Vector(Map<Event, Bounds> events, Bounds items, Bounds children) {
            this(events, items, children, Gaps.NONE);
        }

        static final Vector ZERO = new Vector(Map.of(), Bounds.ZERO, Bounds.ZERO);

        static Vector opaque(UnknownReason reason) {
            Bounds unknown = Bounds.unknown(reason);
            return new Vector(Map.of(), unknown, unknown);
        }

        Bounds get(Event key) {
            return events.getOrDefault(key, key.persistent() ? children : items);
        }

        int size() {
            return events.size() + gaps.targets().size();
        }

        Vector isolate(UnknownReason reason) {
            return new Vector(Map.of(), Bounds.ZERO, Bounds.ZERO, gaps.merge(new Gaps(unknownTargets(reason), true)));
        }

        Map<Event, UnknownReason> unknownTargets(UnknownReason reason) {
            var targets = new LinkedHashMap<Event, UnknownReason>();
            events.forEach((event, bound) -> {
                if (!bound.impossible() && !event.equals(UNCERTAIN_OUTPUT)) {
                    targets.put(event, UnknownReason.limitingCause(bound.reason(), reason));
                }
            });
            return Map.copyOf(targets);
        }

        Vector withUncertainOutput(UnknownReason reason) {
            var values = new LinkedHashMap<>(events);
            values.merge(UNCERTAIN_OUTPUT, Bounds.unknown(reason), (before, after) -> Bounds.unknown(before.cause(after)));
            return new Vector(values, items, children, gaps);
        }

        Vector withHit(Event event) {
            Map<Event, Bounds> copy = new LinkedHashMap<>(events);
            copy.put(event, Bounds.ONE);
            return new Vector(copy, items, children, gaps);
        }

        Vector map(Function<Bounds, Bounds> transform) {
            Map<Event, Bounds> copy = new LinkedHashMap<>();
            events.forEach((event, bound) -> copy.put(event, transform.apply(bound)));
            return new Vector(copy, transform.apply(items), transform.apply(children), gaps);
        }

        Vector combine(Vector other, BinaryOperator<Bounds> op) {
            Map<Event, Bounds> copy = new LinkedHashMap<>();
            events.forEach((key, value) -> copy.put(key, op.apply(value, other.get(key))));
            other.events.forEach((key, value) -> copy.computeIfAbsent(key, missing -> op.apply(get(missing), value)));
            return new Vector(copy, op.apply(items, other.items), op.apply(children, other.children), gaps.merge(other.gaps));
        }

        Vector withChanges(Vector before, Vector changed) {
            Set<Event> keys = new LinkedHashSet<>(events.keySet());
            keys.addAll(changed.events.keySet());
            Map<Event, Bounds> merged = new LinkedHashMap<>();
            for (Event key : keys) {
                merged.put(key, accumulateChange(get(key), before.get(key), changed.get(key)));
            }
            return new Vector(merged, accumulateChange(items, before.items, changed.items),
                    accumulateChange(children, before.children, changed.children), gaps.merge(changed.gaps));
        }

        private static Bounds accumulateChange(Bounds current, Bounds before, Bounds changed) {
            double loss = Math.max(0, before.lower() - changed.lower());
            double gain = Math.max(0, changed.upper() - before.upper());
            if (loss == 0 && gain == 0) return current;
            return new Bounds(Math.max(0, current.lower() - loss), Math.min(1, current.upper() + gain),
                    current.cause(changed));
        }

        Vector scale(double chance) {
            return chance == 0 ? ZERO : chance == 1 ? this : map(value -> value.scale(chance));
        }

        Vector scale(Bounds chance) {
            if (chance.impossible()) return ZERO;
            return chance.equals(Bounds.ONE) ? this : map(value -> value.product(chance));
        }

        Vector plus(Vector other) {
            return other == ZERO ? this : this == ZERO ? other : combine(other, Bounds::plus);
        }

        Vector union(Vector other) {
            return other == ZERO ? this : this == ZERO ? other : combine(other, Bounds::union);
        }

        Vector unionConservative(Vector other) {
            return combine(other, Bounds::conservativeUnion);
        }

        Vector envelope(Vector other, UnknownReason reason) {
            return combine(other, (a, b) -> a.envelope(b, reason));
        }

        Vector gate(Gate gate) {
            if (gate.impossible()) return ZERO;
            if (gate.equals(Gate.ALWAYS)) return this;
            return gate.known() || gate.conditionRange() ? map(value -> value.multiply(gate))
                    : map(value -> value.gateUnknown(gate.chance(), gate.reason()));
        }

        Vector replaceItems(Vector added, Gate gate, boolean ifRaw) {
            Bounds raw = ifRaw ? added.get(RAW) : Bounds.ONE;
            double chance = gate.chance();
            var replaced = combine(added, (before, after) -> {
                if ((gate.conditionRange() || gate.estimated() && gate.known()) && !ifRaw) return before.mix(after, gate);
                if (!gate.known()) {
                    boolean clears = (gate.reason() == UnknownReason.WORLD_FACT || gate.reason() == UnknownReason.PLAYER_STATE) && !ifRaw
                            && after.upper() == 0 && (before.lower() == before.upper()
                            || before.proof() == IntervalProof.REMOVAL);
                    return new Bounds(Math.max(0, before.lower() - Math.min(chance, raw.upper())),
                            Math.min(1, before.upper() + Math.min(chance, after.upper())),
                            UnknownReason.limitingCause(gate.reason(), before.cause(after)),
                            clears ? IntervalProof.REMOVAL : IntervalProof.NONE);
                }
                var trigger = Bounds.chance(gate);
                var stay = raw.product(trigger).complement();
                var combined = before.product(stay).plus(after.product(trigger));
                return new Bounds(combined.lower(), Math.min(1, combined.upper()), combined.reason(),
                        raw.hasRange() ? IntervalProof.NONE : combined.proof(), combined.estimated());
            });
            Map<Event, Bounds> values = new LinkedHashMap<>(replaced.events);
            values.replaceAll((event, bound) -> !event.persistent() ? bound : gate.known()
                    ? get(event).union(added.get(event).multiply(gate))
                    : get(event).conservativeUnion(added.get(event).gateUnknown(chance, gate.reason())));
            Bounds childDefaults = gate.known() ? children.union(added.children.multiply(gate))
                    : children.conservativeUnion(added.children.gateUnknown(chance, gate.reason()));
            var surviving = gate.equals(Gate.ALWAYS) && raw.lower() >= 1
                    ? gaps.retain(Event::persistent) : gaps;
            return new Vector(values, replaced.items, childDefaults, surviving.merge(added.gaps));
        }
    }

    private static final class Sum {
        private final Map<Event, Bounds> values = new LinkedHashMap<>();
        private Bounds items = Bounds.ZERO;
        private Bounds children = Bounds.ZERO;
        private Gaps gaps = Gaps.NONE;

        void add(Vector vector, double factor) {
            add(vector, Bounds.mass(factor));
        }

        void add(Vector vector, Bounds factor) {
            if (factor.impossible() || vector == Vector.ZERO) return;
            gaps = gaps.merge(vector.gaps());
            if (!vector.items().impossible() || !vector.children().impossible()) {
                Vector merged = finish().plus(vector.scale(factor));
                values.clear();
                values.putAll(merged.events());
                items = merged.items();
                children = merged.children();
                return;
            }
            vector.events().forEach((event, bound) -> values.compute(event, (key, previous) ->
                    (previous != null ? previous : getDefault(event)).plus(bound.product(factor))));
        }

        private Bounds getDefault(Event event) {
            return event.persistent() ? children : items;
        }

        Vector finish() {
            return new Vector(Map.copyOf(values), items, children, gaps);
        }
    }

    private static final class BudgetExceeded extends RuntimeException {
    }

    private static final class StackWorkLimit extends RuntimeException {
    }

    private final class WeightWork {
        private int remaining = MAX_POOL_WEIGHT_WORK;

        void charge(int amount) {
            if (amount > remaining) throw new WeightWorkLimit();
            LootProgramEvaluator.this.charge(amount);
            remaining -= amount;
        }
    }

    private static final class WeightWorkLimit extends RuntimeException {
    }
}
