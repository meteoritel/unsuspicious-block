package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.journal.catalog.ArchaeologyJournalServerCatalog;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.ItemDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Probability.Evidence;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultMatcher;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.SignatureExcludedComponents;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProbabilitySimulator.SimResult;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.function.Predicate;
import java.util.function.Function;

/** 单个场景的概率任务。主线程负责捕获规则，后台只读取已移交的规则与场景。 */
final class LootProbabilitySimulationJob {
    private static final int SAMPLE_BUDGET = 10_000;
    private static final Evidence UNKNOWN = new Probability.Unknown(UnknownReason.UNSUPPORTED_EXECUTION);
    private final ResourceLocation tableId;
    private final TableDefinition rawTable;
    private final ServerLevel level;
    private final SimulationScenario scenario;
    private final SimulationInput input;
    private SimResult result;
    private FutureTask<SimulationMeasurement> computation;
    private long captureNanos;
    private String diagnostics = "";

    LootProbabilitySimulationJob(ResourceLocation tableId, TableDefinition rawTable,
                                 ServerLevel level, SimulationScenario scenario, SimulationInput input) {
        this.tableId = tableId;
        this.rawTable = rawTable;
        this.level = level;
        this.scenario = scenario;
        this.input = input;
    }

    boolean advance(Executor executor) {
        if (this.result != null) return true;
        try {
            if (this.computation == null) {
                long start = System.nanoTime();
                try {
                    prepare();
                } finally {
                    this.captureNanos = System.nanoTime() - start;
                }
                executor.execute(this.computation);
            }
            if (!this.computation.isDone()) return false;
            this.result = new SimResult(this.tableId, this.input, this.computation.get(), true);
        } catch (LootProgramCompiler.UnsupportedRule rule) {
            this.diagnostics = "unsupported=" + rule.getMessage();
            this.result = new SimResult(this.tableId, this.input, unknownMeasurement(), true);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待战利品概率任务被中断", exception);
        } catch (ExecutionException | RuntimeException exception) {
            Throwable failure = exception instanceof ExecutionException ? exception.getCause() : exception;
            Constants.LOG.warn(Constants.LOG_TAG + "求值 {} 的输入 {} 失败", this.tableId,
                    this.input.key(), failure);
            this.result = SimResult.failure(this.tableId, this.input);
        }
        return true;
    }

    private void prepare() {
        var server = this.level.getServer();
        var table = server.reloadableRegistries().getLootTable(ResourceKey.create(Registries.LOOT_TABLE, this.tableId));
        var profile = this.input.params().applyTo(this.scenario.profile(), this.level.registryAccess());
        var paramSet = table.getParamSet();
        var compiler = new LootProgramCompiler(this.level, profile,
                paramSet.getAllowed().contains(LootContextParams.TOOL),
                paramSet.getAllowed().contains(LootContextParams.ORIGIN));
        LootProgram program = compiler.compile(this.tableId, Services.PLATFORM.lootSimulationModifiers(server, this.tableId));
        this.diagnostics = program.modifiers().stream().filter(rule -> Double.isNaN(rule.gate()))
                .findFirst().map(rule -> "unsupported=" + rule.id()).orElse("compiled");
        SignatureExcludedComponents exclusions = ArchaeologyJournalServerCatalog.signatureExclusions();
        FeatureFlagSet features = this.level.enabledFeatures();
        TableDefinition definition = this.rawTable;
        this.computation = new FutureTask<>(() -> measure(program, definition, exclusions, features));
    }

    private static SimulationMeasurement measure(LootProgram program, TableDefinition rawTable,
                                                 SignatureExcludedComponents exclusions, FeatureFlagSet features) {
        var evaluator = new LootProgramEvaluator(program);
        Predicate<ItemStack> enabled = stack -> stack.isItemEnabled(features);
        Map<String, LootResultSignature> signatures = new LinkedHashMap<>();
        Map<Item, List<LootResultSignature>> candidates = new HashMap<>();
        Map<LootResultSignature, ItemStack> previews = new HashMap<>();
        for (ItemDefinition item : rawTable.items()) {
            LootResultSignature signature = item.signature();
            signatures.put(signature.toStoredKey(), signature);
            candidates.computeIfAbsent(BuiltInRegistries.ITEM.get(signature.itemId()), ignored -> new ArrayList<>()).add(signature);
        }

        Map<String, LootResultSignature> discovered = new LinkedHashMap<>();
        evaluator.discover(stack -> {
            var options = candidates.getOrDefault(stack.getItem(), List.of());
            if (LootResultMatcher.resolve(stack, options,
                    signature -> previews.computeIfAbsent(signature, LootResultSignature::createPreviewStack)) != null) return;
            var signature = LootResultSignature.isActuallyEnchanted(stack)
                    ? LootResultSignature.enchantedApprox(BuiltInRegistries.ITEM.getKey(stack.getItem()))
                    : LootResultSignature.componentExact(stack, exclusions);
            String key = signature.toStoredKey();
            if (!signatures.containsKey(key)) discovered.putIfAbsent(key, signature);
        }, enabled);
        discovered.forEach((key, signature) -> {
            signatures.put(key, signature);
            candidates.computeIfAbsent(BuiltInRegistries.ITEM.get(signature.itemId()), ignored -> new ArrayList<>()).add(signature);
        });

        Map<String, Evidence> items = new LinkedHashMap<>();
        signatures.forEach((key, signature) -> {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            Item item = BuiltInRegistries.ITEM.get(signature.itemId());
            var options = candidates.get(item);
            var bounds = evaluator.item(stack -> signature.equals(LootResultMatcher.resolve(stack, options,
                            candidate -> previews.computeIfAbsent(candidate, LootResultSignature::createPreviewStack))),
                    item, enabled);
            if (discovered.containsKey(key) && bounds.upper() == 0) return;
            items.put(key, value(bounds, evaluator.uncertainty()));
        });
        discovered.keySet().retainAll(items.keySet());
        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>();
        rawTable.childTables().forEach(child -> {
            var bounds = evaluator.child(child, enabled);
            children.put(child, value(bounds, evaluator.uncertainty()));
        });
        var exact = new SimulationMeasurement(items, children, discovered, discovered.keySet(), Map.of());
        if (items.values().stream().noneMatch(LootProbabilitySimulationJob::exhausted)
                && children.values().stream().noneMatch(LootProbabilitySimulationJob::exhausted)) return exact;
        return sample(program, enabled, exact, stack -> {
            var signature = LootResultMatcher.resolve(stack, candidates.getOrDefault(stack.getItem(), List.of()),
                    candidate -> previews.computeIfAbsent(candidate, LootResultSignature::createPreviewStack));
            return signature == null ? LootResultSignature.componentExact(stack, exclusions) : signature;
        });
    }

    private static SimulationMeasurement sample(LootProgram program, Predicate<ItemStack> enabled,
                                                SimulationMeasurement partial,
                                                Function<ItemStack, LootResultSignature> match) {
        var sampler = new LootProgramSampler(program, enabled);
        if (!sampler.supportsProgram()) return partial;
        Map<String, Integer> hits = new HashMap<>();
        Map<ResourceLocation, Integer> childHits = new HashMap<>();
        Map<String, LootResultSignature> discovered = new LinkedHashMap<>(partial.discoveredSignatures());
        try {
            for (int i = 0; i < SAMPLE_BUDGET; i++) {
                var roll = sampler.roll();
                Set<String> seen = new HashSet<>();
                for (ItemStack stack : roll.items()) {
                    if (stack.isEmpty()) continue;
                    var signature = match.apply(stack);
                    String key = signature.toStoredKey();
                    if (seen.add(key)) hits.merge(key, 1, Integer::sum);
                    if (!partial.itemProbabilities().containsKey(key)) discovered.putIfAbsent(key, signature);
                }
                for (ResourceLocation child : roll.children()) childHits.merge(child, 1, Integer::sum);
            }
        } catch (LootProgramSampler.Unavailable unavailable) {
            return partial;
        }
        Map<String, Evidence> items = new LinkedHashMap<>(partial.itemProbabilities());
        items.replaceAll((key, value) -> exhausted(value)
                ? new Probability.Sampled(hits.getOrDefault(key, 0), SAMPLE_BUDGET) : value);
        discovered.forEach((key, signature) -> items.putIfAbsent(key,
                new Probability.Sampled(hits.getOrDefault(key, 0), SAMPLE_BUDGET)));
        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>(partial.childProbabilities());
        children.replaceAll((child, value) -> exhausted(value)
                ? new Probability.Sampled(childHits.getOrDefault(child, 0), SAMPLE_BUDGET) : value);
        return new SimulationMeasurement(items, children, discovered, discovered.keySet(), Map.of());
    }

    private SimulationMeasurement unknownMeasurement() {
        Map<String, Evidence> items = new LinkedHashMap<>();
        for (ItemDefinition item : this.rawTable.items()) items.put(item.signature().toStoredKey(), UNKNOWN);
        Map<ResourceLocation, Evidence> children = new LinkedHashMap<>();
        for (var child : this.rawTable.childTables()) children.put(child, UNKNOWN);
        return new SimulationMeasurement(items, children, Map.of(), Set.of(), Map.of());
    }

    private static Evidence value(LootProgramEvaluator.Bounds bounds, UnknownReason uncertainty) {
        double lower = LootProbabilityMath.clamp(bounds.lower());
        double upper = LootProbabilityMath.clamp(Math.max(lower, bounds.upper()));
        if (lower == upper) return new Probability.Exact(lower);
        if (lower == 0 && upper == 1) return Probability.unknown(uncertainty);
        return new Probability.Interval(lower, upper, uncertainty);
    }

    private static boolean exhausted(Evidence evidence) {
        return evidence instanceof Probability.Unknown(var reason) && reason == UnknownReason.BUDGET_EXHAUSTED;
    }

    void cancel() {
        if (this.computation != null) this.computation.cancel(true);
    }

    SimResult result() {
        return this.result;
    }

    String metricsSummary() {
        return this.diagnostics + ", capture_us=" + this.captureNanos / 1_000;
    }
}
