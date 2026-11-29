package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.condition.ToolEnchantmentCondition;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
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
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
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
    private static final double UNKNOWN_GATE = Double.NaN;

    private final ServerLevel level;
    private final SimulationProfile profile;
    private final ItemStack tool;
    private final boolean hasOrigin;
    private final Map<ResourceLocation, LootProgram.Table> tables = new LinkedHashMap<>();
    private final Set<ResourceLocation> visiting = new HashSet<>();
    private int nodes;
    private ResourceLocation queriedTable;

    LootProgramCompiler(ServerLevel level, SimulationProfile profile, boolean hasTool, boolean hasOrigin) {
        this.level = level;
        this.profile = profile;
        this.tool = hasTool ? profile.tool() : ItemStack.EMPTY;
        this.hasOrigin = hasOrigin;
    }

    LootProgram compile(ResourceLocation id, List<LootModifierRule> rules) {
        LootProgram.Table root = namedTable(id, 0);
        this.queriedTable = id;
        List<LootProgram.Modifier> modifiers = new ArrayList<>();
        for (LootModifierRule rule : rules) {
            double gate = all(rule.conditions());
            if (gate == 0) continue;
            if (rule.operation() == LootModifierRule.Operation.UNKNOWN || Double.isNaN(gate)) {
                modifiers.add(new LootProgram.Modifier(rule.id(), UNKNOWN_GATE, false, List.of(), null));
                break;
            }
            gate *= LootProbabilityMath.floatChance(rule.chance());
            if (gate == 0) continue;
            LootProgram.Call child = null;
            if (rule.child() != null) {
                LootTable extra = this.level.getServer().reloadableRegistries()
                        .getLootTable(ResourceKey.create(Registries.LOOT_TABLE, rule.child()));
                child = new LootProgram.Call(rule.child(), table(extra, 0),
                        rule.operation() == LootModifierRule.Operation.APPEND_SPLIT_TABLE);
            }
            modifiers.add(new LootProgram.Modifier(rule.id(), gate, rule.operation() == LootModifierRule.Operation.REPLACE,
                    rule.items().stream().map(ItemStack::copy).toList(), child));
        }
        return new LootProgram(root, Map.copyOf(this.tables), List.copyOf(modifiers));
    }

    private LootProgram.Table namedTable(ResourceLocation id, int depth) {
        LootProgram.Table cached = this.tables.get(id);
        if (cached != null) return cached;
        if (!this.visiting.add(id)) return LootProgram.Table.EMPTY;
        LootTable table = this.level.getServer().reloadableRegistries()
                .getLootTable(ResourceKey.create(Registries.LOOT_TABLE, id));
        LootProgram.Table compiled = table(table, depth);
        this.visiting.remove(id);
        this.tables.put(id, compiled);
        return compiled;
    }

    private LootProgram.Table table(LootTable table, int depth) {
        checkBudget(depth);
        if (table.getClass() != LootTable.class) throw unsupported(table);
        return new LootProgram.Table(table.pools.stream().map(pool -> pool(pool, depth + 1)).toList(),
                functions(table.functions));
    }

    private LootProgram.Pool pool(LootPool pool, int depth) {
        checkBudget(depth);
        if (pool.getClass() != LootPool.class) throw unsupported(pool);
        double gate = all(pool.conditions);
        if (gate == 0) return new LootProgram.Pool(0, Map.of(), List.of(), List.of());
        Map<Integer, Double> counts = integers(pool.rolls);
        if (!(pool.bonusRolls instanceof ConstantValue bonus)) throw unsupported(pool.bonusRolls);
        int extraRolls = Mth.floor(bonus.value() * this.profile.luck());
        Map<Integer, Double> rolls = new HashMap<>();
        counts.forEach((count, chance) -> rolls.merge(Math.max(0, count + extraRolls), chance, Double::sum));
        if (rolls.keySet().stream().allMatch(count -> count == 0)) {
            return new LootProgram.Pool(0, Map.of(), List.of(), List.of());
        }
        return new LootProgram.Pool(gate, Map.copyOf(rolls),
                pool.entries.stream().map(entry -> entry(entry, depth + 1)).toList(), functions(pool.functions));
    }

    private LootProgram.Entry entry(LootPoolEntryContainer entry, int depth) {
        checkBudget(depth);
        double gate = all(entry.conditions);
        if (gate == 0) return new LootProgram.Entry(0, LootProgram.Expansion.LEAF, List.of(), List.of());
        Class<?> type = entry.getClass();
        if (type == EntryGroup.class || type == SequentialEntry.class || type == AlternativesEntry.class) {
            var group = (CompositeEntryBase) entry;
            var mode = type == EntryGroup.class ? LootProgram.Expansion.GROUP
                    : type == SequentialEntry.class ? LootProgram.Expansion.SEQUENCE : LootProgram.Expansion.ALTERNATIVES;
            return new LootProgram.Entry(gate, mode, group.children.stream().map(child -> entry(child, depth + 1)).toList(), List.of());
        }
        if (!(entry instanceof LootPoolSingletonContainer leaf)) throw unsupported(entry);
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
            var contents = ((NestedLootTable) leaf).contents;
            child = contents.map(key -> {
                if (this.visiting.contains(key.location())) return new LootProgram.Call(null, LootProgram.Table.EMPTY, false);
                namedTable(key.location(), depth + 1);
                return new LootProgram.Call(key.location(), null, false);
            }, inline -> new LootProgram.Call(null, table(inline, depth + 1), false));
        } else if (type != EmptyLootItem.class) {
            throw unsupported(entry);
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
        return functions.stream().map(this::function).filter(function -> function.gate() != 0).toList();
    }

    private LootProgram.Function function(LootItemFunction function) {
        double gate = function instanceof LootItemConditionalFunction conditional ? all(conditional.predicates) : 1;
        if (gate == 0) return new LootProgram.Function(0, List.of());
        Class<?> type = function.getClass();
        if (type == SetItemCountFunction.class) {
            var count = (SetItemCountFunction) function;
            boolean add = count.add;
            return new LootProgram.Function(gate, integers(count.value).entrySet().stream().map(entry ->
                    new LootProgram.Outcome(entry.getValue(), stack -> {
                        stack.setCount((add ? stack.getCount() : 0) + entry.getKey());
                        return stack;
                    })).toList());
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
            boolean canLocate = this.hasOrigin && this.level.registryAccess().registryOrThrow(Registries.STRUCTURE)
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

    private static LootProgram.Function transform(double gate, UnaryOperator<ItemStack> transform) {
        return new LootProgram.Function(gate, List.of(new LootProgram.Outcome(1, transform)));
    }

    double all(List<LootItemCondition> conditions) {
        double result = 1;
        for (LootItemCondition condition : conditions) {
            if (result == 0 || Double.isNaN(result)) return result;
            result *= condition(condition);
        }
        return result;
    }

    double condition(LootItemCondition condition) {
        ResourceLocation expected = Services.PLATFORM.lootSimulationTableCondition(condition);
        if (expected != null) return this.queriedTable == null ? UNKNOWN_GATE : expected.equals(this.queriedTable) ? 1 : 0;
        Class<?> type = condition.getClass();
        if (type == AllOfCondition.class) return all(((CompositeLootItemCondition) condition).terms);
        if (type == AnyOfCondition.class) {
            double result = 0;
            for (LootItemCondition term : ((CompositeLootItemCondition) condition).terms) {
                if (result == 1 || Double.isNaN(result)) return result;
                result = LootProbabilityMath.union(result, condition(term));
            }
            return result;
        }
        if (type == InvertedLootItemCondition.class) return 1 - condition(((InvertedLootItemCondition) condition).term());
        if (type == LootItemRandomChanceCondition.class && ((LootItemRandomChanceCondition) condition).chance() instanceof ConstantValue chance) {
            return LootProbabilityMath.floatChance(chance.value());
        }
        if (type == MatchTool.class) {
            return ((MatchTool) condition).predicate().map(filter -> filter.test(this.tool)).orElse(true) ? 1 : 0;
        }
        if (type == ToolEnchantmentCondition.class) {
            var enchantment = (ToolEnchantmentCondition) condition;
            int enchantmentLevel = this.tool.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY)
                    .getLevel(enchantment.enchantment());
            return enchantmentLevel < enchantment.minLevel() ? 0 : enchantment.chance()
                    .map(chance -> LootProbabilityMath.floatChance(chance.calculate(enchantmentLevel))).orElse(1.0);
        }
        var id = BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        if (SimulationScenarioPlanner.isScenarioControlled(id)) {
            Boolean result = this.profile.conditionOutcome(condition);
            if (result != null) return result ? 1 : 0;
        }
        return UNKNOWN_GATE;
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
