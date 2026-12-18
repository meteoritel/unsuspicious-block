package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.ChildProbabilityMath.Call;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulationWorker.SimulationRequest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgramSampler.Drop;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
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
import java.util.function.Predicate;
import org.jetbrains.annotations.Nullable;

/** 只将冻结目标在独立确认批中的完整终表计入分母。 */
final class BlackboxConfirmation {
    // 已知前缀的分层响应与空子层时的无条件响应共享全局错误率。
    private static final int RESPONSES_PER_CELL = 3;
    private final Map<String, ResourceLocation> signatures = new LinkedHashMap<>();
    private final Set<String> groups = new HashSet<>();
    private final Map<Stratum, Layer> layers = new LinkedHashMap<>();
    private final Map<String, List<Probability.Layer>> completed = new LinkedHashMap<>();
    private final Function<ItemStack, LootResultSignature> classify;
    private final Predicate<ResourceLocation> keepsEnchantments;
    private final Map<String, Double> masses = new HashMap<>();

    BlackboxConfirmation(Function<ItemStack, LootResultSignature> classify) {
        this(classify, ignored -> false);
    }

    private BlackboxConfirmation(Function<ItemStack, LootResultSignature> classify,
                                 Predicate<ResourceLocation> keepsEnchantments) {
        this.classify = classify;
        this.keepsEnchantments = keepsEnchantments;
    }

    static BlackboxConfirmation forRequest(SimulationRequest request, RegistryAccess registries) {
        var ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        var identity = request.rules().identity();
        Predicate<ResourceLocation> keepsEnchantments = itemId -> {
            var components = identity.components(itemId);
            return components.contains(DataComponents.ENCHANTMENTS)
                    || components.contains(DataComponents.STORED_ENCHANTMENTS);
        };
        var batch = new BlackboxConfirmation(stack -> identity.identify(stack, ops), keepsEnchantments);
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

    private long responses;
    private Map<Stratum, ChildProbabilityMath> histograms = Map.of();

    void freeze(Set<LootResultSignature> discoveries, Map<Stratum, ChildProbabilityMath> strata,
                SimulationMeasurement base, boolean exactPrefix, int round) {
        // 迟到目标另开独立分母。已收敛的目标只保留读数，不因后来发现而反复估计。
        if (!layers.isEmpty()) {
            publish(completed);
            layers.clear();
            masses.clear();
        }
        base.discoveredSignatures().values().forEach(this::register);
        groups.addAll(base.groupProbabilities().keySet());
        discoveries.forEach(this::register);
        var targets = new HashSet<String>();
        base.identityProbabilities().keySet().forEach(id -> targets.add("identity:" + id));
        for (var entry : signatures.entrySet()) {
            targets.add("item:" + entry.getKey());
            targets.add("identity:" + entry.getValue());
        }
        for (var group : groups) targets.add("group:" + group);
        boolean first = histograms.isEmpty();
        if (first) histograms = strata;
        for (var histogram : histograms.values()) targets.removeAll(histogram.targets());
        targets.removeAll(completed.keySet());
        // 轮间再按 1/(r(r+1)) 分配错误率，新增目标数不必预先给定。
        long vectors = first ? histograms.values().stream().mapToLong(ChildProbabilityMath::responses).sum() : 0;
        responses = ((long) targets.size() * strata.size() * RESPONSES_PER_CELL + vectors) * round * (round + 1L);
        if (exactPrefix) {
            base.identityProbabilities().forEach((id, evidence) -> {
                if (targets.contains("identity:" + id) && evidence instanceof Probability.Baseline baseline
                        && !baseline.estimated()
                        && baseline.lower() == baseline.upper() && baseline.referenceReason() == null) {
                    masses.put("identity:" + id, baseline.lower());
                }
            });
        }
        for (var stratum : strata.keySet()) {
            var layer = new Layer();
            if (first) layer.histogram = histograms.get(stratum);
            for (var target : targets) {
                layer.counts.put(target, new Counts());
            }
            layers.put(stratum, layer);
        }
    }

    Set<String> prefix(List<Drop> output) {
        if (masses.isEmpty()) {
            return Set.of();
        }
        var present = new HashSet<String>();
        for (var drop : output) {
            present.add("identity:" + BuiltInRegistries.ITEM.getKey(drop.item()));
        }
        return present;
    }

    boolean commit(Stratum stratum, Set<String> prefix, List<Drop> output, Set<ItemStack> uncertain,
                   Map<Call, Integer> vector, Set<ResourceLocation> nativeChildren) {
        var layer = layers.get(stratum);
        var events = events(output, uncertain);
        if (layer.histogram != null) {
            layer.histogram.observe(vector, events.confirmed().keySet(), events.ambiguous(), nativeChildren);
        }
        for (var key : prefix) {
            if (masses.containsKey(key)) {
                layer.counts.get(key).prefix++;
            }
        }
        events.confirmed().forEach((key, quantity) -> {
            var counts = layer.counts.get(key);
            if (counts != null) {
                counts.confirmed++;
                counts.possible++;
                counts.quantity += quantity;
                if (masses.containsKey(key) && prefix.contains(key)) {
                    counts.retained++;
                }
            }
        });
        for (var key : events.ambiguous()) {
            var counts = layer.counts.get(key);
            if (counts != null && !events.confirmed().containsKey(key)) counts.possible++;
        }

        if (++layer.draws != layer.next) {
            return false;
        }
        var plan = new SequentialEstimate(layer.draws, responses);
        layer.counts.forEach((key, counts) -> counts.assess(plan, layer.draws, masses.getOrDefault(key, -1.0)));
        if (layer.histogram != null) layer.histogram.assess(plan, responses);
        layer.next = plan.next(layer.draws);
        return layer.next == 0;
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
            if (drop.approximateEnchant() && keepsEnchantments.test(item)) {
                signatures.forEach((key, id) -> {
                    if (id.equals(item)) ambiguous.add("item:" + key);
                });
            } else {
                var signature = drop.route().similarSignature(item);
                if (signature == null) signature = classify.apply(stack);
                confirmed.merge("item:" + signature.toStoredKey(), quantity, Long::sum);
            }
            if (drop.source() != null) confirmed.merge("group:" + drop.source(), quantity, Long::sum);
        }
        return new Events(confirmed, ambiguous);
    }

    boolean registered(LootResultSignature signature) {
        return signatures.containsKey(signature.toStoredKey());
    }

    ChildProbabilityMath.Composition composition() {
        return ChildProbabilityMath.combine(histograms);
    }

    Map<String, List<Probability.Layer>> results() {
        var output = new LinkedHashMap<>(completed);
        publish(output);
        return output;
    }

    private void publish(Map<String, List<Probability.Layer>> output) {
        for (var entry : layers.entrySet()) {
            var stratum = entry.getKey();
            var layer = entry.getValue();
            if (layer.next != 0) {
                continue;
            }
            layer.counts.forEach((key, counts) -> {
                var reading = new Probability.Layer(stratum.biome(), stratum.region(), counts.confirmed,
                        counts.possible, layer.draws, counts.quantity, counts.prefix, counts.retained,
                        masses.getOrDefault(key, -1.0), counts.confidence);
                output.computeIfAbsent(key, ignored -> new ArrayList<>()).add(reading);
            });
        }
    }

    record Stratum(ResourceLocation biome, int region) {}

    private record Events(Map<String, Long> confirmed, Set<String> ambiguous) {}

    private static final class Layer {
        private final Map<String, Counts> counts = new LinkedHashMap<>();
        private int draws;
        private int next = SequentialEstimate.FIRST;
        private @Nullable ChildProbabilityMath histogram;
    }

    private static final class Counts {
        private double previousLower = Double.NaN;
        private double previousUpper = Double.NaN;
        private Probability.@Nullable Confidence confidence;
        private int confirmed;
        private int possible;
        private long quantity;
        private int prefix;
        private int retained;

        private void assess(SequentialEstimate plan, int draws, double mass) {
            double lower = (double) confirmed / draws;
            double upper = (double) possible / draws;
            if (mass >= 0 && prefix > 0 && prefix < draws) {
                var present = plan.bounds(retained, prefix);
                var absent = plan.bounds(confirmed - retained, draws - prefix);
                lower = mass * retained / prefix + (1 - mass) * (confirmed - retained) / (draws - prefix);
                upper = lower;
                confidence = new Probability.Confidence(mass * present.lower() + (1 - mass) * absent.lower(),
                        mass * present.upper() + (1 - mass) * absent.upper());
            } else {
                confidence = new Probability.Confidence(plan.bounds(confirmed, draws).lower(),
                        plan.bounds(possible, draws).upper());
            }
            // 来源歧义本身不会随样本增加消失，分别控制两端的抽样误差。
            plan.assess(draws, lower, previousLower, lower - confidence.lower());
            plan.assess(draws, upper, previousUpper, confidence.upper() - upper);
            previousLower = lower;
            previousUpper = upper;
        }
    }
}
