package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import net.minecraft.advancements.critereon.LocationPredicate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** 场景约束下的有限世界读取域。每个区域贯穿一次完整的表和规则链求值。 */
record LootEnvironment(Map<Read, Set<ResourceLocation>> domains, Set<Test> deferred) {
    private static final int MAX_REGIONS = 32;
    private static final int MAX_SHAPES = 4096;
    record Read(Optional<EntityTarget> entity, boolean biome, boolean truncate, BlockPos offset) {}
    private record Test(Read read, Set<ResourceLocation> matches) {}

    record Plan(List<LootEnvironment> regions, boolean complete) {}

    static Plan plan(ResourceLocation table, SimulationInput input, SimulationProfile profile,
                     LootHost host, LootTableSourceSnapshot sources, LootRuleSet rules) {
        Set<Test> tests = new LinkedHashSet<>();
        Map<LootItemCondition, Boolean> fixed = new LinkedHashMap<>();
        Consumer<LootItemCondition> collect = condition -> collect(condition, profile, tests, fixed);
        var pending = new ArrayDeque<ResourceLocation>();
        pending.add(table);
        for (var rule : rules.forTable(table)) {
            if (input.disabledMods().contains(rule.id().getNamespace())) continue;
            rule.conditions().forEach(collect);
            for (var path : rules.matchingPaths(rule, table)) {
                if (path.parameters().stream().anyMatch(test -> host.test(test, profile).chance() == 0)) continue;
                path.conditions().forEach(collect);
                for (var draw : path.weightedDraws()) {
                    draw.choices().forEach(choice -> choice.conditions().forEach(collect));
                }
                path.draws().forEach(draw -> pending.add(draw.table()));
            }
        }

        var visited = new LinkedHashSet<ResourceLocation>();
        var work = new ShapeWork();
        while (!pending.isEmpty() && work.remaining > 0) {
            var current = pending.removeFirst();
            if (!visited.add(current)) continue;
            var shape = sources.shape(current);
            scan(shape, collect, work);
            shape.calls().forEach(site -> pending.add(site.target()));
        }

        Map<Read, Set<ResourceLocation>> domains = new LinkedHashMap<>();
        LootTableContextPrior prior = input.environment() == SimulationInput.Environment.NATURAL
                ? sources.contextPrior(table) : null;
        if (prior != null) {
            domains.put(new Read(prior.entity(), false, false, BlockPos.ZERO), Set.of(prior.dimension()));
            if (!prior.biomes().isEmpty()) {
                domains.put(new Read(prior.entity(), true, prior.truncate(), BlockPos.ZERO), Set.copyOf(prior.biomes()));
            }
        }
        domains.keySet().removeIf(read -> !available(read, host, profile));
        for (var test : tests) {
            var read = test.read();
            if (available(read, host, profile)) {
                domains.computeIfAbsent(read, key -> sources.environmentDomain(key.biome()));
            }
        }
        for (var entry : fixed.entrySet()) {
            var constraints = facts(entry.getKey());
            if (!entry.getValue() && constraints.size() != 1) continue;
            for (var test : constraints) {
                domains.computeIfPresent(test.read(), (read, domain) -> subset(domain, test.matches(), entry.getValue()));
            }
        }
        if (domains.values().stream().anyMatch(Set::isEmpty)) return new Plan(List.of(), true);

        List<LootEnvironment> regions = new ArrayList<>();
        regions.add(new LootEnvironment(Map.copyOf(domains), Set.of()));
        Set<Test> deferred = new LinkedHashSet<>();
        boolean complete = work.remaining > 0;
        for (Test test : tests) {
            if (!domains.containsKey(test.read())) continue;
            List<LootEnvironment> next = new ArrayList<>();
            for (var region : regions) {
                var current = region.domains().get(test.read());
                var positive = subset(current, test.matches(), true);
                var negative = subset(current, test.matches(), false);
                if (positive.isEmpty() || negative.isEmpty()) next.add(region);
                else {
                    next.add(region.with(test.read(), positive));
                    next.add(region.with(test.read(), negative));
                }
            }
            if (next.size() > MAX_REGIONS) {
                deferred.add(test);
                complete = false;
                continue;
            }
            regions = next;
        }
        var unresolved = Set.copyOf(deferred);
        return new Plan(regions.stream().map(region -> new LootEnvironment(region.domains(), unresolved))
                .filter(region -> fixed.entrySet().stream().noneMatch(entry ->
                        Boolean.valueOf(!entry.getValue()).equals(region.outcome(entry.getKey())))).toList(), complete);
    }

    static boolean conflicts(List<ConditionOption> options, List<String> enabled, @Nullable LootTableContextPrior prior) {
        var selected = Set.copyOf(enabled);
        Map<Read, Set<ResourceLocation>> allowed = new LinkedHashMap<>();
        if (prior != null) {
            allowed.put(new Read(prior.entity(), false, false, BlockPos.ZERO), Set.of(prior.dimension()));
            if (!prior.biomes().isEmpty()) {
                allowed.put(new Read(prior.entity(), true, prior.truncate(), BlockPos.ZERO), Set.copyOf(prior.biomes()));
            }
        }
        Map<Read, Set<ResourceLocation>> denied = new LinkedHashMap<>();
        for (var option : options) {
            if (!selected.contains(option.id()) || option.condition().source() == null) continue;
            var constraints = facts(option.condition().source());
            if (option.inverted() && constraints.size() != 1) continue;
            for (var test : constraints) {
                if (option.inverted()) denied.computeIfAbsent(test.read(), ignored -> new LinkedHashSet<>()).addAll(test.matches());
                else allowed.merge(test.read(), test.matches(), (left, right) -> subset(left, right, true));
            }
        }
        return allowed.entrySet().stream().anyMatch(entry ->
                denied.getOrDefault(entry.getKey(), Set.of()).containsAll(entry.getValue()));
    }

    private LootEnvironment with(Read read, Set<ResourceLocation> domain) {
        var copy = new LinkedHashMap<>(domains);
        copy.put(read, domain);
        return new LootEnvironment(Map.copyOf(copy), deferred);
    }

    boolean deferred(LootItemCondition condition) {
        return !deferred.isEmpty() && facts(condition).stream().anyMatch(deferred::contains);
    }

    @Nullable Boolean outcome(LootItemCondition condition) {
        var facts = facts(condition);
        if (facts.isEmpty()) return null;
        boolean unknown = false;
        for (var test : facts) {
            var domain = domains.get(test.read());
            if (domain == null) {
                unknown = true;
                continue;
            }
            if (domain.stream().noneMatch(test.matches()::contains)) return false;
            unknown |= !test.matches().containsAll(domain);
        }
        return unknown ? null : Boolean.TRUE;
    }

    private static boolean available(Read read, LootHost host, SimulationProfile profile) {
        if (read.biome() && !host.origin()) return false;
        return read.entity().isEmpty()
                || host.test(new ParameterTest(read.entity().get().getParam(), true), profile).equals(LootProgram.Gate.ALWAYS);
    }

    private static Set<ResourceLocation> subset(Set<ResourceLocation> domain, Set<ResourceLocation> match, boolean in) {
        return domain.stream().filter(id -> match.contains(id) == in).collect(Collectors.toUnmodifiableSet());
    }

    private static void collect(LootItemCondition condition, SimulationProfile profile, Set<Test> tests,
                                Map<LootItemCondition, Boolean> fixed) {
        var facts = facts(condition);
        if (!facts.isEmpty()) {
            tests.addAll(facts);
            Boolean outcome = profile.conditionOutcome(condition);
            if (outcome != null) fixed.put(condition, outcome);
        }
        switch (condition) {
            case AllOfCondition all -> all.terms.forEach(term -> collect(term, profile, tests, fixed));
            case AnyOfCondition any -> any.terms.forEach(term -> collect(term, profile, tests, fixed));
            case InvertedLootItemCondition inverted -> collect(inverted.term(), profile, tests, fixed);
            default -> {}
        }
    }

    private static List<Test> facts(LootItemCondition condition) {
        if (condition instanceof AnyOfCondition any) {
            Test first = null;
            var ids = new LinkedHashSet<ResourceLocation>();
            for (var term : any.terms) {
                var facts = facts(term);
                if (facts.size() != 1) return List.of();
                var child = facts.getFirst();
                if (first != null && !first.read().equals(child.read())) return List.of();
                first = child;
                ids.addAll(child.matches());
            }
            return first == null ? List.of() : List.of(new Test(first.read(), Set.copyOf(ids)));
        }
        Optional<EntityTarget> entity = Optional.empty();
        boolean truncate = false;
        if (condition instanceof LootWorldCondition(var role, var truncateOrigin, var vanilla)) {
            entity = role;
            truncate = truncateOrigin;
            condition = vanilla;
        }
        if (!(condition instanceof LocationCheck(var location, var offset)) || location.isEmpty()) return List.of();
        LocationPredicate predicate = location.get();
        if (predicate.position().isPresent() || predicate.structures().isPresent() || predicate.smokey().isPresent()
                || predicate.light().isPresent() || predicate.block().isPresent() || predicate.fluid().isPresent()
                || predicate.canSeeSky().isPresent()) return List.of();
        List<Test> result = new ArrayList<>(2);
        if (predicate.dimension().isPresent()) {
            result.add(new Test(new Read(entity, false, false, BlockPos.ZERO), Set.of(predicate.dimension().get().location())));
        }
        if (predicate.biomes().isPresent()) {
            var ids = new LinkedHashSet<ResourceLocation>();
            for (var holder : predicate.biomes().get()) {
                var key = holder.unwrapKey();
                if (key.isEmpty()) return List.of();
                ids.add(key.get().location());
            }
            result.add(new Test(new Read(entity, true, truncate, offset), Set.copyOf(ids)));
        }
        return result;
    }

    private static void scan(TableShape shape, Consumer<LootItemCondition> collect, ShapeWork work) {
        if (--work.remaining < 0) return;
        functions(shape.table().functions, collect);
        for (var pool : shape.pools()) {
            if (--work.remaining < 0) return;
            pool.pool().conditions.forEach(collect);
            functions(pool.pool().functions, collect);
            for (var entry : pool.entries()) scan(entry, collect, work);
        }
    }

    private static void scan(EntryShape shape, Consumer<LootItemCondition> collect, ShapeWork work) {
        if (--work.remaining < 0) return;
        shape.entry().conditions.forEach(collect);
        if (shape.entry() instanceof LootPoolSingletonContainer leaf) functions(leaf.functions, collect);
        if (shape.inline() != null) scan(shape.inline(), collect, work);
        for (var child : shape.children()) scan(child, collect, work);
    }

    private static void functions(List<LootItemFunction> functions, Consumer<LootItemCondition> collect) {
        for (var function : functions) {
            if (function instanceof LootItemConditionalFunction conditional) conditional.predicates.forEach(collect);
        }
    }

    private static final class ShapeWork {
        int remaining = MAX_SHAPES;
    }
}
