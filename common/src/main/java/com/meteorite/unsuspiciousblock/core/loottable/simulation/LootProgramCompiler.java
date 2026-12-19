package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.EnchantmentComponent;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootLuck;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootInvocationAddress;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootHost.Fact;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan.FreshContext;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootPredicateReferences;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryKind;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.FunctionSequence;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.PoolShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.advancements.critereon.ItemPredicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.IntRange;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.functions.*;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.*;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import net.minecraft.world.level.storage.loot.providers.number.NumberProviders;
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
    private final LootPredicateReferences predicates;
    private final LootRuleSet rules;
    private ItemStack tool;
    private LootHost host;
    private final LootEnvironment environment;
    private final @Nullable Map<TableCall, CompiledTable> sharedTables;
    private final Set<ResourceLocation> sensitiveTables;
    private final Map<TableCall, CompiledTable> tables = new LinkedHashMap<>();
    private final Map<LootProgram.Table, Boolean> singleStackTables = new IdentityHashMap<>();
    private LootNativeFunctions nativeFunctions;
    private final LootEnchantmentInputs enchantmentInputs;
    private final LootStackEnchantmentQueries stackEnchantments;
    private final Set<ResourceLocation> visiting = new HashSet<>();
    private final Set<ResourceLocation> fullCalls = new HashSet<>();
    private final LootConditionTrials.Plan trials;
    private BlackboxLootTrial.Access reads;
    private final List<Integer> modifierTrialStarts = new ArrayList<>();
    private int nodes;
    private LootInvocationAddress address;
    private @Nullable ResourceLocation queriedTable;
    private @Nullable LootCallSite freshScope;
    private boolean unboundFreshLuck;
    private boolean unboundQuery;

    LootProgramCompiler(ServerLevel level, SimulationProfile profile, LootHost host,
                        LootTableSourceSnapshot sources, LootRuleSet rules, LootEnvironment environment,
                        @Nullable Map<TableCall, CompiledTable> sharedTables,
                        Set<ResourceLocation> sensitiveTables, LootEnchantmentInputs enchantmentInputs,
                        LootStackEnchantmentQueries stackEnchantments, LootConditionTrials.Plan trials,
                        BlackboxLootTrial.Access reads) {
        this.trials = trials;
        this.reads = reads;
        this.level = level;
        this.profile = profile;
        this.tool = host.tool() ? profile.tool() : ItemStack.EMPTY;
        this.host = host;
        this.environment = environment;
        this.sharedTables = sharedTables;
        this.sensitiveTables = sensitiveTables;
        this.sources = sources;
        this.predicates = sources.predicateReferences();
        this.rules = rules;
        this.enchantmentInputs = enchantmentInputs;
        this.stackEnchantments = stackEnchantments;
        this.nativeFunctions = new LootNativeFunctions(level, profile, sources, host, enchantmentInputs, stackEnchantments);
    }

    LootProgram compile(LootInvocationPlan plan, boolean observeHistory) {
        address = plan.address();
        var mode = address.mode();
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
        var modifiers = modifiers(id, query, plan.input(), plan.modifiers(), 0);
        if (!observeHistory) {
            int first = LootListProjection.firstOutputModifier(modifiers);
            if (first >= 0) {
                trials.discardBefore(modifierTrialStarts.get(first));
                root = LootProgram.Table.EMPTY;
                modifiers = List.copyOf(modifiers.subList(first, modifiers.size()));
            }
        }
        return new LootProgram(root, modifiers, mode.splitsRawOutput());
    }

    private List<LootProgram.Modifier> modifiers(ResourceLocation id, ResourceLocation query, SimulationInput input,
                                                 List<LootModifierRule> selectedRules, int depth) {
        List<LootProgram.Modifier> modifiers = new ArrayList<>();
        for (var rule : selectedRules) {
            if (input.disabledMods().contains(rule.owner())) continue;
            var branches = rules.reachableBranches(rule, query, host, profile, environment);
            if (branches.isEmpty()) continue;
            int mark = trials.mark();
            Gate outer = all(rule.conditions());
            if (outer.impossible()) continue;
            var modifier = compileDomain(id, query, input, rule, branches, outer, depth);
            if (modifier == null) {
                trials.discardSince(mark);
            } else {
                if (depth == 0) modifierTrialStarts.add(mark);
                modifiers.add(modifier);
            }
        }
        return List.copyOf(modifiers);
    }

    private @Nullable LootProgram.Modifier compileDomain(ResourceLocation id, ResourceLocation query, SimulationInput input,
                                                         LootModifierRule rule, List<LootRuleSet.EffectiveBranch> branches,
                                                         Gate outer, int depth) {
        var domain = Objects.requireNonNull(rule.domain());
        var model = domain.branches();
        double noOpMass = model instanceof BranchModel.Exclusive exclusive ? exclusive.noOpMass() : 0;
        var effects = new ArrayList<LootProgram.Effect>();
        for (var indexed : branches) {
            checkBudget(depth);
            var branch = indexed.branch();
            int mark = trials.mark();
            Gate conditions = all(branch.conditions());
            Gate gate = conditions.and(trigger(branch.trigger()));
            for (var requirement : branch.requirements()) {
                gate = gate.and(host.test(requirement));
                if (requirement instanceof ContextRequirement.RequiresEquipment(var equipment)) {
                    var fact = equipment.condition(rule.id());
                    Boolean outcome = profile.conditionOutcome(fact.identity());
                    if (outcome == null) gate = gate.and(Gate.fact(fact.identity(), UnknownReason.PLAYER_STATE));
                    else if (!outcome) gate = Gate.NEVER;
                }
            }
            for (var prerequisite : branch.prerequisites()) {
                Boolean outcome = prerequisite.source() == null ? null : environment.outcome(prerequisite.source());
                if (outcome == null) outcome = profile.conditionOutcome(prerequisite.identity());
                if (outcome == null) {
                    var reason = EquipmentRequirement.from(prerequisite) == null ? UnknownReason.WORLD_FACT : UnknownReason.PLAYER_STATE;
                    gate = gate.and(Gate.fact(prerequisite.identity(), reason));
                } else if (!outcome) gate = Gate.NEVER;
            }
            if (gate.impossible()) {
                trials.discardSince(mark);
                continue;
            }
            String owner = rule.owner();
            boolean unreadable = outer.unreadableCondition() || conditions.unreadableCondition();
            var tests = branch.inputTests();
            var causes = gate.reason() == null ? Set.<UnknownReason>of() : Set.of(gate.reason());
            var action = branch.effect();
            var call = action.invocation();
            var draws = call == null ? List.<LootProgram.Call>of()
                    : List.of(compileCall(indexed.call(id, call), call.freshContext(), input, depth + 1));
            var weighted = action instanceof RuleEffect.WeightedSelect selection
                    ? weightedSelection(query, selection, indexed.choices()) : List.<LootProgram.WeightedDraw>of();
            var opaque = action.opaque();
            var possible = opaque == null ? List.<Item>of()
                    : opaque.openCandidates().stream().map(BuiltInRegistries.ITEM::get).toList();
            var effect = new LootProgram.Effect(gate, operation(action), action.items(), draws, 1, tests,
                    action.removedItem(), owner, unreadable || opaque != null, possible, weighted, causes, opaque);
            effects.add(effect);
        }
        if (effects.isEmpty()) return null;
        boolean sequential = model instanceof BranchModel.Sequential;
        return new LootProgram.Modifier(rule.id(), List.copyOf(effects), !sequential, outer, noOpMass,
                sequential, domain.provenance());
    }

    private List<LootProgram.WeightedDraw> weightedSelection(ResourceLocation query, RuleEffect.WeightedSelect selection,
                                                             List<LootRuleSet.EligibleChoice> choices) {
        var masks = rules.eligibility(query, selection, choices);
        if (masks != null) {
            var draw = masks.select(environment, host);
            if (draw != null) {
                return draw;
            }
        }
        var eligible = new ArrayList<LootProgram.WeightedChoice>();
        for (var option : choices) {
            var choice = option.choice();
            var gate = all(choice.conditions());
            if (gate.impossible()) continue;
            eligible.add(new LootProgram.WeightedChoice(gate, choice.weight(), choice.items()));
        }
        return eligible.isEmpty() ? List.of() : List.of(new LootProgram.WeightedDraw(List.copyOf(eligible)));
    }

    private static Operation operation(RuleEffect action) {
        return switch (action.change()) {
            case RuleEffect.Edit edit -> switch (edit) {
                case CLEAR -> Operation.REPLACE;
                case REMOVE_ITEM -> Operation.REMOVE_ITEM;
                case KEEP -> throw new IllegalStateException("No-op branches are not executable");
            };
            case RuleEffect.MergeMode merge -> switch (merge) {
                case APPEND -> Operation.APPEND;
                case REPLACE_ALWAYS -> Operation.REPLACE;
                case REPLACE_IF_NONEMPTY -> Operation.REPLACE_IF_NONEMPTY;
            };
            case RuleEffect.OpaqueMutationKind mutation -> switch (mutation) {
                case APPEND_ONLY -> Operation.UNKNOWN_APPEND;
                case REPLACE_OR_CLEAR -> Operation.UNKNOWN_REPLACE;
                case ARBITRARY -> Operation.UNKNOWN;
            };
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
        boolean previousUnboundQuery = this.unboundQuery;
        var previousQuery = this.queriedTable;
        var parent = address;
        try {
            address = childAddress(site);
            if (capture != null) {
                this.queriedTable = Services.PLATFORM.initialLootQueryId();
                this.unboundQuery = false;
                this.freshScope = site;
                this.unboundFreshLuck = capture == FreshContext.UNBOUND;
                this.host = LootInvocationPlan.freshHost(previousHost, capture);
                this.tool = this.host.tool() ? profile.tool() : ItemStack.EMPTY;
                this.nativeFunctions = new LootNativeFunctions(this.level, this.profile, this.sources, this.host,
                        enchantmentInputs, stackEnchantments);
            }
            var table = namedTable(site.target(), depth);
            if (!full) return new LootProgram.Call(site, table);
            var query = LootInvocationPlan.modifierQuery(site.target(), this.queriedTable, Services.PLATFORM.initialLootQueryId());
            this.queriedTable = query;
            this.unboundQuery = false;
            var modifiers = modifiers(site.target(), query, input, rules.forTable(query), depth);
            return new LootProgram.Call(site, table, modifiers);
        } finally {
            address = parent;
            if (full) fullCalls.remove(site.target());
            this.queriedTable = previousQuery;
            this.unboundQuery = previousUnboundQuery;
            this.freshScope = previousScope;
            this.unboundFreshLuck = previousUnboundLuck;
            this.host = previousHost;
            this.tool = previousTool;
            this.nativeFunctions = previousFunctions;
        }
    }

    private LootInvocationAddress childAddress(LootCallSite site) {
        if (address.path().size() >= LootInvocationAddress.MAX_PATH || site.position().length() > LootInvocationAddress.MAX_POSITION) {
            throw new UnsupportedRule("The call exceeds the invocation address budget");
        }
        return address.descend(List.of(site));
    }

    private LootProgram.Table nativeTable(LootCallSite site, int depth) {
        var parent = address;
        address = childAddress(site);
        try {
            return namedTable(site.target(), depth);
        } finally {
            address = parent;
        }
    }

    private LootProgram.Table namedTable(ResourceLocation id, int depth) {
        var key = new TableCall(id, address.rootTable(), this.queriedTable, this.unboundQuery, this.freshScope);
        boolean shareable = this.sharedTables != null && !this.sensitiveTables.contains(id);
        var cached = tables.get(key);
        if (cached == null && shareable) {
            cached = sharedTables.get(key);
        }
        if (cached != null) {
            reads.include(cached.reads());
            return cached.table();
        }
        if (!this.visiting.add(id)) return LootProgram.Table.EMPTY;
        int trialSites = trials.sites();
        var parent = reads;
        reads = new BlackboxLootTrial.Access();
        LootProgram.Table body = table(sources.shape(id), depth);
        var dependencies = reads.snapshot();
        reads = parent;
        reads.include(dependencies);
        var compiled = new LootProgram.Table(body.pools(), body.functions(), key);
        this.visiting.remove(id);
        // 未绑定的表仅在本次遍历内复用，不能进入跨区域的冻结表缓存。
        if (trials.sites() != trialSites) return compiled;
        var entry = new CompiledTable(compiled, dependencies);
        if (shareable && !trials.pending()) {
            sharedTables.put(key, entry);
        } else {
            tables.put(key, entry);
        }
        return compiled;
    }

    record CompiledTable(LootProgram.Table table, BlackboxLootEvidence.Dependencies reads) {}

    record TableCall(ResourceLocation table, ResourceLocation root, @Nullable ResourceLocation queriedTable, boolean unboundQuery,
                     @Nullable LootCallSite freshScope) {
    }

    private LootProgram.Table table(TableShape shape, int depth) {
        LootTable table = shape.table();
        if (shape.depthCutoff() || table.getClass() != LootTable.class) {
            return new LootProgram.Table(List.of(new LootProgram.Pool(Gate.OPAQUE, Map.of(1, 1.0),
                    List.of(), List.of(), true)), List.of());
        }
        checkBudget(depth);
        var pools = shape.pools().stream().map(pool -> pool(pool, depth + 1)).toList();
        boolean empty = pools.stream().allMatch(pool -> pool.gate().impossible());
        return new LootProgram.Table(pools, empty ? List.of() : functions(shape.sequence(), depth));
    }

    private LootProgram.Pool pool(PoolShape shape, int depth) {
        checkBudget(depth);
        LootPool pool = shape.pool();
        int mark = trials.mark();
        Gate gate = all(pool.conditions);
        if (gate.impossible()) return new LootProgram.Pool(Gate.NEVER, Map.of(), List.of(), List.of());
        if (pool.getClass() != LootPool.class) {
            return new LootProgram.Pool(gate, Map.of(1, 1.0), List.of(), List.of(), true);
        }
        boolean bonusDependsOnLuck = !(pool.bonusRolls instanceof ConstantValue(var value) && value == 0);
        if (this.unboundFreshLuck && bonusDependsOnLuck) {
            return new LootProgram.Pool(gate, Map.of(1, 1.0), List.of(), List.of(), true);
        }
        reads.luck |= bonusDependsOnLuck;
        Map<Integer, Double> rolls;
        boolean opaque = false;
        try {
            rolls = LootNumberDistribution.rolls(pool.rolls, pool.bonusRolls, this.profile.luck(), host.values().enchantmentLevel());
        } catch (UnsupportedRule exception) {
            rolls = Map.of(1, 1.0);
            opaque = true;
        }
        var entries = rolls.keySet().stream().anyMatch(count -> count > 0)
                ? entries(shape, depth) : List.<LootProgram.Entry>of();
        if (entries.isEmpty()) {
            trials.discardSince(mark);
            return new LootProgram.Pool(Gate.NEVER, Map.of(), List.of(), List.of());
        }
        return new LootProgram.Pool(gate, rolls, entries, functions(shape.sequence(), depth), opaque);
    }

    private List<LootProgram.Function> functions(FunctionSequence shape, int depth) {
        if (shape.replacements().isEmpty()) {
            return functions(shape.steps());
        }
        List<LootProgram.Function> compiled = new ArrayList<>();
        var active = new LinkedHashSet<ResourceKey<LootItemFunction>>();
        for (int index = 0; index < shape.steps().size(); index++) {
            var replacement = shape.replacements().get(index);
            if (replacement == null) {
                compileFunctions(List.of(shape.steps().get(index)), compiled, active, 0);
                continue;
            }
            var gate = all(replacement.conditions());
            if (!gate.impossible()) {
                var site = replacement.call();
                var target = nativeTable(site, depth + 1);
                compiled.add(LootProgram.Function.replaceStack(gate, site, target, emitsAtMostOneStack(target)));
            }
        }
        return List.copyOf(compiled);
    }

    // 命中向量只有“至少出现一次”的证据。证明一次原始抽取最多产出一栈后才能用于首栈求值。
    private boolean emitsAtMostOneStack(LootProgram.Table table) {
        var known = singleStackTables.get(table);
        if (known != null) {
            return known;
        }
        boolean single = hasSingleRollOutput(table);
        singleStackTables.put(table, single);
        return single;
    }

    private boolean hasSingleRollOutput(LootProgram.Table table) {
        if (table.pools().size() > 1) {
            return false;
        }
        for (var pool : table.pools()) {
            if (pool.opaque() || pool.rolls().keySet().stream().anyMatch(rolls -> rolls > 1)
                    || !pool.entries().stream().allMatch(this::emitsAtMostOneStack)) {
                return false;
            }
        }
        return true;
    }

    private boolean emitsAtMostOneStack(LootProgram.Entry entry) {
        if (entry.mode() == LootExpansion.OPAQUE) {
            return false;
        }
        for (var ticket : entry.tickets()) {
            if (ticket.opaqueOutput() != null || ticket.items().size() > 1
                    || ticket.child() != null && (!ticket.items().isEmpty() || !emitsAtMostOneStack(ticket.child().table()))) {
                return false;
            }
        }
        return entry.children().stream().allMatch(this::emitsAtMostOneStack);
    }

    private List<LootProgram.Entry> entries(PoolShape pool, int depth) {
        List<LootProgram.Entry> entries = new ArrayList<>();
        for (var shape : pool.entries()) {
            int mark = trials.mark();
            var entry = entry(shape, depth + 1);
            // 顶层展开结果只通过票参与竞争。组合内部的空票列仍有短路意义。
            if (entry.mode() == LootExpansion.LEAF && entry.tickets().isEmpty()) {
                trials.discardSince(mark);
            } else {
                entries.add(entry);
            }
        }
        return List.copyOf(entries);
    }

    private LootProgram.Entry entry(EntryShape shape, int depth) {
        checkBudget(depth);
        Gate gate = all(shape.entry().conditions);
        if (gate.impossible()) return new LootProgram.Entry(Gate.NEVER, LootExpansion.LEAF, List.of(), List.of());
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
            List<LootProgram.Entry> children = new ArrayList<>();
            for (var child : shape.children()) {
                var compiled = entry(child, depth + 1);
                children.add(compiled);
                if (expansion == LootExpansion.SEQUENCE && compiled.gate().impossible()) {
                    break;
                }
                if (expansion == LootExpansion.ALTERNATIVES && compiled.mode() == LootExpansion.LEAF
                        && compiled.gate().equals(Gate.ALWAYS)) {
                    break;
                }
            }
            return new LootProgram.Entry(gate, expansion, List.copyOf(children), List.of());
        }

        var leaf = (LootPoolSingletonContainer) shape.entry();
        if (shape.kind() == EntryKind.DYNAMIC) return opaqueOutput(gate, leaf);
        boolean unboundWeight = this.unboundFreshLuck && leaf.quality != 0;
        if (unboundWeight) gate = gate.and(new Gate(1, UnknownReason.WORLD_FACT));
        int weight = unboundWeight ? 0 : weight(leaf);
        if (weight == 0 && !unboundWeight) return new LootProgram.Entry(gate, LootExpansion.LEAF, List.of(), List.of());
        List<LootProgram.Ticket> tickets = switch (shape.kind()) {
            case TAG_MEMBERS -> this.sources.tagMembers(shape.tag()).stream()
                    .sorted(Comparator.comparing(item -> BuiltInRegistries.ITEM.getKey(item.value())))
                    .map(item -> new LootProgram.Ticket(weight, List.of(new ItemStack(item)), null, List.of())).toList();
            case TAG_CONTENTS -> List.of(new LootProgram.Ticket(weight,
                    this.sources.tagMembers(shape.tag()).stream().map(ItemStack::new).toList(),
                    null, functions(shape.sequence(), depth)));
            case ITEM -> List.of(new LootProgram.Ticket(weight, List.of(new ItemStack(((LootItem) leaf).item)),
                    null, functions(shape.sequence(), depth)));
            case EMPTY -> List.of(new LootProgram.Ticket(weight, List.of(), null, List.of()));
            case NAMED_TABLE -> {
                var site = Objects.requireNonNull(shape.call());
                yield List.of(new LootProgram.Ticket(weight, List.of(),
                        new LootProgram.Call(site, nativeTable(site, depth + 1)), functions(shape.sequence(), depth)));
            }
            case INLINE_TABLE -> List.of(new LootProgram.Ticket(weight, List.of(),
                    new LootProgram.Call(null, table(Objects.requireNonNull(shape.inline()), depth + 1)), functions(shape.sequence(), depth)));
            default -> throw new IllegalStateException("Expected a vanilla singleton entry");
        };
        return new LootProgram.Entry(gate, LootExpansion.LEAF, List.of(), tickets);
    }

    private LootProgram.Entry opaqueOutput(Gate gate, LootPoolSingletonContainer leaf) {
        if (this.unboundFreshLuck && leaf.quality != 0) {
            return new LootProgram.Entry(gate, LootExpansion.OPAQUE, List.of(), List.of());
        }
        int weight = weight(leaf);
        var tickets = weight == 0 ? List.<LootProgram.Ticket>of()
                : List.of(new LootProgram.Ticket(weight, List.of(), null, List.of(), UnknownReason.UNSUPPORTED_EXECUTION));
        return new LootProgram.Entry(gate, LootExpansion.LEAF, List.of(), tickets);
    }

    private int weight(LootPoolSingletonContainer leaf) {
        reads.luck |= leaf.quality != 0;
        return LootLuck.weight(leaf.weight, leaf.quality, profile.luck());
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
            int mark = trials.mark();
            var gate = function instanceof LootItemConditionalFunction conditional ? all(conditional.predicates) : Gate.ALWAYS;
            if (gate.impossible()) continue;
            if (function.getClass() == FilteredFunction.class) {
                var filtered = (FilteredFunction) function;
                List<LootProgram.Function> steps = new ArrayList<>();
                compileFunctions(List.of(filtered.modifier), steps, active, depth + 1);
                if (steps.isEmpty()) {
                    trials.discardSince(mark);
                } else {
                    compiled.add(LootProgram.Function.group(gate, List.copyOf(steps), filtered.filter,
                            nativeFunctions.encode(ItemPredicate.CODEC, filtered.filter)));
                }
                continue;
            }
            if (function.getClass() == FunctionReference.class) {
                var name = ((FunctionReference) function).name;
                if (!active.add(name)) {
                    trials.discardSince(mark);
                    continue;
                }
                int before = compiled.size();
                var referenced = sources.function(name).orElse(null);
                if (referenced != null) {
                    List<LootProgram.Function> steps = new ArrayList<>();
                    compileFunctions(List.of(referenced), steps, active, depth + 1);
                    if (gate.equals(Gate.ALWAYS)) compiled.addAll(steps);
                    else if (!steps.isEmpty()) compiled.add(LootProgram.Function.group(gate, List.copyOf(steps), null,
                            StringTag.valueOf(name.location().toString())));
                }
                active.remove(name);
                if (before == compiled.size()) trials.discardSince(mark);
                continue;
            }
            compiled.add(nativeFunctions.compile(function, gate));
        }
    }

    private Gate all(List<LootItemCondition> conditions) {
        int mark = trials.mark();
        Gate result = Gate.ALWAYS;
        for (var condition : conditions) {
            result = result.and(condition(condition));
            if (result.impossible()) {
                trials.discardSince(mark);
                return Gate.NEVER;
            }
        }
        return result.withUnreadableCondition(rules.hasUnreadableConditions(conditions));
    }

    private Gate any(List<LootItemCondition> conditions) {
        int mark = trials.mark();
        Gate result = Gate.NEVER;
        for (var condition : conditions) {
            result = result.or(condition(condition));
            if (result.equals(Gate.ALWAYS)) {
                trials.discardSince(mark);
                return Gate.ALWAYS;
            }
        }
        return result;
    }

    private Gate condition(LootItemCondition condition) {
        var mathematical = conditionByModel(condition);
        if (mathematical.known()) {
            return mathematical;
        }
        if (!(rules.admission(condition) instanceof ConditionAdmission.Allowed admitted)) {
            return mathematical;
        }
        reads.luck |= admitted.contract().readsLuck();
        return trials.request(condition, admitted.contract(), address, host, tool, queriedTable, unboundQuery,
                profile.luck(), unboundFreshLuck, mathematical);
    }

    private Gate conditionByModel(LootItemCondition condition) {
        if (condition instanceof ConditionReference(var key)) {
            return predicates.expand(key.location(), this::condition, Gate.OPAQUE);
        }
        if (condition instanceof EnchantmentActiveCheck(var active)) {
            Boolean bound = host.values().enchantmentActive();
            return bound == null ? conditionFact(condition, UnknownReason.WORLD_FACT)
                    : bound == active ? Gate.ALWAYS : Gate.NEVER;
        }
        if (condition instanceof ValueCheckCondition(var provider, var range)) {
            return valueCheck(condition, provider, range);
        }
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
            if (!(semantic.scope() instanceof TableScope.Unrestricted)) {
                ResourceLocation subject = switch (semantic.basis()) {
                    case PHYSICAL_TABLE -> address.tableId();
                    case ROOT_ENTRY -> address.kind() == LootInvocationAddress.Kind.ENTRY ? address.rootTable() : null;
                    case QUERY_ID -> unboundQuery ? null : queriedTable;
                };
                if (subject == null) return conditionFact(condition, UnknownReason.MISSING_INPUT);
                if (!semantic.scope().includes(subject)) return Gate.NEVER;
            }
            return switch (semantic.residual()) {
                case PURE_SCOPE -> Gate.ALWAYS;
                case TOOL -> toolAbility(condition, semantic.toolAbility());
                case CHANCE, UNKNOWN -> trigger(Objects.requireNonNull(semantic.trigger()));
            };
        }
        Class<?> type = condition.getClass();
        if (type == AllOfCondition.class) {
            return all(((AllOfCondition) condition).terms);
        }
        if (type == AnyOfCondition.class) {
            return any(((AnyOfCondition) condition).terms);
        }
        if (type == InvertedLootItemCondition.class) {
            return condition(((InvertedLootItemCondition) condition).term()).not();
        }
        return switch (rules.conditionSemantics(condition)) {
            case ConditionSemantics.Chance(float threshold) -> floatGate(threshold);
            case ConditionSemantics.UniformChance fact -> LootNumberDistribution.uniformChance(fact);
            case ConditionSemantics.SurvivesExplosion ignored -> host.mayHaveExplosionRadius()
                    ? new Gate(1, UnknownReason.WORLD_FACT) : Gate.ALWAYS;
            case ConditionSemantics.AttackerChance(float base) -> host.mayHaveAttacker()
                    ? new Gate(1, UnknownReason.PLAYER_STATE) : floatGate(base);
            case ConditionSemantics.EnchantedChance fact -> {
                if (host.toolFact() == Fact.UNBOUND) yield enchantedToolChance(fact);
                var enchantments = EnchantmentComponent.APPLIED.levels(readTool());
                int level = enchantments == null ? 0 : enchantments.getOrDefault(fact.enchantment(), 0);
                yield floatGate(fact.threshold(level));
            }
            case ConditionSemantics.ToolAbility ability -> toolAbility(condition, ability);
            case ConditionSemantics.ToolPredicate fact -> {
                if (host.toolFact() != Fact.PRESENT) yield originalToolPredicate(condition);
                yield switch (fact.matches(readTool())) {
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
            case ConditionSemantics.Unknown ignored ->
                    condition instanceof MatchTool ? originalToolPredicate(condition) : Gate.OPAQUE;
        };
    }

    private Gate valueCheck(LootItemCondition condition, NumberProvider provider, IntRange range) {
        var ops = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess());
        var encoded = IntRange.CODEC.encodeStart(ops, range).getOrThrow();
        Integer enchantmentLevel = host.values().enchantmentLevel();
        try {
            int min;
            int max;
            if (encoded instanceof CompoundTag bounds) {
                min = bounds.contains("min") ? LootNumberDistribution.constantInteger(
                        NumberProviders.CODEC.parse(ops, bounds.get("min")).getOrThrow(), enchantmentLevel)
                        : Integer.MIN_VALUE;
                max = bounds.contains("max") ? LootNumberDistribution.constantInteger(
                        NumberProviders.CODEC.parse(ops, bounds.get("max")).getOrThrow(), enchantmentLevel)
                        : Integer.MAX_VALUE;
            } else {
                min = ((NumericTag) encoded).getAsInt();
                max = min;
            }
            double passing = 0;
            for (var value : LootNumberDistribution.integers(provider, enchantmentLevel).entrySet()) {
                if (value.getKey() >= min && value.getKey() <= max) passing += value.getValue();
            }
            return Gate.probability(LootProbabilityMath.clamp(passing));
        } catch (UnsupportedRule unsupported) {
            return conditionFact(condition, UnknownReason.WORLD_FACT);
        }
    }

    private ItemStack readTool() {
        reads.tool |= host.tool();
        return tool;
    }

    private Gate toolAbility(LootItemCondition condition, ConditionSemantics.ToolAbility ability) {
        return switch (host.toolFact()) {
            case ABSENT -> Gate.NEVER;
            case PRESENT -> ability.matches(readTool()) ? Gate.ALWAYS : Gate.NEVER;
            case UNBOUND -> conditionFact(condition, UnknownReason.WORLD_FACT);
        };
    }

    private Gate originalToolPredicate(LootItemCondition condition) {
        if (!(condition instanceof MatchTool(var predicate))) return Gate.OPAQUE;
        return switch (host.toolFact()) {
            case ABSENT -> Gate.NEVER;
            case PRESENT -> predicate.map(filter -> filter.test(readTool())).orElse(true) ? Gate.ALWAYS : Gate.NEVER;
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
