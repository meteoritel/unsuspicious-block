package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.ExclusiveScenarioGroup.Axis;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.SimulationInput.Environment;
import net.minecraft.advancements.critereon.LocationPredicate;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.WeatherCheck;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 场景约束下的有限世界读取域。每个区域贯穿一次完整的表和规则链求值。 */
record LootEnvironment(Map<Read, Set<ResourceLocation>> domains, boolean concrete) {
    private static final int MAX_REGIONS = 128;
    private static final int MAX_SHAPES = 4096;
    static final ResourceLocation NO_RAIN = ResourceLocation.withDefaultNamespace("no_rain");
    static final ResourceLocation RAIN = ResourceLocation.withDefaultNamespace("rain");
    static final ResourceLocation THUNDER = ResourceLocation.withDefaultNamespace("thunder");
    private static final Set<ResourceLocation> WEATHER = Set.of(NO_RAIN, RAIN, THUNDER);

    private static final ResourceLocation OVERWORLD = ResourceLocation.withDefaultNamespace("overworld");
    private static final ResourceLocation PLAINS = ResourceLocation.withDefaultNamespace("plains");

    record Read(Optional<EntityTarget> entity, Axis kind, boolean truncate, BlockPos offset) {
        Set<ResourceLocation> domain(LootTableSourceSnapshot sources) {
            return switch (kind) {
                case DIMENSION -> sources.environmentDomain(false);
                case BIOME -> sources.environmentDomain(true);
                case WEATHER -> WEATHER;
                case TIME -> throw new IllegalStateException("Time domain requires table predicates");
            };
        }
    }
    record Test(Read read, Set<ResourceLocation> matches) {}
    private record GuardGroup(List<LootItemCondition> guards, List<Test> tests) {}

    record Plan(List<LootEnvironment> regions, Set<ResourceLocation> sensitiveTables, boolean complete) {}

    private record TableCall(ResourceLocation id, @Nullable ResourceLocation modifierQuery) {
        static TableCall draw(ResourceLocation table, LootCallSite.Kind kind, @Nullable LootInvocationPlan.FreshContext fresh,
                              ResourceLocation parentQuery) {
            return new TableCall(table, kind.runsModifiers() ? fresh == null ? parentQuery : table : null);
        }
    }

    private static void collectModifiers(ResourceLocation table, List<LootModifierRule> modifiers,
                                         SimulationInput input, @Nullable LootHost host, LootRuleSet rules,
                                         Consumer<List<LootItemCondition>> recordGroup, ArrayDeque<TableCall> pending,
                                         ShapeWork work) {
        for (var rule : modifiers) {
            if (work.remaining-- <= 0) return;
            if (input.disabledMods().contains(rule.id().getNamespace())) continue;
            recordGroup.accept(rule.conditions());
            if (rule.domain() != null) {
                for (var indexed : rules.matchingBranches(rule, table)) {
                    if (work.remaining-- <= 0) return;
                    var branch = indexed.branch();
                    if (host != null && branch.requirements().stream().anyMatch(value -> host.test(value).chance() == 0)) continue;
                    var conditions = combine(rule.conditions(), branch.conditions());
                    recordGroup.accept(conditions);
                    switch (branch.effect()) {
                        case RuleEffect.InvokeTable call -> pending.add(TableCall.draw(call.table(), call.kind(), call.freshContext(), table));
                        case RuleEffect.WeightedSelect selection -> selection.choices().forEach(choice ->
                                recordGroup.accept(combine(conditions, choice.conditions())));
                        case RuleEffect.NoOp ignored -> {}
                        case RuleEffect.AppendItems ignored -> {}
                        case RuleEffect.ReplaceAll ignored -> {}
                        case RuleEffect.RemoveItem ignored -> {}
                        case RuleEffect.OpaqueEffect ignored -> {}
                    }
                }
                continue;
            }
            for (var terminal : rule.partition().terminals()) {
                if (terminal.unchanged() && !terminal.incomplete()
                        && terminal.tables().stream().allMatch(test -> test.passes(table))
                        && (host == null || terminal.parameters().stream().allMatch(test -> host.test(test).chance() > 0))) {
                    recordGroup.accept(combine(rule.conditions(), terminal.conditions()));
                }
            }
            for (var path : rules.matchingPaths(rule, table)) {
                if (host != null && path.parameters().stream().anyMatch(test -> host.test(test).chance() == 0)) continue;
                var combined = combine(rule.conditions(), path.conditions());
                recordGroup.accept(combined);
                for (var draw : path.weightedDraws()) {
                    for (var choice : draw.choices()) {
                        if (!choice.conditions().isEmpty()) recordGroup.accept(combine(combined, choice.conditions()));
                    }
                }
                path.draws().forEach(draw -> pending.add(TableCall.draw(draw.table(), draw.kind(), draw.freshContext(), table)));
            }
        }
    }

    static Plan plan(LootInvocationPlan invocation, SimulationProfile profile,
                     LootTableSourceSnapshot sources, LootRuleSet rules) {
        var table = invocation.address().tableId();
        var input = invocation.input();
        var host = invocation.host();
        Set<Test> allTests = new LinkedHashSet<>();
        Map<LootItemCondition, Boolean> fixed = new LinkedHashMap<>();
        List<GuardGroup> groups = new ArrayList<>();
        Consumer<List<LootItemCondition>> recordGroup = conditions -> {
            if (conditions.isEmpty()) return;
            Set<Test> groupTests = new LinkedHashSet<>();
            for (var condition : conditions) {
                collect(condition, profile, sources, groupTests, fixed);
            }
            if (!groupTests.isEmpty()) {
                allTests.addAll(groupTests);
                groups.add(new GuardGroup(List.copyOf(conditions), List.copyOf(groupTests)));
            }
        };

        var pending = new ArrayDeque<TableCall>();
        var root = new TableCall(table, invocation.address().mode().runsModifiers() ? invocation.modifierTable() : null);
        pending.add(root);
        var visited = new LinkedHashSet<ResourceLocation>();
        var visitedFull = new HashSet<TableCall>();
        Map<ResourceLocation, Set<Read>> directTableReads = new HashMap<>();
        Map<ResourceLocation, Set<ResourceLocation>> callers = new HashMap<>();
        var work = new ShapeWork();
        while (!pending.isEmpty() && work.remaining > 0) {
            var call = pending.removeFirst();
            var current = call.id();
            var query = call.modifierQuery();
            if (query != null && visitedFull.add(call)) {
                boolean entry = call.equals(root);
                var localRules = entry ? invocation.applicableModifiers(rules) : rules.forTable(query);
                collectModifiers(query, localRules, input, entry ? host : null, rules, recordGroup, pending, work);
            }
            if (!visited.add(current)) continue;
            var shape = sources.shape(current);
            Set<Read> tableReads = new HashSet<>();
            scan(shape, conditions -> {
                if (conditions.isEmpty()) return;
                Set<Test> groupTests = new LinkedHashSet<>();
                for (var condition : conditions) {
                    collect(condition, profile, sources, groupTests, fixed);
                }
                if (!groupTests.isEmpty()) {
                    allTests.addAll(groupTests);
                    groupTests.forEach(test -> tableReads.add(test.read()));
                    groups.add(new GuardGroup(List.copyOf(conditions), List.copyOf(groupTests)));
                }
            }, work);
            if (!tableReads.isEmpty()) directTableReads.put(current, tableReads);
            for (var site : shape.calls()) {
                callers.computeIfAbsent(site.target(), ignored -> new HashSet<>()).add(current);
                pending.add(new TableCall(site.target(), null));
            }
        }

        var selection = invocation.worldSelection();
        var bound = selection.executionDomains();
        Map<Read, Set<ResourceLocation>> domains = new LinkedHashMap<>(bound);
        boolean concrete = input.environment() == Environment.CONCRETE;
        domains.keySet().removeIf(read -> !available(read, host));
        for (var test : allTests) {
            var read = test.read();
            if (available(read, host)) domains.computeIfAbsent(read, key -> selection.executionDomain(key, sources));
        }
        for (var entry : fixed.entrySet()) {
            var constraints = facts(entry.getKey());
            if (!entry.getValue() && constraints.size() != 1) continue;
            for (var test : constraints) {
                domains.computeIfPresent(test.read(), (read, domain) -> subset(domain, test.matches(), entry.getValue()));
            }
        }
        if (concrete) {
            domains.replaceAll((read, domain) -> bound.containsKey(read) || domain.isEmpty()
                    ? domain : Set.of(representative(read.kind(), domain)));
        }
        Set<ResourceLocation> sensitiveTables = propagateSensitiveTables(directTableReads, callers, domains.keySet());
        if (work.remaining <= 0) sensitiveTables = Set.copyOf(visited);
        if (domains.values().stream().anyMatch(Set::isEmpty)) return new Plan(List.of(), sensitiveTables, true);

        // 先切分维度与天气，已排除的分支无需继续按群系切分。
        List<LootEnvironment> regions = new ArrayList<>();
        regions.add(new LootEnvironment(Map.copyOf(domains), concrete));
        boolean complete = work.remaining > 0;

        List<Test> worldTests = allTests.stream()
                .filter(test -> test.read().kind() != Axis.BIOME && domains.containsKey(test.read())).toList();
        var worldResult = splitRegions(regions, region -> worldTests);
        regions = worldResult.regions();
        complete &= worldResult.complete();

        var biomeResult = splitRegions(regions, region -> activeBiomeTests(region, groups, domains.keySet()));
        regions = biomeResult.regions();
        complete &= biomeResult.complete();

        var surviving = regions.stream()
                .filter(region -> fixed.entrySet().stream().noneMatch(entry ->
                        Boolean.valueOf(!entry.getValue()).equals(region.evaluate(entry.getKey()))))
                .toList();
        return new Plan(surviving, sensitiveTables, complete);
    }

    private record SplitOutcome(List<LootEnvironment> regions, boolean complete) {}

    private static List<Test> activeBiomeTests(LootEnvironment region, List<GuardGroup> groups, Set<Read> activeReads) {
        Set<Test> active = new LinkedHashSet<>();
        for (var group : groups) {
            if (isFalsified(region, group.guards())) continue;
            for (var test : group.tests()) {
                if (test.read().kind() == Axis.BIOME && activeReads.contains(test.read())) {
                    active.add(test);
                }
            }
        }
        return List.copyOf(active);
    }

    private static boolean isFalsified(LootEnvironment region, List<LootItemCondition> guards) {
        for (var guard : guards) {
            if (Boolean.FALSE.equals(region.evaluate(guard))) return true;
        }
        return false;
    }

    private static SplitOutcome splitRegions(List<LootEnvironment> initial,
                                             Function<LootEnvironment, List<Test>> testSelector) {
        boolean complete = true;
        List<LootEnvironment> next = new ArrayList<>();
        for (int regionIndex = 0; regionIndex < initial.size(); regionIndex++) {
            var region = initial.get(regionIndex);
            var tests = testSelector.apply(region);
            if (tests.isEmpty()) {
                next.add(region);
                continue;
            }
            int reservedAfter = initial.size() - 1 - regionIndex;
            Map<Read, List<Test>> byRead = new LinkedHashMap<>();
            for (var test : tests) {
                byRead.computeIfAbsent(test.read(), ignored -> new ArrayList<>()).add(test);
            }
            List<LootEnvironment> expanded = List.of(region);
            for (var entry : byRead.entrySet()) {
                Read read = entry.getKey();
                List<Test> readTests = entry.getValue();
                int budget = MAX_REGIONS - next.size() - reservedAfter;
                List<LootEnvironment> refined = new ArrayList<>();
                boolean overflowed = false;
                for (int candidateIndex = 0; candidateIndex < expanded.size(); candidateIndex++) {
                    var candidate = expanded.get(candidateIndex);
                    var buckets = partitionBySignature(candidate.domains().get(read), readTests);
                    if (buckets.size() <= 1) {
                        refined.add(candidate);
                        continue;
                    }
                    int remainingCandidates = expanded.size() - 1 - candidateIndex;
                    if (refined.size() + buckets.size() + remainingCandidates <= budget) {
                        for (var bucket : buckets) {
                            refined.add(candidate.with(read, bucket));
                        }
                    } else {
                        overflowed = true;
                        break;
                    }
                }
                if (!overflowed) {
                    expanded = refined;
                    continue;
                }
                // 软上限兜底：逐条切分至上限，无法继续细分的单条测试留待求值阶段按局部世界事实保守处理。
                List<LootEnvironment> step = expanded;
                for (var test : readTests) {
                    List<LootEnvironment> split = new ArrayList<>();
                    for (var candidate : step) {
                        var domain = candidate.domains().get(read);
                        var positive = subset(domain, test.matches(), true);
                        var negative = subset(domain, test.matches(), false);
                        if (positive.isEmpty() || negative.isEmpty()) {
                            split.add(candidate);
                        } else {
                            split.add(candidate.with(read, positive));
                            split.add(candidate.with(read, negative));
                        }
                    }
                    if (split.size() > budget) {
                        complete = false;
                    } else {
                        step = split;
                    }
                }
                expanded = step;
            }
            next.addAll(expanded);
        }
        return new SplitOutcome(next, complete);
    }

    static List<Set<ResourceLocation>> partitionBySignature(Set<ResourceLocation> domain, List<Test> tests) {
        if (domain.size() <= 1 || tests.isEmpty()) return List.of(domain);
        Map<BitSet, Set<ResourceLocation>> buckets = new LinkedHashMap<>();
        for (var id : domain.stream().sorted().toList()) {
            BitSet signature = new BitSet(tests.size());
            for (int index = 0; index < tests.size(); index++) {
                if (tests.get(index).matches().contains(id)) signature.set(index);
            }
            buckets.computeIfAbsent(signature, ignored -> new LinkedHashSet<>()).add(id);
        }
        return buckets.values().stream().map(Set::copyOf).toList();
    }

    static ResourceLocation representative(Axis axis, Set<ResourceLocation> domain) {
        var preferred = switch (axis) {
            case DIMENSION -> List.of(OVERWORLD);
            case BIOME -> List.of(PLAINS);
            case WEATHER -> List.of(NO_RAIN, RAIN, THUNDER);
            case TIME -> List.of(ScenarioTime.id(0));
        };
        return preferred.stream().filter(domain::contains).findFirst().orElseGet(() -> axis == Axis.TIME
                ? domain.stream().min(Comparator.comparingLong(ScenarioTime::tick)).orElseThrow()
                : domain.stream().min(ResourceLocation::compareTo).orElseThrow());
    }

    private static Set<ResourceLocation> propagateSensitiveTables(Map<ResourceLocation, Set<Read>> directReads,
                                                                  Map<ResourceLocation, Set<ResourceLocation>> callers,
                                                                  Set<Read> activeReads) {
        Set<ResourceLocation> sensitive = new HashSet<>();
        var queue = new ArrayDeque<ResourceLocation>();
        directReads.forEach((id, reads) -> {
            if (reads.stream().anyMatch(activeReads::contains) && sensitive.add(id)) {
                queue.add(id);
            }
        });
        while (!queue.isEmpty()) {
            var target = queue.removeFirst();
            for (var caller : callers.getOrDefault(target, Set.of())) {
                if (sensitive.add(caller)) queue.add(caller);
            }
        }
        return Set.copyOf(sensitive);
    }

    static void applyPrior(LootTableContextPrior prior, Set<ResourceLocation> biomes, Map<Read, Set<ResourceLocation>> target) {
        // 自然生成位置对箱子上下文和开启玩家在同一维度且零偏移原点一致，避免 API 读键差异把同一位置拆成自由域。
        List<Optional<EntityTarget>> entities = prior.entity().equals(Optional.of(EntityTarget.ATTACKER))
                ? List.of(prior.entity())
                : List.of(Optional.empty(), Optional.of(EntityTarget.THIS));
        Set<ResourceLocation> dimSet = Set.of(prior.dimension());
        for (var entity : entities) {
            target.put(new Read(entity, Axis.DIMENSION, false, BlockPos.ZERO), dimSet);
            if (biomes.isEmpty()) continue;
            if (entity.filter(EntityTarget.ATTACKER::equals).isPresent() && !prior.biomes().isEmpty()) {
                target.put(new Read(entity, Axis.BIOME, prior.truncate(), BlockPos.ZERO), biomes);
            } else {
                target.put(new Read(entity, Axis.BIOME, false, BlockPos.ZERO), biomes);
                target.put(new Read(entity, Axis.BIOME, true, BlockPos.ZERO), biomes);
            }
        }
    }

    private static List<LootItemCondition> combine(List<LootItemCondition> first, List<LootItemCondition> second) {
        if (first.isEmpty()) return second;
        if (second.isEmpty()) return first;
        var merged = new ArrayList<LootItemCondition>(first.size() + second.size());
        merged.addAll(first);
        merged.addAll(second);
        return List.copyOf(merged);
    }

    private LootEnvironment with(Read read, Set<ResourceLocation> domain) {
        var copy = new LinkedHashMap<>(domains);
        copy.put(read, domain);
        return new LootEnvironment(Map.copyOf(copy), concrete);
    }

    @Nullable Boolean outcome(LootItemCondition condition) {
        var facts = facts(condition);
        if (facts.isEmpty()) {
            ScenarioTime time = ScenarioTime.read(condition);
            if (time == null) return null;
            var role = condition instanceof LootWorldCondition world ? world.entity() : Optional.<EntityTarget>empty();
            var ticks = domains.get(new Read(role, Axis.TIME, false, BlockPos.ZERO));
            if (ticks == null) return concrete ? time.matches(0) : null;
            boolean first = time.matches(ScenarioTime.tick(ticks.iterator().next()));
            return ticks.stream().allMatch(tick -> time.matches(ScenarioTime.tick(tick)) == first) ? first : null;
        }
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

    private @Nullable Boolean evaluate(LootItemCondition condition) {
        Boolean direct = outcome(condition);
        if (direct != null) return direct;
        return switch (condition) {
            case AllOfCondition all -> {
                boolean unknown = false;
                for (var term : all.terms) {
                    Boolean result = evaluate(term);
                    if (Boolean.FALSE.equals(result)) yield Boolean.FALSE;
                    if (result == null) unknown = true;
                }
                yield unknown ? null : Boolean.TRUE;
            }
            case AnyOfCondition any -> {
                boolean unknown = false;
                for (var term : any.terms) {
                    Boolean result = evaluate(term);
                    if (Boolean.TRUE.equals(result)) yield Boolean.TRUE;
                    if (result == null) unknown = true;
                }
                yield unknown ? null : Boolean.FALSE;
            }
            case InvertedLootItemCondition inverted -> {
                Boolean inner = evaluate(inverted.term());
                yield inner == null ? null : !inner;
            }
            default -> null;
        };
    }

    static boolean available(Read read, LootHost host) {
        if ((read.kind() == Axis.BIOME || read.kind() == Axis.DIMENSION) && !host.origin()) return false;
        return read.entity().isEmpty()
                || host.fact(read.entity().get().getParam()) == LootHost.Fact.PRESENT;
    }

    static boolean availableForCapture(Read read, LootHost host) {
        if ((read.kind() == Axis.BIOME || read.kind() == Axis.DIMENSION) && !host.origin()) return false;
        return read.entity().isEmpty() || host.fact(read.entity().get().getParam()) == LootHost.Fact.PRESENT
                || host.scenarioBindable(read.entity().get());
    }

    private static Set<ResourceLocation> subset(Set<ResourceLocation> domain, Set<ResourceLocation> match, boolean in) {
        return domain.stream().filter(id -> match.contains(id) == in).collect(Collectors.toUnmodifiableSet());
    }

    private static void collect(LootItemCondition condition, SimulationProfile profile, LootTableSourceSnapshot sources,
                                Set<Test> tests, Map<LootItemCondition, Boolean> fixed) {
        var facts = facts(condition);
        if (!facts.isEmpty()) {
            tests.addAll(facts);
            Boolean outcome = profile.conditionOutcome(condition, sources);
            if (outcome != null) fixed.put(condition, outcome);
        }
        switch (condition) {
            case AllOfCondition all -> all.terms.forEach(term -> collect(term, profile, sources, tests, fixed));
            case AnyOfCondition any -> any.terms.forEach(term -> collect(term, profile, sources, tests, fixed));
            case InvertedLootItemCondition inverted -> collect(inverted.term(), profile, sources, tests, fixed);
            default -> {}
        }
    }

    static List<Test> facts(LootItemCondition condition) {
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
        if (condition instanceof WeatherCheck(var raining, var thundering)) {
            // Level 的雷暴强度乘以降雨强度，达到雷暴门槛时也已达到降雨门槛。
            Set<ResourceLocation> matches = WEATHER.stream()
                    .filter(state -> raining.isEmpty() || raining.get() != state.equals(NO_RAIN))
                    .filter(state -> thundering.isEmpty() || thundering.get() == state.equals(THUNDER))
                    .collect(Collectors.toUnmodifiableSet());
            return List.of(new Test(new Read(entity, Axis.WEATHER, false, BlockPos.ZERO), matches));
        }
        if (!(condition instanceof LocationCheck(var location, var offset)) || location.isEmpty()) return List.of();
        LocationPredicate predicate = location.get();
        if (hasLocalRestrictions(predicate)) return List.of();
        List<Test> result = new ArrayList<>(2);
        if (predicate.dimension().isPresent()) {
            result.add(new Test(new Read(entity, Axis.DIMENSION, false, BlockPos.ZERO),
                    Set.of(predicate.dimension().get().location())));
        }
        if (predicate.biomes().isPresent()) {
            var ids = new LinkedHashSet<ResourceLocation>();
            for (var holder : predicate.biomes().get()) {
                var key = holder.unwrapKey();
                if (key.isEmpty()) return List.of();
                ids.add(key.get().location());
            }
            result.add(new Test(new Read(entity, Axis.BIOME, truncate, offset), Set.copyOf(ids)));
        }
        return result;
    }

    static boolean unrestrictedLocation(LocationPredicate predicate) {
        return predicate.dimension().isEmpty() && predicate.biomes().isEmpty() && !hasLocalRestrictions(predicate);
    }

    private static boolean hasLocalRestrictions(LocationPredicate predicate) {
        return predicate.position().filter(position -> !(position.x().isAny() && position.y().isAny() && position.z().isAny())).isPresent()
                || predicate.structures().isPresent() || predicate.smokey().isPresent()
                || predicate.light().isPresent() || predicate.block().isPresent() || predicate.fluid().isPresent()
                || predicate.canSeeSky().isPresent();
    }

    private static void scan(TableShape shape, Consumer<List<LootItemCondition>> collect, ShapeWork work) {
        scan(shape, List.of(), collect, work);
    }

    private static void scan(TableShape shape, List<LootItemCondition> outer,
                             Consumer<List<LootItemCondition>> collect, ShapeWork work) {
        if (--work.remaining < 0) return;
        functions(shape.table().functions, outer, collect);
        for (var pool : shape.pools()) {
            if (--work.remaining < 0) return;
            var poolGuards = combine(outer, pool.pool().conditions);
            collect.accept(poolGuards);
            functions(pool.pool().functions, poolGuards, collect);
            for (var entry : pool.entries()) scan(entry, poolGuards, collect, work);
        }
    }

    private static void scan(EntryShape shape, List<LootItemCondition> outer,
                             Consumer<List<LootItemCondition>> collect, ShapeWork work) {
        if (--work.remaining < 0) return;
        var entryGuards = combine(outer, shape.entry().conditions);
        collect.accept(entryGuards);
        functions(shape.functions(), entryGuards, collect);
        if (shape.inline() != null) scan(shape.inline(), entryGuards, collect, work);
        for (var child : shape.children()) scan(child, entryGuards, collect, work);
    }

    private static void functions(List<LootItemFunction> functions, List<LootItemCondition> outer,
                                  Consumer<List<LootItemCondition>> collect) {
        for (var function : functions) {
            if (function instanceof LootItemConditionalFunction conditional && !conditional.predicates.isEmpty()) {
                collect.accept(combine(outer, conditional.predicates));
            }
        }
    }

    private static final class ShapeWork {
        int remaining = MAX_SHAPES;
    }
}
