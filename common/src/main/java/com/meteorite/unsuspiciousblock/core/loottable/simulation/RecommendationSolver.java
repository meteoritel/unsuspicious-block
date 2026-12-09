package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootLuck;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LuckGrid;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.LootAcquisitionPath;
import net.minecraft.util.Mth;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.Recommendation;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ScenarioBranchCatalog.Candidate;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * 沿条件树惰性构造需求，只搜索请求范围内的完整路径及其引用参数。
 */
public final class RecommendationSolver {
    private static final int MAX_ATTEMPTS = 2048;
    private static final long TIME_BUDGET_NANOS = 15_000_000L;

    private RecommendationSolver() {
    }

    /**
     * 结束原因区分已知冲突、尚未解释的规则与搜索截断。
     */
    public enum Outcome {FOUND, UNSUPPORTED, BUDGET_EXHAUSTED, NO_CANDIDATE}

    /**
     * 成功附带路径归属；未知诊断保留条件身份或幸运原因。
     */
    public record Result(Outcome outcome, @Nullable Recommendation recommendation, List<String> reasons) {
        public Result {
            reasons = List.copyOf(reasons);
        }
    }

    /**
     * 使用生产预算；候选范围由同代分支索引解析，求解器不扩大范围。
     */
    public static Result solve(List<Candidate> candidates, SimulationConstraintCatalog catalog, SimulationInput current,
                               HolderLookup.Provider registries) {
        return solve(candidates, catalog, current, registries, MAX_ATTEMPTS, TIME_BUDGET_NANOS, System::nanoTime);
    }

    /**
     * 可注入预算与时钟以确定性验证搜索终态，时间单位为纳秒。
     */
    public static Result solve(List<Candidate> candidates, SimulationConstraintCatalog catalog, SimulationInput current,
                               HolderLookup.Provider registries, int maxAttempts, long duration, LongSupplier clock) {
        Budget budget = new Budget(maxAttempts, duration, clock);
        Set<String> unknown = new LinkedHashSet<>();
        var issued = new LinkedHashSet<String>();
        catalog.conditions().forEach(option -> issued.add(option.id()));
        var currentWorld = catalog.worldSelection(current);
        for (Candidate candidate : candidates) {
            if (!budget.take()) break;
            LootAcquisitionPath path = candidate.path();
            if (!path.active(current.disabledMods())) continue;
            boolean knownLuck = path.luckRequirements().isEmpty()
                    ? knownEntranceLuck(candidate, current.params().luck())
                        || !path.luckAffected() && (path.luckGate() == null || path.luckGate().isTrivial())
                    : path.luckRequirements().stream().allMatch(spec -> spec.rolls() != null && spec.bonusRolls() != null)
                    && numericPath(path, current.params().luck());
            if (!path.luckImpossible() && knownLuck
                    && ScenarioConditionEvaluator.evaluate(path.allConditions(), current, currentWorld, registries) == ConditionTree.Truth.TRUE)
                return found(candidate, current, unknown);
        }
        List<Candidate> ordered = new ArrayList<>(candidates);
        ordered.sort(Comparator.comparing(candidate -> !candidate.path().active(current.disabledMods())));
        for (Candidate candidate : ordered) {
            if (!budget.take()) break;
            LootAcquisitionPath path = candidate.path();
            List<String> disabled = path.active(current.disabledMods()) ? current.disabledMods()
                    : current.disabledMods().stream().filter(mod -> !mod.equals(path.modifierSource())).toList();
            Float luck = jointLuck(candidate, current.params().luck(), budget, unknown);
            if (luck == null) continue;
            var preferred = catalog.resolve(current.enabledConditions(), disabled, new ScenarioParams(luck,
                    current.params().toolId(), current.params().toolEnchantments()), current.environment());
            if (preferred.isPresent()
                    && ScenarioConditionEvaluator.evaluate(path.allConditions(), preferred.get(), catalog.worldSelection(preferred.get()), registries)
                    == ConditionTree.Truth.TRUE)
                return found(candidate, preferred.get(), unknown);
            Supplier<Stream<Requirement>> alternatives = requirements(path.allConditions(), budget);
            Iterator<Requirement> iterator = alternatives.get().iterator();
            while (!budget.exhausted() && iterator.hasNext()) {
                Requirement requirement = iterator.next();
                List<String> enabled = new ArrayList<>(requirement.apply(current.enabledConditions(), issued));
                var candidateGroups = catalog.worldConstraints().groupsFor(
                        catalog.controls(), requirement.environment().keySet());
                for (var group : candidateGroups) {
                    if (group.requiresPlayer() && group.sourcesActive(disabled)) {
                        enabled.remove(ConditionOption.negativeId(LootHost.PLAYER_CONTEXT.key()));
                    }
                }
                var groups = candidateGroups.stream().filter(group -> group.active(disabled, enabled)).toList();
                List<ToolOption> tools = new ArrayList<>(catalog.tools());
                tools.sort(Comparator.comparing(tool -> !tool.id().equals(current.params().toolId())));
                if (!requirement.equipment()) tools.removeIf(tool -> !tool.id().equals(current.params().toolId()));
                Map<ResourceLocation, List<Integer>> domains = levelDomains(requirement, catalog, current.params());
                for (ToolOption tool : tools) {
                    Search search = new Search(path, catalog, registries, enabled, disabled, current.environment(), luck, tool.id(),
                            groups, List.copyOf(domains.entrySet()), budget, unknown);
                    SimulationInput found = search.levels(0, new LinkedHashMap<>(current.params().toolEnchantments()));
                    if (found != null) return found(candidate, found, unknown);
                    if (budget.exhausted()) break;
                }
            }
            if (budget.exhausted()) break;
        }
        return new Result(budget.exhausted() ? Outcome.BUDGET_EXHAUSTED
                : unknown.isEmpty() ? Outcome.NO_CANDIDATE : Outcome.UNSUPPORTED, null, List.copyOf(unknown));
    }

    private static Result found(Candidate candidate, SimulationInput input, Set<String> unknown) {
        return new Result(Outcome.FOUND, new Recommendation(input,
                new Recommendation.Witness(candidate.branchReference(), candidate.kind(), candidate.target(),
                        candidate.itemSignature(), candidate.pathId())), List.copyOf(unknown));
    }

    private record Leaf(LootConditionInfo condition, boolean negated) {
    }

    private record Requirement(Map<String, Boolean> environment, List<Leaf> leaves) {
        static Requirement empty() {
            return new Requirement(Map.of(), List.of());
        }

        @Nullable Requirement merge(Requirement other) {
            Map<String, Boolean> values = new LinkedHashMap<>(environment);
            for (var entry : other.environment.entrySet()) {
                Boolean previous = values.putIfAbsent(entry.getKey(), entry.getValue());
                if (previous != null && !previous.equals(entry.getValue())) return null;
            }
            List<Leaf> combined = new ArrayList<>(leaves);
            combined.addAll(other.leaves);
            return new Requirement(values, combined);
        }

        List<String> apply(List<String> preferred, Set<String> issued) {
            Set<String> enabled = new LinkedHashSet<>(preferred);
            environment.forEach((id, value) -> {
                if (!value) enabled.remove(id);
                else if (issued.contains(id)) enabled.add(id);
            });
            return SimulationInput.canonicalize(List.copyOf(enabled));
        }

        boolean equipment() {
            return leaves.stream().anyMatch(leaf -> leaf.condition().semantics() instanceof ConditionSemantics.ToolPredicate
                    || leaf.condition().semantics() instanceof ConditionSemantics.EnchantedChance
                    || leaf.condition().semantics() instanceof ConditionSemantics.ToolAbility);
        }
    }

    private static Supplier<Stream<Requirement>> requirements(List<LootConditionInfo> conditions, Budget budget) {
        ConditionTree.Algebra<Supplier<Stream<Requirement>>> algebra = new ConditionTree.Algebra<>() {
            public Supplier<Stream<Requirement>> leaf(LootConditionInfo node, boolean negated) {
                if (node.semantics() instanceof ConditionSemantics.Controlled controlled && ConditionIdentity.isStable(node)) {
                    String key = node.identity().key();
                    Map<String, Boolean> outcomes = controlled.explicit()
                            ? Map.of(key, !negated, ConditionOption.negativeId(key), negated) : Map.of(key, !negated);
                    return () -> Stream.of(new Requirement(outcomes, List.of()));
                }
                return () -> Stream.of(new Requirement(Map.of(), List.of(new Leaf(node, negated))));
            }

            public Supplier<Stream<Requirement>> identity(boolean conjunction) {
                return conjunction ? () -> Stream.of(Requirement.empty()) : Stream::empty;
            }

            public Supplier<Stream<Requirement>> combine(boolean conjunction, Supplier<Stream<Requirement>> left,
                                                         Supplier<Stream<Requirement>> right) {
                if (!conjunction)
                    return () -> Stream.concat(left.get(), right.get()).takeWhile(ignored -> budget.take());
                return () -> left.get().flatMap(a -> right.get().takeWhile(ignored -> budget.take())
                        .map(a::merge).filter(Objects::nonNull));
            }

            public boolean isTerminal(boolean conjunction, Supplier<Stream<Requirement>> value) {
                return false;
            }

            public boolean canVisit(LootConditionInfo node) {
                return budget.take();
            }

            public Supplier<Stream<Requirement>> unknown(LootConditionInfo node) {
                return Stream::empty;
            }
        };
        Supplier<Stream<Requirement>> result = algebra.identity(true);
        for (LootConditionInfo condition : conditions)
            result = algebra.combine(true, result, ConditionTree.fold(condition, false, algebra));
        return result;
    }

    private static Map<ResourceLocation, List<Integer>> levelDomains(Requirement requirement,
                                                                     SimulationConstraintCatalog catalog, ScenarioParams current) {
        Map<ResourceLocation, Set<Integer>> boundaries = new LinkedHashMap<>();
        for (Leaf leaf : requirement.leaves()) {
            if (leaf.condition().semantics() instanceof ConditionSemantics.EnchantedChance(
                    var enchantment, var probabilities
            )) {
                for (int level = 0; level < probabilities.size(); level++)
                    boundary(boundaries, catalog, enchantment, level);
            } else if (leaf.condition().semantics() instanceof ConditionSemantics.ToolPredicate tool) {
                for (var enchantment : tool.appliedEnchantments()) {
                    Set<ResourceLocation> ids = enchantment.anyEnchantment() ? catalog.enchantmentMaxLevels().keySet() : enchantment.ids();
                    for (ResourceLocation id : ids) {
                        boundary(boundaries, catalog, id, 0);
                        boundary(boundaries, catalog, id, 1);
                        boundary(boundaries, catalog, id, enchantment.min());
                        if (enchantment.max() < Integer.MAX_VALUE)
                            boundary(boundaries, catalog, id, enchantment.max() + 1);
                    }
                }
            }
        }
        Map<ResourceLocation, List<Integer>> domains = new LinkedHashMap<>();
        boundaries.entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator.comparing(ResourceLocation::toString)))
                .forEach(entry -> {
                    Set<Integer> levels = new LinkedHashSet<>();
                    levels.add(current.toolEnchantments().getOrDefault(entry.getKey(), 0));
                    entry.getValue().stream().sorted().forEach(levels::add);
                    domains.put(entry.getKey(), List.copyOf(levels));
                });
        return domains;
    }

    private static void boundary(Map<ResourceLocation, Set<Integer>> domains, SimulationConstraintCatalog catalog,
                                 ResourceLocation id, int level) {
        Integer max = catalog.enchantmentMaxLevels().get(id);
        if (max != null && level >= 0 && level <= max)
            domains.computeIfAbsent(id, ignored -> new LinkedHashSet<>()).add(level);
    }

    private record Search(LootAcquisitionPath path, SimulationConstraintCatalog catalog,
                          HolderLookup.Provider registries, List<String> enabled,
                          List<String> disabled,
                          SimulationInput.Environment environment, float luck, ResourceLocation tool,
                          List<ExclusiveScenarioGroup> groups,
                          List<Map.Entry<ResourceLocation, List<Integer>>> domains, Budget budget,
                          Set<String> unknown) {
        @Nullable SimulationInput levels(int index, Map<ResourceLocation, Integer> values) {
            if (!budget.take()) return null;
            if (index < domains.size()) {
                var domain = domains.get(index);
                Integer previous = values.get(domain.getKey());
                for (int value : domain.getValue()) {
                    if (value == 0) values.remove(domain.getKey());
                    else values.put(domain.getKey(), value);
                    SimulationInput found = levels(index + 1, values);
                    if (found != null) return found;
                    if (budget.exhausted()) break;
                }
                if (previous == null) values.remove(domain.getKey());
                else values.put(domain.getKey(), previous);
                return null;
            }
            var params = new ScenarioParams(luck, tool, values);
            if (environment != SimulationInput.Environment.CONCRETE) {
                var inScope = evaluate(enabled, params, environment);
                if (inScope != null) return inScope;
            }
            return groups(0, new LinkedHashSet<>(enabled), params);
        }

        private @Nullable SimulationInput groups(int index, Set<String> selected, ScenarioParams params) {
            if (!budget.take()) return null;
            if (index == groups.size()) {
                return evaluate(List.copyOf(selected), params, SimulationInput.Environment.CONCRETE);
            }
            var group = groups.get(index);
            var preferred = group.options().stream().map(ExclusiveScenarioGroup.Option::id)
                    .filter(selected::contains).findFirst().orElse(group.defaultOptionId());
            var ordered = new LinkedHashSet<String>();
            ordered.add(preferred);
            group.options().forEach(option -> ordered.add(option.id()));

            var next = new LinkedHashSet<>(selected);
            next.removeAll(ordered);
            for (String id : ordered) {
                next.add(id);
                var found = groups(index + 1, next, params);
                if (found != null) return found;
                next.remove(id);
                if (budget.exhausted()) break;
            }
            return null;
        }

        private @Nullable SimulationInput evaluate(List<String> selected, ScenarioParams params,
                                                   SimulationInput.Environment scope) {
            var input = catalog.resolve(selected, disabled, params, scope);
            if (input.isEmpty()) return null;
            var valid = input.get();
            var world = catalog.worldSelection(valid);
            ConditionTree.Truth truth = ScenarioConditionEvaluator.evaluate(path.allConditions(), valid, world, registries);
            if (truth == ConditionTree.Truth.TRUE) return valid;
            if (truth == ConditionTree.Truth.UNKNOWN) for (LootConditionInfo condition : path.allConditions())
                ConditionTree.walkLogic(condition, node -> {
                    if (node.kind() == ConditionTree.Kind.LEAF
                            && ScenarioConditionEvaluator.evaluate(node, valid, world, registries) == ConditionTree.Truth.UNKNOWN)
                        unknown.add(node.identity().key());
                });
            return null;
        }
    }

    private static boolean knownEntranceLuck(Candidate candidate, float luck) {
        var gate = candidate.path().luckGate();
        return candidate.kind().equals("table") && candidate.itemSignature().isEmpty()
                && gate != null && !gate.rangeLimited()
                && ScenarioConditionEvaluator.isLuckSatisfied(gate, luck);
    }

    private static @Nullable Float jointLuck(Candidate candidate, float current, Budget budget, Set<String> unknown) {
        var path = candidate.path();
        if (path.luckImpossible()) return null;
        if (candidate.kind().equals("table") && candidate.itemSignature().isEmpty()) {
            var gate = path.luckGate();
            if (knownEntranceLuck(candidate, current)) return current;
            if (gate != null && !gate.rangeLimited() && gate.minLuck().isPresent()) {
                return LuckGrid.quantize((float) gate.minLuck().getAsDouble());
            }
        }
        if (path.luckRequirements().isEmpty()) {
            if (!path.luckAffected() && (path.luckGate() == null || path.luckGate().isTrivial())) return current;
            unknown.add("luck_requirements");
            return null;
        }
        if (path.luckRequirements().stream().anyMatch(spec -> spec.rolls() == null || spec.bonusRolls() == null)) {
            unknown.add("luck_provider");
            return null;
        }
        if (numericPath(path, current)) return current;
        for (int i = 0; i <= LuckGrid.MAX_STEP - LuckGrid.MIN_STEP; i++) {
            if (!budget.take()) return null;
            int step = i <= LuckGrid.MAX_STEP ? i : LuckGrid.MAX_STEP - i;
            float luck = LuckGrid.atStep(step);
            if (numericPath(path, luck)) return luck;
        }
        return null;
    }

    private static boolean numericPath(LootAcquisitionPath path, float luck) {
        for (var spec : path.luckRequirements()) {
            if (LootLuck.weight(spec.weight(), spec.quality(), luck) == 0) return false;
            int base = Mth.floor(Objects.requireNonNull(spec.rolls()).floatValue());
            int bonus = LootLuck.bonusRolls(Objects.requireNonNull(spec.bonusRolls()).floatValue(), luck);
            if (LootLuck.rolls(base, bonus) == 0) return false;
        }
        return true;
    }

    private static final class Budget {
        private final int maxAttempts;
        private final long deadline;
        private final LongSupplier clock;
        private int attempts;
        private boolean exhausted;

        Budget(int maxAttempts, long duration, LongSupplier clock) {
            this.maxAttempts = maxAttempts;
            this.clock = clock;
            deadline = clock.getAsLong() + duration;
        }

        boolean take() {
            if (attempts >= maxAttempts || clock.getAsLong() >= deadline) {
                exhausted = true;
                return false;
            }
            attempts++;
            return true;
        }

        boolean exhausted() {
            return exhausted;
        }
    }
}
