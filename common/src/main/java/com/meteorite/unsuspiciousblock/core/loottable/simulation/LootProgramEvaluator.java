package com.meteorite.unsuspiciousblock.core.loottable.simulation;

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
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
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

/** 同时求所有观测的边际概率，按总权重合并候选组的随机状态。 */
final class LootProgramEvaluator {
    private static final int MAX_WORK = 262_144;
    private static final int MAX_POOL_WEIGHT_WORK = MAX_WORK / 4;
    private static final int MAX_POOL_CONDITION_RANGES = 4;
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
    private final Set<LootProgram.Effect> referenceExclusions = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ObservationCache observations;
    private @Nullable ObservedOutputs observing;
    private Set<Event> requestedObservations = Set.of();
    private boolean collectSignatureItems;
    private int work = MAX_WORK;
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
        private final LootObservationData saved;
        private final LootObservationInputs inputs;
        private final Map<CompoundTag, CompoundTag> writes = new LinkedHashMap<>();
        private final Set<CompoundTag> savedHits = new LinkedHashSet<>();
        private long stagedBytes;
        private int size;
        private int diskHits;
        private int misses;
        private int differentDependencies;
        private int recursions;
        private long lookupNanos;
        private long nativeNanos;

        ObservationCache(LootObservationData saved, LootObservationInputs inputs) {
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

        private @Nullable Observation restore(@Nullable CompoundTag query) {
            if (query == null) return null;
            Tag staged = writes.get(query);
            var fromDisk = staged == null ? saved.lookup(query) : null;
            if (fromDisk != null && fromDisk.otherDependencies()) differentDependencies++;
            Tag tag = fromDisk == null ? staged : fromDisk.evidence();
            var reading = tag == null ? null : LootObservationCodec.Evidence.CODEC.parse(NbtOps.INSTANCE, tag)
                    .result().orElse(null);
            if (reading == null) {
                misses++;
                return null;
            }
            Map<Event, Bounds> events = new LinkedHashMap<>();
            for (var value : reading.values()) {
                if (events.put(value.event(), value.bounds()) != null) {
                    misses++;
                    return null;
                }
            }
            var outputs = new ObservedOutputs();
            outputs.signatures.addAll(reading.discoveries());
            reading.signatureItems().forEach(item -> outputs.items.put(item.signature(), item.item()));
            if (staged == null) {
                diskHits++;
                if (savedHits.size() < MAX_OBSERVATIONS) savedHits.add(query);
            }
            return new Observation(new Vector(events, reading.items(), reading.children()), outputs);
        }

        private void stage(@Nullable CompoundTag key, Observation observed) {
            if (key == null || writes.size() >= MAX_OBSERVATIONS || stagedBytes >= MAX_WRITE_BYTES) return;
            var result = observed.result();
            var values = result.events().entrySet().stream()
                    .map(entry -> new LootObservationCodec.Value(entry.getKey(), entry.getValue())).toList();
            var signatures = observed.outputs().items.entrySet().stream()
                    .map(entry -> new LootObservationCodec.SignatureItem(entry.getKey(), entry.getValue())).toList();
            var evidence = new LootObservationCodec.Evidence(values, result.items(), result.children(),
                    List.copyOf(observed.outputs().signatures), signatures);
            if (!(LootObservationCodec.Evidence.CODEC.encodeStart(NbtOps.INSTANCE, evidence).result().orElse(null)
                    instanceof CompoundTag tag) || !LootObservationData.fitsRecord(key, tag)) return;
            long bytes = LootObservationData.recordSize(key, tag);
            if (stagedBytes + bytes > MAX_WRITE_BYTES) return;
            writes.put(key, tag);
            stagedBytes += bytes;
        }

        void commit(boolean baseline) {
            saved.commit(writes, savedHits, baseline);
        }

        String diagnostics() {
            return "observation_hits=" + diskHits + " observation_misses=" + misses
                    + " observation_dependency_variants=" + differentDependencies
                    + " native_evaluations=" + recursions + " observation_lookup_us=" + lookupNanos / 1_000
                    + " native_evaluation_us=" + nativeNanos / 1_000;
        }

        long accountedNanos() {
            return lookupNanos + nativeNanos;
        }
    }

    private record ObservationQuery(TableUse use, Set<Event> events, boolean collectSignatureItems) {}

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

    Result evaluate(LootProgram program) {
        Vector actual;
        try {
            actual = evaluateChain(program);
        } catch (BudgetExceeded exceeded) {
            return new Result(Vector.opaque(UnknownReason.BUDGET_EXHAUSTED), Vector.ZERO, Map.of());
        }
        Set<LootProgram.Effect> omissions = Set.copyOf(referenceExclusions);
        if (omissions.isEmpty() || !actual.items().needsReference() && actual.events().entrySet().stream()
                .noneMatch(entry -> !entry.getKey().persistent() && entry.getValue().needsReference())) {
            return new Result(actual, actual, Map.of());
        }

        try {
            Vector reference = evaluateChain(withOmissions(program, omissions, null));
            Map<ResourceLocation, Vector> restored = new LinkedHashMap<>();
            for (var modifier : program.modifiers()) {
                if (!restored.containsKey(modifier.id()) && modifier.paths().stream().anyMatch(omissions::contains)) {
                    restored.put(modifier.id(), evaluateChain(withOmissions(program, omissions, modifier.id())));
                }
            }
            return new Result(actual, reference, restored);
        } catch (BudgetExceeded exceeded) {
            return new Result(actual, actual, Map.of());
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
        return new LootProgram(program.root(), retained);
    }

    private Vector evaluateChain(LootProgram program) {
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
        Vector result = evaluateRoot(program.root());
        for (var modifier : program.modifiers()) {
            var changed = modify(result, modifier);
            Gate outer = modifier.outer();
            if (outer.equals(Gate.ALWAYS)) result = changed;
            else if (outer.known()) result = result.scale(1 - outer.chance()).plus(changed.scale(outer.chance()));
            else result = result.combine(changed, (before, after) -> before.mix(after, outer));
        }
        return collectSignatureItems || program.modifiers().stream().anyMatch(LootProgram.Modifier::readsList)
                ? projectListReads(program, result) : result;
    }

    private Vector modify(Vector before, LootProgram.Modifier modifier) {
        var paths = modifier.paths();
        if (paths.size() == 1 && modifier.unchangedMass() == 0) {
            var path = paths.getFirst();
            Gate gate = selectedGate(before, path);
            if (gate.chance() == 0) return before;
            considerForReference(path, gate.and(modifier.outer()));
            return apply(before, path, gate);
        }
        Vector proved = before.scale(modifier.unchangedMass());
        double residualMass = 1 - modifier.unchangedMass();
        var unresolved = new ArrayList<LootProgram.Effect>();
        for (var path : paths) {
            if (!modifier.disjoint() || !path.tests().isEmpty() || !path.gate().known()) {
                unresolved.add(path);
                continue;
            }
            double mass = path.gate().chance();
            considerForReference(path, path.gate().and(modifier.outer()));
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
            considerForReference(path, selected.and(modifier.outer()));
            Vector changed = apply(before, path, new Gate(conditionalUpper, reason));
            residual = residual.withChanges(before, changed);
        }
        return proved.plus(residual.scale(residualMass));
    }

    private static Gate selectedGate(Vector before, LootProgram.Effect effect) {
        Gate gate = effect.gate();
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
            if (signature == null) return new Bounds(0, bound.upper(), UnknownReason.UNSUPPORTED_EXECUTION);
            if (signatureItems.get(signature) != removed) return bound;
            return gate.known() || gate.conditionRange() ? bound.multiply(gate.not())
                    : new Bounds(Math.max(0, bound.lower() - gate.chance()), bound.upper(),
                            UnknownReason.limitingCause(gate.reason(), bound.reason()));
        });
        return new Vector(retained, old.items(), old.children());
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
        Set<Query> goals = new LinkedHashSet<>();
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
            Vector root = evaluateRoot(program.root());
            var exact = projection.evaluate(query -> hits(root, query), effect -> {
                Vector extra = generated(effect);
                return query -> hits(extra, query);
            });
            Map<Event, Bounds> values = new LinkedHashMap<>(fallback.events());
            exact.forEach((query, chance) -> values.put(Event.forQuery(query), new Bounds(chance, chance, null)));
            return new Vector(values, fallback.items(), fallback.children());
        } catch (BudgetExceeded | LootListProjection.LimitExceeded exceeded) {
            return fallback;
        }
    }

    private void observeQuery(Query query) {
        if (!query.synthetic()) return;
        var event = Event.projection(query);
        if (!additionalObservations.add(event)) return;
        for (Item item : query.items()) {
            itemObservations.computeIfAbsent(item, ignored -> new LinkedHashSet<>()).add(event);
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

    private Vector evaluateRoot(LootProgram.Table root) {
        return table(root, new TableUse(List.of(), true, Route.ROOT, null));
    }

    private Vector table(LootProgram.Table table, TableUse use) {
        var query = new ObservationQuery(use, requestedObservations, collectSignatureItems);
        Observation cached = observations.get(table, query);
        CompoundTag durable = null;
        if (cached == null) {
            long started = System.nanoTime();
            durable = observationKey(table, query);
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
        if (weightLimits == previousLimits) {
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
        if (address.queriedTable() != null) name.putString("queried", address.queriedTable().toString());
        var dependencies = new CompoundTag();
        dependencies.put("rules", inputs.rules());
        var childValues = new CompoundTag();
        inputs.children().forEach(childValues::put);
        dependencies.put("children", childValues);
        var use = query.use();
        name.put("route", observingRoute(use.route()));
        name.putBoolean("split", use.split());
        name.putBoolean("collect_signature_items", query.collectSignatureItems());
        name.put("observations", queryEvents(query.events()));
        if (use.probe() != null) {
            name.putInt("probe_outer_functions", use.probe().outerFunctions());
            name.putBoolean("probe_split", use.probe().split());
            name.put("probe_observations", queryEvents(use.probe().observations()));
        }

        var additional = new LootObservationInputs.Reads();
        dependencies.put("outer_functions", LootObservationInputs.functions(use.functions(), additional));
        if (!additional.complete) return null;
        Set<Item> usedItems = new LinkedHashSet<>(inputs.items());
        usedItems.addAll(additional.items);
        additional.components.addAll(inputs.components());
        dependencies.put("excluded_components", observations.inputs.excludedComponents(additional.components));
        var itemValues = new CompoundTag();
        for (Item item : usedItems) {
            var itemInput = observations.inputs.item(item);
            if (itemInput == null) return null;
            var actual = new CompoundTag();
            actual.put("properties", itemInput.properties());
            if (use.split() || use.probe() != null && use.probe().split()) actual.putBoolean("enabled", itemInput.enabled());
            itemValues.put(BuiltInRegistries.ITEM.getKey(item).toString(), actual);
        }
        dependencies.put("items", itemValues);

        if (use.route().open()) {
            var routes = new ListTag();
            for (var site : inputs.calls().stream().sorted(Comparator.comparing(LootCallSite::source)
                    .thenComparing(LootCallSite::position).thenComparing(LootCallSite::target)
                    .thenComparing(LootCallSite::kind)).toList()) {
                var resolved = observingRoute(catalogView.follow(use.route(), site));
                resolved.put("site", LootObservationInputs.site(site));
                routes.add(resolved);
            }
            dependencies.put("call_routes", routes);
        }
        var key = new CompoundTag();
        key.put("query", name);
        key.put("dependencies", dependencies);
        return key;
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
        var values = new ArrayList<Tag>();
        for (Event event : events) {
            values.add(LootObservationCodec.QUERY.encodeStart(NbtOps.INSTANCE, event.query()).getOrThrow());
        }
        values.sort(Comparator.comparing(Tag::getAsString));
        var list = new ListTag();
        list.addAll(values);
        return list;
    }

    private Vector evaluateTable(LootProgram.Table table, TableUse use) {
        Vector result = Vector.ZERO;
        var outer = join(table.functions(), use.functions());
        for (var pool : table.pools()) {
            if (pool.gate().chance() == 0) continue;
            charge(1);
            var current = use.withFunctions(join(pool.functions(), outer));
            Vector perRoll;
            try {
                perRoll = pool(pool, current);
            } catch (WeightWorkLimit exceeded) {
                weightLimits++;
                perRoll = Vector.opaque(UnknownReason.BUDGET_EXHAUSTED);
            }
            Vector repeated = perRoll.map(value -> value.repeat(pool.rolls()));
            if (pool.opaque()) repeated = repeated.possible(UnknownReason.UNSUPPORTED_EXECUTION);
            Vector gated = repeated.gate(pool.gate());
            result = pool.gate().known() || pool.gate().conditionRange()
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
        Gate gate = entry.gate();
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
        EntranceProbe probe = use.probe();
        if (entry) {
            List<Event> observations = entranceObservations.getOrDefault(call.id(), Set.of()).stream()
                    .filter(event -> {
                        var entrance = Objects.requireNonNull(event.query().entrance());
                        return entrance.site() == null || Objects.equals(site, entrance.site());
                    })
                    .toList();
            if (!observations.isEmpty()) probe = new EntranceProbe(use.functions().size(), call.split(), observations);
        }
        Vector result = table(call.table(), new TableUse(use.functions(), use.split() || call.split(), route, probe));
        if (!entry) return result;
        Vector atEntry = table(call.table(), new TableUse(List.of(), call.split(), route, null));
        Bounds nonempty = atEntry.get(NONEMPTY);
        var events = new LinkedHashMap<>(result.events());
        events.put(new Event(null, call.id(), false), nonempty);
        events.put(Event.projection(Query.entrance(call.id(), call.site())), nonempty);
        return new Vector(events, result.items(), result.children());
    }

    private Vector stack(ItemStack stack, TableUse use, int index) {
        charge(1);
        var functions = use.functions();
        var source = use.route().child();
        var probe = use.probe();
        if (probe != null && index == functions.size() - probe.outerFunctions()) {
            var output = stack(stack, new TableUse(functions, use.split(), use.route(), null), index);
            if (stack.isEmpty() || probe.split() && !enabled.test(stack)) return output;
            charge(probe.observations().size());
            var events = new LinkedHashMap<>(output.events());
            for (var event : probe.observations()) events.put(event, Bounds.ONE);
            return new Vector(events, output.items(), output.children());
        }
        if (index == functions.size()) {
            if (use.split() && !enabled.test(stack)) return Vector.ZERO;
            if (stack.isEmpty()) return observe(Map.of(RAW, Bounds.ONE), stack.getItem(), null, source, null);
            var signature = classify.apply(stack);
            discovered.accept(signature);
            if (observing != null) observing.signatures.add(signature);
            String key = signature.toStoredKey();
            return observeOutput(stack.getItem(), key, source, use.route().inlineSource());
        }
        var function = functions.get(index);
        Gate gate = function.gate();
        Vector missed = gate.equals(Gate.ALWAYS)
                ? Vector.ZERO : stack(stack, use, index + 1);
        Vector hit;
        List<LootProgram.Outcome> outcomes;
        try {
            outcomes = function.outcomes(stack);
        } catch (LootProgramCompiler.UnsupportedRule unsupported) {
            return Vector.opaque(UnknownReason.UNSUPPORTED_EXECUTION).with(RAW, Bounds.ONE);
        }
        if (outcomes.isEmpty()) {
            Item replacement = function.uncertainReplacement();
            UnknownReason reason = function.uncertainty();
            if (replacement == null) {
                hit = Vector.opaque(reason).with(RAW, Bounds.ONE);
            } else {
                Bounds unknown = Bounds.unknown(reason);
                var laterFunctions = functions.subList(index + 1, functions.size());
                boolean preservesOutput = replacement == Items.ENCHANTED_BOOK && !stack.isEmpty()
                        && laterFunctions.isEmpty();
                hit = Vector.ZERO.with(RAW, Bounds.ONE).with(NONEMPTY, preservesOutput ? Bounds.ONE : unknown);
                String group = use.route().inlineSource();
                if (group != null && groups.contains(group)) {
                    hit = hit.with(Event.projection(Query.group(group)), preservesOutput ? Bounds.ONE : unknown);
                }
                Set<Item> items = new LinkedHashSet<>();
                items.add(replacement == Items.ENCHANTED_BOOK && stack.is(Items.BOOK) ? replacement : stack.getItem());
                for (var later : laterFunctions) {
                    if (later.uncertainty() == UnknownReason.UNSUPPORTED_EXECUTION && later.uncertainReplacement() == null) {
                        return Vector.opaque(UnknownReason.UNSUPPORTED_EXECUTION).with(RAW, Bounds.ONE);
                    }
                    if (later.uncertainReplacement() == Items.ENCHANTED_BOOK && items.contains(Items.BOOK))
                        items.add(Items.ENCHANTED_BOOK);
                    if (later.gate().reason() == UnknownReason.EXPLORATION_MAP && items.contains(Items.MAP))
                        items.add(Items.FILLED_MAP);
                }
                for (Item item : items) {
                    for (var candidate : known.apply(item)) {
                        String key = candidate.toStoredKey();
                        rememberItem(key, item);
                        hit = hit.with(new Event(key, null, false), unknown);
                    }
                }
                if (!additionalObservations.isEmpty()) {
                    var possible = new LinkedHashMap<>(hit.events());
                    charge(additionalObservations.size());
                    additionalObservations.forEach(event -> possible.put(event, unknown));
                    hit = new Vector(possible, hit.items(), hit.children());
                }
            }
        } else {
            Sum result = new Sum();
            for (var outcome : outcomes) {
                var transformed = outcome.transform().apply(LootProgram.copyForFunction(stack));
                result.add(stack(transformed, use, index + 1), outcome.chance());
            }
            hit = result.finish();
        }
        if (gate.conditionRange()) return missed.combine(hit, (before, after) -> before.mix(after, gate));
        if (!gate.known()) return missed.envelope(hit, gate.reason());
        return missed.scale(1 - gate.chance()).plus(hit.scale(gate.chance()));
    }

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

    record Result(Vector values, Vector baseline, Map<ResourceLocation, Vector> restored) {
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
            return new Result(values.combine(other.values, Bounds::across),
                    baseline.combine(other.baseline, Bounds::across), combined);
        }

        Probability.Evidence item(String key, boolean all) { return evidence(new Event(key, null, false), all); }
        Probability.Evidence child(ResourceLocation id, boolean all) { return evidence(new Event(null, id, false), all); }
        Probability.Evidence group(String source, boolean all) { return evidence(Event.projection(Query.group(source)), all); }
        boolean possibleItem(String key) { return values.get(new Event(key, null, false)).upper() > 0; }
        boolean unlisted() { return values.items().upper() > 0; }

        private Probability.Evidence evidence(Event event, boolean all) {
            var actual = values.get(event);
            var evidence = actual.evidence(all);
            boolean provedInterval = evidence instanceof Probability.Interval interval
                    && (interval.reason() == UnknownReason.BUDGET_EXHAUSTED
                    || actual.proof() == IntervalProof.CONDITION || actual.proof() == IntervalProof.ENVIRONMENT
                    || actual.lower() > 0 && actual.proof() != IntervalProof.REMOVAL);
            if (evidence instanceof Probability.Exact || provedInterval || restored.isEmpty() || event.persistent()) {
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
                if (query != null && query.origin() != null && probability.upper() > 0) {
                    origins.computeIfAbsent(query.signature(), ignored -> new LinkedHashSet<>()).add(query.origin());
                }
            });
            return origins;
        }
    }

    private Vector observe(Map<Event, Bounds> events, Item item, @Nullable String signature,
                           @Nullable LootCallSite source, @Nullable String group) {
        if (additionalObservations.isEmpty()) return new Vector(events, Bounds.ZERO, Bounds.ZERO);
        var matchingItems = itemObservations.get(item);
        var matchingSignatures = signature == null ? null : signatureObservations.get(signature);
        var matchingGroups = group == null ? null : groupObservations.get(group);
        if (matchingItems == null && matchingSignatures == null && matchingGroups == null && rawObservations.isEmpty()) {
            return new Vector(events, Bounds.ZERO, Bounds.ZERO);
        }
        var observed = new LinkedHashMap<>(events);
        addObservations(observed, matchingItems, item, signature, source, group);
        addObservations(observed, matchingSignatures, item, signature, source, group);
        addObservations(observed, matchingGroups, item, signature, source, group);
        addObservations(observed, rawObservations, item, signature, source, group);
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
                                 Item item, @Nullable String signature, @Nullable LootCallSite source, @Nullable String group) {
        if (observations == null) return;
        charge(observations.size());
        for (Event event : observations) {
            if (event.query().matches(item, signature, source, group)) values.put(event, Bounds.ONE);
        }
    }

    record Event(String item, ResourceLocation child, boolean raw, Query query) {
        Event(String item, ResourceLocation child, boolean raw) { this(item, child, raw, null); }

        static Event projection(Query query) { return new Event(null, null, false, query); }

        static Event forQuery(Query query) {
            if (query.synthetic() || query.origin() != null || query.group() != null) return projection(query);
            if (query.entrance() != null) return query.entrance().site() == null
                    ? new Event(null, query.entrance().target(), false) : projection(query);
            return query.raw() ? RAW : new Event(query.signature(), null, false);
        }

        boolean persistent() {
            return child != null || query != null && query.entrance() != null && !query.synthetic();
        }
    }
    private record EntranceProbe(int outerFunctions, boolean split, List<Event> observations) {}

    private record TableUse(List<LootProgram.Function> functions, boolean split, Route<LootCallSite> route,
                            @Nullable EntranceProbe probe) {
        TableUse withFunctions(List<LootProgram.Function> applied) {
            return new TableUse(applied, split, route, probe);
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
