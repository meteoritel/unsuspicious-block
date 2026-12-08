package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.EnchantmentComponent;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootLuck;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Fact;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan.FreshContext;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.InvokeTable;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryKind;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.PoolShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.advancements.critereon.ItemPredicate;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.*;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.*;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Consumer;

/**
 * 从正在生效的表中提取可有界计算的规则，保留引用和条件短路。
 */
final class LootProgramCompiler {
    private static final int MAX_DEPTH = 48;
    private static final int MAX_NODES = 4096;

    private final ServerLevel level;
    private final SimulationProfile profile;
    private final LootTableSourceSnapshot sources;
    private final LootRuleSet rules;
    private ItemStack tool;
    private LootHost host;
    private final LootEnvironment environment;
    private final @Nullable Map<TableCall, LootProgram.Table> sharedTables;
    private final Set<ResourceLocation> sensitiveTables;
    private final Map<TableCall, LootProgram.Table> tables = new LinkedHashMap<>();
    private LootNativeFunctions nativeFunctions;
    private final Set<ResourceLocation> visiting = new HashSet<>();
    private final Set<ResourceLocation> fullCalls = new HashSet<>();
    private int nodes;
    private @Nullable ResourceLocation queriedTable;
    private @Nullable LootCallSite freshScope;
    private boolean unboundFreshLuck;
    private boolean unboundQuery;

    LootProgramCompiler(ServerLevel level, SimulationProfile profile, LootHost host,
                        LootTableSourceSnapshot sources, LootRuleSet rules, LootEnvironment environment) {
        this(level, profile, host, sources, rules, environment, null, Set.of());
    }

    LootProgramCompiler(ServerLevel level, SimulationProfile profile, LootHost host,
                        LootTableSourceSnapshot sources, LootRuleSet rules, LootEnvironment environment,
                        @Nullable Map<TableCall, LootProgram.Table> sharedTables,
                        Set<ResourceLocation> sensitiveTables) {
        this.level = level;
        this.profile = profile;
        this.tool = host.tool() ? profile.tool() : ItemStack.EMPTY;
        this.host = host;
        this.environment = environment;
        this.sharedTables = sharedTables;
        this.sensitiveTables = sensitiveTables;
        this.sources = sources;
        this.rules = rules;
        this.nativeFunctions = new LootNativeFunctions(level, profile, sources, host);
    }

    LootProgram compile(LootInvocationPlan plan) {
        var mode = plan.address().mode();
        this.freshScope = plan.scope().randomRoot();
        this.unboundFreshLuck = plan.scope().freshContext() == FreshContext.UNBOUND;
        var id = plan.address().tableId();
        this.queriedTable = plan.queryId();
        this.unboundQuery = plan.scope().querySource() == LootInvocationPlan.QuerySource.UNBOUND;
        LootProgram.Table root = namedTable(id, 0);
        this.unboundQuery = false;
        this.fullCalls.add(id);
        var query = plan.modifierTable();
        this.queriedTable = query;
        var modifiers = modifiers(id, query, plan.input(), plan.applicableModifiers(rules), 0);
        return new LootProgram(root, modifiers, mode.splitsRawOutput());
    }

    private List<LootProgram.Modifier> modifiers(ResourceLocation id, ResourceLocation query, SimulationInput input,
                                                 List<LootModifierRule> selectedRules, int depth) {
        List<LootProgram.Modifier> modifiers = new ArrayList<>();
        for (var rule : selectedRules) {
            if (input.disabledMods().contains(rule.id().getNamespace())) continue;
            Gate outer = all(rule.conditions());
            if (outer.chance() == 0) continue;
            if (rule.domain() != null) {
                var modifier = compileDomain(id, query, input, rule, outer, depth);
                if (modifier != null) modifiers.add(modifier);
                continue;
            }
            boolean independentOuter = outer.known() || outer.conditionRange();
            var applicable = rules.matchingPaths(rule, query);
            var selected = new ArrayList<LootModifierRule.Path>();
            List<LootProgram.Effect> paths = new ArrayList<>(applicable.size());
            for (int index = 0; index < applicable.size(); index++) {
                var path = applicable.get(index);
                var operation = path.operation();
                boolean independent = operation == Operation.APPEND_INDEPENDENT_ITEMS;
                Gate gate = all(path.conditions());
                if (!independentOuter) gate = outer.and(gate);
                for (var test : path.parameters()) gate = gate.and(host.test(test));
                var causes = new LinkedHashSet<UnknownReason>();
                boolean requiresEquipment = false;
                for (var note : path.notes().conditions()) {
                    if (!(note.semantics() instanceof Controlled)) continue;
                    boolean equipment = EquipmentRequirement.from(note) != null;
                    requiresEquipment |= equipment;
                    Boolean outcome = note.source() == null ? null : environment.outcome(note.source());
                    if (outcome == null) outcome = profile.conditionOutcome(note.identity());
                    if (Boolean.FALSE.equals(outcome)) {
                        gate = Gate.NEVER;
                        break;
                    }
                    if (outcome == null) {
                        var reason = equipment ? UnknownReason.PLAYER_STATE : UnknownReason.WORLD_FACT;
                        causes.add(reason);
                        gate = gate.and(new Gate(1, reason));
                    }
                }
                if (!independent) {
                    var trigger = switch (path.trigger()) {
                        case INDEPENDENT -> Gate.probability(path.chance());
                        case UPPER_BOUND -> new Gate(path.chance(), UnknownReason.BOUNDED_TRIGGER);
                        case WORLD_FACT -> new Gate(path.chance(),
                                requiresEquipment ? UnknownReason.PLAYER_STATE : UnknownReason.WORLD_FACT);
                    };
                    if (trigger.reason() != null) {
                        causes.add(trigger.reason());
                        if (requiresEquipment) causes.add(UnknownReason.PLAYER_STATE);
                    }
                    gate = gate.and(trigger);
                }
                if (gate.chance() == 0 || path.chance() == 0) continue;
                List<LootProgram.Call> draws = new ArrayList<>(path.draws().size());
                for (int draw = 0; draw < path.draws().size(); draw++) {
                    var site = LootRuleSet.call(id, rule.id(), index, path, draw);
                    draws.add(compileCall(site, path.draws().get(draw).freshContext(), input, depth + 1));
                }
                selected.add(path);
                var outputs = outputStacks(path.items(), path.identityItems());
                paths.add(new LootProgram.Effect(gate, operation, outputs, List.copyOf(draws),
                        independent ? path.chance() : 1, path.tests().stream()
                                .map(test -> new RuleBranch.InputTest(test.item(), test.present())).toList(), path.removedItem(),
                        CatalogTopology.injectionSource(rule.id().getNamespace()),
                        path.possibleItems().stream().map(BuiltInRegistries.ITEM::get).toList(),
                        path.indexedDraws().stream().map(selection -> new LootProgram.IndexedDraw(selection.randomIndex(),
                                outputStacks(List.of(), selection.choices()))).toList(),
                        weightedDraws(path), Set.copyOf(causes), null));
            }
            if (!paths.isEmpty()) {
                boolean disjoint = disjoint(rule.partition(), selected);
                double unchanged = independentOuter ? unchangedMass(rule.partition(), query, selected, paths, disjoint) : 0;
                modifiers.add(new LootProgram.Modifier(rule.id(), List.copyOf(paths), disjoint,
                        independentOuter ? outer : Gate.ALWAYS, unchanged));
            }
        }
        return List.copyOf(modifiers);
    }

    private @Nullable LootProgram.Modifier compileDomain(ResourceLocation id, ResourceLocation query, SimulationInput input,
                                                         LootModifierRule rule, Gate outer, int depth) {
        var domain = Objects.requireNonNull(rule.domain());
        var model = domain.branches();
        double noOpMass = model instanceof BranchModel.Exclusive exclusive ? exclusive.noOpMass() : 0;
        var effects = new ArrayList<LootProgram.Effect>();
        for (var indexed : rules.matchingBranches(rule, query)) {
            checkBudget(depth);
            var branch = indexed.branch();
            Gate gate = all(branch.conditions()).and(trigger(branch.trigger()));
            for (var requirement : branch.requirements()) {
                gate = gate.and(host.test(requirement));
                if (requirement instanceof ContextRequirement.RequiresEquipment(var equipment)) {
                    var fact = equipment.condition(rule.id());
                    Boolean outcome = profile.conditionOutcome(fact.identity());
                    if (outcome == null) gate = gate.and(Gate.fact(fact.identity(), UnknownReason.PLAYER_STATE));
                    else if (!outcome) gate = Gate.NEVER;
                }
            }
            for (var note : branch.notes().conditions()) {
                if (!(note.semantics() instanceof Controlled)) continue;
                Boolean outcome = note.source() == null ? null : environment.outcome(note.source());
                if (outcome == null) outcome = profile.conditionOutcome(note.identity());
                if (outcome == null) {
                    var reason = EquipmentRequirement.from(note) == null ? UnknownReason.WORLD_FACT : UnknownReason.PLAYER_STATE;
                    gate = gate.and(Gate.fact(note.identity(), reason));
                } else if (!outcome) gate = Gate.NEVER;
            }
            if (gate.chance() == 0) continue;
            var source = CatalogTopology.injectionSource(rule.id().getNamespace());
            var tests = branch.inputTests();
            var causes = gate.reason() == null ? Set.<UnknownReason>of() : Set.of(gate.reason());
            var effect = switch (branch.effect()) {
                case RuleEffect.NoOp ignored -> throw new IllegalStateException("No-op branches do not reach compilation");
                case RuleEffect.AppendItems(var items) -> new LootProgram.Effect(gate, Operation.APPEND, items,
                        List.of(), 1, tests, null, source, List.of(), List.of(), List.of(), causes, null);
                case RuleEffect.ReplaceAll(var items) -> new LootProgram.Effect(gate, Operation.REPLACE, items,
                        List.of(), 1, tests, null, source, List.of(), List.of(), List.of(), causes, null);
                case RuleEffect.RemoveItem(var item) -> new LootProgram.Effect(gate, Operation.REMOVE_ITEM, List.of(),
                        List.of(), 1, tests, item, source, List.of(), List.of(), List.of(), causes, null);
                case RuleEffect.WeightedSelect(var choices, var merge) -> new LootProgram.Effect(gate, operation(merge),
                        List.of(), List.of(), 1, tests, null, source, List.of(), List.of(), weightedSelection(choices), causes, null);
                case InvokeTable call -> new LootProgram.Effect(gate, operation(call.mergeMode()), List.of(),
                        List.of(compileCall(LootRuleSet.call(id, rule.id(), indexed.index(), call),
                                call.freshContext(), input, depth + 1)),
                        1, tests, null, source, List.of(), List.of(), List.of(), causes, null);
                case RuleEffect.OpaqueEffect(var mutation, var candidates) -> new LootProgram.Effect(gate,
                        switch (mutation) {
                            case APPEND_ONLY -> Operation.UNKNOWN_APPEND;
                            case REPLACE_OR_CLEAR -> Operation.UNKNOWN_REPLACE;
                            case ARBITRARY -> Operation.UNKNOWN;
                        }, List.of(), List.of(), 1, tests, null, source,
                        candidates.stream().map(BuiltInRegistries.ITEM::get).toList(), List.of(), List.of(), causes, mutation);
            };
            effects.add(effect);
        }
        if (effects.isEmpty()) return null;
        boolean sequential = model instanceof BranchModel.Sequential;
        return new LootProgram.Modifier(rule.id(), List.copyOf(effects), !sequential, outer, noOpMass,
                sequential, domain.provenance());
    }

    private List<LootProgram.WeightedDraw> weightedSelection(List<RuleEffect.Choice> choices) {
        var eligible = new ArrayList<LootProgram.WeightedChoice>();
        double total = 0;
        boolean fixed = true;
        for (var choice : choices) {
            var gate = all(choice.conditions());
            if (gate.chance() == 0) continue;
            fixed &= gate.equals(Gate.ALWAYS);
            eligible.add(new LootProgram.WeightedChoice(choice.weight(), choice.items()));
            total += choice.weight();
        }
        return eligible.isEmpty() ? List.of() : List.of(new LootProgram.WeightedDraw(List.copyOf(eligible), total, fixed, 0));
    }

    private static Operation operation(RuleEffect.MergeMode merge) {
        return switch (merge) {
            case APPEND -> Operation.APPEND;
            case REPLACE_ALWAYS -> Operation.REPLACE;
            case REPLACE_IF_NONEMPTY -> Operation.REPLACE_NONEMPTY_RAW_TABLE;
        };
    }

    private static Gate trigger(TriggerSpec trigger) {
        return switch (trigger) {
            case TriggerSpec.ExactChance(var chance) -> Gate.probability(chance);
            case TriggerSpec.BoundedChance(var upper) -> new Gate(upper, UnknownReason.BOUNDED_TRIGGER);
            case TriggerSpec.WorldFact fact -> new Gate(fact.maximum(), UnknownReason.WORLD_FACT);
        };
    }

    private LootProgram.Call compileCall(LootCallSite site, @Nullable FreshContext capture, SimulationInput input, int depth) {
        checkBudget(depth);
        boolean full = site.kind().runsModifiers();
        if (full && !fullCalls.add(site.target())) return new LootProgram.Call(site, LootProgram.Table.EMPTY);
        if (capture == null && site.kind() == LootCallSite.Kind.MODIFIER_FRESH_RAW) capture = FreshContext.UNBOUND;

        LootHost previousHost = this.host;
        ItemStack previousTool = this.tool;
        LootNativeFunctions previousFunctions = this.nativeFunctions;
        LootCallSite previousScope = this.freshScope;
        boolean previousUnboundLuck = this.unboundFreshLuck;
        var previousQuery = this.queriedTable;
        try {
            if (capture != null) {
                this.queriedTable = Services.PLATFORM.initialLootQueryId();
                this.freshScope = site;
                this.unboundFreshLuck = capture == FreshContext.UNBOUND;
                this.host = LootInvocationPlan.freshHost(previousHost, capture);
                this.tool = this.host.tool() ? profile.tool() : ItemStack.EMPTY;
                this.nativeFunctions = new LootNativeFunctions(this.level, this.profile, this.sources, this.host);
            }
            var table = namedTable(site.target(), depth);
            if (!full) return new LootProgram.Call(site, table);
            var query = LootInvocationPlan.modifierQuery(site.target(), this.queriedTable, Services.PLATFORM.initialLootQueryId());
            this.queriedTable = query;
            var modifiers = modifiers(site.target(), query, input, rules.forTable(query), depth);
            return new LootProgram.Call(site, table, modifiers);
        } finally {
            if (full) fullCalls.remove(site.target());
            this.queriedTable = previousQuery;
            this.freshScope = previousScope;
            this.unboundFreshLuck = previousUnboundLuck;
            this.host = previousHost;
            this.tool = previousTool;
            this.nativeFunctions = previousFunctions;
        }
    }

    private double unchangedMass(LootModifierRule.Partition partition, ResourceLocation table,
                                 List<LootModifierRule.Path> selected, List<LootProgram.Effect> effects, boolean disjoint) {
        Map<LootModifierRule.Path, List<LootModifierRule.RandomSpan>> ranks = new IdentityHashMap<>();
        for (var arm : partition.arms()) ranks.put(arm.path(), arm.random());
        var effectsRanks = new ArrayList<List<LootModifierRule.RandomSpan>>(selected.size());
        for (var path : selected) {
            var spans = ranks.get(path);
            if (spans == null || spans.isEmpty()) return 0;
            effectsRanks.add(spans);
        }
        var noOps = new ArrayList<LootModifierRule.Terminal>();
        double unchanged = 0;
        for (var terminal : partition.terminals()) {
            if (!terminal.unchanged() || terminal.incomplete() || !terminal.tests().isEmpty()
                    || terminal.tables().stream().anyMatch(test -> !test.passes(table))) continue;
            Gate gate = all(terminal.conditions());
            for (var test : terminal.parameters()) gate = gate.and(host.test(test));
            if (!gate.known() || gate.chance() != 1) continue;

            boolean independent = effectsRanks.stream().allMatch(spans -> randomDisjoint(terminal.random(), spans));
            if (!independent || noOps.stream().anyMatch(other -> !randomDisjoint(terminal.random(), other.random())))
                continue;
            noOps.add(terminal);
            double mass = 1;
            for (var span : terminal.random()) mass *= (double) (span.end() - span.start()) / span.size();
            unchanged += mass;
        }
        // 具名表的空结果与宿主输入都可能影响终点，完整覆盖时用编译后的质量交叉核对。
        if (partition.covered() && disjoint && effects.stream().allMatch(effect -> effect.gate().known() && effect.tests().isEmpty())) {
            double changes = effects.stream().mapToDouble(effect -> effect.gate().chance()).sum();
            return LootProbabilityMath.nearlyEqual(unchanged + changes, 1) ? Math.max(0, 1 - changes) : 0;
        }
        return LootProbabilityMath.clamp(unchanged);
    }

    private static boolean randomDisjoint(List<LootModifierRule.RandomSpan> first, List<LootModifierRule.RandomSpan> second) {
        return first.stream().anyMatch(span -> second.stream().anyMatch(span::disjoint));
    }

    private List<LootProgram.WeightedDraw> weightedDraws(LootModifierRule.Path path) {
        List<LootProgram.WeightedDraw> draws = new ArrayList<>();
        for (var draw : path.weightedDraws()) {
            var choices = new ArrayList<LootProgram.WeightedChoice>();
            double weight = 0;
            boolean fixed = true;
            for (var choice : draw.choices()) {
                Gate gate = all(choice.conditions());
                if (gate.chance() == 0) continue;
                fixed &= gate.equals(Gate.ALWAYS);
                var outputs = outputStacks(choice.items(), choice.identityItems());
                choices.add(new LootProgram.WeightedChoice(choice.weight(), outputs));
                weight += choice.weight();
            }
            if (!choices.isEmpty())
                draws.add(new LootProgram.WeightedDraw(List.copyOf(choices), weight, fixed, draw.rankCount()));
        }
        return List.copyOf(draws);
    }

    private static List<ItemStack> outputStacks(List<ItemStack> stacks, List<ResourceLocation> defaults) {
        if (defaults.isEmpty()) return stacks;
        var result = new ArrayList<>(stacks);
        // 平台只记录已验证使用基础 Item 实现的默认栈。
        defaults.forEach(id -> result.add(new ItemStack(BuiltInRegistries.ITEM.get(id))));
        return List.copyOf(result);
    }

    private boolean disjoint(LootModifierRule.Partition partition, List<LootModifierRule.Path> paths) {
        for (int index = 0; index < paths.size(); index++) {
            var left = paths.get(index);
            for (int other = index + 1; other < paths.size(); other++) {
                var right = paths.get(other);
                if (!rules.disjoint(partition, left, right)) return false;
            }
        }
        return true;
    }

    private LootProgram.Table namedTable(ResourceLocation id, int depth) {
        var key = new TableCall(id, this.queriedTable, this.unboundQuery, this.freshScope);
        boolean shareable = this.sharedTables != null && !this.sensitiveTables.contains(id);
        LootProgram.Table cached = shareable ? this.sharedTables.get(key) : this.tables.get(key);
        if (cached != null) return cached;
        if (!this.visiting.add(id)) return LootProgram.Table.EMPTY;
        LootProgram.Table body = table(sources.shape(id), depth);
        var compiled = new LootProgram.Table(body.pools(), body.functions(), key);
        this.visiting.remove(id);
        if (shareable) this.sharedTables.put(key, compiled);
        else this.tables.put(key, compiled);
        return compiled;
    }

    record TableCall(ResourceLocation table, @Nullable ResourceLocation queriedTable, boolean unboundQuery,
                     @Nullable LootCallSite freshScope) {
    }

    private LootProgram.Table table(TableShape shape, int depth) {
        LootTable table = shape.table();
        if (shape.depthCutoff() || table.getClass() != LootTable.class) {
            return new LootProgram.Table(List.of(new LootProgram.Pool(Gate.OPAQUE, Map.of(1, 1.0),
                    List.of(), List.of(), true)), List.of());
        }
        checkBudget(depth);
        return new LootProgram.Table(shape.pools().stream().map(pool -> pool(pool, depth + 1)).toList(),
                functions(table.functions));
    }

    private LootProgram.Pool pool(PoolShape shape, int depth) {
        checkBudget(depth);
        LootPool pool = shape.pool();
        Gate gate = all(pool.conditions);
        if (gate.chance() == 0) return new LootProgram.Pool(Gate.NEVER, Map.of(), List.of(), List.of());
        if (pool.getClass() != LootPool.class) {
            return new LootProgram.Pool(gate, Map.of(1, 1.0), List.of(), List.of(), true);
        }
        if (this.unboundFreshLuck
                && !(pool.bonusRolls instanceof ConstantValue(var value) && value == 0)) {
            return new LootProgram.Pool(gate, Map.of(1, 1.0), List.of(), List.of(), true);
        }
        Map<Integer, Double> rolls;
        try {
            rolls = LootNumberDistribution.rolls(pool.rolls, pool.bonusRolls, this.profile.luck());
        } catch (UnsupportedRule exception) {
            return new LootProgram.Pool(gate, Map.of(1, 1.0),
                    shape.entries().stream().map(entry -> entry(entry, depth + 1)).toList(), functions(pool.functions), true);
        }
        if (rolls.keySet().stream().allMatch(count -> count == 0)) {
            return new LootProgram.Pool(Gate.NEVER, Map.of(), List.of(), List.of());
        }
        return new LootProgram.Pool(gate, rolls,
                shape.entries().stream().map(entry -> entry(entry, depth + 1)).toList(), functions(pool.functions));
    }

    private LootProgram.Entry entry(EntryShape shape, int depth) {
        checkBudget(depth);
        Gate gate = all(shape.entry().conditions);
        if (gate.chance() == 0) return new LootProgram.Entry(Gate.NEVER, LootExpansion.LEAF, List.of(), List.of());
        LootExpansion expansion = shape.expansion();
        if (expansion == LootExpansion.OPAQUE) {
            if (shape.entry() instanceof LootPoolSingletonContainer leaf && inheritsSingletonExpansion(leaf)) {
                return opaqueOutput(gate, leaf);
            }
            var reason = shape.kind() == EntryKind.DEPTH_LIMIT
                    ? UnknownReason.BUDGET_EXHAUSTED : UnknownReason.UNSUPPORTED_EXECUTION;
            return new LootProgram.Entry(gate.and(new Gate(1, reason)), expansion, List.of(), List.of());
        }
        if (expansion != LootExpansion.LEAF) {
            return new LootProgram.Entry(gate, expansion,
                    shape.children().stream().map(child -> entry(child, depth + 1)).toList(), List.of());
        }

        var leaf = (LootPoolSingletonContainer) shape.entry();
        if (shape.kind() == EntryKind.DYNAMIC) return opaqueOutput(gate, leaf);
        boolean unboundWeight = this.unboundFreshLuck && leaf.quality != 0;
        if (unboundWeight) gate = gate.and(new Gate(1, UnknownReason.WORLD_FACT));
        int weight = unboundWeight ? 0 : LootLuck.weight(leaf.weight, leaf.quality, this.profile.luck());
        if (weight == 0 && !unboundWeight) return new LootProgram.Entry(gate, LootExpansion.LEAF, List.of(), List.of());
        List<LootProgram.Ticket> tickets = switch (shape.kind()) {
            case TAG_MEMBERS -> this.sources.tagMembers(shape.tag()).stream()
                    .sorted(Comparator.comparing(item -> BuiltInRegistries.ITEM.getKey(item.value())))
                    .map(item -> new LootProgram.Ticket(weight, List.of(new ItemStack(item)), null, List.of())).toList();
            case TAG_CONTENTS -> List.of(new LootProgram.Ticket(weight,
                    this.sources.tagMembers(shape.tag()).stream().map(ItemStack::new).toList(),
                    null, functions(shape.functions())));
            case ITEM -> List.of(new LootProgram.Ticket(weight, List.of(new ItemStack(((LootItem) leaf).item)),
                    null, functions(shape.functions())));
            case EMPTY -> List.of(new LootProgram.Ticket(weight, List.of(), null, List.of()));
            case NAMED_TABLE -> {
                var site = Objects.requireNonNull(shape.call());
                yield List.of(new LootProgram.Ticket(weight, List.of(),
                        new LootProgram.Call(site, namedTable(site.target(), depth + 1)), functions(shape.functions())));
            }
            case INLINE_TABLE -> List.of(new LootProgram.Ticket(weight, List.of(),
                    new LootProgram.Call(null, table(Objects.requireNonNull(shape.inline()), depth + 1)), functions(shape.functions())));
            default -> throw new IllegalStateException("Expected a vanilla singleton entry");
        };
        return new LootProgram.Entry(gate, LootExpansion.LEAF, List.of(), tickets);
    }

    private LootProgram.Entry opaqueOutput(Gate gate, LootPoolSingletonContainer leaf) {
        if (this.unboundFreshLuck && leaf.quality != 0) {
            return new LootProgram.Entry(gate, LootExpansion.OPAQUE, List.of(), List.of());
        }
        int weight = LootLuck.weight(leaf.weight, leaf.quality, this.profile.luck());
        var tickets = weight == 0 ? List.<LootProgram.Ticket>of()
                : List.of(new LootProgram.Ticket(weight, List.of(), null, List.of(), UnknownReason.UNSUPPORTED_EXECUTION));
        return new LootProgram.Entry(gate, LootExpansion.LEAF, List.of(), tickets);
    }

    private static boolean inheritsSingletonExpansion(LootPoolSingletonContainer leaf) {
        // 展开方法在运行时可能已重映射。签名可识别自行决定候选资格的实现。
        for (Class<?> type = leaf.getClass(); type != LootPoolSingletonContainer.class; type = type.getSuperclass()) {
            for (var method : type.getDeclaredMethods()) {
                if (method.getReturnType() == boolean.class && method.getParameterCount() == 2) {
                    var parameters = method.getParameterTypes();
                    if (parameters[0] == LootContext.class && parameters[1] == Consumer.class) return false;
                }
            }
        }
        return true;
    }

    private List<LootProgram.Function> functions(List<LootItemFunction> functions) {
        List<LootProgram.Function> compiled = new ArrayList<>();
        compileFunctions(functions, compiled, new LinkedHashSet<>(), 0);
        return List.copyOf(compiled);
    }

    private void compileFunctions(List<LootItemFunction> functions, List<LootProgram.Function> compiled,
                                  Set<ResourceKey<LootItemFunction>> active, int depth) {
        for (var function : functions) {
            checkBudget(depth);
            if (function.getClass() == SequenceFunction.class) {
                compileFunctions(((SequenceFunction) function).functions, compiled, active, depth + 1);
                continue;
            }
            var gate = function instanceof LootItemConditionalFunction conditional ? all(conditional.predicates) : Gate.ALWAYS;
            if (gate.chance() == 0) continue;
            if (function.getClass() == FilteredFunction.class) {
                var filtered = (FilteredFunction) function;
                List<LootProgram.Function> steps = new ArrayList<>();
                compileFunctions(List.of(filtered.modifier), steps, active, depth + 1);
                if (!steps.isEmpty()) compiled.add(LootProgram.Function.group(gate, List.copyOf(steps), filtered.filter,
                        nativeFunctions.encode(ItemPredicate.CODEC, filtered.filter)));
                continue;
            }
            if (function.getClass() == FunctionReference.class) {
                var name = ((FunctionReference) function).name;
                if (!active.add(name)) continue;
                var referenced = level.getServer().reloadableRegistries().get().lookup(Registries.ITEM_MODIFIER)
                        .flatMap(registry -> registry.get(name)).map(Holder::value).orElse(null);
                if (referenced != null) {
                    List<LootProgram.Function> steps = new ArrayList<>();
                    compileFunctions(List.of(referenced), steps, active, depth + 1);
                    if (gate.equals(Gate.ALWAYS)) compiled.addAll(steps);
                    else if (!steps.isEmpty()) compiled.add(LootProgram.Function.group(gate, List.copyOf(steps), null,
                            StringTag.valueOf(name.location().toString())));
                }
                active.remove(name);
                continue;
            }
            compiled.add(nativeFunctions.compile(function, gate));
        }
    }

    private Gate all(List<LootItemCondition> conditions) {
        Gate result = Gate.ALWAYS;
        for (LootItemCondition condition : conditions) {
            if (result.chance() == 0) return result;
            result = result.and(condition(condition));
        }
        return result;
    }

    private Gate condition(LootItemCondition condition) {
        boolean readsOrigin = condition instanceof LocationCheck
                || condition instanceof LootWorldCondition world && world.predicate() instanceof LocationCheck;
        if (readsOrigin && host.originFact() == Fact.ABSENT) return Gate.NEVER;
        if (condition instanceof LootWorldCondition world && world.entity().isPresent()) {
            var entity = world.entity().get().getParam();
            if (host.fact(entity) == Fact.ABSENT) return Gate.NEVER;
            if (host.fact(entity) == Fact.UNBOUND) return conditionFact(condition, UnknownReason.WORLD_FACT);
        }
        if (readsOrigin && host.originFact() == Fact.UNBOUND) return conditionFact(condition, UnknownReason.WORLD_FACT);
        if (condition instanceof LocationCheck check
                && check.predicate().map(LootEnvironment::unrestrictedLocation).orElse(true)) return Gate.ALWAYS;
        if (condition.getClass() == LootItemKilledByPlayerCondition.class) {
            return switch (host.fact(LootContextParams.LAST_DAMAGE_PLAYER)) {
                case PRESENT -> Gate.ALWAYS;
                case ABSENT -> Gate.NEVER;
                case UNBOUND -> conditionFact(condition, UnknownReason.PLAYER_STATE);
            };
        }
        Boolean location = environment.outcome(condition);
        if (location != null) return location ? Gate.ALWAYS : Gate.NEVER;
        var semantic = rules.resolvedCondition(condition);
        if (semantic != null) {
            Gate scope = Gate.ALWAYS;
            if (!(semantic.scope() instanceof TableScope.Unrestricted)) {
                scope = unboundQuery ? conditionFact(condition, UnknownReason.WORLD_FACT)
                        : queriedTable != null && semantic.scope().includes(queriedTable) ? Gate.ALWAYS : Gate.NEVER;
            }
            return semantic.trigger() == null ? scope : scope.and(trigger(semantic.trigger()));
        }
        Class<?> type = condition.getClass();
        if (type == AllOfCondition.class) return all(((CompositeLootItemCondition) condition).terms);
        if (type == AnyOfCondition.class) {
            Gate result = Gate.NEVER;
            for (LootItemCondition term : ((CompositeLootItemCondition) condition).terms) {
                if (result.equals(Gate.ALWAYS)) return result;
                result = result.or(condition(term));
            }
            return result;
        }
        if (type == InvertedLootItemCondition.class)
            return condition(((InvertedLootItemCondition) condition).term()).not();
        return switch (rules.conditionSemantics(condition)) {
            case ConditionSemantics.Chance(float threshold) -> floatGate(threshold);
            case ConditionSemantics.UniformChance fact -> LootNumberDistribution.uniformChance(fact);
            case ConditionSemantics.SurvivesExplosion ignored -> host.mayHaveExplosionRadius()
                    ? new Gate(1, UnknownReason.WORLD_FACT) : Gate.ALWAYS;
            case ConditionSemantics.AttackerChance(float base) -> host.mayHaveAttacker()
                    ? new Gate(1, UnknownReason.PLAYER_STATE) : floatGate(base);
            case ConditionSemantics.EnchantedChance fact -> {
                if (host.toolFact() == Fact.UNBOUND) yield enchantedToolChance(fact);
                var enchantments = EnchantmentComponent.APPLIED.levels(tool);
                int level = enchantments == null ? 0 : enchantments.getOrDefault(fact.enchantment(), 0);
                yield floatGate(fact.threshold(level));
            }
            case ConditionSemantics.ToolPredicate fact -> {
                if (host.toolFact() != Fact.PRESENT) yield originalToolPredicate(condition);
                yield switch (fact.matches(tool)) {
                    case TRUE -> Gate.ALWAYS;
                    case FALSE -> Gate.NEVER;
                    case UNKNOWN -> originalToolPredicate(condition);
                };
            }
            case Controlled controlled -> {
                Boolean result = profile.conditionOutcome(condition, sources);
                if (result != null) yield result ? Gate.ALWAYS : Gate.NEVER;
                if (environment.concrete() && sources.conditionIdentity(condition).semantic()) {
                    boolean baseline = Boolean.TRUE.equals(ConditionOption.scenarioOutcome(controlled,
                            false, false, SimulationInput.Environment.CONCRETE));
                    yield baseline ? Gate.ALWAYS : Gate.NEVER;
                }
                var reason = controlled.mode() == Controlled.Control.PLAYER_CONTEXT
                        ? UnknownReason.PLAYER_STATE : UnknownReason.WORLD_FACT;
                yield conditionFact(condition, reason);
            }
            case ConditionSemantics.Unknown ignored -> originalToolPredicate(condition);
        };
    }

    private Gate originalToolPredicate(LootItemCondition condition) {
        if (!(condition instanceof MatchTool(var predicate))) return Gate.OPAQUE;
        return switch (host.toolFact()) {
            case ABSENT -> Gate.NEVER;
            case PRESENT -> predicate.map(filter -> filter.test(tool)).orElse(true) ? Gate.ALWAYS : Gate.NEVER;
            case UNBOUND -> conditionFact(condition, UnknownReason.WORLD_FACT);
        };
    }

    private Gate conditionFact(LootItemCondition condition, UnknownReason reason) {
        return scopedFact(sources.conditionIdentity(condition), reason);
    }

    private Gate scopedFact(ConditionIdentity name, UnknownReason reason) {
        if (!name.semantic()) return new Gate(1, reason);
        if (this.freshScope != null) {
            var scope = this.freshScope;
            name = new ConditionIdentity(scope.source() + "/" + scope.position() + "/" + scope.target()
                    + "|" + name.key(), true);
        }
        return Gate.fact(name, reason);
    }

    private static Gate enchantedToolChance(ConditionSemantics.EnchantedChance fact) {
        double lower = 1;
        double upper = 0;
        for (float threshold : fact.probabilities()) {
            if (!Float.isFinite(threshold)) return Gate.OPAQUE;
            double chance = LootProbabilityMath.floatChance(threshold);
            lower = Math.min(lower, chance);
            upper = Math.max(upper, chance);
        }
        if (lower > upper) return Gate.OPAQUE;
        return lower == upper ? Gate.probability(lower) : new Gate(lower, upper, UnknownReason.WORLD_FACT, false);
    }

    private static Gate floatGate(@Nullable Float threshold) {
        return threshold != null && Float.isFinite(threshold)
                ? Gate.probability(LootProbabilityMath.floatChance(threshold)) : Gate.OPAQUE;
    }

    private void checkBudget(int depth) {
        if (depth > MAX_DEPTH || ++this.nodes > MAX_NODES)
            throw new UnsupportedRule("The rule exceeds the evaluation budget");
    }

    static final class UnsupportedRule extends RuntimeException {
        UnsupportedRule(String rule) {
            super(rule);
        }
    }
}
