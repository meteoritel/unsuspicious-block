package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.SignatureExcludedComponents;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 同一资源代次的有序平台规则，目录来源和求值从同一份实例派生。 */
public final class LootRuleSet {
    private final List<LootModifierRule> rules;
    private final DynamicOps<JsonElement> ops;
    private final BitSet global = new BitSet();
    private final BitSet childCalls = new BitSet();
    private final Map<ResourceLocation, BitSet> exact = new HashMap<>();
    private final Map<String, BitSet> prefixes = new HashMap<>();
    private final Map<ResourceLocation, List<LootModifierRule>> relevant = new HashMap<>();
    private final Map<LootModifierRule, String> fingerprints = new HashMap<>();
    private final Map<LootItemCondition, Optional<ResourceLocation>> tableConditions = new IdentityHashMap<>();
    private final Map<LootItemCondition, Optional<Double>> configuration = new IdentityHashMap<>();
    private final Map<LootTable, List<String>> tableConfiguration = new IdentityHashMap<>();

    public LootRuleSet(List<LootModifierRule> rules, HolderLookup.Provider registries) {
        this.rules = List.copyOf(rules);
        this.ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        for (int index = 0; index < this.rules.size(); index++) {
            LootModifierRule rule = this.rules.get(index);
            if (rule.chance() == 0) continue;
            if (rule.child() != null) this.childCalls.set(index);
            Set<ResourceLocation> tables = restrictedTables(rule.conditions());
            if (tables != null) {
                for (ResourceLocation table : tables) {
                    if (rule.scope().includes(table)) this.exact.computeIfAbsent(table, ignored -> new BitSet()).set(index);
                }
            } else if (rule.scope().all()) {
                this.global.set(index);
            } else {
                for (ResourceLocation table : rule.scope().tables()) {
                    this.exact.computeIfAbsent(table, ignored -> new BitSet()).set(index);
                }
                if (!rule.scope().prefix().isEmpty()) {
                    this.prefixes.computeIfAbsent(rule.scope().prefix(), ignored -> new BitSet()).set(index);
                }
            }
        }
    }

    /** 按加载顺序返回仍可能改变当前根表的规则。仅在服务端线程读取。 */
    public List<LootModifierRule> forTable(ResourceLocation table) {
        return relevant.computeIfAbsent(table, id -> candidates(id).stream().mapToObj(rules::get)
                .filter(rule -> applies(rule, id)).toList());
    }

    private BitSet candidates(ResourceLocation table) {
        var result = (BitSet) global.clone();
        BitSet indexed = exact.get(table);
        if (indexed != null) result.or(indexed);
        prefixes.forEach((prefix, entries) -> {
            if (table.getPath().startsWith(prefix)) result.or(entries);
        });
        return result;
    }

    /** 已证明的表集合。null 表示需要从范围索引继续判断。 */
    private @Nullable Set<ResourceLocation> restrictedTables(List<LootItemCondition> conditions) {
        Set<ResourceLocation> intersection = null;
        for (LootItemCondition condition : conditions) {
            Set<ResourceLocation> current = restrictedTables(condition);
            if (current == null) continue;
            if (intersection == null) intersection = new HashSet<>(current);
            else intersection.retainAll(current);
        }
        return intersection;
    }

    private @Nullable Set<ResourceLocation> restrictedTables(LootItemCondition condition) {
        ResourceLocation id = tableCondition(condition).orElse(null);
        if (id != null) return Set.of(id);
        if (constantChance(condition) == Truth.FALSE) return Set.of();
        return switch (condition) {
            case AllOfCondition all -> restrictedTables(all.terms);
            case AnyOfCondition any -> {
                Set<ResourceLocation> union = new HashSet<>();
                for (LootItemCondition term : any.terms) {
                    Set<ResourceLocation> part = restrictedTables(term);
                    if (part == null) yield null;
                    union.addAll(part);
                }
                yield union;
            }
            default -> null;
        };
    }

    /** 量化规则变更，并把与本表无关的规则排除在缓存身份之外。 */
    public List<String> fingerprint(ResourceLocation table) {
        return forTable(table).stream().map(rule -> fingerprints.computeIfAbsent(rule, entry -> {
            var conditions = entry.conditions().stream().map(c -> ConditionIdentity.ofRaw(c, ops).key()).toList();
            List<String> config = new ArrayList<>();
            captureConditions(entry.conditions(), config);
            var items = entry.items().stream().map(stack -> ItemStack.CODEC.encodeStart(ops, stack).getOrThrow().toString()).toList();
            var scope = entry.scope();
            var required = scope.required().stream().map(Object::toString).sorted().toList();
            var absent = scope.absent().stream().map(Object::toString).sorted().toList();
            var test = entry.inputTest();
            String inputTest = test == null ? "" : inputTestKey(test);
            var removedItem = entry.removedItem() == null ? "" : BuiltInRegistries.ITEM.getKey(entry.removedItem());
            return entry.id() + "|" + entry.operation() + "|" + entry.chance() + "|" + entry.child()
                    + "|" + items + "|" + conditions + "|" + config + "|" + scope.requiresPlayer()
                    + "|" + required + "|" + absent + "|" + inputTest + "|" + removedItem;
        })).toList();
    }

    /** 冻结代次内求值与缓存共用的生效配置。 */
    public @Nullable Double configurationChance(LootItemCondition condition) {
        return configuration.computeIfAbsent(condition,
                key -> Optional.ofNullable(Services.PLATFORM.lootConfigurationChance(key))).orElse(null);
    }

    /** 返回本表及内联表用到的配置值，具名子表由调用者沿图处理。 */
    public List<String> configurationFingerprint(LootTable table) {
        List<String> found = tableConfiguration.get(table);
        if (found != null) return found;
        List<String> values = new ArrayList<>();
        captureFunctions(table.functions, values);
        table.pools.forEach(pool -> {
            captureConditions(pool.conditions, values);
            captureFunctions(pool.functions, values);
            pool.entries.forEach(entry -> captureEntry(entry, values));
        });
        List<String> frozen = List.copyOf(values);
        tableConfiguration.put(table, frozen);
        return frozen;
    }

    /** 已发布目录使用的生效配置是否变化。定期从服务端读取，后台只消费快照。 */
    public boolean configurationChanged() {
        return configuration.entrySet().stream().anyMatch(entry -> entry.getValue().isPresent()
                && !entry.getValue().equals(Optional.ofNullable(Services.PLATFORM.lootConfigurationChance(entry.getKey()))));
    }

    private void captureEntry(LootPoolEntryContainer entry, List<String> values) {
        captureConditions(entry.conditions, values);
        if (entry instanceof CompositeEntryBase composite) composite.children.forEach(child -> captureEntry(child, values));
        if (entry instanceof LootPoolSingletonContainer leaf) captureFunctions(leaf.functions, values);
        if (entry instanceof NestedLootTable nested) nested.contents.right()
                .ifPresent(table -> values.addAll(configurationFingerprint(table)));
    }

    private void captureFunctions(List<LootItemFunction> functions, List<String> values) {
        for (var function : functions) if (function instanceof LootItemConditionalFunction conditional)
            captureConditions(conditional.predicates, values);
    }

    private void captureConditions(List<LootItemCondition> conditions, List<String> values) {
        for (var condition : conditions) {
            switch (condition) {
                case AllOfCondition all -> captureConditions(all.terms, values);
                case AnyOfCondition any -> captureConditions(any.terms, values);
                case InvertedLootItemCondition inverted -> captureConditions(List.of(inverted.term()), values);
                default -> {
                    Double chance = configurationChance(condition);
                    if (chance != null) values.add(Double.toHexString(chance));
                }
            }
        }
    }

    /** 生效平台规则中的直接物品路径。 */
    public List<DeclaredLootInjection> items(ResourceLocation table, SignatureExcludedComponents exclusions) {
        List<DeclaredLootInjection> result = new ArrayList<>();
        for (LootModifierRule rule : forTable(table)) {
            if (rule.items().isEmpty()) continue;
            List<LootConditionInfo> conditions = new ArrayList<>(describe(rule));
            if (rule.operation() == LootModifierRule.Operation.CONDITIONAL_APPEND
                    || rule.operation() == LootModifierRule.Operation.CONDITIONAL_REPLACE
                    || rule.operation() == LootModifierRule.Operation.UNKNOWN_APPEND) {
                conditions.add(new LootConditionInfo(rule.id(),
                        Component.translatable("screen.unsuspiciousblock.archaeology_journal.condition.world_fact"),
                        null, ConditionTree.Kind.LEAF, List.of(), List.of(), Map.of("modifier", rule.id().toString()),
                        null, new ConditionIdentity("modifier:" + rule.id(), true),
                        new ConditionSemantics.Unknown("world_fact")));
            }
            float declaredChance = rule.operation() == LootModifierRule.Operation.UNKNOWN_APPEND ? 1 : (float) rule.chance();
            for (var stack : rule.items()) {
                result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions),
                        rule.id().getNamespace(), mode(rule), declaredChance, conditions));
            }
        }
        return List.copyOf(result);
    }

    /** 由每个实际调用位点产生具名子表边。 */
    public List<InjectionEdge> edges(Set<ResourceLocation> tables) {
        if (this.childCalls.isEmpty()) return List.of();
        List<InjectionEdge> result = new ArrayList<>();
        Map<LootModifierRule, List<LootConditionInfo>> gates = new IdentityHashMap<>();
        for (ResourceLocation table : tables) {
            BitSet tableCalls = candidates(table);
            tableCalls.and(this.childCalls);
            for (int index = tableCalls.nextSetBit(0); index >= 0; index = tableCalls.nextSetBit(index + 1)) {
                LootModifierRule rule = this.rules.get(index);
                if (!table.equals(rule.child()) && tables.contains(rule.child()) && applies(rule, table)) {
                    var conditions = gates.computeIfAbsent(rule, entry -> {
                        List<LootConditionInfo> gate = new ArrayList<>(describe(entry));
                        if (entry.chance() < 1) gate.addAll(LootConditionHandlers.analyzeAll(List.of(
                                LootItemRandomChanceCondition.randomChance((float) entry.chance()).build()), ops));
                        return List.copyOf(gate);
                    });
                    result.add(new InjectionEdge(table, rule.child(), rule.id(), mode(rule), conditions));
                }
            }
        }
        return List.copyOf(result);
    }

    private List<LootConditionInfo> describe(LootModifierRule rule) {
        var declared = LootConditionHandlers.analyzeAll(rule.conditions().stream()
                .filter(condition -> tableCondition(condition).isEmpty()).toList(), ops);
        var test = rule.inputTest();
        if (test == null) return declared;
        String prefix = "screen.unsuspiciousblock.archaeology_journal.condition.previous_drops.";
        Component label;
        if (test.item() == null) label = Component.translatable(prefix + (test.present() ? "nonempty" : "empty"));
        else label = Component.translatable(prefix + (test.present() ? "contains" : "excludes"), test.item().getDescription());
        String identity = rule.id() + ":" + inputTestKey(test);
        List<LootConditionInfo> result = new ArrayList<>(declared);
        result.add(new LootConditionInfo(rule.id(), label, null, ConditionTree.Kind.LEAF, List.of(), List.of(),
                Map.of(), null, new ConditionIdentity("previous_drops:" + identity, true),
                new ConditionSemantics.Unknown("previous_drops")));
        return List.copyOf(result);
    }

    private static String inputTestKey(LootModifierRule.InputTest test) {
        return test.present() + ":" + (test.item() == null ? "list_length" : BuiltInRegistries.ITEM.getKey(test.item()));
    }

    private static String mode(LootModifierRule rule) {
        return switch (rule.operation()) {
            case REPLACE, REPLACE_NONEMPTY_RAW_TABLE, CONDITIONAL_REPLACE -> "replace";
            default -> "append";
        };
    }

    private boolean applies(LootModifierRule rule, ResourceLocation id) {
        return rule.chance() > 0 && rule.scope().includes(id)
                && rule.conditions().stream().noneMatch(condition -> truth(condition, id) == Truth.FALSE);
    }

    private Optional<ResourceLocation> tableCondition(LootItemCondition condition) {
        return tableConditions.computeIfAbsent(condition,
                key -> Optional.ofNullable(Services.PLATFORM.lootSimulationTableCondition(key)));
    }

    private Truth truth(LootItemCondition condition, ResourceLocation id) {
        ResourceLocation expected = tableCondition(condition).orElse(null);
        if (expected != null) return expected.equals(id) ? Truth.TRUE : Truth.FALSE;
        return switch (condition) {
            case AllOfCondition all -> terms(all.terms, id, Truth.TRUE, Truth.FALSE);
            case AnyOfCondition any -> terms(any.terms, id, Truth.FALSE, Truth.TRUE);
            case InvertedLootItemCondition inverted -> switch (truth(inverted.term(), id)) {
                case TRUE -> Truth.FALSE;
                case FALSE -> Truth.TRUE;
                case UNKNOWN -> Truth.UNKNOWN;
            };
            default -> constantChance(condition);
        };
    }

    private static Truth constantChance(LootItemCondition condition) {
        if (condition instanceof LootItemRandomChanceCondition(var value) && value instanceof ConstantValue(float threshold)) {
            if (threshold <= 0) return Truth.FALSE;
            if (threshold >= 1) return Truth.TRUE;
        }
        return Truth.UNKNOWN;
    }

    private Truth terms(List<LootItemCondition> terms, ResourceLocation id, Truth identity, Truth terminal) {
        Truth result = identity;
        for (var term : terms) {
            Truth value = truth(term, id);
            if (value == terminal) return terminal;
            if (value == Truth.UNKNOWN) result = value;
        }
        return result;
    }

    private enum Truth { TRUE, FALSE, UNKNOWN }
}
