package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootObservationData;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.Bounds.IntervalProof;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Origin;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootListProjection.Query;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultMatcher;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Atom;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationInputs.ReadKey;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservationInputs.ReadValues;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Source;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Stage;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootObservation.Target;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 同时求所有观测的边际概率，按总权重合并候选组的随机状态。 */
final class LootProgramEvaluator {
    private static final ReadKey CALL_ROUTES = new ReadKey(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_observation"), "call_routes");
    private static final ReadKey OUTER_FUNCTIONS = new ReadKey(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_observation"), "outer_functions");
    private static final ReadKey SHARED_FACTS = new ReadKey(
            ResourceLocation.fromNamespaceAndPath(Constants.MOD_ID, "loot_observation"), "shared_facts");
    private static final int MAX_WORK = 262_144;
    private static final int MAX_POOL_WEIGHT_WORK = MAX_WORK / 4;
    private static final int MAX_POOL_CONDITION_RANGES = 4;
    private static final int MAX_JOINT_ATOMS = 7;
    private static final int MAX_SHARED_FACTS = 5;
    private static final Event RAW = new Event(null, null, true);
    private static final Event NONEMPTY = new Event(null, null, false);
    private final Function<ItemStack, LootResultSignature> classify;
    private final Consumer<LootResultSignature> discovered;
    private final Function<Item, List<LootResultSignature>> known;
    private final Predicate<ItemStack> enabled;
    private final CatalogTopology.View catalogView;
    private final Set<String> groups;
    private final Map<String, Set<Event>> groupObservations = new HashMap<>();
    private final Set<ResourceLocation> identityItems;
    private final Map<String, Item> signatureItems = new HashMap<>();
    private final Map<Item, Set<Event>> itemObservations = new HashMap<>();
    private final Map<String, Set<Event>> signatureObservations = new HashMap<>();
    private final Set<Event> rawObservations = new LinkedHashSet<>();
    private final Map<ResourceLocation, Set<Event>> entranceObservations = new HashMap<>();
    private final Set<Event> additionalObservations = new LinkedHashSet<>();
    private final Map<ResourceLocation, Query> childQueries = new LinkedHashMap<>();
    private final Map<List<LootCallSite>, Query> callQueries = new LinkedHashMap<>();
    private Map<Query, Set<LootObservation.Cause>> projectionCauses = Map.of();
    private final Set<LootProgram.Effect> referenceExclusions = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ObservationCache observations;
    private @Nullable ObservedOutputs observing;
    private Set<Event> requestedObservations = Set.of();
    private boolean collectSignatureItems;
    private int work = MAX_WORK;
    private Map<ConditionIdentity, Boolean> facts = Map.of();
    private Set<Event> nativeEvents = Set.of();
    private final Map<ResourceLocation, Set<Source>> nativeItems = new LinkedHashMap<>();
    private final Map<LootResultSignature, Set<Source>> nativeSignatures = new LinkedHashMap<>();
    private final Map<Atom, Set<LootObservation.Cause>> nativeCauses = new LinkedHashMap<>();
    private int weightLimits;
    private int peakWeightStates;
    private long peakStateWeightSpan;
    private boolean workLimitReached;

    LootProgramEvaluator(Function<ItemStack, LootResultSignature> classify, Consumer<LootResultSignature> discovered,
                         Function<Item, List<LootResultSignature>> known, Predicate<ItemStack> enabled,
                         CatalogTopology.View catalogView, Set<String> groups, Set<ResourceLocation> identityItems,
                         ObservationCache observations) {
        this.classify = classify;
        this.discovered = discovered;
        this.known = known;
        this.enabled = enabled;
        this.catalogView = catalogView;
        this.groups = groups;
        this.identityItems = identityItems;
        this.observations = observations;
    }

    /** 同一任务内共享已经绑定的原始表观测，持久化观测随最终结果提交。 */
    static final class ObservationCache {
        private static final int MAX_OBSERVATIONS = 4096;
        private static final int MAX_WRITE_BYTES = 4 * 1024 * 1024;
        private final Map<LootProgram.Table, Map<ObservationQuery, Observation>> entries = new IdentityHashMap<>();
        private final LootObservationData.Snapshot saved;
        private final LootObservationInputs inputs;
        private final Map<CompoundTag, CompoundTag> writes = new LinkedHashMap<>();
        private final Set<CompoundTag> savedHits = new LinkedHashSet<>();
        private long stagedBytes;
        private int size;
        private int diskHits;
        private int misses;
        private int differentDependencies;
        private int invalidEvidence;
        private int encodingFailures;
        private int oversized;
        private int stagingRefusals;
        private int recursions;
        private long lookupNanos;
        private long nativeNanos;

        ObservationCache(LootObservationData.Snapshot saved, LootObservationInputs inputs) {
            this.saved = saved;
            this.inputs = inputs;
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

        private @Nullable Observation restore(@Nullable CompoundTag key) {
            var tag = lookup(key);
            if (tag == null) return null;
            var reading = LootObservationCodec.Evidence.CODEC.parse(NbtOps.INSTANCE, tag).result().orElse(null);
            if (reading == null) {
                invalidEvidence++;
                return null;
            }
            Map<Event, Bounds> events = new LinkedHashMap<>();
            for (var value : reading.values()) {
                if (events.put(value.event(), value.bounds()) != null) {
                    invalidEvidence++;
                    return null;
                }
            }
            var outputs = new ObservedOutputs();
            outputs.signatures.addAll(reading.discoveries());
            reading.signatureItems().forEach(item -> outputs.items.put(item.signature(), item.item()));
            acceptHit(key);
            return new Observation(new Vector(events, reading.items(), reading.children()), outputs);
        }

        private @Nullable LootObservation.Result restoreNative(CompoundTag query, @Nullable CompoundTag key,
                                                               ReadValues reads) {
            var tag = lookup(key);
            if (tag == null) return null;
            try {
                var result = LootObservationCodec.readNative(query, tag, reads);
                acceptHit(key);
                return result;
            } catch (RuntimeException exception) {
                invalidEvidence++;
                return null;
            }
        }

        private @Nullable CompoundTag lookup(@Nullable CompoundTag key) {
            if (key == null) return null;
            var staged = writes.get(key);
            if (staged != null) return staged;
            var reading = saved.lookup(key);
            if (reading.otherDependencies()) differentDependencies++;
            if (reading.evidence() == null) misses++;
            return reading.evidence();
        }

        private void acceptHit(CompoundTag key) {
            if (writes.containsKey(key)) return;
            diskHits++;
            if (savedHits.size() < MAX_OBSERVATIONS) savedHits.add(key);
        }

        private void stage(@Nullable CompoundTag key, Observation observed) {
            if (key == null) return;
            var result = observed.result();
            var values = result.events().entrySet().stream()
                    .map(entry -> new LootObservationCodec.Value(entry.getKey(), entry.getValue())).toList();
            var signatures = observed.outputs().items.entrySet().stream()
                    .map(entry -> new LootObservationCodec.SignatureItem(entry.getKey(), entry.getValue())).toList();
            var evidence = new LootObservationCodec.Evidence(values, result.items(), result.children(),
                    List.copyOf(observed.outputs().signatures), signatures);
            if (LootObservationCodec.Evidence.CODEC.encodeStart(NbtOps.INSTANCE, evidence).result().orElse(null)
                    instanceof CompoundTag tag) {
                stage(key, tag);
            } else {
                encodingFailures++;
            }
        }

        private void stageNative(CompoundTag query, CompoundTag key, LootObservation.Result observed) {
            try {
                stage(key, LootObservationCodec.nativeEvidence(query, observed));
            } catch (RuntimeException exception) {
                encodingFailures++;
            }
        }

        private void stage(CompoundTag key, CompoundTag evidence) {
            if (writes.containsKey(key)) return;
            long bytes = LootObservationData.recordSize(key, evidence);
            if (!LootObservationData.fitsRecord(key, evidence)) {
                oversized++;
                return;
            }
            if (writes.size() >= MAX_OBSERVATIONS || stagedBytes + bytes > MAX_WRITE_BYTES) {
                stagingRefusals++;
                return;
            }
            try {
                LootObservationCodec.checkEncoding(key, evidence);
            } catch (IOException exception) {
                encodingFailures++;
                return;
            }
            writes.put(key, evidence);
            stagedBytes += bytes;
        }

        void commit(LootObservationData data, boolean baseline) {
            data.commit(writes, savedHits, baseline);
        }

        String diagnostics() {
            return "observation_hits=" + diskHits + " observation_misses=" + misses
                    + " observation_read_mismatch=" + differentDependencies
                    + " observation_invalid_evidence=" + invalidEvidence + " observation_encoding_failures=" + encodingFailures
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
                                    Map<ConditionIdentity, Boolean> factReads) {}

    private record Observation(Vector result, ObservedOutputs outputs) {}

    private static final class ObservedOutputs {
        private final Set<LootResultSignature> signatures = new LinkedHashSet<>();
        private final Map<String, Item> items = new LinkedHashMap<>();

        void add(ObservedOutputs outputs) {
            signatures.addAll(outputs.signatures);
            outputs.items.forEach(items::putIfAbsent);
        }
    }

    int weightLimits() { return weightLimits; }

    int peakWeightStates() { return peakWeightStates; }

    long peakStateWeightSpan() { return peakStateWeightSpan; }

    boolean workLimitReached() { return workLimitReached; }

    /** 对同一次抽取的原始阶段执行联合观测，列表规则由调用者以原始观测组装。 */
    LootObservation.Result observe(LootProgram program, LootObservation.Query query) {
        long lookupStarted = System.nanoTime();
        var root = program.root();
        var reads = observations.inputs.readValues(root, program.splitRoot());
        CompoundTag name = null;
        CompoundTag key = null;
        if (root.address() != null && reads != ReadValues.EMPTY) {
            var dependencies = new LinkedHashMap<>(reads.values());
            appendRouteReads(root, Route.ROOT, dependencies);
            reads = new ReadValues(dependencies);
            try {
                name = LootObservationCodec.nativeQuery(root.address().table(), program.splitRoot(), query);
                key = LootObservationData.key(name, LootObservationCodec.reads(reads));
            } catch (RuntimeException exception) {
                observations.encodingFailures++;
            }
            if (name != null) {
                var cached = observations.restoreNative(name, key, reads);
                if (cached != null) {
                    observations.lookupNanos += System.nanoTime() - lookupStarted;
                    cached.signatures().keySet().forEach(discovered);
                    return cached;
                }
            }
        } else {
            observations.encodingFailures++;
        }
        observations.lookupNanos += System.nanoTime() - lookupStarted;
        int previousLimits = weightLimits;
        long started = System.nanoTime();
        observations.recursions++;
        var result = evaluateObservation(program, query, reads);
        observations.nativeNanos += System.nanoTime() - started;
        if (name != null && key != null && !workLimitReached && previousLimits == weightLimits) {
            observations.stageNative(name, key, result);
        }
        return result;
    }

    private LootObservation.Result evaluateObservation(LootProgram program, LootObservation.Query query,
                                                       ReadValues reads) {
        var atoms = List.copyOf(query.atoms());
        var events = new LinkedHashSet<Event>();
        for (var atom : atoms) events.add(Event.rawObservation(Set.of(atom)));
        if (atoms.size() <= MAX_JOINT_ATOMS) {
            for (int mask = 1; mask < 1 << atoms.size(); mask++) {
                var subset = new LinkedHashSet<Atom>();
                for (int index = 0; index < atoms.size(); index++) {
                    if ((mask & 1 << index) != 0) subset.add(atoms.get(index));
                }
                events.add(Event.rawObservation(Set.copyOf(subset)));
            }
        } else {
            events.add(Event.rawObservation(query.atoms()));
        }
        nativeEvents = events;
        nativeItems.clear();
        nativeSignatures.clear();
        nativeCauses.clear();
        Vector result;
        try {
            var root = new Checkpoint(0, List.of(), false, program.splitRoot());
            result = withFacts(new LootProgram(program.root(), List.of(), program.splitRoot()), () -> table(program.root(),
                    new TableUse(List.of(), program.splitRoot(), Route.ROOT, List.of(), List.of(), List.of(root))));
        } catch (BudgetExceeded exceeded) {
            result = Vector.opaque(UnknownReason.BUDGET_EXHAUSTED);
        } finally {
            nativeEvents = Set.of();
        }
        var probabilities = new LinkedHashMap<Set<Atom>, Bounds>();
        for (var event : events) {
            var atomsInEvent = event.atoms();
            Bounds bounds = atomsInEvent.stream().anyMatch(atom -> atom.stage() == Stage.FINAL_LIST)
                    ? Bounds.unknown(UnknownReason.UNSUPPORTED_EXECUTION) : result.get(event);
            probabilities.put(atomsInEvent, bounds);
            if (atomsInEvent.size() == 1 && bounds.reason() != null) {
                var atom = atomsInEvent.iterator().next();
                var causes = nativeCauses.computeIfAbsent(atom, ignored -> new LinkedHashSet<>());
                if (causes.isEmpty()) causes.add(new LootObservation.Cause(bounds.reason(), atom.stage(), atom.path(), "native"));
            }
        }
        nativeCauses.keySet().removeIf(atom -> probabilities.get(Set.of(atom)).reason() == null);
        return new LootObservation.Result(probabilities, nativeItems, nativeSignatures, nativeCauses, reads);
    }

    Result evaluate(LootProgram program) {
        return evaluate(program, Map.of());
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
        Vector actual;
        try {
            actual = evaluateChain(program);
        } catch (BudgetExceeded exceeded) {
            return new Result(Vector.opaque(UnknownReason.BUDGET_EXHAUSTED), Vector.ZERO, Map.of(),
                    childQueries, callQueries, projectionCauses);
        }
        var actualCauses = projectionCauses;
        Set<LootProgram.Effect> omissions = Set.copyOf(referenceExclusions);
        if (omissions.isEmpty() || !actual.items().needsReference() && actual.events().entrySet().stream()
                .noneMatch(entry -> !entry.getKey().persistent() && entry.getValue().needsReference())) {
            return new Result(actual, actual, Map.of(), childQueries, callQueries, actualCauses);
        }

        try {
            Vector reference = evaluateChain(withOmissions(program, omissions, null));
            Map<ResourceLocation, Vector> restored = new LinkedHashMap<>();
            for (var modifier : program.modifiers()) {
                if (!restored.containsKey(modifier.id()) && modifier.paths().stream().anyMatch(omissions::contains)) {
                    restored.put(modifier.id(), evaluateChain(withOmissions(program, omissions, modifier.id())));
                }
            }
            return new Result(actual, reference, restored, childQueries, callQueries, actualCauses);
        } catch (BudgetExceeded exceeded) {
            return new Result(actual, actual, Map.of(), childQueries, callQueries, actualCauses);
        }
    }

    private static LootProgram withOmissions(LootProgram program, Set<LootProgram.Effect> omitted,
                                             @Nullable ResourceLocation restore) {
        List<LootProgram.Modifier> retained = new ArrayList<>();
        for (var modifier : program.modifiers()) {
            if (modifier.id().equals(restore)) {
                retained.add(modifier);
                continue;
            }
            var paths = modifier.paths().stream().filter(path -> !omitted.contains(path)).toList();
            if (!paths.isEmpty()) retained.add(new LootProgram.Modifier(modifier.id(), paths, modifier.disjoint(),
                    modifier.outer(), modifier.unchangedMass()));
        }
        return new LootProgram(program.root(), retained, program.splitRoot());
    }

    private Vector evaluateChain(LootProgram program) {
        projectionCauses = Map.of();
        return withFacts(program, () -> evaluateBoundChain(program));
    }

    private Vector evaluateBoundChain(LootProgram program) {
        collectSignatureItems = program.modifiers().stream().flatMap(step -> step.paths().stream())
                .anyMatch(path -> path.removedItem() != null);
        for (var step : program.modifiers()) {
            for (var path : step.paths()) {
                for (var test : path.tests()) {
                    observeQuery(Query.NONE.with(test));
                }
            }
        }
        requestedObservations = Set.copyOf(additionalObservations);
        Vector result = evaluateRoot(program);
        for (var modifier : program.modifiers()) {
            Gate outer = gate(modifier.outer());
            if (outer.chance() == 0) continue;
            var changed = modify(result, modifier);
            if (outer.equals(Gate.ALWAYS)) result = changed;
            else if (outer.known()) result = result.scale(1 - outer.chance()).plus(changed.scale(outer.chance()));
            else result = result.combine(changed, (before, after) -> before.mix(after, outer));
        }
        return program.modifiers().isEmpty() ? result : projectListReads(program, result);
    }

    private Vector modify(Vector before, LootProgram.Modifier modifier) {
        var paths = modifier.paths();
        if (paths.size() == 1 && modifier.unchangedMass() == 0) {
            var path = paths.getFirst();
            Gate gate = selectedGate(before, path);
            if (gate.chance() == 0) return before;
            considerForReference(path, gate.and(gate(modifier.outer())));
            return apply(before, path, gate);
        }
        Vector proved = before.scale(modifier.unchangedMass());
        double residualMass = 1 - modifier.unchangedMass();
        var unresolved = new ArrayList<LootProgram.Effect>();
        for (var path : paths) {
            Gate gate = gate(path.gate());
            if (gate.chance() == 0) continue;
            if (!modifier.disjoint() || !path.tests().isEmpty() || !gate.known()) {
                unresolved.add(path);
                continue;
            }
            double mass = gate.chance();
            considerForReference(path, gate.and(gate(modifier.outer())));
            proved = proved.plus(apply(before, path, Gate.ALWAYS).scale(mass));
            residualMass -= mass;
        }
        residualMass = Math.max(0, residualMass);
        if (residualMass == 0) return proved;
        // 剩余执行路径的触发率可能相关，列表测试仍读取同一份输入。
        Vector residual = before;
        for (var path : unresolved) {
            Gate selected = selectedGate(before, path);
            if (selected.chance() == 0) continue;
            UnknownReason reason = selected.known() ? UnknownReason.UNSUPPORTED_EXECUTION : selected.reason();
            double conditionalUpper = Math.min(1, selected.chance() / residualMass);
            considerForReference(path, selected.and(gate(modifier.outer())));
            Vector changed = apply(before, path, new Gate(conditionalUpper, reason));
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

    private void considerForReference(LootProgram.Effect path, Gate selected) {
        if (selected.chance() < 1) return;
        if (path.operation().openOutputs() || !path.gate().known() && switch (path.operation()) {
            case REPLACE, REPLACE_CANDIDATES, REPLACE_NONEMPTY_RAW_TABLE, REMOVE_ITEM -> true;
            default -> false;
        }) referenceExclusions.add(path);
    }

    private Vector apply(Vector old, LootProgram.Effect rule, Gate gate) {
        Vector extra;
        try {
            extra = generated(rule);
        } catch (BudgetExceeded exceeded) {
            var uncertain = Bounds.unknown(UnknownReason.BUDGET_EXHAUSTED);
            extra = new Vector(Map.of(), uncertain, rule.draws().isEmpty() ? Bounds.ZERO : uncertain);
        }
        if (rule.operation() == Operation.UNKNOWN_APPEND || rule.operation() == Operation.UNKNOWN_REPLACE)
            extra = restrictGeneratedSources(old, extra, rule.inlineSource());
        return switch (rule.operation()) {
            case REPLACE, REPLACE_CANDIDATES, UNKNOWN_REPLACE, UNKNOWN -> old.replaceItems(extra, gate, false);
            case REPLACE_NONEMPTY_RAW_TABLE -> old.replaceItems(extra, gate, true);
            case APPEND, APPEND_INDEPENDENT_ITEMS, APPEND_RAW_TABLE, APPEND_FRESH_RAW_TABLE,
                    APPEND_SPLIT_TABLE, APPEND_CANDIDATES, UNKNOWN_APPEND -> gate.known() ? old.union(extra.scale(gate.chance()))
                    : gate.conditionRange() ? old.union(extra.gate(gate)) : old.unionConservative(extra.gate(gate));
            case REMOVE_ITEM -> {
                var result = remove(old, Objects.requireNonNull(rule.removedItem()), gate);
                yield extra == Vector.ZERO ? result : result.unionConservative(extra.gate(gate));
            }
        };
    }

    private Vector restrictGeneratedSources(Vector before, Vector extra, @Nullable String source) {
        Map<Event, Bounds> values = new LinkedHashMap<>(extra.events());
        for (String group : groups) {
            if (!group.equals(source)) values.put(Event.projection(Query.group(group)), Bounds.ZERO);
        }
        for (Event event : before.events().keySet()) {
            Query query = event.query();
            if (query == null || query.synthetic() || query.origin() == null) continue;
            if (query.origin().site() != null || !Objects.equals(query.origin().inlineSource(), source)) {
                values.put(event, Bounds.ZERO);
            }
        }
        return new Vector(values, extra.items(), extra.children());
    }

    private Vector remove(Vector old, Item removed, Gate gate) {
        Map<Event, Bounds> retained = new LinkedHashMap<>(old.events());
        retained.replaceAll((event, bound) -> {
            if (event.persistent() || bound.upper() == 0) return bound;
            String signature = event.query() == null ? event.item() : event.query().signature();
            Item identity = queryIdentity(event);
            if (identity == null && signature == null)
                return new Bounds(0, bound.upper(), UnknownReason.UNSUPPORTED_EXECUTION);
            if ((identity == null ? signatureItems.get(signature) : identity) != removed) return bound;
            return gate.known() || gate.conditionRange() ? bound.multiply(gate.not())
                    : new Bounds(Math.max(0, bound.lower() - gate.chance()), bound.upper(),
                            UnknownReason.limitingCause(gate.reason(), bound.reason()));
        });
        return new Vector(retained, old.items(), old.children());
    }

    private static @Nullable Item queryIdentity(Event event) {
        return event.query() == null ? null : event.query().identity();
    }

    private Vector generated(LootProgram.Effect rule) {
        Vector extra = Vector.ZERO;
        var use = new TableUse(List.of(), false, Route.begin(rule.inlineSource()), null);
        for (ItemStack item : rule.items()) {
            Vector observed = stack(item, use, 0).scale(rule.itemChance());
            if (rule.operation() == Operation.APPEND_CANDIDATES || rule.operation() == Operation.REPLACE_CANDIDATES) {
                extra = extra.unionConservative(observed.map(bound -> bound.upper() == 0 ? Bounds.ZERO
                        : new Bounds(0, bound.upper(), rule.gate().reason() == UnknownReason.BOUNDED_TRIGGER
                                ? UnknownReason.BOUNDED_TRIGGER : UnknownReason.WORLD_FACT)));
            } else extra = extra.union(observed);
        }
        var indexed = new LinkedHashMap<Integer, List<LootProgram.IndexedDraw>>();
        for (var draw : rule.indexedDraws()) {
            indexed.computeIfAbsent(draw.randomIndex(), ignored -> new ArrayList<>()).add(draw);
        }
        for (var draws : indexed.values()) {
            int size = draws.getFirst().choices().size();
            Sum choices = new Sum();
            for (int index = 0; index < size; index++) {
                Vector branch = Vector.ZERO;
                for (var draw : draws) {
                    charge(1);
                    branch = branch.union(identityOutput(draw.choices().get(index), rule.inlineSource()));
                }
                choices.add(branch, 1);
            }
            extra = extra.union(choices.finish().map(bound -> bound.divide(size)));
        }
        for (var draw : rule.weightedDraws()) {
            Sum choices = new Sum();
            for (var choice : draw.choices()) {
                charge(1);
                Vector branch = Vector.ZERO;
                for (var stack : choice.items()) branch = branch.union(stack(stack, use, 0));
                for (Item item : choice.identityItems()) branch = branch.union(identityOutput(item, rule.inlineSource()));
                choices.add(branch, choice.weight());
            }
            Vector possible = choices.finish();
            extra = draw.fixed() ? extra.union(possible.map(bound -> bound.divide(draw.weight())))
                    : extra.unionConservative(possible.possible(UnknownReason.WORLD_FACT));
        }
        for (Item item : rule.identityItems()) {
            extra = extra.union(identityOutput(item, rule.inlineSource()));
        }
        for (Item item : rule.possibleItems()) {
            extra = extra.unionConservative(unknownSignatures(item, rule.inlineSource()));
        }
        for (var call : rule.draws()) {
            extra = extra.union(call(call, use));
        }
        if (rule.operation().openOutputs()) {
            Gate trigger = rule.gate();
            UnknownReason reason = !trigger.known() ? trigger.reason() : trigger.chance() < 1
                    ? UnknownReason.BOUNDED_TRIGGER : UnknownReason.UNSUPPORTED_EXECUTION;
            var unknown = Bounds.unknown(reason);
            extra = new Vector(extra.events(), unknown, extra.children());
        }
        return extra;
    }

    private Vector identityOutput(Item item, @Nullable String source) {
        var id = BuiltInRegistries.ITEM.getKey(item);
        if (identityItems.contains(id)) return observeOutput(item, LootResultSignature.plain(id).toStoredKey(), null, source);
        var exact = observe(Map.of(RAW, Bounds.ONE, NONEMPTY, Bounds.ONE), item, null, null, source);
        if (source != null && groups.contains(source)) exact = exact.with(Event.projection(Query.group(source)), Bounds.ONE);
        return exact.unionConservative(unknownSignatures(item, source));
    }

    private Vector unknownSignatures(Item item, @Nullable String source) {
        Set<LootResultSignature> signatures = new LinkedHashSet<>(known.apply(item));
        signatures.add(LootResultSignature.plain(BuiltInRegistries.ITEM.getKey(item)));
        Vector output = Vector.ZERO;
        for (var signature : signatures) {
            charge(1);
            output = output.union(observeOutput(item, signature.toStoredKey(), null, source));
        }
        return output.map(bound -> bound.upper() == 0 ? Bounds.ZERO : Bounds.unknown(UnknownReason.UNSUPPORTED_EXECUTION));
    }

    private Vector projectListReads(LootProgram program, Vector fallback) {
        Set<Query> goals = new LinkedHashSet<>(childQueries.values());
        goals.addAll(callQueries.values());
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
            Vector root = evaluateRoot(program);
            var additions = new IdentityHashMap<LootProgram.Effect, Vector>();
            var exact = projection.evaluate(query -> hits(root, query), effect -> query ->
                    generatedHits(effect, additions.computeIfAbsent(effect, this::generated), query), this::gate);
            projectionCauses = mergeCauses(projectionCauses, exact.causes());
            Map<Event, Bounds> values = new LinkedHashMap<>(fallback.events());
            exact.probabilities().forEach((query, bounds) -> {
                if (!query.equals(Query.NONE)) values.put(Event.forQuery(query), bounds);
            });
            return new Vector(values, fallback.items(), fallback.children());
        } catch (BudgetExceeded | LootListProjection.LimitExceeded exceeded) {
            return fallback;
        }
    }

    private static Bounds generatedHits(LootProgram.Effect effect, Vector extra, Query query) {
        if (!query.synthetic() && effect.operation().openOutputs() && !extra.events().containsKey(Event.forQuery(query))) {
            if (query.origin() != null && (query.origin().site() != null
                    || !Objects.equals(query.origin().inlineSource(), effect.inlineSource()))) return Bounds.ZERO;
            if (query.group() != null && !query.group().equals(effect.inlineSource())) return Bounds.ZERO;
        }
        return hits(extra, query);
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
        if (query.group() != null) groupObservations.computeIfAbsent(query.group(), ignored -> new LinkedHashSet<>()).add(event);
        if (query.raw()) rawObservations.add(event);
        if (query.entrance() != null) entranceObservations.computeIfAbsent(query.entrance().target(),
                ignored -> new LinkedHashSet<>()).add(event);
    }

    private static Bounds hits(Vector result, Query query) {
        if (query.equals(Query.NONE)) return Bounds.ZERO;
        return result.get(Event.forQuery(query));
    }

    private Vector evaluateRoot(LootProgram program) {
        return table(program.root(), new TableUse(List.of(), program.splitRoot(), Route.ROOT, null));
    }

    private Vector withFacts(LootProgram program, Supplier<Vector> calculate) {
        var pending = new LinkedHashSet<ConditionIdentity>();
        var visited = Collections.newSetFromMap(new IdentityHashMap<LootProgram.Table, Boolean>());
        collectFacts(program.root(), pending, visited);
        for (var modifier : program.modifiers()) {
            pending.addAll(modifier.outer().facts());
            for (var effect : modifier.paths()) {
                pending.addAll(effect.gate().facts());
                effect.draws().forEach(call -> collectFacts(call.table(), pending, visited));
            }
        }
        if (pending.isEmpty() || pending.size() > MAX_SHARED_FACTS) return calculate.get();
        var keys = List.copyOf(pending);
        Vector result = null;
        try {
            for (int mask = 0; mask < 1 << keys.size(); mask++) {
                var assignment = new LinkedHashMap<ConditionIdentity, Boolean>();
                for (int index = 0; index < keys.size(); index++) {
                    assignment.put(keys.get(index), (mask & 1 << index) != 0);
                }
                facts = assignment;
                var conditional = calculate.get();
                result = result == null ? conditional : result.envelope(conditional, UnknownReason.WORLD_FACT);
            }
            return Objects.requireNonNull(result);
        } finally {
            facts = Map.of();
        }
    }

    private static void collectFacts(LootProgram.Table table, Set<ConditionIdentity> names, Set<LootProgram.Table> visited) {
        if (!visited.add(table) || names.size() > MAX_SHARED_FACTS) return;
        table.functions().forEach(function -> names.addAll(function.gate().facts()));
        for (var pool : table.pools()) {
            names.addAll(pool.gate().facts());
            pool.functions().forEach(function -> names.addAll(function.gate().facts()));
            collectFacts(pool.entries(), names, visited);
        }
    }

    private static void collectFacts(List<LootProgram.Entry> entries, Set<ConditionIdentity> names,
                                     Set<LootProgram.Table> visited) {
        for (var entry : entries) {
            if (names.size() > MAX_SHARED_FACTS) return;
            names.addAll(entry.gate().facts());
            for (var ticket : entry.tickets()) {
                ticket.functions().forEach(function -> names.addAll(function.gate().facts()));
                if (ticket.child() != null) collectFacts(ticket.child().table(), names, visited);
            }
            collectFacts(entry.children(), names, visited);
        }
    }

    private Gate gate(Gate gate) {
        return facts.isEmpty() ? gate : gate.resolve(facts);
    }

    private Vector table(LootProgram.Table table, TableUse use) {
        if (!nativeEvents.isEmpty()) return evaluateTable(table, use);
        var query = new ObservationQuery(use, requestedObservations, collectSignatureItems, factReads(table, use));
        Observation cached = observations.get(table, query);
        CompoundTag durable = null;
        if (cached == null) {
            long started = System.nanoTime();
            try {
                durable = observationKey(table, query);
            } catch (RuntimeException exception) {
                Constants.LOG.debug("{}Could not encode loot observation query", Constants.LOG_TAG, exception);
            }
            if (durable == null) observations.encodingFailures++;
            cached = observations.restore(durable);
            observations.lookupNanos += System.nanoTime() - started;
            if (cached != null) observations.put(table, query, cached);
        }
        if (cached != null) {
            var outputs = cached.outputs();
            outputs.signatures.forEach(discovered);
            outputs.items.forEach(signatureItems::putIfAbsent);
            if (observing != null) observing.add(outputs);
            return cached.result();
        }
        var caller = observing;
        var outputs = new ObservedOutputs();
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
        if (caller != null) caller.add(outputs);
        if (!workLimitReached && weightLimits == previousLimits) {
            var observed = new Observation(result, outputs);
            observations.put(table, query, observed);
            observations.stage(durable, observed);
        }
        return result;
    }

    private @Nullable CompoundTag observationKey(LootProgram.Table table, ObservationQuery query) {
        var address = table.address();
        var inputs = observations.inputs.table(table);
        if (address == null || inputs == null) return null;

        var name = new CompoundTag();
        name.putString("table", address.table().toString());
        var use = query.use();
        boolean split = use.split() || use.probes().stream().anyMatch(EntranceProbe::split);
        name.put("route", observingRoute(use.route()));
        name.putBoolean("split", use.split());
        name.putBoolean("collect_signature_items", query.collectSignatureItems());
        name.put("observations", queryEvents(query.events()));
        if (query.events().stream().anyMatch(LootProgramEvaluator::needsCallPath)) {
            name.put("path", LootObservationCodec.encodePath(use.path()));
        }
        if (!use.probes().isEmpty()) {
            var probes = new ListTag();
            for (var probe : use.probes()) {
                var value = new CompoundTag();
                value.putInt("outer_functions", probe.outerFunctions());
                value.putBoolean("split", probe.split());
                value.put("observations", queryEvents(probe.observations()));
                probes.add(value);
            }
            name.put("probes", probes);
        }

        var additional = new LootObservationInputs.Reads();
        additional.items.addAll(inputs.items());
        var outer = LootObservationInputs.functions(use.functions(), additional);
        if (!additional.complete) return null;
        var captured = observations.inputs.readValues(table, split);
        if (captured == ReadValues.EMPTY) return null;
        additional.components.addAll(inputs.components());
        var combined = new LinkedHashMap<>(captured.values());
        if (!observations.inputs.appendAdditional(combined, additional, split)) return null;
        if (!outer.isEmpty()) combined.put(OUTER_FUNCTIONS, outer);
        if (!query.factReads().isEmpty()) {
            var values = new CompoundTag();
            query.factReads().forEach((identity, selected) ->
                    values.putBoolean((identity.semantic() ? "semantic:" : "opaque:") + identity.key(), selected));
            combined.put(SHARED_FACTS, values);
        }
        appendRouteReads(table, use.route(), combined);
        return LootObservationData.key(name, LootObservationCodec.reads(new ReadValues(combined)));
    }

    private Map<ConditionIdentity, Boolean> factReads(LootProgram.Table table, TableUse use) {
        if (facts.isEmpty()) return Map.of();
        var names = new LinkedHashSet<ConditionIdentity>();
        collectFacts(table, names, Collections.newSetFromMap(new IdentityHashMap<>()));
        use.functions().forEach(function -> names.addAll(function.gate().facts()));
        var reads = new LinkedHashMap<ConditionIdentity, Boolean>();
        for (var name : names) reads.put(name, Boolean.TRUE.equals(facts.get(name)));
        return Map.copyOf(reads);
    }

    private static boolean needsCallPath(Event event) {
        var query = event.query();
        return query != null && query.entrance() != null && !query.entrance().paths().isEmpty();
    }

    private void appendRouteReads(LootProgram.Table table, Route<LootCallSite> parent, Map<ReadKey, Tag> dependencies) {
        var reads = new ListTag();
        appendRouteReads(table, parent, reads, new IdentityHashMap<>());
        if (!reads.isEmpty()) dependencies.put(CALL_ROUTES, reads);
    }

    private void appendRouteReads(LootProgram.Table table, Route<LootCallSite> parent, ListTag reads,
                                  Map<LootProgram.Table, Set<Route<LootCallSite>>> visited) {
        if (!parent.open() || !visited.computeIfAbsent(table, ignored -> new LinkedHashSet<>()).add(parent)) return;
        for (var pool : table.pools()) {
            if (pool.gate().chance() == 0) continue;
            appendRouteReads(pool.entries(), parent, reads, visited);
        }
    }

    private void appendRouteReads(List<LootProgram.Entry> entries, Route<LootCallSite> parent, ListTag reads,
                                  Map<LootProgram.Table, Set<Route<LootCallSite>>> visited) {
        for (var entry : entries) {
            if (entry.gate().chance() == 0) continue;
            for (var ticket : entry.tickets()) {
                var call = ticket.child();
                if (call == null) continue;
                var site = call.site();
                var route = site == null ? parent : catalogView.follow(parent, site);
                if (site != null) {
                    var resolved = observingRoute(route);
                    resolved.put("site", LootObservationInputs.site(site));
                    reads.add(resolved);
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
        return value;
    }

    private static ListTag queryEvents(Iterable<Event> events) {
        var values = new ArrayList<Query>();
        for (Event event : events) values.add(event.query());
        return LootObservationCodec.orderedQueries(values);
    }

    private Vector evaluateTable(LootProgram.Table table, TableUse use) {
        Vector result = Vector.ZERO;
        var outer = join(table.functions(), use.functions());
        for (var pool : table.pools()) {
            var gate = gate(pool.gate());
            if (gate.chance() == 0) continue;
            var current = use.withFunctions(join(pool.functions(), outer));
            Vector perRoll;
            try {
                charge(1);
                perRoll = pool(pool, current);
            } catch (WeightWorkLimit exceeded) {
                weightLimits++;
                perRoll = Vector.opaque(UnknownReason.BUDGET_EXHAUSTED);
            } catch (BudgetExceeded exceeded) {
                perRoll = Vector.opaque(UnknownReason.BUDGET_EXHAUSTED);
            }
            Vector repeated = perRoll.map(value -> value.repeat(pool.rolls()));
            if (pool.opaque()) repeated = repeated.possible(UnknownReason.UNSUPPORTED_EXECUTION);
            Vector gated = repeated.gate(gate);
            result = gate.known() || gate.conditionRange()
                    ? result.union(gated) : result.unionConservative(gated);
        }
        return result;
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

    private static void collectRanges(LootProgram.Entry entry, Map<LootProgram.Entry, Integer> bounded) {
        if (entry.gate().conditionRange()) bounded.computeIfAbsent(entry, ignored -> bounded.size());
        entry.children().forEach(child -> collectRanges(child, bounded));
    }

    private static LootProgram.Entry bindRanges(LootProgram.Entry entry, Map<LootProgram.Entry, Integer> bounded, int mask) {
        Integer index = bounded.get(entry);
        Gate gate = entry.gate();
        if (index != null) gate = Gate.probability((mask & 1 << index) == 0 ? gate.lower() : gate.chance());
        return new LootProgram.Entry(gate, entry.mode(),
                entry.children().stream().map(child -> bindRanges(child, bounded, mask)).toList(), entry.tickets());
    }

    private Vector poolAt(LootProgram.Pool pool, TableUse use) {
        if (pool.opaque() && pool.entries().isEmpty()) return Vector.opaque(UnknownReason.UNSUPPORTED_EXECUTION);
        List<Expansion> groups = new ArrayList<>();
        var weightWork = new WeightWork();
        UnknownReason reason = null;
        boolean fixed = true;
        for (var entry : pool.entries()) {
            Expansion group = expand(entry, use, weightWork);
            groups.add(group);
            if (group.reason() != null) reason = group.reason();
            fixed &= group.branches().size() == 1;
        }
        if (reason != null) {
            Sum possible = new Sum();
            for (Expansion group : groups) for (Branch branch : group.branches()) possible.add(branch.hits(), 1);
            return possible.finish().possible(reason);
        }
        if (fixed) {
            long total = 0;
            Sum hits = new Sum();
            for (Expansion group : groups) {
                Branch branch = group.branches().getFirst();
                total += branch.state().weight();
                hits.add(branch.hits(), 1);
            }
            return total == 0 ? Vector.ZERO : hits.finish().scale(1.0 / total);
        }
        Vector certainHits = equalCertainHits(groups, weightWork);
        if (certainHits != null) return certainHits;

        return weightedPool(groups, weightWork);
    }

    // 一次抽取只选择一个候选。分母的递推只需要总权重，产出观测在算出分支的选择质量后合入。
    private Vector weightedPool(List<Expansion> groups, WeightWork weightWork) {
        List<Map<Long, Double>> prefixes = new ArrayList<>(groups.size() + 1);
        Map<Long, Double> weights = Map.of(0L, 1.0);
        prefixes.add(weights);
        for (Expansion group : groups) {
            Map<Long, Double> next = new LinkedHashMap<>();
            long minimum = Long.MAX_VALUE;
            long maximum = 0;
            for (var state : weights.entrySet()) {
                for (Branch branch : group.branches()) {
                    if (branch.chance() == 0) continue;
                    weightWork.charge(1);
                    long weight = state.getKey() + branch.state().weight();
                    next.merge(weight, state.getValue() * branch.chance(), Double::sum);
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

        Map<Long, Double> reciprocal = new LinkedHashMap<>();
        for (long weight : weights.keySet()) {
            reciprocal.put(weight, weight == 0 ? 0.0 : 1.0 / weight);
        }
        // 回代每个前缀状态在剩余候选下的期望倒数，前缀质量用于同一分支的全部产出观测。
        Sum hits = new Sum();
        for (int group = groups.size() - 1; group >= 0; group--) {
            List<Branch> branches = groups.get(group).branches();
            double[] factors = new double[branches.size()];
            Map<Long, Double> previous = new LinkedHashMap<>();
            for (var state : prefixes.get(group).entrySet()) {
                double expected = 0;
                for (int index = 0; index < branches.size(); index++) {
                    Branch branch = branches.get(index);
                    if (branch.chance() == 0) continue;
                    weightWork.charge(1);
                    double inverseWeight = reciprocal.get(state.getKey() + branch.state().weight());
                    expected += inverseWeight * branch.chance();
                    factors[index] += state.getValue() * inverseWeight;
                }
                previous.put(state.getKey(), expected);
            }
            for (int index = 0; index < branches.size(); index++) {
                Vector observed = branches.get(index).hits();
                weightWork.charge(observed.size());
                hits.add(observed, factors[index]);
            }
            reciprocal = previous;
        }
        return hits.finish();
    }

    private @Nullable Vector equalCertainHits(List<Expansion> groups, WeightWork weightWork) {
        Vector outcome = null;
        double nonempty = 0;
        for (Expansion group : groups) {
            double available = 0;
            for (Branch branch : group.branches()) {
                if (branch.chance() == 0 || branch.state().weight() == 0) continue;
                Vector hits = branch.hits();
                weightWork.charge(hits.size() + 1);
                double mass = branch.chance() * branch.state().weight();
                Bounds certain = new Bounds(mass, mass, null);
                if (!hits.items().equals(Bounds.ZERO) || !hits.children().equals(Bounds.ZERO)
                        || hits.events().values().stream().anyMatch(value -> !value.equals(certain))) return null;
                if (outcome == null) {
                    Map<Event, Bounds> present = new LinkedHashMap<>();
                    hits.events().keySet().forEach(event -> present.put(event, Bounds.ONE));
                    outcome = new Vector(present, Bounds.ZERO, Bounds.ZERO);
                } else if (!outcome.events().keySet().equals(hits.events().keySet())) return null;
                available += branch.chance();
            }
            nonempty = LootProbabilityMath.union(nonempty, available);
        }
        // 所有可选分支命中同一组观测，只有候选池为空会改变这些概率。
        return outcome == null ? Vector.ZERO : outcome.scale(nonempty);
    }

    private Expansion expand(LootProgram.Entry entry, TableUse use, WeightWork weightWork) {
        charge(1);
        Gate gate = gate(entry.gate());
        if (gate.chance() == 0) return new Expansion(List.of(Branch.FAILED), null);
        UnknownReason reason = gate.reason();
        List<Branch> inner;
        switch (entry.mode()) {
            case OPAQUE -> {
                return new Expansion(List.of(Branch.FAILED, new Branch(new State(1, true), 1,
                        Vector.opaque(UnknownReason.UNSUPPORTED_EXECUTION))), UnknownReason.UNSUPPORTED_EXECUTION);
            }
            case LEAF -> {
                long weight = 0;
                Sum hits = new Sum();
                for (var ticket : entry.tickets()) {
                    charge(1);
                    TableUse applied = use.withFunctions(join(ticket.functions(), use.functions()));
                    Vector vector = Vector.ZERO;
                    if (ticket.child() != null) vector = call(ticket.child(), applied);
                    for (ItemStack item : ticket.items()) {
                        vector = vector.union(stack(item, applied, 0));
                    }
                    hits.add(vector, ticket.weight());
                    weight += ticket.weight();
                }
                inner = List.of(new Branch(new State(weight, true), 1, hits.finish()));
            }
            default -> {
                var composite = composite(entry, use, weightWork);
                inner = composite.branches();
                if (reason == null) reason = composite.reason();
            }
        }
        if (gate.equals(Gate.ALWAYS)) return new Expansion(inner, reason);
        List<Branch> branches = new ArrayList<>();
        // 未知门槛的两条边只用于计算可能产物，权重质量使用已知门槛的结果。
        double chance = gate.known() ? gate.chance() : 1;
        branches.add(Branch.FAILED.scale(gate.known() ? 1 - chance : 1));
        for (Branch branch : inner) branches.add(branch.scale(chance));
        return new Expansion(branches, reason);
    }

    private Expansion composite(LootProgram.Entry entry, TableUse use, WeightWork weightWork) {
        LootExpansion mode = entry.mode();
        List<Branch> branches = List.of(mode == LootExpansion.ALTERNATIVES ? Branch.FAILED : Branch.PASSED);
        UnknownReason reason = null;
        for (var child : entry.children()) {
            Map<State, Mass> next = new LinkedHashMap<>();
            Expansion childBranches = null;
            for (Branch branch : branches) {
                State state = branch.state();
                if (!mode.continuesAfter(state.success())) {
                    weightWork.charge(branch.hits().size() + 1);
                    var mass = next.computeIfAbsent(state, ignored -> new Mass());
                    mass.chance += branch.chance();
                    mass.hits.add(branch.hits(), 1);
                    continue;
                }
                if (childBranches == null) childBranches = expand(child, use, weightWork);
                if (childBranches.reason() != null) reason = childBranches.reason();
                for (Branch outcome : childBranches.branches()) {
                    weightWork.charge(branch.hits().size() + outcome.hits().size() + 1);
                    var combined = new State(state.weight() + outcome.state().weight(), outcome.state().success());
                    accumulate(next.computeIfAbsent(combined, ignored -> new Mass()), branch.chance(), branch.hits(), outcome);
                }
            }
            branches = next.entrySet().stream().map(value -> new Branch(value.getKey(), value.getValue().chance,
                    value.getValue().hits.finish())).toList();
        }
        if (mode == LootExpansion.GROUP) branches = branches.stream().map(branch -> new Branch(new State(branch.state().weight(), true),
                branch.chance(), branch.hits())).toList();
        return new Expansion(branches, reason);
    }

    private static void accumulate(Mass result, double first, Vector before, Branch second) {
        result.chance += first * second.chance();
        result.hits.add(before, second.chance());
        result.hits.add(second.hits(), first);
    }

    private Vector call(LootProgram.Call call, TableUse use) {
        LootCallSite site = call.site();
        var route = this.catalogView.follow(use.route(), site);
        boolean entry = use.route().open() && route.child() != null;
        var path = site == null ? use.path() : join(use.path(), List.of(site));
        var probes = use.probes();
        if (site != null) {
            List<Event> observed = entranceObservations.getOrDefault(call.id(), Set.of()).stream()
                    .filter(event -> Objects.requireNonNull(event.query().entrance()).matches(path, entry ? route.child() : null))
                    .toList();
            if (!observed.isEmpty()) probes = join(List.of(new EntranceProbe(use.functions().size(), call.split(), observed)), probes);
        }
        if (!nativeEvents.isEmpty()) {
            var checkpoints = site == null ? use.checkpoints() : join(List.of(
                    new Checkpoint(use.functions().size(), path, true, call.split())), use.checkpoints());
            return table(call.table(), new TableUse(use.functions(), use.split() || call.split(), route, probes,
                    path, checkpoints));
        }
        Vector result = table(call.table(), new TableUse(use.functions(), use.split() || call.split(), route, probes,
                path, List.of()));
        if (!entry) return result;
        Vector atEntry = table(call.table(), new TableUse(List.of(), call.split(), route, null));
        Bounds nonempty = atEntry.get(NONEMPTY);
        var events = new LinkedHashMap<>(result.events());
        events.put(new Event(null, call.id(), false), nonempty);
        events.put(Event.projection(Query.entrance(call.id(), call.site())), nonempty);
        return new Vector(events, result.items(), result.children());
    }

    private Vector stack(ItemStack stack, TableUse use, int index) {
        return stack(stack, use, index, Map.of(), use.checkpoints());
    }

    private Vector stack(ItemStack stack, TableUse use, int index, Map<DataComponentType<?>, UnknownReason> unknown,
                         List<Checkpoint> checkpoints) {
        charge(1);
        var functions = use.functions();
        int remaining = functions.size() - index;
        for (var checkpoint : checkpoints) {
            if (remaining == checkpoint.remaining()) nativeDiscovery(stack, unknown, use);
        }
        var output = stackAfterCheckpoint(stack, use, index, unknown, checkpoints);
        if (nativeEvents.isEmpty()) return output;
        for (var checkpoint : checkpoints) {
            if (remaining == checkpoint.remaining()) {
                var before = checkpointEvents(stack, unknown, use, checkpoint.path(), checkpoint.child(), checkpoint.split());
                // 在同一个栈分支内，先发生的回调和后续输出共享该栈的随机结果。
                output = output.combine(before, Bounds::conservativeUnion);
            }
        }
        return output;
    }

    @SuppressWarnings("deprecation")
    private Vector stackAfterCheckpoint(ItemStack stack, TableUse use, int index,
                                        Map<DataComponentType<?>, UnknownReason> unknown, List<Checkpoint> checkpoints) {
        var functions = use.functions();
        var source = use.route().child();
        var matching = use.probes().stream().filter(probe -> index == functions.size() - probe.outerFunctions()).toList();
        if (!matching.isEmpty()) {
            var later = use.probes().stream().filter(probe -> index != functions.size() - probe.outerFunctions()).toList();
            var withoutProbe = new TableUse(functions, use.split(), use.route(), later, use.path(), checkpoints);
            var output = stackAfterCheckpoint(stack, withoutProbe, index, unknown, checkpoints);
            if (stack.isEmpty()) return output;
            var events = new LinkedHashMap<>(output.events());
            for (var probe : matching) {
                if (probe.split() && !enabled.test(stack)) continue;
                charge(probe.observations().size());
                for (var event : probe.observations()) events.put(event, Bounds.ONE);
            }
            return new Vector(events, output.items(), output.children());
        }
        if (index == functions.size()) return stackOutput(stack, use, unknown);

        var function = functions.get(index);
        var gate = gate(function.gate());
        if (gate.chance() == 0) return stack(stack, use, index + 1, unknown, checkpoints);
        var missed = gate.equals(Gate.ALWAYS) ? Vector.ZERO : stack(stack, use, index + 1, unknown, checkpoints);
        List<LootProgram.Outcome> outcomes;
        var reason = function.uncertainty();
        try {
            outcomes = function.outcomes(stack);
        } catch (LootProgramCompiler.UnsupportedRule unsupported) {
            outcomes = List.of();
            reason = UnknownReason.UNSUPPORTED_EXECUTION;
        }
        Vector hit;
        if (outcomes.isEmpty()) {
            if (reason == null) reason = UnknownReason.UNSUPPORTED_EXECUTION;
            var writes = function.effect().writes();
            if (!writes.isEmpty()) {
                // 有界组件效果保留当前物品、计数和其他组件。
                hit = stack(stack, use, index + 1, updateUnknown(unknown, function, reason), checkpoints);
            } else if (function.uncertainReplacement() == Items.AIR) {
                var empty = LootProgram.copyForFunction(stack);
                empty.setCount(0);
                hit = stack(empty, use, index + 1, unknown, checkpoints)
                        .envelope(stack(stack, use, index + 1, unknown, checkpoints), reason);
            } else {
                hit = opaqueStack(use, index, reason);
            }
        } else {
            var states = new LinkedHashMap<StackState, WeightedStack>();
            for (var outcome : outcomes) {
                var transformed = outcome.transform().apply(LootProgram.copyForFunction(stack));
                var affected = reason == UnknownReason.ENCHANTMENT_LEVELS && !outcome.approximate() ? null : reason;
                var nextUnknown = updateUnknown(unknown, function, affected);
                var key = new StackState(transformed.item, transformed.getCount(), transformed.components.asPatch(), nextUnknown);
                states.compute(key, (ignored, previous) -> new WeightedStack(transformed,
                        outcome.chance() + (previous == null ? 0 : previous.mass())));
            }
            Sum result = new Sum();
            for (var state : states.entrySet()) {
                var weighted = state.getValue();
                result.add(stack(weighted.stack(), use, index + 1, state.getKey().unknown(), checkpoints), weighted.mass());
            }
            hit = result.finish();
        }
        if (gate.conditionRange()) return missed.combine(hit, (before, after) -> before.mix(after, gate));
        if (!gate.known()) return missed.envelope(hit, gate.reason());
        return missed.scale(1 - gate.chance()).plus(hit.scale(gate.chance()));
    }

    private Vector opaqueStack(TableUse use, int index, UnknownReason reason) {
        var values = new LinkedHashMap<Event, Bounds>();
        values.put(RAW, use.split() ? Bounds.unknown(reason) : Bounds.ONE);
        for (var probe : use.probes()) {
            if (probe.outerFunctions() >= use.functions().size() - index) continue;
            for (var event : probe.observations()) values.put(event, Bounds.unknown(reason));
        }
        for (var event : nativeEvents) {
            for (var atom : event.atoms()) {
                for (var checkpoint : use.checkpoints()) {
                    if (checkpoint.remaining() >= use.functions().size() - index
                            || !checkpoint.path().equals(atom.path()) || atom.stage() != Stage.RAW_CALLBACK) continue;
                    var target = atom.target();
                    if (target.acceptsEmpty() && target.item() == null && target.signature() == null
                            && (target.group() == null || target.group().equals(use.route().inlineSource()))
                            && (target.source() == null || use.path().contains(target.source()))) {
                        values.put(event, Bounds.ONE);
                    }
                }
            }
        }
        return new Vector(values, Bounds.unknown(reason), Bounds.ZERO);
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
        LootResultSignature signature = provenSignature(stack, unknown);
        if (signature != null) {
            discovered.accept(signature);
            if (observing != null) observing.signatures.add(signature);
            return observeOutput(stack.getItem(), signature.toStoredKey(), source, group);
        }

        var values = new LinkedHashMap<>(observe(Map.of(RAW, Bounds.ONE, NONEMPTY, Bounds.ONE), stack.getItem(),
                null, source, group).events());
        if (group != null && groups.contains(group)) values.put(Event.projection(Query.group(group)), Bounds.ONE);
        var unresolved = Bounds.unknown(uncertainty(unknown));
        for (var candidate : known.apply(stack.getItem())) {
            if (!LootResultMatcher.couldMatch(stack, candidate, unknown.keySet())) continue;
            String key = candidate.toStoredKey();
            rememberItem(key, stack.getItem());
            values.put(new Event(key, null, false), unresolved);
            values.put(Event.projection(Query.signature(key, new Origin(source, group))), unresolved);
            var additional = signatureObservations.get(key);
            if (additional == null) continue;
            for (var event : additional) {
                if (event.query().matches(stack.getItem(), key, source, group, false)) values.putIfAbsent(event, unresolved);
            }
        }
        return new Vector(values, Bounds.ZERO, Bounds.ZERO);
    }

    private @Nullable LootResultSignature provenSignature(ItemStack stack, Map<DataComponentType<?>, UnknownReason> unknown) {
        if (unknown.isEmpty()) return classify.apply(stack);
        var itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        var result = classify.apply(stack);
        if (identityItems.contains(itemId)) return LootResultSignature.plain(itemId);
        boolean competingExact = known.apply(stack.getItem()).stream().anyMatch(candidate ->
                candidate.type() == LootResultSignature.SignatureType.COMPONENT_EXACT
                        && LootResultMatcher.couldMatch(stack, candidate, unknown.keySet()));
        if (competingExact || result.type() == LootResultSignature.SignatureType.COMPONENT_EXACT) return null;
        if (unknown.containsKey(DataComponents.ENCHANTMENTS) || unknown.containsKey(DataComponents.STORED_ENCHANTMENTS)) {
            boolean enchanted = LootResultSignature.isActuallyEnchanted(stack)
                    && unknown.entrySet().stream().filter(entry -> entry.getKey() == DataComponents.ENCHANTMENTS
                            || entry.getKey() == DataComponents.STORED_ENCHANTMENTS)
                    .allMatch(entry -> entry.getValue() == UnknownReason.ENCHANTMENT_LEVELS);
            if (!enchanted) return null;
        }
        return result;
    }

    private static UnknownReason uncertainty(Map<DataComponentType<?>, UnknownReason> unknown) {
        return unknown.values().stream().reduce(UnknownReason::limitingCause).orElse(UnknownReason.UNSUPPORTED_EXECUTION);
    }

    private void nativeDiscovery(ItemStack stack, Map<DataComponentType<?>, UnknownReason> unknown, TableUse use) {
        if (stack.isEmpty()) return;
        var source = new Source(use.path(), use.route().inlineSource());
        nativeItems.computeIfAbsent(BuiltInRegistries.ITEM.getKey(stack.getItem()), ignored -> new LinkedHashSet<>()).add(source);
        var signature = provenSignature(stack, unknown);
        if (signature != null) nativeSignatures.computeIfAbsent(signature, ignored -> new LinkedHashSet<>()).add(source);
    }

    private Vector checkpointEvents(ItemStack stack, Map<DataComponentType<?>, UnknownReason> unknown, TableUse use,
                                    List<LootCallSite> path, boolean child, boolean split) {
        var values = new LinkedHashMap<Event, Bounds>();
        var signature = stack.isEmpty() ? null : provenSignature(stack, unknown);
        for (var event : nativeEvents) {
            for (var atom : event.atoms()) {
                if (!atom.path().equals(path) || atom.stage() == Stage.FINAL_LIST
                        || child && atom.stage() == Stage.NATIVE_LIST) continue;
                if (atom.stage() != Stage.RAW_CALLBACK && split && !enabled.test(stack)) continue;
                Bounds hit = test(atom.target(), stack, signature, unknown, use);
                if (hit.upper() == 0) continue;
                values.merge(event, hit, Bounds::conservativeUnion);
                if (hit.reason() != null) {
                    var causes = nativeCauses.computeIfAbsent(atom, ignored -> new LinkedHashSet<>());
                    unknown.forEach((component, reason) ->
                            causes.add(new LootObservation.Cause(reason, atom.stage(), path, component.toString())));
                }
            }
        }
        return new Vector(values, Bounds.ZERO, Bounds.ZERO);
    }

    private static Bounds test(Target target, ItemStack stack, @Nullable LootResultSignature signature,
                               Map<DataComponentType<?>, UnknownReason> unknown, TableUse use) {
        if (target.source() != null && !use.path().contains(target.source())) return Bounds.ZERO;
        if (target.group() != null && !target.group().equals(use.route().inlineSource())) return Bounds.ZERO;
        if (stack.isEmpty()) return target.acceptsEmpty() && target.item() == null && target.signature() == null
                ? Bounds.ONE : Bounds.ZERO;
        if (target.item() != null && !target.item().equals(BuiltInRegistries.ITEM.getKey(stack.getItem()))) return Bounds.ZERO;
        if (target.signature() == null || target.signature().equals(signature)) return Bounds.ONE;
        if (signature != null || !LootResultMatcher.couldMatch(stack, target.signature(), unknown.keySet())) return Bounds.ZERO;
        return Bounds.unknown(uncertainty(unknown));
    }

    private record WeightedStack(ItemStack stack, double mass) {}
    private record StackState(@Nullable Item item, int count, DataComponentPatch patch,
                              Map<DataComponentType<?>, UnknownReason> unknown) {}

    private void charge(int amount) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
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

    record Result(Vector values, Vector baseline, Map<ResourceLocation, Vector> restored,
                  Map<ResourceLocation, Query> childQueries, Map<List<LootCallSite>, Query> callQueries,
                  Map<Query, Set<LootObservation.Cause>> targetCauses) {
        Result(Vector values, Vector baseline, Map<ResourceLocation, Vector> restored) {
            this(values, baseline, restored, Map.of(), Map.of(), Map.of());
        }
        static Result unsupported(UnknownReason reason) {
            Vector unknown = Vector.opaque(reason);
            return new Result(unknown, unknown, Map.of());
        }

        Result across(Result other) {
            Map<ResourceLocation, Vector> combined = new LinkedHashMap<>();
            restored.forEach((id, value) -> combined.put(id,
                    value.combine(other.restored.getOrDefault(id, other.baseline), Bounds::across)));
            other.restored.forEach((id, value) -> combined.computeIfAbsent(id,
                    missing -> baseline.combine(value, Bounds::across)));
            var children = new LinkedHashMap<>(childQueries);
            children.putAll(other.childQueries);
            var calls = new LinkedHashMap<>(callQueries);
            calls.putAll(other.callQueries);
            return new Result(values.combine(other.values, Bounds::across),
                    baseline.combine(other.baseline, Bounds::across), combined, children, calls,
                    mergeCauses(targetCauses, other.targetCauses));
        }

        Probability.Evidence item(String key, boolean all) { return evidence(new Event(key, null, false), all); }
        Probability.Evidence child(ResourceLocation id, boolean all) {
            return evidence(Event.forQuery(childQueries.getOrDefault(id, Query.entrance(id, null))), all);
        }

        Probability.Evidence call(List<LootCallSite> path, boolean all) {
            Query query = callQueries.get(path);
            return query == null ? new Probability.Unknown(UnknownReason.UNSUPPORTED_EXECUTION)
                    : evidence(Event.forQuery(query), all);
        }

        Probability.Evidence itemIdentity(ResourceLocation item, boolean all) {
            return evidence(Event.forQuery(Query.identity(BuiltInRegistries.ITEM.get(item), null)), all);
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
            var reason = values.get(Event.forQuery(query)).reason();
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
        Probability.Evidence group(String source, boolean all) { return evidence(Event.projection(Query.group(source)), all); }
        boolean possibleItem(String key) { return values.get(new Event(key, null, false)).upper() > 0; }
        boolean unlisted() { return values.items().upper() > 0; }

        private Probability.Evidence evidence(Event event, boolean all) {
            var actual = values.get(event);
            var evidence = actual.evidence(all);
            if (evidence instanceof Probability.Exact || evidence instanceof Probability.Interval
                    || restored.isEmpty() || event.persistent()) {
                return evidence;
            }

            Bounds reference = baseline.get(event);
            var referenceEvidence = reference.evidence(all);
            double lower = referenceEvidence.lowerBound();
            double upper = referenceEvidence.upperBound();
            if (upper > 0 && (upper < LootProbabilityMath.clamp(actual.upper())
                    || lower > LootProbabilityMath.clamp(actual.lower()))) {
                var excluded = restored.entrySet().stream().filter(entry -> {
                    var counterfactual = entry.getValue().get(event);
                    return counterfactual.lower() != reference.lower() || counterfactual.upper() != reference.upper();
                }).map(Map.Entry::getKey).toList();
                if (!excluded.isEmpty()) {
                    var referenceReason = referenceEvidence instanceof Probability.Interval interval ? interval.reason() : null;
                    return new Probability.Baseline(lower, upper, actual.evidenceReason(), referenceReason, excluded);
                }
            }
            return evidence;
        }

        Map<String, Set<Origin>> survivingOrigins() {
            Map<String, Set<Origin>> origins = new LinkedHashMap<>();
            values.events().forEach((event, probability) -> {
                Query query = event.query();
                if (query != null && query.signature() != null && query.origin() != null && probability.lower() > 0) {
                    origins.computeIfAbsent(query.signature(), ignored -> new LinkedHashSet<>()).add(query.origin());
                }
            });
            return origins;
        }

        Map<ResourceLocation, Set<Origin>> survivingItemOrigins() {
            Map<ResourceLocation, Set<Origin>> origins = new LinkedHashMap<>();
            values.events().forEach((event, probability) -> {
                Query query = event.query();
                if (query != null && query.identity() != null && query.origin() != null && probability.lower() > 0) {
                    var id = BuiltInRegistries.ITEM.getKey(query.identity());
                    origins.computeIfAbsent(id, ignored -> new LinkedHashSet<>()).add(query.origin());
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
        return group != null && groups.contains(group) ? result.with(Event.projection(Query.group(group)), Bounds.ONE) : result;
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

    record Event(String item, ResourceLocation child, boolean raw, Query query, Set<Atom> atoms) {
        Event(String item, ResourceLocation child, boolean raw, Query query) { this(item, child, raw, query, Set.of()); }
        Event(String item, ResourceLocation child, boolean raw) { this(item, child, raw, null); }

        static Event rawObservation(Set<Atom> atoms) { return new Event(null, null, false, null, atoms); }

        static Event projection(Query query) { return new Event(null, null, false, query); }

        static Event forQuery(Query query) {
            if (query.synthetic() || query.identity() != null || query.origin() != null || query.group() != null) return projection(query);
            if (query.entrance() != null) return query.entrance().site() == null && query.entrance().paths().isEmpty()
                    ? new Event(null, query.entrance().target(), false) : projection(query);
            return query.raw() ? RAW : new Event(query.signature(), null, false);
        }

        boolean persistent() {
            return child != null || query != null && query.entrance() != null && !query.synthetic();
        }
    }
    private record EntranceProbe(int outerFunctions, boolean split, List<Event> observations) {}

    private record Checkpoint(int remaining, List<LootCallSite> path, boolean child, boolean split) {}

    private record TableUse(List<LootProgram.Function> functions, boolean split, Route<LootCallSite> route,
                            List<EntranceProbe> probes, List<LootCallSite> path, List<Checkpoint> checkpoints) {
        TableUse(List<LootProgram.Function> functions, boolean split, Route<LootCallSite> route, @Nullable EntranceProbe probe) {
            this(functions, split, route, probe == null ? List.of() : List.of(probe), List.of(), List.of());
        }

        TableUse withFunctions(List<LootProgram.Function> applied) {
            return new TableUse(applied, split, route, probes, path, checkpoints);
        }
    }
    private record State(long weight, boolean success) {}
    private record Expansion(List<Branch> branches, UnknownReason reason) {}
    private record Branch(State state, double chance, Vector hits) {
        static final Branch FAILED = new Branch(new State(0, false), 1, Vector.ZERO);
        static final Branch PASSED = new Branch(new State(0, true), 1, Vector.ZERO);

        Branch scale(double factor) { return new Branch(state, chance * factor, hits.scale(factor)); }
    }

    private static final class Mass {
        double chance;
        final Sum hits;

        Mass() { this(0, new Sum()); }
        Mass(double chance, Sum hits) { this.chance = chance; this.hits = hits; }
    }

    private record Vector(Map<Event, Bounds> events, Bounds items, Bounds children) {
        static final Vector ZERO = new Vector(Map.of(), Bounds.ZERO, Bounds.ZERO);

        static Vector opaque(UnknownReason reason) {
            Bounds unknown = Bounds.unknown(reason);
            return new Vector(Map.of(), unknown, unknown);
        }

        Bounds get(Event key) { return events.getOrDefault(key, key.persistent() ? children : items); }
        int size() { return events.size(); }

        Vector with(Event event, Bounds value) {
            Map<Event, Bounds> copy = new LinkedHashMap<>(events);
            copy.put(event, value);
            return new Vector(copy, items, children);
        }

        Vector map(Function<Bounds, Bounds> transform) {
            Map<Event, Bounds> copy = new LinkedHashMap<>();
            events.forEach((event, bound) -> copy.put(event, transform.apply(bound)));
            return new Vector(copy, transform.apply(items), transform.apply(children));
        }

        Vector combine(Vector other, BinaryOperator<Bounds> op) {
            Map<Event, Bounds> copy = new LinkedHashMap<>();
            events.forEach((key, value) -> copy.put(key, op.apply(value, other.get(key))));
            other.events.forEach((key, value) -> copy.computeIfAbsent(key, missing -> op.apply(get(missing), value)));
            return new Vector(copy, op.apply(items, other.items), op.apply(children, other.children));
        }

        Vector withChanges(Vector before, Vector changed) {
            Set<Event> keys = new LinkedHashSet<>(events.keySet());
            keys.addAll(changed.events.keySet());
            Map<Event, Bounds> merged = new LinkedHashMap<>();
            for (Event key : keys) {
                merged.put(key, accumulateChange(get(key), before.get(key), changed.get(key)));
            }
            return new Vector(merged, accumulateChange(items, before.items, changed.items),
                    accumulateChange(children, before.children, changed.children));
        }

        private static Bounds accumulateChange(Bounds current, Bounds before, Bounds changed) {
            double loss = Math.max(0, before.lower() - changed.lower());
            double gain = Math.max(0, changed.upper() - before.upper());
            if (loss == 0 && gain == 0) return current;
            return new Bounds(Math.max(0, current.lower() - loss), Math.min(1, current.upper() + gain),
                    current.cause(changed));
        }

        Vector scale(double chance) { return chance == 0 ? ZERO : chance == 1 ? this : map(value -> value.scale(chance)); }
        Vector plus(Vector other) { return other == ZERO ? this : this == ZERO ? other : combine(other, Bounds::plus); }
        Vector union(Vector other) { return other == ZERO ? this : this == ZERO ? other : combine(other, Bounds::union); }
        Vector unionConservative(Vector other) { return combine(other, Bounds::conservativeUnion); }
        Vector possible(UnknownReason reason) { return map(value -> value.possible(reason)); }
        Vector envelope(Vector other, UnknownReason reason) { return combine(other, (a, b) -> a.envelope(b, reason)); }
        Vector gate(Gate gate) {
            return gate.known() ? scale(gate.chance()) : gate.conditionRange() ? map(value -> value.multiply(gate))
                    : map(value -> value.gateUnknown(gate.chance(), gate.reason()));
        }

        Vector replaceItems(Vector added, Gate gate, boolean ifRaw) {
            Bounds raw = ifRaw ? added.get(RAW) : Bounds.ONE;
            double chance = gate.chance();
            var replaced = combine(added, (before, after) -> {
                if (gate.conditionRange() && !ifRaw) return before.mix(after, gate);
                if (!gate.known()) {
                    boolean clears = (gate.reason() == UnknownReason.WORLD_FACT || gate.reason() == UnknownReason.PLAYER_STATE) && !ifRaw
                            && after.upper() == 0 && (before.lower() == before.upper()
                            || before.proof() == IntervalProof.REMOVAL);
                    return new Bounds(Math.max(0, before.lower() - Math.min(chance, raw.upper())),
                            Math.min(1, before.upper() + Math.min(chance, after.upper())),
                            UnknownReason.limitingCause(gate.reason(), before.cause(after)),
                            clears ? IntervalProof.REMOVAL : IntervalProof.NONE);
                }
                Bounds stay = new Bounds(1 - chance * raw.upper(), 1 - chance * raw.lower(), raw.reason());
                return new Bounds(before.lower() * stay.lower() + chance * after.lower(),
                        Math.min(1, before.upper() * stay.upper() + chance * after.upper()),
                        UnknownReason.limitingCause(raw.reason(), before.cause(after)),
                        raw.lower() == raw.upper() ? before.mergeProof(after) : IntervalProof.NONE);
            });
            Map<Event, Bounds> values = new LinkedHashMap<>(replaced.events);
            values.replaceAll((event, bound) -> !event.persistent() ? bound : gate.known()
                    ? get(event).union(added.get(event).scale(chance))
                    : get(event).conservativeUnion(added.get(event).gateUnknown(chance, gate.reason())));
            Bounds childDefaults = gate.known() ? children.union(added.children.scale(chance))
                    : children.conservativeUnion(added.children.gateUnknown(chance, gate.reason()));
            return new Vector(values, replaced.items, childDefaults);
        }
    }

    private static final class Sum {
        private final Map<Event, Bounds> values = new LinkedHashMap<>();
        private Bounds items = Bounds.ZERO;
        private Bounds children = Bounds.ZERO;

        void add(Vector vector, double factor) {
            if (factor == 0 || vector == Vector.ZERO) return;
            if (vector.items().upper() != 0 || vector.children().upper() != 0) {
                Vector merged = finish().plus(vector.scale(factor));
                values.clear();
                values.putAll(merged.events());
                items = merged.items();
                children = merged.children();
                return;
            }
            vector.events().forEach((event, bound) -> values.compute(event, (key, previous) ->
                    (previous != null ? previous : getDefault(event)).plus(bound.scale(factor))));
        }

        private Bounds getDefault(Event event) { return event.persistent() ? children : items; }

        Vector finish() { return new Vector(Map.copyOf(values), items, children); }
    }

    private static final class BudgetExceeded extends RuntimeException {}

    private final class WeightWork {
        private int remaining = MAX_POOL_WEIGHT_WORK;

        void charge(int amount) {
            if (amount > remaining) throw new WeightWorkLimit();
            LootProgramEvaluator.this.charge(amount);
            remaining -= amount;
        }
    }

    private static final class WeightWorkLimit extends RuntimeException {}
}
