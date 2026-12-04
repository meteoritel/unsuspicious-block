package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice.Impact;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.DeclaredPath;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableIds;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TablePrefix;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.TableTarget;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.InputTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Partition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Path;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.WeightedDraw;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 同一资源代次的有序平台规则，目录来源和求值从同一份实例派生。 */
public final class LootRuleSet {
    private static final String NOTICE_TEXT = "screen.unsuspiciousblock.archaeology_journal.simulation.modifiers.";
    private static final int MAX_NOTICE_DEPTH = 12;
    private static final int MAX_NOTICE_WEIGHT = 4096;
    private static final long DOUBLE_RANDOM_STEPS = 1L << 53;
    private final Map<String, Component> sourceLabels = new HashMap<>();
    private final List<LootModifierRule> rules;
    private final DynamicOps<JsonElement> ops;
    private final LootConditionDescriptions descriptions;
    private final LootTableSourceSnapshot sources;
    private final BitSet global = new BitSet();
    private final BitSet childCalls = new BitSet();
    private final Map<ResourceLocation, BitSet> exact = new HashMap<>();
    private final Map<String, BitSet> prefixes = new HashMap<>();
    private final Map<ResourceLocation, List<LootModifierRule>> relevant = new HashMap<>();
    private final Map<LootModifierRule.Path, Fingerprint> pathFingerprints = new IdentityHashMap<>();
    private final Map<Path, Fingerprint> weightedPathFingerprints = new IdentityHashMap<>();
    private final Map<LootItemCondition, Optional<ResourceLocation>> tableConditions = Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<LootItemCondition, Optional<Double>> configuration = Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<LootItemCondition, ConditionSemantics> conditionSemantics = new IdentityHashMap<>();
    private final Map<LootTable, List<String>> tableConfiguration = new IdentityHashMap<>();

    public LootRuleSet(List<LootModifierRule> rules, HolderLookup.Provider registries, LootConditionDescriptions descriptions,
                       LootTableSourceSnapshot sources) {
        this.descriptions = descriptions;
        this.sources = sources;
        this.rules = List.copyOf(rules);
        this.ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        for (int index = 0; index < this.rules.size(); index++) {
            LootModifierRule rule = this.rules.get(index);
            if (rule.paths().stream().noneMatch(path -> path.chance() > 0)) continue;
            if (rule.paths().stream().anyMatch(path -> !path.draws().isEmpty())) this.childCalls.set(index);
            Set<ResourceLocation> tables = restrictedTables(rule.conditions());
            if (tables != null) {
                for (ResourceLocation table : tables) {
                    this.exact.computeIfAbsent(table, ignored -> new BitSet()).set(index);
                }
            } else if (!indexPathTargets(rule.paths(), index)) {
                this.global.set(index);
            }
        }
    }

    /** 按加载顺序返回仍可能改变当前根表的规则。仅在服务端线程读取。 */
    public List<LootModifierRule> forTable(ResourceLocation table) {
        return relevant.computeIfAbsent(table, id -> candidates(id).stream().mapToObj(rules::get)
                .filter(rule -> applies(rule, id)).toList());
    }

    /** 返回独立执行的外部规则和常驻规则的条件，按实际命中路径归属。 */
    Map<String, List<LootConditionInfo>> scenarioConditions(ResourceLocation table) {
        Map<String, List<LootConditionInfo>> sources = new LinkedHashMap<>();
        for (LootModifierRule rule : forTable(table)) {
            String source = CatalogTopology.modifierSource(rule.id().getNamespace());
            var conditions = sources.computeIfAbsent(source == null ? ConditionOption.TABLE : source,
                    ignored -> new ArrayList<>());
            var weightedConditions = new LinkedHashSet<LootItemCondition>();
            for (var path : matchingPaths(rule, table)) {
                conditions.addAll(describe(table, rule, path));
                path.weightedDraws().stream().flatMap(draw -> draw.choices().stream())
                        .filter(choice -> choice.conditions().stream().noneMatch(condition -> truth(condition, table) == Truth.FALSE))
                        .forEach(choice -> weightedConditions.addAll(choice.conditions()));
            }
            // 加权候选即使没有独立的物品获取路径，也会影响同一次抽取的总权重。
            conditions.addAll(LootConditionHandlers.analyzeAll(List.copyOf(weightedConditions), ops, descriptions));
        }
        return sources;
    }

    /** 取得签发来源的本地化显示名。 */
    Component scenarioSourceName(String namespace) {
        return sourceLabels.computeIfAbsent(namespace, LootRuleSet::sourceLabel);
    }

    List<LootModifierRule.Path> matchingPaths(LootModifierRule rule, ResourceLocation table) {
        return rule.paths().stream().filter(path -> applies(path, table)).toList();
    }

    static LootCallSite call(ResourceLocation source, ResourceLocation modifier, int pathIndex,
                             LootModifierRule.Path path, int drawIndex) {
        var draw = path.draws().get(drawIndex);
        String pointer = modifier.toString().replace("/", "~1");
        String prefix = "/modifiers/" + pointer + "/" + pathIndex;
        String location = path.draws().size() == 1 ? prefix : prefix + "/" + drawIndex;
        return new LootCallSite(source, draw.table(), location, draw.kind());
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

    private record Fingerprint(String value, List<LootItemCondition> dependencies) {
    }

    /** 按执行顺序读取当前表的规则指纹，并提供这些规则引用的原始条件。 */
    public List<String> fingerprint(ResourceLocation table, Consumer<LootItemCondition> dependencies) {
        var result = new ArrayList<String>();
        for (var rule : forTable(table)) {
            var matches = matchingPaths(rule, table);
            boolean weighted = matches.stream().anyMatch(LootRuleSet::independentWeightedPath)
                    && matches.stream().allMatch(path -> path.draws().isEmpty());
            var scope = weighted ? new Fingerprint(ruleHeader(rule), rule.conditions())
                    : ruleFingerprint(rule, table);
            scope.dependencies().forEach(dependencies);
            String paths = fingerprintPaths(rule, matches, dependencies, weighted);
            var candidates = new ArrayList<String>();
            for (var candidate : rule.candidates()) {
                if (!candidate.tables().contains(table)) continue;
                candidate.conditions().forEach(dependencies);
                candidates.add(candidate.items() + "|" + candidate.countsForCompletion() + "|"
                        + conditionKeys(candidate.conditions()));
            }
            result.add(scope.value() + "|" + paths + "|" + candidates);
        }
        return result;
    }

    private static boolean independentWeightedPath(Path path) {
        return path.operation() == Operation.APPEND && path.tests().isEmpty() && path.draws().isEmpty()
                && path.items().isEmpty() && path.identityItems().isEmpty() && path.indexedDraws().isEmpty()
                && path.possibleItems().isEmpty() && !path.weightedDraws().isEmpty()
                && path.weightedDraws().stream().allMatch(LootRuleSet::completeDoubleDraw);
    }

    private static boolean completeDoubleDraw(WeightedDraw draw) {
        if (draw.rankCount() != DOUBLE_RANDOM_STEPS) return false;
        long ranks = 0;
        for (var choice : draw.choices()) {
            if (!choice.conditions().isEmpty() || choice.weight() <= 0 || choice.weight() > draw.rankCount()
                    || choice.weight() != (long) choice.weight()) return false;
            ranks += (long) choice.weight();
            if (ranks > draw.rankCount()) return false;
        }
        return ranks == draw.rankCount();
    }

    private String fingerprintPaths(LootModifierRule rule, List<Path> paths, Consumer<LootItemCondition> dependencies,
                                    boolean weighted) {
        var keys = new ArrayList<String>(paths.size());
        for (Path path : paths) {
            boolean normalized = weighted && independentWeightedPath(path);
            var fingerprints = normalized ? weightedPathFingerprints : pathFingerprints;
            var fingerprint = fingerprints.computeIfAbsent(path, key -> pathFingerprint(key, normalized));
            fingerprint.dependencies().forEach(dependencies);
            keys.add(fingerprint.value());
        }
        if (!weighted) return keys.toString();

        // 这些路径只追加独立单选的产物。保留影响求值的互斥关系及重叠路径的先后顺序。
        var relations = new ArrayList<String>();
        for (int first = 0; first < paths.size(); first++) {
            for (int second = first + 1; second < paths.size(); second++) {
                if (!disjoint(rule.partition(), paths.get(first), paths.get(second))) {
                    relations.add("overlap:" + keys.get(first) + "|" + keys.get(second));
                }
            }
        }
        return keys.stream().sorted().toList() + "|" + relations.stream().sorted().toList();
    }

    boolean disjoint(Partition partition, Path left, Path right) {
        if (partition.disjoint(left, right)) return true;
        if (left.tests().stream().anyMatch(test -> right.tests().contains(new InputTest(test.item(), !test.present())))) {
            return true;
        }
        var empty = new InputTest(null, false);
        if (left.tests().stream().anyMatch(InputTest::present) && right.tests().contains(empty)
                || right.tests().stream().anyMatch(InputTest::present) && left.tests().contains(empty)) return true;
        if (left.parameters().stream().anyMatch(test -> right.parameters().contains(
                new ParameterTest(test.parameter(), test.type(), !test.matches())))) return true;
        return left.conditions().stream().anyMatch(a -> right.conditions().stream().anyMatch(b -> oppositeWorldConditions(a, b)));
    }

    private boolean oppositeWorldConditions(LootItemCondition left, LootItemCondition right) {
        boolean inverted = left instanceof InvertedLootItemCondition;
        if (inverted == (right instanceof InvertedLootItemCondition)) return false;
        LootItemCondition a = left instanceof InvertedLootItemCondition(var term) ? term : left;
        LootItemCondition b = right instanceof InvertedLootItemCondition(var term) ? term : right;
        if (!SimulationScenarioPlanner.isScenarioControlled(BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(a.getType()))) {
            return false;
        }
        var identity = sources.conditionIdentity(a);
        return identity.semantic() && identity.equals(sources.conditionIdentity(b));
    }

    private String ruleHeader(LootModifierRule entry) {
        List<String> config = new ArrayList<>();
        captureConditions(entry.conditions(), config);
        return entry.id() + "|" + conditionKeys(entry.conditions()) + "|" + config + "|" + entry.partition().covered();
    }

    private Fingerprint ruleFingerprint(LootModifierRule entry, ResourceLocation table) {
        var dependencies = new ArrayList<>(entry.conditions());
        var partition = entry.partition();
        var digest = LootTableSourceSnapshot.newDigest();
        for (var terminal : partition.terminals()) {
            if (terminal.tables().stream().anyMatch(test -> !test.passes(table))) continue;
            dependencies.addAll(terminal.conditions());
            LootTableSourceSnapshot.updateDigest(digest, List.of(
                terminal.tests().stream().map(LootRuleSet::inputTestKey).toList(),
                terminal.parameters().stream().map(LootRuleSet::parameterTestKey).toList(),
                conditionKeys(terminal.conditions()),
                terminal.random(), terminal.unchanged(), terminal.incomplete()).toString());
        }
        return new Fingerprint(ruleHeader(entry) + "|" + HexFormat.of().formatHex(digest.digest()), List.copyOf(dependencies));
    }

    private Fingerprint pathFingerprint(Path path, boolean normalized) {
        var dependencies = new ArrayList<>(path.conditions());
        var items = path.items().stream().map(this::itemFingerprint).toList();
        var gates = conditionKeys(path.conditions());
        List<String> config = new ArrayList<>();
        captureConditions(path.conditions(), config);
        var tests = path.tests().stream().map(LootRuleSet::inputTestKey).toList();
        var parameters = path.parameters().stream().map(LootRuleSet::parameterTestKey).toList();
        var removed = path.removedItem() == null ? "" : BuiltInRegistries.ITEM.getKey(path.removedItem());
        var notes = path.notes().conditions().stream().map(info -> ConditionIdentity.fingerprint(info)
                + "|" + new TreeMap<>(info.metadata())).toList();
        var weighted = new ArrayList<List<Object>>();
        for (var draw : path.weightedDraws()) {
            var choices = new ArrayList<String>();
            for (var choice : draw.choices()) {
                dependencies.addAll(choice.conditions());
                // 完整 nextDouble 单选的端点舍入受候选位置影响，按求值器使用的精度比较每个产物的概率。
                String weight = normalized
                        ? Long.toString(Math.max(1, Math.round(choice.weight() / draw.rankCount() / LootProbabilityMath.EPSILON)))
                        : Double.toHexString(choice.weight());
                choices.add(List.of(weight, choice.identityItems().stream().sorted().toList(),
                        choice.items().stream().map(this::itemFingerprint).toList(), conditionKeys(choice.conditions())).toString());
            }
            if (normalized) choices.sort(String::compareTo);
            weighted.add(List.of(draw.rankCount(), choices));
        }
        String value = path.operation() + "|" + path.trigger() + "|" + path.chance() + "|" + path.draws() + "|"
                + items + "|" + path.indexedDraws() + "|" + path.identityItems().stream().sorted().toList() + "|"
                + path.possibleItems().stream().sorted().toList() + "|"
                + (normalized ? gates.stream().sorted().toList() : gates) + "|" + config + "|" + tests
                + "|" + parameters + "|" + removed + "|" + path.notes().countsForCompletion() + "|" + notes + "|" + weighted;
        return new Fingerprint(value, List.copyOf(dependencies));
    }

    private List<String> conditionKeys(List<LootItemCondition> conditions) {
        return conditions.stream().map(condition -> {
            var identity = sources.conditionIdentity(condition);
            return identity.semantic() ? identity.key() : "opaque:" + BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType());
        }).toList();
    }

    private String itemFingerprint(ItemStack stack) {
        return stack.isEmpty() ? "empty"
                : ConditionIdentity.canonicalJson(ItemStack.CODEC.encodeStart(ops, stack).getOrThrow()).toString();
    }

    ConditionSemantics conditionSemantics(LootItemCondition condition) {
        return conditionSemantics.computeIfAbsent(condition, key ->
                LootConditionHandlers.analyzeAll(List.of(key), ops, descriptions).getFirst().semantics());
    }

    /** 冻结代次内求值与缓存共用的生效配置（后台模拟线程可安全并发读取）。 */
    public @Nullable Double configurationChance(LootItemCondition condition) {
        synchronized (configuration) {
            return configuration.computeIfAbsent(condition,
                    key -> Optional.ofNullable(Services.PLATFORM.lootConfigurationChance(key))).orElse(null);
        }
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
        List<Map.Entry<LootItemCondition, Optional<Double>>> snapshot;
        synchronized (configuration) {
            snapshot = List.copyOf(configuration.entrySet());
        }
        return snapshot.stream().anyMatch(entry -> entry.getValue().isPresent()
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
                    if (LootConditionHandlers.get(BuiltInRegistries.LOOT_CONDITION_TYPE.getKey(condition.getType())) == null) {
                        var description = descriptions.describe(condition, ops);
                        if (description != null) values.add(description.description() + "|" + description.semantics());
                    }
                }
            }
        }
    }

    /** 生效修改器在当前表可能产生未枚举的运行时产物。 */
    public boolean hasOpenOutputs(ResourceLocation table) {
        return forTable(table).stream().flatMap(rule -> rule.paths().stream())
                .anyMatch(path -> path.operation().openOutputs() && applies(path, table));
    }

    /** 从命中表的非常规或外部介入路径生成表级说明；完全精确且无世界依赖的常规规则不触发顶栏警示。 */
    public ModifierNotice.Summary notices(ResourceLocation table) {
        Map<NoticeKey, ModifierNotice> matches = new LinkedHashMap<>();
        for (LootModifierRule rule : forTable(table)) {
            String diagnostic = rule.diagnostics().stream()
                    .filter(problem -> problem.tables().stream().allMatch(test -> test.passes(table)))
                    .map(LootModifierRule.Diagnostic::message)
                    .distinct()
                    .collect(Collectors.joining(" / "));
            String summary = diagnostic.isEmpty() ? rule.analysis() : diagnostic;
            String visibleSummary = summary.substring(0, Math.min(summary.length(), ModifierNotice.MAX_DIAGNOSTIC_LENGTH));
            for (var path : rule.paths()) {
                if (!applies(path, table)) continue;
                var conditions = describe(table, rule, path);
                boolean world = path.trigger() != LootModifierRule.Trigger.INDEPENDENT
                        || conditions.stream().anyMatch(LootRuleSet::requiresWorld);
                if (!path.operation().opaque() && !world && path.notes().conditions().isEmpty() && diagnostic.isEmpty()) continue;
                Impact impact = impact(path);
                if (path.chance() < 1 && path.trigger() == LootModifierRule.Trigger.INDEPENDENT) {
                    var chance = LootItemRandomChanceCondition.randomChance((float) path.chance()).build();
                    conditions = Stream.concat(conditions.stream(), LootConditionHandlers.analyzeAll(List.of(chance), ops, descriptions).stream()).toList();
                }
                // 已完整建模的纯环境分区路径明细已在场景分支树中完整呈现，此处按 (规则, 影响) 合并为单条摘要避免刷爆权重上限。
                boolean pureModeledEnvironment = !path.operation().opaque()
                        && path.trigger() == LootModifierRule.Trigger.INDEPENDENT
                        && path.notes().conditions().isEmpty()
                        && conditions.stream().allMatch(LootRuleSet::isPureEnvironmentOrChance);
                List<LootConditionInfo> noticeConditions = pureModeledEnvironment ? List.of() : conditions;
                var key = new NoticeKey(rule.id(), impact, world,
                        noticeConditions.stream().map(LootConditionInfo::identity).toList());
                if (!matches.containsKey(key)) {
                    var source = ruleSourceLabel(rule.id());
                    matches.put(key, new ModifierNotice(rule.id(), source, impact, world, noticeConditions, visibleSummary));
                }
            }
            for (var declaration : rule.declarations()) {
                var path = declaration.path();
                if (!inScope(path, table)) continue;
                var conditions = new ArrayList<>(describe(table, rule, path));
                conditions.add(declarationNote(rule, declaration, null));
                var key = new NoticeKey(rule.id(), impact(path), false,
                        conditions.stream().map(LootConditionInfo::identity).toList());
                matches.putIfAbsent(key, new ModifierNotice(rule.id(), ruleSourceLabel(rule.id()), key.impact(),
                        key.world(), conditions, visibleSummary));
            }
        }
        List<ModifierNotice> visible = new ArrayList<>(ModifierNotice.MAX_NOTICES);
        int remaining = MAX_NOTICE_WEIGHT;
        for (ModifierNotice notice : matches.values()) {
            if (visible.size() == ModifierNotice.MAX_NOTICES) break;
            int weight = notice.id().toString().length() + notice.source().getString().length() + notice.diagnostic().length();
            for (ConditionPresentation condition : notice.conditions()) {
                weight += conditionWeight(condition, 0);
                if (weight > remaining) break;
            }
            if (weight > remaining) continue;
            visible.add(notice);
            remaining -= weight;
        }
        return new ModifierNotice.Summary(visible, matches.size() - visible.size());
    }

    private static Impact impact(Path path) {
        return switch (path.operation()) {
            case REMOVE_ITEM -> Impact.REMOVE;
            case UNKNOWN -> Impact.MAY_CHANGE;
            case REPLACE -> path.items().isEmpty() && path.draws().isEmpty() ? Impact.REMOVE : Impact.REPLACE;
            case REPLACE_NONEMPTY_RAW_TABLE, REPLACE_CANDIDATES, UNKNOWN_REPLACE -> Impact.REPLACE;
            case APPEND, APPEND_INDEPENDENT_ITEMS, APPEND_RAW_TABLE, APPEND_FRESH_RAW_TABLE,
                    APPEND_SPLIT_TABLE, APPEND_CANDIDATES, UNKNOWN_APPEND -> Impact.ADD;
        };
    }

    private record NoticeKey(ResourceLocation id, Impact impact, boolean world, List<ConditionIdentity> conditions) {}

    private Component ruleSourceLabel(ResourceLocation ruleId) {
        String namespace = ruleId.getNamespace();
        if ("minecraft".equals(namespace) || Services.PLATFORM.isModLoaded(namespace)) {
            return sourceLabels.computeIfAbsent(namespace, LootRuleSet::sourceLabel);
        }
        String humanized = LootReadableFormat.humanizePath(ruleId.getPath());
        if (!humanized.isBlank() && humanized.length() <= 96) {
            return Component.literal(humanized);
        }
        String raw = ruleId.toString();
        return raw.length() <= 96
                ? Component.literal(raw)
                : Component.translatable(NOTICE_TEXT + "source_unknown");
    }

    private static Component sourceLabel(String namespace) {
        if (!"minecraft".equals(namespace) && !Services.PLATFORM.isModLoaded(namespace)) {
            return Component.translatable(NOTICE_TEXT + "source_unknown");
        }
        String name = Services.PLATFORM.getModDisplayName(namespace);
        return name.isBlank() || name.length() > 96
                ? Component.translatable(NOTICE_TEXT + "source_unknown") : Component.literal(name);
    }

    private static boolean requiresWorld(LootConditionInfo info) {
        return info.semantics() instanceof ConditionSemantics.Controlled
                || info.semantics() instanceof ConditionSemantics.Unknown(String reason) && reason.equals("world_fact")
                || info.logicChildren().stream().anyMatch(LootRuleSet::requiresWorld);
    }

    private static boolean isPureEnvironmentOrChance(LootConditionInfo info) {
        if (info.semantics() instanceof ConditionSemantics.Chance
                || info.semantics() instanceof ConditionSemantics.UniformChance) return true;
        if (info.semantics() instanceof ConditionSemantics.Controlled(var control)) {
            return control != ConditionSemantics.Controlled.Control.HYPOTHETICAL;
        }
        return info.kind() != ConditionTree.Kind.LEAF
                && !info.logicChildren().isEmpty()
                && info.logicChildren().stream().allMatch(LootRuleSet::isPureEnvironmentOrChance);
    }

    private static int conditionWeight(ConditionPresentation condition, int depth) {
        if (depth >= MAX_NOTICE_DEPTH) return MAX_NOTICE_WEIGHT + 1;
        int weight = condition.conditionType().toString().length() + condition.description().getString().length();
        if (condition instanceof LootConditionInfo info) weight += info.identity().key().length();
        for (var entry : condition.metadata().entrySet()) weight += entry.getKey().length() + entry.getValue().length();
        for (ConditionPresentation child : condition.displayChildren()) {
            weight += conditionWeight(child, depth + 1);
            if (weight > MAX_NOTICE_WEIGHT) break;
        }
        return weight;
    }

    /** 生效平台规则中的直接物品路径。 */
    public List<DeclaredLootInjection> items(ResourceLocation table, LootSignaturePolicy exclusions) {
        List<DeclaredLootInjection> result = new ArrayList<>();
        for (LootModifierRule rule : forTable(table)) {
            for (var path : rule.paths()) {
                if (!applies(path, table)) continue;
                boolean supplements = path.outputsOpen() && !rule.candidates().isEmpty();
                if (path.items().isEmpty() && path.identityItems().isEmpty() && path.possibleItems().isEmpty()
                        && path.indexedDraws().isEmpty() && path.weightedDraws().isEmpty() && !supplements) continue;
                List<LootConditionInfo> conditions = describe(table, rule, path);
                boolean quantified = path.trigger() == LootModifierRule.Trigger.INDEPENDENT;
                float declaredChance = quantified ? (float) path.chance() : 1;
                boolean unresolved = !quantified || path.operation().opaque();
                for (var stack : path.items()) {
                    if (stack.isEmpty()) continue;
                    result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions),
                            rule.id().getNamespace(), mode(path), declaredChance, conditions,
                            path.notes().countsForCompletion(), unresolved));
                }
                for (var item : path.identityItems()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                            mode(path), declaredChance, conditions, path.notes().countsForCompletion(), true));
                }
                var indexedItems = new LinkedHashSet<ResourceLocation>();
                for (var draw : path.indexedDraws()) indexedItems.addAll(draw.choices());
                for (var item : indexedItems) {
                    result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                            mode(path), 1, conditions, path.notes().countsForCompletion(), true));
                }
                for (var item : path.possibleItems()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                            mode(path), 1, conditions, path.notes().countsForCompletion(), true));
                }
                for (var draw : path.weightedDraws()) {
                    for (var choice : draw.choices()) {
                        if (choice.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE)) continue;
                        var eligibility = new ArrayList<>(conditions);
                        eligibility.addAll(LootConditionHandlers.analyzeAll(choice.conditions(), ops, descriptions));
                        for (var stack : choice.items()) {
                            if (stack.isEmpty()) continue;
                            result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions),
                                    rule.id().getNamespace(), mode(path), 1, eligibility, path.notes().countsForCompletion(), true));
                        }
                        for (var item : choice.identityItems()) {
                            result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                                    mode(path), 1, eligibility, path.notes().countsForCompletion(), true));
                        }
                    }
                }
                if (!supplements) continue;
                for (var candidate : rule.candidates()) {
                    if (!candidate.tables().contains(table)
                            || candidate.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE)) continue;
                    var candidateConditions = new ArrayList<>(conditions);
                    candidateConditions.addAll(LootConditionHandlers.analyzeAll(candidate.conditions(), ops, descriptions));
                    for (var item : candidate.items()) {
                        result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                                mode(path), 1, candidateConditions, candidate.countsForCompletion(), true));
                    }
                }
            }
            addDeclaredItems(table, exclusions, rule, result);
        }
        return result.stream().distinct().toList();
    }

    private void addDeclaredItems(ResourceLocation table, LootSignaturePolicy exclusions, LootModifierRule rule,
                                  List<DeclaredLootInjection> result) {
        for (var declaration : rule.declarations()) {
            var path = declaration.path();
            if (!applies(path, table)) continue;
            var conditions = describe(table, rule, path);
            if (!path.items().isEmpty()) {
                var evidence = new ArrayList<>(conditions);
                evidence.add(declarationNote(rule, declaration, null));
                for (var stack : path.items()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions),
                            rule.id().getNamespace(), mode(path), 1, evidence, path.notes().countsForCompletion(), true));
                }
            }
            for (var draw : path.weightedDraws()) {
                for (var choice : draw.choices()) {
                    if (choice.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE)) continue;
                    var evidence = new ArrayList<>(conditions);
                    evidence.add(declarationNote(rule, declaration, choice.weight()));
                    evidence.addAll(LootConditionHandlers.analyzeAll(choice.conditions(), ops, descriptions));
                    for (var stack : choice.items()) {
                        result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions),
                                rule.id().getNamespace(), mode(path), 1, evidence, path.notes().countsForCompletion(), true));
                    }
                }
            }
        }
    }

    private static LootConditionInfo declarationNote(LootModifierRule rule, DeclaredPath declaration,
                                                      @Nullable Double weight) {
        Path path = declaration.path();
        Component description = Component.translatable(NOTICE_TEXT + "declared_chance",
                Double.toString(path.chance()), declaration.pack(), declaration.file().toString(), declaration.branch(),
                rule.id().toString());
        if (weight != null) {
            description = Component.translatable(NOTICE_TEXT + "declared_weight", description, Double.toString(weight));
        }
        String identity = ModifierNotice.DECLARATION_METADATA + ":" + rule.id() + ":" + declaration.file() + ":" + declaration.branch()
                + ":" + path.chance() + ":" + weight;
        return new LootConditionInfo(rule.id(), description, null)
                .withIdentity(new ConditionIdentity(identity, true))
                .withMetadata(ModifierNotice.DECLARATION_METADATA, "true")
                .withSemantics(new ConditionSemantics.Unknown(ModifierNotice.DECLARATION_METADATA));
    }

    /** 由每个实际调用位点产生具名子表边。 */
    public List<InjectionEdge> edges(Set<ResourceLocation> tables) {
        if (this.childCalls.isEmpty()) return List.of();
        List<InjectionEdge> result = new ArrayList<>();
        for (ResourceLocation table : tables) {
            BitSet tableCalls = candidates(table);
            tableCalls.and(this.childCalls);
            for (int index = tableCalls.nextSetBit(0); index >= 0; index = tableCalls.nextSetBit(index + 1)) {
                LootModifierRule rule = rules.get(index);
                if (!applies(rule, table)) continue;
                var paths = matchingPaths(rule, table);
                for (int pathIndex = 0; pathIndex < paths.size(); pathIndex++) {
                    var path = paths.get(pathIndex);
                    if (path.draws().isEmpty()) continue;
                    var conditions = new ArrayList<>(describe(table, rule, path));
                    if (path.chance() < 1 && path.trigger() == LootModifierRule.Trigger.INDEPENDENT) {
                        conditions.addAll(LootConditionHandlers.analyzeAll(List.of(
                                LootItemRandomChanceCondition.randomChance((float) path.chance()).build()), ops, descriptions));
                    }
                    for (int draw = 0; draw < path.draws().size(); draw++) {
                        result.add(new InjectionEdge(call(table, rule.id(), pathIndex, path, draw), rule.id(), mode(path), conditions));
                    }
                }
            }
        }
        return List.copyOf(result);
    }

    private List<LootConditionInfo> describe(ResourceLocation table, LootModifierRule rule, LootModifierRule.Path path) {
        var declared = LootConditionHandlers.analyzeAll(Stream.concat(rule.conditions().stream(), path.conditions().stream())
                .filter(condition -> tableCondition(condition).isEmpty()).toList(), ops, descriptions);
        if (path.tests().isEmpty() && path.parameters().isEmpty() && path.notes().conditions().isEmpty()) return declared;
        String prefix = "screen.unsuspiciousblock.archaeology_journal.condition.previous_drops.";
        List<LootConditionInfo> result = new ArrayList<>(declared);
        result.addAll(path.notes().conditions());
        for (var test : path.tests()) {
            Component label = test.item() == null
                    ? Component.translatable(prefix + (test.present() ? "nonempty" : "empty"))
                    : Component.translatable(prefix + (test.present() ? "contains" : "excludes"), test.item().getDescription());
            String identity = rule.id() + ":" + inputTestKey(test);
            Map<String, String> metadata = test.item() == null ? Map.of()
                    : Map.of("previous_drop_item", BuiltInRegistries.ITEM.getKey(test.item()).toString());
            result.add(new LootConditionInfo(rule.id(), label, null, ConditionTree.Kind.LEAF, List.of(), List.of(),
                    metadata, null, new ConditionIdentity("previous_drops:" + identity, true),
                    new ConditionSemantics.Unknown("previous_drops")));
        }
        if (!path.parameters().isEmpty()) {
            var host = LootHost.representative(table, "", sources.table(table).getParamSet());
            String conditionText = "screen.unsuspiciousblock.archaeology_journal.condition.";
            boolean hasOpaqueContextConstraint = false;
            for (var test : path.parameters()) {
                Constants.LOG.debug("{}Modifier {} context parameter condition: param={}, type={}, matches={}",
                        Constants.LOG_TAG, rule.id(), test.parameter().getName(),
                        test.type() == null ? "any" : test.type().getName(), test.matches());
                if (host.controlsPlayer(test)) {
                    var player = new LootConditionInfo(rule.id(), Component.translatable(conditionText + "mod_requires_player"), null)
                            .withIdentity(LootHost.PLAYER_CONTEXT)
                            .withSemantics(new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.PLAYER_CONTEXT));
                    var predicate = test.matches() ? player
                            : LootConditionInfo.branch(ConditionTree.Kind.NOT, ConditionTree.NOT,
                            Component.translatable(conditionText + "inverted", player.description()), List.of(player));
                    if (result.stream().noneMatch(value -> value.identity().equals(predicate.identity()))) result.add(predicate);
                } else {
                    hasOpaqueContextConstraint = true;
                }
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

    private static String inputTestKey(LootModifierRule.InputTest test) {
        return test.present() + ":" + (test.item() == null ? "list_length" : BuiltInRegistries.ITEM.getKey(test.item()));
    }

    private static String parameterTestKey(LootModifierRule.ParameterTest test) {
        return test.matches() + ":" + test.parameter().getName() + (test.type() == null ? "" : ":" + test.type().getName());
    }

    private static String mode(LootModifierRule.Path path) {
        return switch (path.operation()) {
            case REPLACE, REPLACE_NONEMPTY_RAW_TABLE, REPLACE_CANDIDATES, UNKNOWN_REPLACE -> "replace";
            default -> "append";
        };
    }

    private boolean applies(LootModifierRule rule, ResourceLocation id) {
        return rule.conditions().stream().noneMatch(condition -> truth(condition, id) == Truth.FALSE)
                && rule.paths().stream().anyMatch(path -> applies(path, id));
    }

    private boolean applies(LootModifierRule.Path path, ResourceLocation id) {
        return path.chance() > 0 && inScope(path, id);
    }

    private boolean inScope(Path path, ResourceLocation id) {
        return path.tables().stream().allMatch(test -> test.passes(id))
                && path.conditions().stream().noneMatch(condition -> truth(condition, id) == Truth.FALSE);
    }

    private Optional<ResourceLocation> tableCondition(LootItemCondition condition) {
        synchronized (tableConditions) {
            return tableConditions.computeIfAbsent(condition,
                    key -> Optional.ofNullable(Services.PLATFORM.lootSimulationTableCondition(key)));
        }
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
