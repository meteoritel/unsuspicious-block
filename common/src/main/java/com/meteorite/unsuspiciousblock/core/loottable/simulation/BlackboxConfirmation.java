package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Call;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramSampler.Drop;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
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
import java.util.function.Function;
import java.util.function.Predicate;

import static com.meteorite.unsuspiciousblock.core.loottable.simulation.BlackboxLootEvidence.*;

/** 只在整条修改器链完成后累计一次。每层共享分母，首次出现的事件只需分配命中计数。 */
final class BlackboxConfirmation {
    record Stratum(ResourceLocation biome, int region) {}

    private final Map<ResourceLocation, Set<String>> ordinary = new HashMap<>();
    private final Set<String> affected = new HashSet<>();
    private final Set<String> targets = new HashSet<>();
    private final Map<Stratum, Layer> layers = new LinkedHashMap<>();
    private final Function<ItemStack, LootResultSignature> classify;
    private final Predicate<ResourceLocation> keepsEnchantments;
    private final Map<String, Long> confirmed = new HashMap<>();
    private final Set<String> residual = new HashSet<>();
    private final Set<String> ambiguous = new HashSet<>();
    private final Set<String> residualAmbiguous = new HashSet<>();
    private final Set<LootResultSignature> discoveries = new HashSet<>();
    private final Map<String, Set<ResourceLocation>> paths = new HashMap<>();

    BlackboxConfirmation(SimulationRequest request, RegistryAccess registries, SimulationMeasurement base) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        var identity = request.rules().identity();
        classify = stack -> identity.identify(stack, ops);
        keepsEnchantments = itemId -> {
            var components = identity.components(itemId);
            return components.contains(DataComponents.ENCHANTMENTS)
                    || components.contains(DataComponents.STORED_ENCHANTMENTS);
        };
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
        String item = ITEM + signature.toStoredKey();
        if (!targets.add(item)) return;
        targets.add(IDENTITY + signature.itemId());
        var source = signature.similarInjectionSource();
        if (source != null) {
            targets.add(GROUP + source);
        } else {
            ordinary.computeIfAbsent(signature.itemId(), ignored -> new HashSet<>()).add(item);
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

    /** 最终栈按来源、组件和数量逐份抵消，包含后续规则因输入条件变化而增减的产物。 */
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
                    && ItemStack.matches(drop.stack(), candidate.stack());
        }

        @Override
        public int hashCode() {
            return 31 * drop.route().hashCode() + new ChildCallTrace.Stack(drop.stack()).hashCode();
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
        var owner = drop.route().similarInjectionSource();
        if (owner != null) {
            keys.add(ITEM + LootResultSignature.similarInjection(item, owner).toStoredKey());
            if (draw.pendingMaps.contains(original) && drop.stack().is(Items.MAP)) {
                var filled = BuiltInRegistries.ITEM.getKey(Items.FILLED_MAP);
                keys.add(ITEM + LootResultSignature.similarInjection(filled, owner).toStoredKey());
            }
        } else if (drop.approximateEnchant() && keepsEnchantments.test(item)) {
            keys.addAll(ordinary.getOrDefault(item, Set.of()));
        } else {
            keys.add(ITEM + classify.apply(drop.stack()).toStoredKey());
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
        } else if (drop.approximateEnchant() && keepsEnchantments.test(item)) {
            var keys = ordinary.getOrDefault(item, Set.of());
            ambiguous.addAll(keys);
            residualAmbiguous.addAll(keys);
            return;
        } else {
            signature = classify.apply(drop.stack());
        }
        record(ITEM + signature.toStoredKey(), quantity, conditional, call, histogram);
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
        return new BlackboxLootEvidence(discoveries, modifiers, samples, observed, batch, dependencies, childSources, composition);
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
