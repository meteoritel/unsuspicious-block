package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramSampler.Drop;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 只将冻结目标在独立确认批中的完整终表计入分母。 */
final class BlackboxConfirmation {
    private static final int MAX_CELLS = 4096;
    private static final int RESPONSES_PER_CELL = 2;
    private final Map<String, ResourceLocation> signatures = new LinkedHashMap<>();
    private final Set<String> groups = new HashSet<>();
    private final Map<Stratum, Map<String, Counts>> layers = new LinkedHashMap<>();
    private final Function<ItemStack, LootResultSignature> classify;
    private final Map<String, Double> masses = new HashMap<>();

    BlackboxConfirmation(Function<ItemStack, LootResultSignature> classify) {
        this.classify = classify;
    }

    static BlackboxConfirmation forRequest(SimulationRequest request, RegistryAccess registries) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        var batch = new BlackboxConfirmation(stack -> request.rules().identity().identify(stack, ops));
        for (var item : request.rawTable().items()) {
            batch.register(item.signature());
        }
        batch.groups.addAll(request.rawTable().sourceGroups().keySet());
        return batch;
    }

    private void register(LootResultSignature signature) {
        signatures.put(signature.toStoredKey(), signature.itemId());
        if (signature.similarInjectionSource() != null) {
            groups.add(signature.similarInjectionSource());
        }
    }

    enum Coverage { EMPTY_PLAN, DUPLICATE_LAYER, CELL_LIMIT, MISSING_LAYER, SHORT_BATCH, COMPLETE }

    private Coverage coverage = Coverage.EMPTY_PLAN;

    boolean freeze(Set<LootResultSignature> discoveries, List<Stratum> strata,
                   SimulationMeasurement base, boolean exactPrefix) {
        if (strata.isEmpty()) {
            return false;
        }
        if (new HashSet<>(strata).size() != strata.size()) {
            coverage = Coverage.DUPLICATE_LAYER;
            return false;
        }
        discoveries.forEach(this::register);
        var targets = new HashSet<String>();
        for (var entry : signatures.entrySet()) {
            targets.add("item:" + entry.getKey());
            targets.add("identity:" + entry.getValue());
        }
        for (var group : groups) targets.add("group:" + group);
        if ((long) targets.size() * strata.size() > MAX_CELLS) {
            coverage = Coverage.CELL_LIMIT;
            return false;
        }
        coverage = Coverage.MISSING_LAYER;
        if (exactPrefix) {
            base.identityProbabilities().forEach((id, evidence) -> {
                if (evidence instanceof Probability.Baseline baseline && !baseline.estimated()
                        && baseline.lower() == baseline.upper() && baseline.referenceReason() == null) {
                    masses.put("identity:" + id, baseline.lower());
                }
            });
        }
        for (var stratum : strata) {
            var counts = new LinkedHashMap<String, Counts>();
            for (var target : targets) counts.put(target, new Counts());
            layers.put(stratum, counts);
        }
        return true;
    }

    Set<String> prefix(List<Drop> output) {
        return events(output, Set.of()).confirmed().keySet();
    }

    void commit(Stratum stratum, Set<String> prefix, List<Drop> output, Set<ItemStack> uncertain) {
        var events = events(output, uncertain);
        layers.get(stratum).forEach((key, counts) -> {
            long quantity = events.confirmed().getOrDefault(key, 0L);
            counts.draws++;
            if (prefix.contains(key)) counts.prefix++;
            if (quantity > 0) {
                counts.confirmed++;
                counts.possible++;
                counts.quantity += quantity;
                if (prefix.contains(key)) counts.retained++;
            } else if (events.ambiguous().contains(key)) {
                counts.possible++;
            }
        });
    }

    private Events events(List<Drop> output, Set<ItemStack> uncertain) {
        var confirmed = new HashMap<String, Long>();
        var ambiguous = new HashSet<String>();
        for (var drop : output) {
            var stack = drop.stack();
            if (stack.isEmpty()) continue;
            var item = BuiltInRegistries.ITEM.getKey(stack.getItem());
            long quantity = stack.getCount();
            confirmed.merge("identity:" + item, quantity, Long::sum);
            if (uncertain.contains(stack)) {
                signatures.forEach((key, id) -> {
                    if (id.equals(item)) ambiguous.add("item:" + key);
                });
                for (var group : groups) ambiguous.add("group:" + group);
                continue;
            }
            var signature = drop.route().similarSignature(item);
            if (signature == null) signature = classify.apply(stack);
            confirmed.merge("item:" + signature.toStoredKey(), quantity, Long::sum);
            if (drop.source() != null) confirmed.merge("group:" + drop.source(), quantity, Long::sum);
        }
        return new Events(confirmed, ambiguous);
    }

    Coverage coverage() {
        if (layers.isEmpty()) {
            return coverage;
        }
        boolean ready = true;
        for (var layer : layers.values()) {
            if (layer.isEmpty()) {
                continue;
            }
            int draws = layer.values().iterator().next().draws;
            if (draws == 0) {
                return Coverage.MISSING_LAYER;
            }
            ready &= draws >= SamplingPlan.FIRST && SamplingPlan.checkpoint(draws) == draws;
        }
        return ready ? Coverage.COMPLETE : Coverage.SHORT_BATCH;
    }

    boolean registered(LootResultSignature signature) {
        return signatures.containsKey(signature.toStoredKey());
    }

    Map<String, List<Probability.Layer>> results() {
        var output = new LinkedHashMap<String, List<Probability.Layer>>();
        int cells = layers.values().stream().mapToInt(Map::size).sum();
        if (cells == 0) return Map.of();
        var plan = new SamplingPlan(cells * RESPONSES_PER_CELL);
        for (var layer : layers.entrySet()) {
            var stratum = layer.getKey();
            for (var target : layer.getValue().entrySet()) {
                var counts = target.getValue();
                if (counts.draws == 0) {
                    continue;
                }
                var key = target.getKey();
                double mass = masses.getOrDefault(key, -1.0);
                var interval = counts.draws >= SamplingPlan.FIRST && SamplingPlan.checkpoint(counts.draws) == counts.draws
                        ? counts.interval(plan, mass) : null;
                var reading = new Probability.Layer(stratum.biome(), stratum.region(), counts.confirmed, counts.possible,
                        counts.draws, counts.quantity, counts.prefix, counts.retained, mass, interval);
                output.computeIfAbsent(key, ignored -> new ArrayList<>()).add(reading);
            }
        }
        return output;
    }

    record Stratum(ResourceLocation biome, int region) {}

    private record Events(Map<String, Long> confirmed, Set<String> ambiguous) {}

    private static final class Counts {
        private int draws;
        private int confirmed;
        private int possible;
        private long quantity;
        private int prefix;
        private int retained;

        private Probability.Confidence interval(SamplingPlan plan, double mass) {
            if (mass < 0) {
                return new Probability.Confidence(plan.interval(confirmed, draws).lower(), plan.interval(possible, draws).upper());
            }
            // 精确前缀质量只用于无来源歧义的物品级事件，空子层保留整个单位区间。
            var present = plan.interval(retained, prefix);
            var absent = plan.interval(confirmed - retained, draws - prefix);
            return new Probability.Confidence(mass * present.lower() + (1 - mass) * absent.lower(),
                    mass * present.upper() + (1 - mass) * absent.upper());
        }
    }
}
