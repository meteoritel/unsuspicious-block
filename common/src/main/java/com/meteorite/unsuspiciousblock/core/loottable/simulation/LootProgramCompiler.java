package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.condition.ToolEnchantmentCondition;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootProgram.Gate;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.EntryShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.PoolShape;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot.TableShape;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.ItemEnchantments;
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
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.predicates.MatchTool;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/** 从正在生效的表中提取可有界计算的规则，保留引用和条件短路。 */
final class LootProgramCompiler {
    private static final int MAX_DEPTH = 48;
    private static final int MAX_NODES = 4096;
    private static final int MAX_FINITE_VALUES = 256;

    private final ServerLevel level;
    private final SimulationProfile profile;
    private final LootTableSourceSnapshot sources;
    private final LootRuleSet rules;
    private final ItemStack tool;
    private final LootHost host;
    private final Map<TableCall, LootProgram.Table> tables = new LinkedHashMap<>();
    private final Set<ResourceLocation> visiting = new HashSet<>();
    private int nodes;
    private ResourceLocation queriedTable;

    LootProgramCompiler(ServerLevel level, SimulationProfile profile, LootHost host,
                        LootTableSourceSnapshot sources, LootRuleSet rules) {
        this.level = level;
        this.profile = profile;
        this.tool = host.tool() ? profile.tool() : ItemStack.EMPTY;
        this.host = host;
        this.sources = sources;
        this.rules = rules;
    }

    LootProgram compile(ResourceLocation id) {
        ResourceLocation initialQuery = Services.PLATFORM.initialLootQueryId();
        this.queriedTable = initialQuery;
        LootProgram.Table root = namedTable(id, 0);
        List<LootProgram.Modifier> modifiers = new ArrayList<>();
        for (var indexed : rules.indexedForTable(id)) {
            LootModifierRule rule = indexed.rule();
            this.queriedTable = id;
            if (!host.admits(rule.scope())) continue;
            Gate outer = all(rule.conditions());
            if (outer.chance() == 0) continue;
            List<LootProgram.Effect> paths = new ArrayList<>(rule.paths().size());
            for (int index = 0; index < rule.paths().size(); index++) {
                var path = rule.paths().get(index);
                if (path.tables().stream().anyMatch(test -> !test.passes(id))) continue;
                var operation = path.operation();
                boolean independent = operation == Operation.APPEND_INDEPENDENT_ITEMS;
                this.queriedTable = id;
                Gate gate = outer.and(all(path.conditions()));
                for (var test : path.parameters()) gate = gate.and(host.test(test));
                if (!independent) gate = gate.and(Gate.probability(path.chance()));
                if (gate.chance() == 0 || path.chance() == 0) continue;
                if (operation == Operation.CONDITIONAL_APPEND || operation == Operation.CONDITIONAL_REPLACE
                        || operation == Operation.UNKNOWN_APPEND) {
                    if (!host.origin()) continue;
                    gate = gate.and(new Gate(1, UnknownReason.WORLD_FACT));
                }
                if (operation == Operation.APPEND_FRESH_RAW_TABLE) this.queriedTable = initialQuery;
                LootProgram.Call child = path.child() == null ? null
                        : new LootProgram.Call(indexed.call(id, index), namedTable(path.child(), 0));
                paths.add(new LootProgram.Effect(gate, operation, path.items(), child,
                        independent ? path.chance() : 1, path.tests(), path.removedItem()));
            }
            if (!paths.isEmpty()) modifiers.add(new LootProgram.Modifier(rule.id(), List.copyOf(paths)));
        }
        return new LootProgram(root, List.copyOf(modifiers));
    }

    private LootProgram.Table namedTable(ResourceLocation id, int depth) {
        var key = new TableCall(id, this.queriedTable);
        LootProgram.Table cached = this.tables.get(key);
        if (cached != null) return cached;
        if (!this.visiting.add(id)) return LootProgram.Table.EMPTY;
        LootProgram.Table compiled = table(sources.shape(id), depth);
        this.visiting.remove(id);
        this.tables.put(key, compiled);
        return compiled;
    }

    private record TableCall(ResourceLocation table, ResourceLocation queriedTable) {}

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
        if (pool.getClass() != LootPool.class || !(pool.bonusRolls instanceof ConstantValue bonus)) {
            return new LootProgram.Pool(gate, Map.of(1, 1.0), List.of(), List.of(), true);
        }
        Map<Integer, Double> counts;
        try {
            counts = integers(pool.rolls);
        } catch (UnsupportedRule exception) {
            return new LootProgram.Pool(gate, Map.of(1, 1.0),
                    shape.entries().stream().map(entry -> entry(entry, depth + 1)).toList(), functions(pool.functions), true);
        }
        int extraRolls = Mth.floor(bonus.value() * this.profile.luck());
        Map<Integer, Double> rolls = new HashMap<>();
        counts.forEach((count, chance) -> rolls.merge(Math.max(0, count + extraRolls), chance, Double::sum));
        if (rolls.keySet().stream().allMatch(count -> count == 0)) {
            return new LootProgram.Pool(Gate.NEVER, Map.of(), List.of(), List.of());
        }
        return new LootProgram.Pool(gate, Map.copyOf(rolls),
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
        int weight = Math.max(Mth.floor(leaf.weight + leaf.quality * this.profile.luck()), 0);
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
            child = site == null ? new LootProgram.Call(null, table(shape.inline(), depth + 1))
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
        if (gate.chance() == 0) return new LootProgram.Function(Gate.NEVER, List.of());
        Class<?> type = function.getClass();
        if (type == SetItemCountFunction.class) {
            var count = (SetItemCountFunction) function;
            boolean add = count.add;
            Map<Integer, Double> values;
            try {
                values = integers(count.value);
            } catch (UnsupportedRule exception) {
                return new LootProgram.Function(gate, List.of(), false, Items.AIR);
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
            var value = name.name.map(text -> text.copy());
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
        if (type == SetItemDamageFunction.class && ((SetItemDamageFunction) function).damage instanceof ConstantValue damage) {
            boolean add = ((SetItemDamageFunction) function).add;
            return transform(gate, stack -> {
                if (stack.isDamageableItem()) {
                    int max = stack.getMaxDamage();
                    float fraction = add ? 1 - (float) stack.getDamageValue() / max : 0;
                    stack.setDamageValue(Mth.floor((1 - Mth.clamp(damage.value() + fraction, 0, 1)) * max));
                }
                return stack;
            });
        }
        if (type == ExplorationMapFunction.class) {
            var map = (ExplorationMapFunction) function;
            boolean canLocate = this.host.origin() && this.level.registryAccess().registryOrThrow(Registries.STRUCTURE)
                    .getTag(map.destination).stream().anyMatch(tag -> tag.size() > 0);
            if (!canLocate) return transform(gate, UnaryOperator.identity());
            return new LootProgram.Function(gate,
                    List.of(new LootProgram.Outcome(1, stack -> stack.is(Items.MAP)
                            ? new ItemStack(Items.FILLED_MAP) : stack)), true, null);
        }
        if (type == EnchantRandomlyFunction.class || type == EnchantWithLevelsFunction.class) {
            return new LootProgram.Function(gate, List.of(), false, Items.ENCHANTED_BOOK);
        }
        if (type == SetItemDamageFunction.class || type == SetStewEffectFunction.class) {
            return new LootProgram.Function(gate, List.of(), false, Items.AIR);
        }
        return new LootProgram.Function(gate, List.of(), false, null);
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
        ResourceLocation expected = Services.PLATFORM.lootSimulationTableCondition(condition);
        if (expected != null) return expected.equals(this.queriedTable) ? Gate.ALWAYS : Gate.NEVER;
        Double config = this.rules.configurationChance(condition);
        if (config != null) return Gate.probability(LootProbabilityMath.doubleChance(config));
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
        if (type == LootItemRandomChanceCondition.class && ((LootItemRandomChanceCondition) condition).chance() instanceof ConstantValue chance) {
            return Gate.probability(LootProbabilityMath.floatChance(chance.value()));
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
        if (condition instanceof BonusLevelTableCondition bonus) {
            int level = this.tool.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY)
                    .getLevel(bonus.enchantment());
            return Gate.probability(LootProbabilityMath.floatChance(bonus.values().get(Math.min(level, bonus.values().size() - 1))));
        }
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        if (SimulationScenarioPlanner.isScenarioControlled(id)) {
            Boolean result = this.profile.conditionOutcome(condition);
            if (result != null) return result ? Gate.ALWAYS : Gate.NEVER;
            return new Gate(1, UnknownReason.WORLD_FACT);
        }
        return Gate.OPAQUE;
    }

    private static Map<Integer, Double> integers(NumberProvider provider) {
        if (provider instanceof ConstantValue value) return Map.of(Mth.floor(value.value()), 1.0);
        if (provider instanceof UniformGenerator uniform && uniform.min() instanceof ConstantValue min
                && uniform.max() instanceof ConstantValue max) {
            int first = Mth.floor(min.value());
            int last = Math.max(Mth.floor(max.value()), first);
            long size = (long) last - first + 1;
            if (size > MAX_FINITE_VALUES) throw unsupported(provider);
            Map<Integer, Double> distribution = new LinkedHashMap<>();
            for (int i = 0; i < size; i++) distribution.put(first + i, 1.0 / size);
            return Map.copyOf(distribution);
        }
        throw unsupported(provider);
    }

    private void checkBudget(int depth) {
        if (depth > MAX_DEPTH || ++this.nodes > MAX_NODES) throw new UnsupportedRule("规则规模超出求值预算");
    }

    private static UnsupportedRule unsupported(Object rule) {
        return new UnsupportedRule(rule.getClass().getName());
    }

    static final class UnsupportedRule extends RuntimeException {
        UnsupportedRule(String rule) {
            super(rule);
        }
    }
}
