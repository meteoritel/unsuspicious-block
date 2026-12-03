package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics.Controlled;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootLuck;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ExplorationMapAssumption;
import com.meteorite.unsuspiciousblock.core.loottable.condition.ToolEnchantmentCondition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.condition.LootWorldCondition;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.PoolShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryCodecs;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.SuspiciousStewEffects;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.AlternativesEntry;
import net.minecraft.world.level.storage.loot.entries.EmptyLootItem;
import net.minecraft.world.level.storage.loot.entries.EntryGroup;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.entries.SequentialEntry;
import net.minecraft.world.level.storage.loot.entries.TagEntry;
import net.minecraft.world.level.storage.loot.functions.EnchantRandomlyFunction;
import net.minecraft.world.level.storage.loot.functions.EnchantWithLevelsFunction;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.SetItemCountFunction;
import net.minecraft.world.level.storage.loot.functions.SetItemDamageFunction;
import net.minecraft.world.level.storage.loot.functions.SetNameFunction;
import net.minecraft.world.level.storage.loot.functions.SetPotionFunction;
import net.minecraft.world.level.storage.loot.functions.SetStewEffectFunction;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.BonusLevelTableCondition;
import net.minecraft.world.level.storage.loot.predicates.CompositeLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LocationCheck;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.predicates.MatchTool;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator;
import net.minecraft.world.level.storage.loot.providers.number.NumberProviders;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.jetbrains.annotations.Nullable;

/** 从正在生效的表中提取可有界计算的规则，保留引用和条件短路。 */
final class LootProgramCompiler {
    private static final int MAX_DEPTH = 48;
    private static final int MAX_NODES = 4096;
    private static final int MAX_DAMAGE_OUTCOMES = 4096;
    private static final List<LootProgram.Outcome> UNCHANGED = List.of(new LootProgram.Outcome(1, UnaryOperator.identity()));

    private final ServerLevel level;
    private final SimulationProfile profile;
    private final LootTableSourceSnapshot sources;
    private final LootRuleSet rules;
    private final ItemStack tool;
    private final LootHost host;
    private final LootEnvironment environment;
    private final @Nullable Map<TableCall, LootProgram.Table> sharedTables;
    private final Set<ResourceLocation> sensitiveTables;
    private final Map<TableCall, LootProgram.Table> tables = new LinkedHashMap<>();
    private final Set<ResourceLocation> visiting = new HashSet<>();
    private int nodes;
    private ResourceLocation queriedTable;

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
    }

    LootProgram compile(ResourceLocation id, SimulationInput input) {
        ResourceLocation initialQuery = Services.PLATFORM.initialLootQueryId();
        this.queriedTable = initialQuery;
        LootProgram.Table root = namedTable(id, 0);
        List<LootProgram.Modifier> modifiers = new ArrayList<>();
        for (var rule : rules.forTable(id)) {
            if (input.disabledMods().contains(rule.id().getNamespace())) continue;
            this.queriedTable = id;
            Gate outer = all(rule.conditions());
            if (outer.chance() == 0) continue;
            boolean independentOuter = outer.known() || outer.conditionRange();
            var applicable = rules.matchingPaths(rule, id);
            var selected = new ArrayList<LootModifierRule.Path>();
            List<LootProgram.Effect> paths = new ArrayList<>(applicable.size());
            for (int index = 0; index < applicable.size(); index++) {
                var path = applicable.get(index);
                var operation = path.operation();
                boolean independent = operation == Operation.APPEND_INDEPENDENT_ITEMS;
                this.queriedTable = id;
                Gate gate = all(path.conditions());
                if (!independentOuter) gate = outer.and(gate);
                for (var test : path.parameters()) gate = gate.and(host.test(test, profile));
                boolean requiresEquipment = false;
                for (var note : path.notes().conditions()) {
                    if (!(note.semantics() instanceof Controlled)) continue;
                    boolean equipment = EquipmentRequirement.from(note) != null;
                    requiresEquipment |= equipment;
                    Boolean outcome = profile.conditionOutcome(note.identity());
                    if (Boolean.FALSE.equals(outcome)) {
                        gate = Gate.NEVER;
                        break;
                    }
                    if (outcome == null) {
                        gate = gate.and(new Gate(1, equipment ? UnknownReason.PLAYER_STATE : UnknownReason.WORLD_FACT));
                    }
                }
                if (!independent) {
                    var trigger = switch (path.trigger()) {
                        case INDEPENDENT -> Gate.probability(path.chance());
                        case UPPER_BOUND -> new Gate(path.chance(),
                                requiresEquipment ? UnknownReason.PLAYER_STATE : UnknownReason.BOUNDED_TRIGGER);
                        case WORLD_FACT -> new Gate(path.chance(),
                                requiresEquipment ? UnknownReason.PLAYER_STATE : UnknownReason.WORLD_FACT);
                    };
                    gate = gate.and(trigger);
                }
                if (gate.chance() == 0 || path.chance() == 0) continue;
                List<LootProgram.Call> draws = new ArrayList<>(path.draws().size());
                for (int draw = 0; draw < path.draws().size(); draw++) {
                    var site = LootRuleSet.call(id, rule.id(), index, path, draw);
                    this.queriedTable = site.kind() == LootCallSite.Kind.MODIFIER_FRESH_RAW ? initialQuery : id;
                    draws.add(new LootProgram.Call(site, namedTable(site.target(), 0)));
                }
                this.queriedTable = id;
                selected.add(path);
                paths.add(new LootProgram.Effect(gate, operation, path.items(), List.copyOf(draws),
                        independent ? path.chance() : 1, path.tests(), path.removedItem(),
                        CatalogTopology.modifierSource(rule.id().getNamespace()),
                        path.possibleItems().stream().map(BuiltInRegistries.ITEM::get).toList(),
                        path.identityItems().stream().map(BuiltInRegistries.ITEM::get).toList(),
                        path.indexedDraws().stream().map(selection -> new LootProgram.IndexedDraw(selection.randomIndex(),
                                selection.choices().stream().map(BuiltInRegistries.ITEM::get).toList())).toList(),
                        weightedDraws(path)));
            }
            if (!paths.isEmpty()) {
                boolean disjoint = disjoint(rule.partition(), selected);
                double unchanged = independentOuter ? unchangedMass(rule.partition(), id, selected, paths, disjoint) : 0;
                modifiers.add(new LootProgram.Modifier(rule.id(), List.copyOf(paths), disjoint,
                        independentOuter ? outer : Gate.ALWAYS, unchanged));
            }
        }
        return new LootProgram(root, List.copyOf(modifiers));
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
            this.queriedTable = table;
            Gate gate = all(terminal.conditions());
            for (var test : terminal.parameters()) gate = gate.and(host.test(test, profile));
            if (!gate.known() || gate.chance() != 1) continue;

            boolean independent = effectsRanks.stream().allMatch(spans -> randomDisjoint(terminal.random(), spans));
            if (!independent || noOps.stream().anyMatch(other -> !randomDisjoint(terminal.random(), other.random()))) continue;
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
                choices.add(new LootProgram.WeightedChoice(choice.weight(), choice.items(),
                        choice.identityItems().stream().map(BuiltInRegistries.ITEM::get).toList()));
                weight += choice.weight();
            }
            if (!choices.isEmpty()) draws.add(new LootProgram.WeightedDraw(List.copyOf(choices), weight, fixed, draw.rankCount()));
        }
        return List.copyOf(draws);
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
        var key = new TableCall(id, this.queriedTable);
        boolean shareable = this.sharedTables != null && !this.sensitiveTables.contains(id);
        LootProgram.Table cached = shareable ? this.sharedTables.get(key) : this.tables.get(key);
        if (cached != null) return cached;
        if (!this.visiting.add(id)) return LootProgram.Table.EMPTY;
        LootProgram.Table compiled = table(sources.shape(id), depth);
        this.visiting.remove(id);
        if (shareable) this.sharedTables.put(key, compiled);
        else this.tables.put(key, compiled);
        return compiled;
    }

    record TableCall(ResourceLocation table, ResourceLocation queriedTable) {}

    private LootProgram.Table table(TableShape shape, int depth) {
        checkBudget(depth);
        LootTable table = shape.table();
        if (table.getClass() != LootTable.class) {
            return new LootProgram.Table(List.of(new LootProgram.Pool(Gate.OPAQUE, Map.of(1, 1.0),
                    List.of(), List.of(), true)), List.of());
        }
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
        LootPoolEntryContainer entry = shape.entry();
        Gate gate = all(entry.conditions);
        if (gate.chance() == 0) return new LootProgram.Entry(Gate.NEVER, LootProgram.Expansion.LEAF, List.of(), List.of());
        Class<?> type = entry.getClass();
        if (type == EntryGroup.class || type == SequentialEntry.class || type == AlternativesEntry.class) {
            var mode = type == EntryGroup.class ? LootProgram.Expansion.GROUP
                    : type == SequentialEntry.class ? LootProgram.Expansion.SEQUENCE : LootProgram.Expansion.ALTERNATIVES;
            return new LootProgram.Entry(gate, mode, shape.children().stream().map(child -> entry(child, depth + 1)).toList(), List.of());
        }
        if (!(entry instanceof LootPoolSingletonContainer leaf))
            return new LootProgram.Entry(gate, LootProgram.Expansion.OPAQUE, List.of(), List.of());
        int weight = LootLuck.weight(leaf.weight, leaf.quality, this.profile.luck());
        if (weight == 0) return new LootProgram.Entry(gate, LootProgram.Expansion.LEAF, List.of(), List.of());
        if (type == TagEntry.class && ((TagEntry) leaf).expand) {
            var tag = (TagEntry) leaf;
            List<LootProgram.Ticket> tickets = tagItems(tag).stream()
                    .map(item -> new LootProgram.Ticket(weight, List.of(item), null, List.of())).toList();
            return new LootProgram.Entry(gate, LootProgram.Expansion.LEAF, List.of(), tickets);
        }
        LootProgram.Call child = null;
        List<ItemStack> items = List.of();
        if (type == LootItem.class) {
            items = List.of(new ItemStack(((LootItem) leaf).item));
        } else if (type == TagEntry.class) {
            items = tagItems((TagEntry) leaf);
        } else if (type == NestedLootTable.class) {
            var site = shape.call();
            child = site == null ? new LootProgram.Call(null, table(Objects.requireNonNull(shape.inline()), depth + 1))
                    : new LootProgram.Call(site, namedTable(site.target(), depth + 1));
        } else if (type != EmptyLootItem.class) {
            return new LootProgram.Entry(gate, LootProgram.Expansion.OPAQUE, List.of(), List.of());
        }
        return new LootProgram.Entry(gate, LootProgram.Expansion.LEAF, List.of(),
                List.of(new LootProgram.Ticket(weight, items, child, functions(leaf.functions))));
    }

    private List<ItemStack> tagItems(TagEntry tag) {
        List<ItemStack> items = new ArrayList<>();
        BuiltInRegistries.ITEM.getTagOrEmpty(tag.tag).forEach(item -> items.add(new ItemStack(item)));
        return List.copyOf(items);
    }

    private List<LootProgram.Function> functions(List<LootItemFunction> functions) {
        return functions.stream().map(this::function).filter(function -> function.gate().chance() != 0).toList();
    }

    private LootProgram.Function function(LootItemFunction function) {
        Gate gate = function instanceof LootItemConditionalFunction conditional ? all(conditional.predicates) : Gate.ALWAYS;
        if (gate.chance() == 0) return new LootProgram.Function(Gate.NEVER, UNCHANGED);
        Class<?> type = function.getClass();
        if (type == SetItemCountFunction.class) {
            var count = (SetItemCountFunction) function;
            boolean add = count.add;
            Map<Integer, Double> values;
            try {
                values = LootNumberDistribution.integers(count.value);
            } catch (UnsupportedRule exception) {
                return LootProgram.Function.uncertain(gate, Items.AIR);
            }
            return new LootProgram.Function(gate, values.entrySet().stream().map(entry ->
                    new LootProgram.Outcome(entry.getValue(), stack -> {
                        stack.setCount((add ? stack.getCount() : 0) + entry.getKey());
                        return stack;
                    }, new LootProgram.CountEffect(add, entry.getKey()))).toList());
        }
        if (type == SetNameFunction.class && ((SetNameFunction) function).resolutionContext.isEmpty()) {
            var name = (SetNameFunction) function;
            var component = name.target.component();
            var value = name.name.map(Component::copy);
            return transform(gate, stack -> {
                value.ifPresent(text -> stack.set(component, text));
                return stack;
            });
        }
        if (type == SetPotionFunction.class) {
            var potion = ((SetPotionFunction) function).potion;
            return transform(gate, stack -> {
                stack.update(DataComponents.POTION_CONTENTS, PotionContents.EMPTY, potion, PotionContents::withPotion);
                return stack;
            });
        }
        if (type == SetItemDamageFunction.class) return damage(gate, (SetItemDamageFunction) function);
        if (type == ExplorationMapFunction.class) {
            var map = (ExplorationMapFunction) function;
            boolean canLocate = this.host.origin() && this.level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                    .getTag(map.destination).stream().anyMatch(tag -> tag.size() > 0);
            if (!canLocate) return transform(gate, UnaryOperator.identity());
            var meta = this.sources.computeFunctionMeta(map, ExplorationMapMeta.class, ops -> {
                var encoded = ExplorationMapFunction.CODEC.codec().encodeStart(ops, map).getOrThrow().getAsJsonObject();
                return new ExplorationMapMeta(ExplorationMapAssumption.identity(map, encoded));
            });
            Boolean located = profile.conditionOutcome(meta.identity());
            if (Boolean.FALSE.equals(located)) return transform(gate, UnaryOperator.identity());
            var outcomes = List.of(new LootProgram.Outcome(1, stack -> stack.is(Items.MAP)
                    ? new ItemStack(Items.FILLED_MAP) : stack));
            return new LootProgram.Function(located == null ? gate.and(new Gate(1, UnknownReason.EXPLORATION_MAP)) : gate,
                    outcomes);
        }
        if (type == EnchantRandomlyFunction.class) return enchantRandomly(gate, (EnchantRandomlyFunction) function);
        if (type == EnchantWithLevelsFunction.class) return enchantWithLevels(gate, (EnchantWithLevelsFunction) function);
        if (type == SetStewEffectFunction.class) return stew(gate, (SetStewEffectFunction) function);
        return LootProgram.Function.uncertain(gate, null);
    }

    private record ExplorationMapMeta(ConditionIdentity identity) {}
    private record EnchantRandomlyMeta(List<Holder<Enchantment>> candidates, boolean onlyCompatible, int maxOutcomes) {}
    private record EnchantWithLevelsMeta(List<Holder<Enchantment>> candidates, Map<Integer, Double> levels, UnknownReason reason) {}
    private record StewMeta(@Nullable List<LootProgram.Outcome> outcomes) {}

    private LootProgram.Function enchantRandomly(Gate gate, EnchantRandomlyFunction enchant) {
        var meta = this.sources.computeFunctionMeta(enchant, EnchantRandomlyMeta.class, ops -> {
            var source = EnchantRandomlyFunction.CODEC.codec().encodeStart(ops, enchant).getOrThrow().getAsJsonObject();
            List<Holder<Enchantment>> candidates = enchantmentOptions(source, ops);
            boolean onlyCompatible = !source.has("only_compatible") || source.get("only_compatible").getAsBoolean();
            int maxOutcomes = candidates.stream().mapToInt(holder -> holder.value().getMaxLevel() - holder.value().getMinLevel() + 1).sum();
            return new EnchantRandomlyMeta(List.copyOf(candidates), onlyCompatible, maxOutcomes);
        });
        List<Holder<Enchantment>> candidates = meta.candidates();
        if (candidates.isEmpty()) return new LootProgram.Function(gate, UNCHANGED);
        boolean onlyCompatible = meta.onlyCompatible();
        return LootProgram.Function.dynamic(gate, meta.maxOutcomes(), stack -> {
            var eligible = onlyCompatible && !stack.is(Items.BOOK)
                    ? candidates.stream().filter(holder -> holder.value().canEnchant(stack)).toList() : candidates;
            if (eligible.isEmpty()) return UNCHANGED;
            List<LootProgram.Outcome> outcomes = new ArrayList<>();
            for (var holder : eligible) {
                int min = holder.value().getMinLevel();
                int max = holder.value().getMaxLevel();
                double chance = 1.0 / eligible.size() / (max - min + 1);
                for (int selectedLevel = min; selectedLevel <= max; selectedLevel++) {
                    int value = selectedLevel;
                    outcomes.add(new LootProgram.Outcome(chance, input -> {
                        ItemStack result = input.is(Items.BOOK) ? new ItemStack(Items.ENCHANTED_BOOK) : input;
                        result.enchant(holder, value);
                        return result;
                    }));
                }
            }
            return outcomes;
        });
    }

    private List<Holder<Enchantment>> enchantmentOptions(JsonObject source, DynamicOps<JsonElement> ops) {
        if (source.has("options")) {
            return RegistryCodecs.homogeneousList(Registries.ENCHANTMENT).parse(ops, source.get("options"))
                    .getOrThrow().stream().toList();
        }
        return level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).holders().<Holder<Enchantment>>map(holder -> holder).toList();
    }

    private LootProgram.Function enchantWithLevels(Gate gate, EnchantWithLevelsFunction enchant) {
        var meta = this.sources.computeFunctionMeta(enchant, EnchantWithLevelsMeta.class, ops -> {
            var source = EnchantWithLevelsFunction.CODEC.codec().encodeStart(ops, enchant).getOrThrow()
                    .getAsJsonObject();
            List<Holder<Enchantment>> candidates = List.copyOf(enchantmentOptions(source, ops));
            var provider = NumberProviders.CODEC.parse(ops, source.get("levels")).getOrThrow();
            Map<Integer, Double> levels;
            UnknownReason reason;
            try {
                levels = LootNumberDistribution.integers(provider);
                reason = UnknownReason.ENCHANTMENT_LEVELS;
            } catch (UnsupportedRule unsupported) {
                levels = Map.of();
                reason = UnknownReason.UNSUPPORTED_EXECUTION;
            }
            return new EnchantWithLevelsMeta(candidates, Map.copyOf(levels), reason);
        });
        return LootProgram.Function.levelEnchantments(gate,
                stack -> LootEnchantmentDistribution.levels(stack, meta.candidates(), meta.levels()), meta.reason());
    }

    private static LootProgram.Function damage(Gate gate, SetItemDamageFunction function) {
        return LootProgram.Function.dynamic(gate, MAX_DAMAGE_OUTCOMES, stack -> {
            if (!stack.isDamageableItem()) return UNCHANGED;
            int max = stack.getMaxDamage();
            float existing = function.add ? 1 - (float) stack.getDamageValue() / max : 0;
            var distribution = LootNumberDistribution.damage(function.damage,
                    value -> Mth.floor((1 - Mth.clamp((float) value + existing, 0, 1)) * max), MAX_DAMAGE_OUTCOMES);
            return distribution.entrySet().stream().map(entry -> new LootProgram.Outcome(entry.getValue(), input -> {
                input.setDamageValue(entry.getKey());
                return input;
            })).toList();
        });
    }

    private LootProgram.Function stew(Gate gate, SetStewEffectFunction function) {
        var meta = this.sources.computeFunctionMeta(function, StewMeta.class, ops -> {
            var source = SetStewEffectFunction.CODEC.codec().encodeStart(ops, function).getOrThrow().getAsJsonObject();
            if (!source.has("effects") || source.getAsJsonArray("effects").isEmpty()) return new StewMeta(List.of());
            var effects = source.getAsJsonArray("effects");
            List<LootProgram.Outcome> outcomes = new ArrayList<>();
            for (var element : effects) {
                var effect = element.getAsJsonObject();
                var type = MobEffect.CODEC.parse(ops, effect.get("type")).getOrThrow();
                var duration = NumberProviders.CODEC.parse(ops, effect.get("duration")).getOrThrow();
                Map<Integer, Double> durations;
                try {
                    durations = LootNumberDistribution.integers(duration);
                } catch (UnsupportedRule unsupported) {
                    return new StewMeta(null);
                }
                for (var entry : durations.entrySet()) {
                    int ticks = type.value().isInstantenous() ? entry.getKey() : entry.getKey() * 20;
                    var applied = new SuspiciousStewEffects.Entry(type, ticks);
                    outcomes.add(new LootProgram.Outcome(entry.getValue() / effects.size(), stack -> {
                        stack.update(DataComponents.SUSPICIOUS_STEW_EFFECTS, SuspiciousStewEffects.EMPTY, applied,
                                SuspiciousStewEffects::withEffectAdded);
                        return stack;
                    }));
                }
            }
            return new StewMeta(List.copyOf(outcomes));
        });
        if (meta.outcomes() == null) return LootProgram.Function.uncertain(gate, null);
        if (meta.outcomes().isEmpty()) return new LootProgram.Function(gate, UNCHANGED);
        var outcomes = meta.outcomes();
        return LootProgram.Function.dynamic(gate, outcomes.size(), stack -> stack.is(Items.SUSPICIOUS_STEW) ? outcomes : UNCHANGED);
    }

    private static LootProgram.Function transform(Gate gate, UnaryOperator<ItemStack> transform) {
        return new LootProgram.Function(gate, List.of(new LootProgram.Outcome(1, transform)));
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
        if (condition instanceof LocationCheck && !host.origin()) return Gate.NEVER;
        if (condition instanceof LootWorldCondition world && (world.predicate() instanceof LocationCheck && !host.origin()
                || world.entity().isPresent() && host.test(new ParameterTest(world.entity().get().getParam(), true),
                profile).chance() == 0)) return Gate.NEVER;
        Boolean location = environment.outcome(condition);
        if (location != null) return location ? Gate.ALWAYS : Gate.NEVER;
        ResourceLocation expected = Services.PLATFORM.lootSimulationTableCondition(condition);
        if (expected != null) return expected.equals(this.queriedTable) ? Gate.ALWAYS : Gate.NEVER;
        Double config = this.rules.configurationChance(condition);
        if (config != null) return Gate.probability(config);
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
        if (type == InvertedLootItemCondition.class) return condition(((InvertedLootItemCondition) condition).term()).not();
        if (condition instanceof LootItemRandomChanceCondition(ConstantValue(var chance))) {
            return Gate.probability(LootProbabilityMath.floatChance(chance));
        }
        if (condition instanceof LootItemRandomChanceCondition(var provider)
                && provider instanceof UniformGenerator(ConstantValue(var first), ConstantValue(var last))
                && Float.isFinite(first) && Float.isFinite(last) && Float.isFinite(last - first)) {
            return LootNumberDistribution.uniformChance(first, last, provider);
        }
        if (type == MatchTool.class) {
            return ((MatchTool) condition).predicate().map(filter -> filter.test(this.tool)).orElse(true) ? Gate.ALWAYS : Gate.NEVER;
        }
        if (type == ToolEnchantmentCondition.class) {
            var enchantment = (ToolEnchantmentCondition) condition;
            int enchantmentLevel = this.tool.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY)
                    .getLevel(enchantment.enchantment());
            return enchantmentLevel < enchantment.minLevel() ? Gate.NEVER : enchantment.chance()
                    .map(chance -> Gate.probability(LootProbabilityMath.floatChance(chance.calculate(enchantmentLevel)))).orElse(Gate.ALWAYS);
        }
        if (condition instanceof BonusLevelTableCondition(var enchantment, var chances)) {
            int level = this.tool.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY)
                    .getLevel(enchantment);
            return Gate.probability(LootProbabilityMath.floatChance(chances.get(Math.min(level, chances.size() - 1))));
        }
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        if (SimulationScenarioPlanner.isScenarioControlled(id) || this.rules.worldFact(condition)) {
            Boolean result = this.profile.conditionOutcome(condition, this.sources);
            if (result != null) return result ? Gate.ALWAYS : Gate.NEVER;
            return new Gate(1, UnknownReason.WORLD_FACT);
        }
        return Gate.OPAQUE;
    }

    private void checkBudget(int depth) {
        if (depth > MAX_DEPTH || ++this.nodes > MAX_NODES) throw new UnsupportedRule("The rule exceeds the evaluation budget");
    }

    static final class UnsupportedRule extends RuntimeException {
        UnsupportedRule(String rule) {
            super(rule);
        }
    }
}
