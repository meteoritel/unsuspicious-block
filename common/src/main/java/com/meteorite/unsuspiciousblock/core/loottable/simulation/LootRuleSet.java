package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableIds;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TablePrefix;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTest;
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
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.CompositeEntryBase;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.LootPoolSingletonContainer;
import net.minecraft.world.level.storage.loot.entries.NestedLootTable;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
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
import java.util.stream.Stream;

/** 同一资源代次的有序平台规则，目录来源和求值从同一份实例派生。 */
public final class LootRuleSet {
    private final List<LootModifierRule> rules;
    private final DynamicOps<JsonElement> ops;
    private final BitSet global = new BitSet();
    private final BitSet childCalls = new BitSet();
    private final Map<ResourceLocation, BitSet> exact = new HashMap<>();
    private final Map<String, BitSet> prefixes = new HashMap<>();
    private final Map<ResourceLocation, List<IndexedRule>> relevant = new HashMap<>();
    private final Map<LootModifierRule, String> fingerprints = new HashMap<>();
    private final Map<LootItemCondition, Optional<ResourceLocation>> tableConditions = new IdentityHashMap<>();
    private final Map<LootItemCondition, Optional<Double>> configuration = new IdentityHashMap<>();
    private final Map<LootTable, List<String>> tableConfiguration = new IdentityHashMap<>();

    public LootRuleSet(List<LootModifierRule> rules, HolderLookup.Provider registries) {
        this.rules = List.copyOf(rules);
        this.ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        for (int index = 0; index < this.rules.size(); index++) {
            LootModifierRule rule = this.rules.get(index);
            if (rule.paths().stream().noneMatch(path -> path.chance() > 0)) continue;
            if (rule.paths().stream().anyMatch(path -> path.child() != null)) this.childCalls.set(index);
            Set<ResourceLocation> tables = restrictedTables(rule.conditions());
            if (tables != null) {
                for (ResourceLocation table : tables) {
                    if (rule.scope().includes(table)) this.exact.computeIfAbsent(table, ignored -> new BitSet()).set(index);
                }
            } else if (indexPathTargets(rule.paths(), index)) {
                continue;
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
        return indexedForTable(table).stream().map(IndexedRule::rule).toList();
    }

    List<IndexedRule> indexedForTable(ResourceLocation table) {
        return relevant.computeIfAbsent(table, id -> candidates(id).stream().mapToObj(this::indexed)
                .filter(entry -> applies(entry.rule(), id)).toList());
    }

    private IndexedRule indexed(int position) {
        return new IndexedRule(position, rules.get(position));
    }

    record IndexedRule(int position, LootModifierRule rule) {
        LootCallSite call(ResourceLocation source, int pathIndex) {
            LootModifierRule.Path path = rule.paths().get(pathIndex);
            LootCallSite.Kind kind = switch (path.operation()) {
                case APPEND_SPLIT_TABLE -> LootCallSite.Kind.MODIFIER_SPLIT_RAW;
                case APPEND_FRESH_RAW_TABLE -> LootCallSite.Kind.MODIFIER_FRESH_RAW;
                default -> LootCallSite.Kind.MODIFIER_RAW;
            };
            return new LootCallSite(source, path.child(), "/modifiers/" + position + "/" + pathIndex, kind);
        }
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

    private boolean indexPathTargets(List<LootModifierRule.Path> paths, int index) {
        List<TableTarget> targets = new ArrayList<>();
        for (var path : paths) {
            if (path.chance() == 0) continue;
            Set<ResourceLocation> ids = restrictedTables(path.conditions());
            if (ids != null) {
                targets.add(new TableIds(ids));
                continue;
            }
            TableTarget target = null;
            for (var test : path.tables()) {
                if (!test.matches()) continue;
                target = test.target();
                if (target instanceof TableIds) break;
            }
            if (target == null) return false;
            targets.add(target);
        }
        for (var target : targets) {
            switch (target) {
                case TableIds ids -> ids.ids().forEach(id -> this.exact.computeIfAbsent(id, ignored -> new BitSet()).set(index));
                case TablePrefix prefix -> this.prefixes.computeIfAbsent(prefix.prefix(), ignored -> new BitSet()).set(index);
            }
        }
        return true;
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
            var scope = entry.scope();
            var required = scope.required().stream().map(Object::toString).sorted().toList();
            var absent = scope.absent().stream().map(Object::toString).sorted().toList();
            List<String> paths = new ArrayList<>();
            for (var path : entry.paths()) {
                var items = path.items().stream().map(stack -> ItemStack.CODEC.encodeStart(ops, stack).getOrThrow().toString()).toList();
                var gates = path.conditions().stream().map(c -> ConditionIdentity.ofRaw(c, ops).key()).toList();
                captureConditions(path.conditions(), config);
                var tests = path.tests().stream().map(LootRuleSet::inputTestKey).toList();
                var parameters = path.parameters().stream().map(LootRuleSet::parameterTestKey).toList();
                var tables = path.tables().stream().map(LootRuleSet::tableTestKey).toList();
                var removed = path.removedItem() == null ? "" : BuiltInRegistries.ITEM.getKey(path.removedItem());
                paths.add(path.operation() + "|" + path.chance() + "|" + path.child() + "|"
                        + items + "|" + gates + "|" + tests + "|" + parameters + "|" + tables + "|" + removed);
            }
            return entry.id() + "|" + conditions + "|" + config + "|" + scope.requiresPlayer()
                    + "|" + required + "|" + absent + "|" + paths;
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
            for (var path : rule.paths()) {
                if (!applies(path, table) || path.items().isEmpty()) continue;
                List<LootConditionInfo> conditions = new ArrayList<>(describe(rule, path));
                if (path.operation() == LootModifierRule.Operation.CONDITIONAL_APPEND
                        || path.operation() == LootModifierRule.Operation.CONDITIONAL_REPLACE
                        || path.operation() == LootModifierRule.Operation.UNKNOWN_APPEND) {
                    conditions.add(new LootConditionInfo(rule.id(),
                            Component.translatable("screen.unsuspiciousblock.archaeology_journal.condition.world_fact"),
                            null, ConditionTree.Kind.LEAF, List.of(), List.of(), Map.of("modifier", rule.id().toString()),
                            null, new ConditionIdentity("modifier:" + rule.id(), true),
                            new ConditionSemantics.Unknown("world_fact")));
                }
                float declaredChance = path.operation() == LootModifierRule.Operation.UNKNOWN_APPEND ? 1 : (float) path.chance();
                for (var stack : path.items()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions),
                            rule.id().getNamespace(), mode(path), declaredChance, conditions));
                }
            }
        }
        return List.copyOf(result);
    }

    /** 由每个实际调用位点产生具名子表边。 */
    public List<InjectionEdge> edges(Set<ResourceLocation> tables) {
        if (this.childCalls.isEmpty()) return List.of();
        List<InjectionEdge> result = new ArrayList<>();
        Map<LootModifierRule.Path, List<LootConditionInfo>> gates = new IdentityHashMap<>();
        for (ResourceLocation table : tables) {
            BitSet tableCalls = candidates(table);
            tableCalls.and(this.childCalls);
            for (int index = tableCalls.nextSetBit(0); index >= 0; index = tableCalls.nextSetBit(index + 1)) {
                IndexedRule indexed = indexed(index);
                LootModifierRule rule = indexed.rule();
                if (!applies(rule, table)) continue;
                for (int pathIndex = 0; pathIndex < rule.paths().size(); pathIndex++) {
                    var path = rule.paths().get(pathIndex);
                    if (path.child() == null || !applies(path, table)) continue;
                    var conditions = gates.computeIfAbsent(path, entry -> {
                        List<LootConditionInfo> gate = new ArrayList<>(describe(rule, entry));
                        if (entry.chance() < 1 && entry.operation() != Operation.CONDITIONAL_APPEND
                                && entry.operation() != Operation.CONDITIONAL_REPLACE
                                && entry.operation() != Operation.UNKNOWN_APPEND) {
                            gate.addAll(LootConditionHandlers.analyzeAll(List.of(
                                    LootItemRandomChanceCondition.randomChance((float) entry.chance()).build()), ops));
                        }
                        return List.copyOf(gate);
                    });
                    result.add(new InjectionEdge(indexed.call(table, pathIndex), rule.id(), mode(path), conditions));
                }
            }
        }
        return List.copyOf(result);
    }

    private List<LootConditionInfo> describe(LootModifierRule rule, LootModifierRule.Path path) {
        var declared = LootConditionHandlers.analyzeAll(Stream.concat(rule.conditions().stream(), path.conditions().stream())
                .filter(condition -> tableCondition(condition).isEmpty()).toList(), ops);
        if (path.tests().isEmpty() && path.parameters().isEmpty()) return declared;
        String prefix = "screen.unsuspiciousblock.archaeology_journal.condition.previous_drops.";
        List<LootConditionInfo> result = new ArrayList<>(declared);
        for (var test : path.tests()) {
            Component label = test.item() == null
                    ? Component.translatable(prefix + (test.present() ? "nonempty" : "empty"))
                    : Component.translatable(prefix + (test.present() ? "contains" : "excludes"), test.item().getDescription());
            String identity = rule.id() + ":" + inputTestKey(test);
            result.add(new LootConditionInfo(rule.id(), label, null, ConditionTree.Kind.LEAF, List.of(), List.of(),
                    Map.of(), null, new ConditionIdentity("previous_drops:" + identity, true),
                    new ConditionSemantics.Unknown("previous_drops")));
        }
        if (!path.parameters().isEmpty()) {
            boolean requiresPlayer = false;
            boolean hasOpaqueContextConstraint = false;
            for (var test : path.parameters()) {
                Constants.LOG.debug("{} 修改器 {} 上下文参数条件: param={}, type={}, matches={}",
                        Constants.LOG_TAG, rule.id(), test.parameter().getName(),
                        test.type() == null ? "any" : test.type().getName(), test.matches());
                if (isPlayerContextCheck(test)) {
                    requiresPlayer = true;
                } else {
                    hasOpaqueContextConstraint = true;
                }
            }
            if (requiresPlayer) {
                result.add(new LootConditionInfo(rule.id(),
                        Component.translatable("screen.unsuspiciousblock.archaeology_journal.condition.mod_requires_player"),
                        null, ConditionTree.Kind.LEAF, List.of(), List.of(), Map.of(), null,
                        new ConditionIdentity("context_parameter:player:" + rule.id(), true),
                        new ConditionSemantics.Unknown("context_parameter")));
            }
            if (hasOpaqueContextConstraint) {
                // 仅保留面向玩家的抽象提示，同时维持 Unknown 语义防止推荐求解器误判；底层参数名与 Java 类型只记日志
                result.add(new LootConditionInfo(rule.id(),
                        Component.translatable("screen.unsuspiciousblock.archaeology_journal.condition.mod_special_context"),
                        null, ConditionTree.Kind.LEAF, List.of(), List.of(), Map.of(), null,
                        new ConditionIdentity("context_parameter:special:" + rule.id(), true),
                        new ConditionSemantics.Unknown("context_parameter")));
            }
        }
        return List.copyOf(result);
    }

    private static boolean isPlayerContextCheck(LootModifierRule.ParameterTest test) {
        if (!test.matches()) {
            return false;
        }
        if (test.parameter() == LootContextParams.LAST_DAMAGE_PLAYER) {
            return true;
        }
        return test.type() != null && Player.class.isAssignableFrom(test.type());
    }

    private static String inputTestKey(LootModifierRule.InputTest test) {
        return test.present() + ":" + (test.item() == null ? "list_length" : BuiltInRegistries.ITEM.getKey(test.item()));
    }

    private static String parameterTestKey(LootModifierRule.ParameterTest test) {
        return test.matches() + ":" + test.parameter().getName() + (test.type() == null ? "" : ":" + test.type().getName());
    }

    private static String tableTestKey(TableTest test) {
        return test.matches() + ":" + switch (test.target()) {
            case TableIds ids -> "ids:" + ids.ids().stream().sorted().toList();
            case TablePrefix prefix -> "prefix:" + prefix.prefix();
        };
    }

    private static String mode(LootModifierRule.Path path) {
        return switch (path.operation()) {
            case REPLACE, REPLACE_NONEMPTY_RAW_TABLE, CONDITIONAL_REPLACE -> "replace";
            default -> "append";
        };
    }

    private boolean applies(LootModifierRule rule, ResourceLocation id) {
        return rule.scope().includes(id)
                && rule.conditions().stream().noneMatch(condition -> truth(condition, id) == Truth.FALSE)
                && rule.paths().stream().anyMatch(path -> applies(path, id));
    }

    private boolean applies(LootModifierRule.Path path, ResourceLocation id) {
        return path.chance() > 0 && path.tables().stream().allMatch(test -> test.passes(id))
                && path.conditions().stream().noneMatch(condition -> truth(condition, id) == Truth.FALSE);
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
