package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Call;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramSampler.Drop;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.*;

/** 只在整条修改器链完成后累计一次。每层共享分母，首次出现的事件只需分配命中计数。 */
final class BlackboxConfirmation {
    record Stratum(ResourceLocation biome, int region) {}

    private final Set<String> affected = new HashSet<>();
    private final Set<String> targets = new HashSet<>();
    private final Map<Stratum, Layer> layers = new LinkedHashMap<>();
    private final Map<String, Long> confirmed = new HashMap<>();
    private final Set<String> residual = new HashSet<>();
    private final Set<String> ambiguous = new HashSet<>();
    private final Set<String> residualAmbiguous = new HashSet<>();
    private final Set<LootResultSignature> discoveries = new HashSet<>();
    private final Set<LootResultSignature> enchanted = new HashSet<>();
    private final Map<String, Set<ResourceLocation>> paths = new HashMap<>();

    BlackboxConfirmation(SimulationRequest request, SimulationMeasurement base) {
        for (var item : request.rawTable().items()) register(item.signature());
        base.discoveredSignatures().values().forEach(this::register);
        for (var id : base.identityProbabilities().keySet()) targets.add(IDENTITY + id);
        for (var group : base.groupProbabilities().keySet()) targets.add(GROUP + group);
        for (var group : request.rawTable().sourceGroups().keySet()) targets.add(GROUP + group);
        request.callGroups().forEach((id, addresses) -> {
            for (var address : addresses) {
                var site = address.path().getLast();
                if (site.discovered() && site.source().equals(request.tableId())) {
                    targets.add(callKey(site));
                    targets.add(CHILD + id);
                }
            }
        });
    }

    private void register(LootResultSignature signature) {
        if (!targets.add(itemKey(signature))) {
            return;
        }
        targets.add(IDENTITY + signature.itemId());
        var source = signature.similarInjectionSource();
        if (source != null) {
            targets.add(GROUP + source);
        }
    }

    void discover(LootResultSignature signature, @Nullable ResourceLocation child) {
        if (discoveries.add(signature)) register(signature);
        if (child != null) {
            paths.computeIfAbsent(signature.toStoredKey(), ignored -> new HashSet<>()).add(child);
        }
    }

    void commit(Stratum stratum, ChildProbabilityMath histogram, List<Drop> output, BlackboxLootProbe.Draw draw,
                Set<ResourceLocation> nativeChildren) {
        confirmed.clear();
        residual.clear();
        ambiguous.clear();
        residualAmbiguous.clear();
        for (var candidate : draw.candidates) discover(candidate, null);
        if (draw.reference != null) compareOutputs(draw.reference, output, draw);
        for (var drop : output) {
            var stack = drop.stack();
            if (stack.isEmpty()) continue;
            var call = draw.decomposed.get(stack);
            var item = BuiltInRegistries.ITEM.getKey(drop.item());
            boolean unresolved = draw.pendingMaps.contains(stack) && stack.is(Items.MAP);
            var uncertain = draw.uncertain.get(stack);
            recordItem(drop, item, unresolved, uncertain != null, call, histogram);
            if (unresolved) {
                recordItem(drop, BuiltInRegistries.ITEM.getKey(Items.FILLED_MAP), true, uncertain != null, call, histogram);
            }
            if (uncertain != null) {
                ambiguous.addAll(uncertain);
                residualAmbiguous.addAll(uncertain);
                affected.addAll(uncertain);
            } else if (drop.source() != null) {
                record(GROUP + drop.source(), stack.getCount(), false, call, histogram);
            }
        }
        for (var id : nativeChildren) confirmed.put(CHILD + id, 1L);
        for (var key : draw.nonEmpty) confirmed.put(key, 1L);
        histogram.observe(draw.vector, residual, residualAmbiguous);
        var layer = layers.computeIfAbsent(stratum, ignored -> new Layer());
        layer.draws++;
        confirmed.forEach((key, quantity) -> {
            var counts = layer.counts.computeIfAbsent(key, ignored -> new Counts());
            counts.confirmed++;
            counts.possible++;
            counts.quantity += quantity;
        });
        for (var key : ambiguous) {
            if (!confirmed.containsKey(key)) layer.counts.computeIfAbsent(key, ignored -> new Counts()).possible++;
        }
    }

    /** 按来源、物品和数量抵消，组件差异不改变黑箱统计事件。 */
    private void compareOutputs(List<Drop> reference, List<Drop> output, BlackboxLootProbe.Draw draw) {
        var differences = new HashMap<Output, Integer>();
        for (var drop : reference) {
            if (!drop.stack().isEmpty()) differences.merge(new Output(drop), 1, Integer::sum);
        }
        for (var drop : output) {
            if (!drop.stack().isEmpty()) differences.merge(new Output(drop), -1, Integer::sum);
        }
        differences.forEach((key, delta) -> {
            if (delta == 0) return;
            var drop = key.drop();
            var stack = drop.stack();
            affected.add(IDENTITY + BuiltInRegistries.ITEM.getKey(drop.item()));
            if (draw.pendingMaps.contains(stack) && stack.is(Items.MAP)) {
                affected.add(IDENTITY + BuiltInRegistries.ITEM.getKey(Items.FILLED_MAP));
            }
            collectOrigins(affected, drop, draw, stack);
        });
    }

    private record Output(Drop drop) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Output(var candidate) && drop.route().equals(candidate.route())
                    && drop.item() == candidate.item() && drop.stack().getCount() == candidate.stack().getCount();
        }

        @Override
        public int hashCode() {
            return 31 * drop.route().hashCode() + drop.item().hashCode();
        }
    }

    void collectOrigins(Set<String> keys, Drop drop, BlackboxLootProbe.Draw draw, ItemStack original) {
        var uncertain = draw.uncertain.get(original);
        if (uncertain != null) {
            keys.addAll(uncertain);
            return;
        }
        if (drop.source() != null) keys.add(GROUP + drop.source());
        var item = BuiltInRegistries.ITEM.getKey(drop.item());
        keys.add(itemKey(item, drop.route().similarSignature(item)));
        if (draw.pendingMaps.contains(original) && drop.stack().is(Items.MAP)) {
            var filled = BuiltInRegistries.ITEM.getKey(Items.FILLED_MAP);
            keys.add(itemKey(filled, drop.route().similarSignature(filled)));
        }
    }

    private void recordItem(Drop drop, ResourceLocation item, boolean conditional, boolean uncertain,
                            @Nullable Call call, ChildProbabilityMath histogram) {
        long quantity = drop.stack().getCount();
        record(IDENTITY + item, quantity, conditional, call, histogram);
        if (uncertain) return;
        var signature = drop.route().similarSignature(item);
        if (signature != null) {
            discover(signature, call == null ? null : call.child().tableId());
            if (LootResultSignature.isActuallyEnchanted(drop.stack())) {
                enchanted.add(signature);
            }
        }
        record(itemKey(item, signature), quantity, conditional, call, histogram);
    }

    private void record(String key, long quantity, boolean conditional, @Nullable Call call, ChildProbabilityMath histogram) {
        if (conditional) {
            ambiguous.add(key);
            if (histogram.residual(call, key)) residualAmbiguous.add(key);
        } else {
            confirmed.merge(key, quantity, Long::sum);
            if (histogram.residual(call, key)) residual.add(key);
        }
    }

    BlackboxLootEvidence evidence(Set<ResourceLocation> modifiers, Batch batch, Dependencies dependencies,
                                  Map<Stratum, ChildProbabilityMath> histograms) {
        var samples = new LinkedHashMap<String, List<Probability.Layer>>();
        var childSources = new HashMap<String, List<ResourceLocation>>();
        paths.forEach((key, ids) -> childSources.put(key, ids.stream().sorted().toList()));
        for (var key : targets) {
            var readings = new ArrayList<Probability.Layer>();
            layers.forEach((stratum, layer) -> {
                var counts = layer.counts.getOrDefault(key, Counts.ZERO);
                readings.add(new Probability.Layer(stratum.biome(), stratum.region(), counts.confirmed,
                        counts.possible, layer.draws, counts.quantity, 0, 0, -1, null));
            });
            if (!readings.isEmpty()) samples.put(key, readings);
        }
        var composition = ChildProbabilityMath.combine(histograms, samples);
        var observed = new HashSet<>(affected);
        observed.retainAll(samples.keySet());
        return new BlackboxLootEvidence(discoveries, enchanted, modifiers, samples, observed, batch, dependencies,
                childSources, composition);
    }

    private static final class Layer {
        private final Map<String, Counts> counts = new HashMap<>();
        private int draws;
    }

    private static final class Counts {
        private static final Counts ZERO = new Counts();
        private int confirmed;
        private int possible;
        private long quantity;
    }
}
