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
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 同一资源代次的有序平台规则，目录来源和求值从同一份实例派生。 */
public final class LootRuleSet {
    private final List<LootModifierRule> rules;
    private final DynamicOps<JsonElement> ops;
    private final Map<ResourceLocation, List<LootModifierRule>> relevant = new HashMap<>();
    private final Map<LootModifierRule, String> fingerprints = new HashMap<>();
    private final Map<LootItemCondition, Optional<ResourceLocation>> tableConditions = new IdentityHashMap<>();
    private final Map<LootItemCondition, Optional<Double>> configuration = new IdentityHashMap<>();
    private final Map<LootTable, List<String>> tableConfiguration = new IdentityHashMap<>();

    public LootRuleSet(List<LootModifierRule> rules, HolderLookup.Provider registries) {
        this.rules = List.copyOf(rules);
        this.ops = RegistryOps.create(JsonOps.INSTANCE, registries);
    }

    /** 按加载顺序返回仍可能改变当前根表的规则。仅在服务端线程读取。 */
    public List<LootModifierRule> forTable(ResourceLocation table) {
        return relevant.computeIfAbsent(table, id -> rules.stream().filter(rule -> applies(rule, id)).toList());
    }

    /** 量化规则变更，并把与本表无关的规则排除在缓存身份之外。 */
    public List<String> fingerprint(ResourceLocation table) {
        return forTable(table).stream().map(rule -> fingerprints.computeIfAbsent(rule, entry -> {
            var conditions = entry.conditions().stream().map(c -> ConditionIdentity.ofRaw(c, ops).key()).toList();
            List<String> config = new ArrayList<>();
            captureConditions(entry.conditions(), config);
            var items = entry.items().stream().map(stack -> ItemStack.CODEC.encodeStart(ops, stack).getOrThrow().toString()).toList();
            return entry.id() + "|" + entry.operation() + "|" + entry.chance() + "|" + entry.child()
                    + "|" + items + "|" + conditions + "|" + config;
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
                && !entry.getValue().get().equals(Services.PLATFORM.lootConfigurationChance(entry.getKey())));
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
        List<InjectionEdge> result = new ArrayList<>();
        for (LootModifierRule rule : this.rules) {
            if (rule.child() == null || !tables.contains(rule.child())) continue;
            List<LootConditionInfo> conditions = new ArrayList<>(describe(rule));
            if (rule.chance() < 1) conditions.addAll(LootConditionHandlers.analyzeAll(List.of(
                    LootItemRandomChanceCondition.randomChance((float) rule.chance()).build()), ops));
            for (ResourceLocation table : tables) {
                if (!table.equals(rule.child()) && applies(rule, table)) {
                    result.add(new InjectionEdge(table, rule.child(), rule.id(), mode(rule), conditions));
                }
            }
        }
        return List.copyOf(result);
    }

    private List<LootConditionInfo> describe(LootModifierRule rule) {
        return LootConditionHandlers.analyzeAll(rule.conditions().stream()
                .filter(condition -> tableCondition(condition).isEmpty()).toList(), ops);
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
        var expected = tableCondition(condition);
        if (expected.isPresent()) return expected.get().equals(id) ? Truth.TRUE : Truth.FALSE;
        return switch (condition) {
            case AllOfCondition all -> terms(all.terms, id, Truth.TRUE, Truth.FALSE);
            case AnyOfCondition any -> terms(any.terms, id, Truth.FALSE, Truth.TRUE);
            case InvertedLootItemCondition inverted -> switch (truth(inverted.term(), id)) {
                case TRUE -> Truth.FALSE;
                case FALSE -> Truth.TRUE;
                case UNKNOWN -> Truth.UNKNOWN;
            };
            default -> Truth.UNKNOWN;
        };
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
