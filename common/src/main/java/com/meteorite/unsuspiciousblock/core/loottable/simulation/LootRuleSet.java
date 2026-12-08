package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.Constants;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.InvokeTable;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice.Impact;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootPathQuantity;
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
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.InputTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.ParameterTest;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Partition;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Path;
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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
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
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** 同一资源代次的有序平台规则，按追踪范围懒激活并保持只读快照供后台模拟读取。 */
public final class LootRuleSet {
    private static final String NOTICE_TEXT = "screen.unsuspiciousblock.archaeology_journal.simulation.modifiers.";
    private static final int MAX_NOTICE_DEPTH = 12;
    private static final int MAX_NOTICE_WEIGHT = 4096;
    private static final int MAX_LABEL_LENGTH = 96;
    private final Map<String, Component> sourceLabels = new HashMap<>();
    private final LootRuleCapture capture;
    private final HolderLookup.Provider registries;
    private final DynamicOps<JsonElement> ops;
    private final LootConditionDescriptions descriptions;
    private final LootTableSourceSnapshot sources;
    private final Map<LootItemCondition, Optional<LootConditionSemanticResult>> resolvedConditions =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<LootItemCondition, ConditionSemantics> conditionSemantics =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private volatile Set<ResourceLocation> coveredTables = Set.of();
    private volatile RuleIndex index;

    public LootRuleSet(LootRuleCapture capture, HolderLookup.Provider registries, LootConditionDescriptions descriptions,
                       LootTableSourceSnapshot sources) {
        this.capture = capture;
        this.registries = registries;
        this.descriptions = descriptions;
        this.sources = sources;
        this.ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        this.index = buildIndex(capture.rules());
    }

    /** 仅在服务端主线程调用：确保目标表集合对应的修改器已按需捕获并建立索引。 */
    public void ensureScope(Set<ResourceLocation> tables) {
        if (tables.isEmpty() || coveredTables.containsAll(tables)) return;
        LootRuleCapture.Activation activation = capture.ensureScope(tables);
        Set<ResourceLocation> nextCovered = new HashSet<>(coveredTables);
        nextCovered.addAll(tables);
        coveredTables = Set.copyOf(nextCovered);
        if (activation.changed()) {
            index = buildIndex(activation.rules());
        }
    }

    private RuleIndex buildIndex(List<LootModifierRule> rules) {
        List<LootModifierRule> frozen = List.copyOf(rules);
        BitSet global = new BitSet();
        BitSet childCalls = new BitSet();
        Map<ResourceLocation, BitSet> exact = new HashMap<>();
        Map<TableScope.Prefix, BitSet> prefixes = new HashMap<>();
        for (int idx = 0; idx < frozen.size(); idx++) {
            LootModifierRule rule = frozen.get(idx);
            var domain = rule.domain();
            if (domain != null) {
                TableScope scope = new TableScope.ExactTables(Set.of());
                for (var branch : domain.branches().branches()) {
                    if (!active(branch)) continue;
                    scope = scope.union(branch.scope().intersect(restrictedScope(branch.conditions())));
                    if (branch.effect() instanceof InvokeTable) childCalls.set(idx);
                }
                indexScope(scope.intersect(domain.scope()).intersect(restrictedScope(rule.conditions())),
                        idx, global, exact, prefixes);
                continue;
            }
            if (rule.paths().stream().noneMatch(path -> path.chance() > 0)) continue;
            if (rule.paths().stream().anyMatch(path -> !path.draws().isEmpty())) childCalls.set(idx);
            Set<ResourceLocation> tables = restrictedTables(rule.conditions());
            if (tables != null) {
                for (ResourceLocation table : tables) {
                    exact.computeIfAbsent(table, ignored -> new BitSet()).set(idx);
                }
            } else if (!indexPathTargets(rule.paths(), idx, exact, prefixes)) {
                global.set(idx);
            }
        }
        return new RuleIndex(frozen, global, childCalls, Map.copyOf(exact), Map.copyOf(prefixes));
    }

    /** 按加载顺序返回仍可能改变当前根表的规则。后台模拟读取已覆盖表的只读快照。 */
    public List<LootModifierRule> forTable(ResourceLocation table) {
        if (!coveredTables.contains(table)) ensureScope(Set.of(table));
        RuleIndex snapshot = this.index;
        return snapshot.relevant.computeIfAbsent(table, id -> candidates(snapshot, id).stream()
                .mapToObj(snapshot.rules::get)
                .filter(rule -> applies(rule, id)).toList());
    }

    /** 返回独立执行的外部规则和常驻规则的条件，按实际命中路径归属。 */
    Map<String, List<LootConditionInfo>> scenarioConditions(ResourceLocation table, @Nullable LootHost host) {
        Map<String, List<LootConditionInfo>> sources = new LinkedHashMap<>();
        for (LootModifierRule rule : forTable(table)) {
            String source = disableableSource(rule.id().getNamespace());
            var conditions = sources.computeIfAbsent(source == null ? ConditionOption.TABLE : source,
                    ignored -> new ArrayList<>());
            if (rule.domain() != null) {
                for (var indexed : matchingBranches(rule, table)) {
                    conditions.addAll(describeBranch(table, rule, indexed, host));
                    if (indexed.branch().effect() instanceof RuleEffect.WeightedSelect selection) {
                        var choices = selection.choices();
                        for (int index = 0; index < choices.size(); index++) {
                            var choice = choices.get(index);
                            if (choice.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE)) continue;
                            conditions.addAll(describeConditions(choice.conditions(), branchPosition(rule, indexed) + "/choices/" + index));
                        }
                    }
                }
                continue;
            }
            var weightedConditions = new LinkedHashMap<ConditionIdentity, LootConditionInfo>();
            for (var path : matchingPaths(rule, table)) {
                conditions.addAll(describe(table, rule, path, host));
                for (var choice : describeChoices(table, path, rulePosition(rule, path))) {
                    for (var condition : choice.conditions()) {
                        weightedConditions.putIfAbsent(condition.identity(), condition);
                    }
                }
            }
            // 加权候选即使没有独立的物品获取路径，也会影响同一次抽取的总权重。
            conditions.addAll(weightedConditions.values());
        }
        return sources;
    }

    /**
     * 返回模拟界面可勾选的规则来源命名空间。
     *
     * <p>原版规则始终并入表自身条件，玩家无法单独排除；本模组内置的全局战利品修改器与第三方模组一样按命名空间归组，
     * 这样玩家才能在模拟里把它关掉重算。目录投影与分支路径仍按 {@code CatalogTopology} 的口径处理，不受此处影响。</p>
     */
    private static @Nullable String disableableSource(String namespace) {
        return ResourceLocation.DEFAULT_NAMESPACE.equals(namespace) ? null : namespace;
    }

    /** 取得签发来源的本地化显示名。 */
    Component scenarioSourceName(String namespace) {
        return sourceLabels.computeIfAbsent(namespace, LootRuleSet::sourceLabel);
    }

    List<LootModifierRule.Path> matchingPaths(LootModifierRule rule, ResourceLocation table) {
        return rule.paths().stream().filter(path -> applies(path, table)).toList();
    }

    record IndexedBranch(int index, RuleBranch branch) {}

    List<IndexedBranch> matchingBranches(LootModifierRule rule, ResourceLocation table) {
        var branches = Objects.requireNonNull(rule.domain()).branches().branches();
        var matches = new ArrayList<IndexedBranch>();
        for (int index = 0; index < branches.size(); index++) {
            var branch = branches.get(index);
            if (active(branch) && branch.scope().includes(table)
                    && branch.conditions().stream().noneMatch(condition -> truth(condition, table) == Truth.FALSE)) {
                matches.add(new IndexedBranch(index, branch));
            }
        }
        return matches;
    }

    private static boolean active(RuleBranch branch) {
        return branch.trigger().maximum() > 0 && !(branch.effect() instanceof RuleEffect.NoOp);
    }

    static LootCallSite call(ResourceLocation source, ResourceLocation modifier, int index, InvokeTable effect) {
        String pointer = modifier.toString().replace("/", "~1");
        return new LootCallSite(source, effect.table(), "/modifiers/" + pointer + "/" + index, effect.kind());
    }

    static LootCallSite call(ResourceLocation source, ResourceLocation modifier, int pathIndex,
                             LootModifierRule.Path path, int drawIndex) {
        var draw = path.draws().get(drawIndex);
        String pointer = modifier.toString().replace("/", "~1");
        String prefix = "/modifiers/" + pointer + "/" + pathIndex;
        String location = path.draws().size() == 1 ? prefix : prefix + "/" + drawIndex;
        return new LootCallSite(source, draw.table(), location, draw.kind());
    }

    /** 返回已捕获的新上下文参数复制方式；其他平台操作保留未绑定。 */
    @Nullable LootInvocationPlan.FreshContext freshContext(LootCallSite site, ResourceLocation query) {
        for (var rule : forTable(query)) {
            if (rule.domain() != null) {
                for (var indexed : matchingBranches(rule, query)) {
                    if (indexed.branch().effect() instanceof InvokeTable effect
                            && call(site.source(), rule.id(), indexed.index(), effect).equals(site)) {
                        return effect.freshContext() != null ? effect.freshContext() : defaultFreshContext(site);
                    }
                }
                continue;
            }
            var paths = matchingPaths(rule, query);
            for (int pathIndex = 0; pathIndex < paths.size(); pathIndex++) {
                var path = paths.get(pathIndex);
                for (int drawIndex = 0; drawIndex < path.draws().size(); drawIndex++) {
                    var draw = path.draws().get(drawIndex);
                    if (call(site.source(), rule.id(), pathIndex, path, drawIndex).equals(site)
                            && draw.freshContext() != null) {
                        return draw.freshContext();
                    }
                }
            }
        }
        return defaultFreshContext(site);
    }

    private static @Nullable LootInvocationPlan.FreshContext defaultFreshContext(LootCallSite site) {
        return site.kind() == LootCallSite.Kind.MODIFIER_FRESH_RAW ? LootInvocationPlan.FreshContext.UNBOUND : null;
    }

    private static void indexScope(TableScope scope, int index, BitSet global, Map<ResourceLocation, BitSet> exact,
                                   Map<TableScope.Prefix, BitSet> prefixes) {
        switch (scope) {
            case TableScope.Unrestricted ignored -> global.set(index);
            case TableScope.ExactTables(var ids) -> ids.forEach(id -> exact.computeIfAbsent(id, ignored -> new BitSet()).set(index));
            case TableScope.PrefixTables(var ranges) -> ranges.forEach(range ->
                    prefixes.computeIfAbsent(range, ignored -> new BitSet()).set(index));
            case TableScope.Union(var ids, var ranges) -> {
                indexScope(ids, index, global, exact, prefixes);
                indexScope(ranges, index, global, exact, prefixes);
            }
        }
    }

    private static BitSet candidates(RuleIndex snapshot, ResourceLocation table) {
        var result = (BitSet) snapshot.global.clone();
        BitSet indexed = snapshot.exact.get(table);
        if (indexed != null) result.or(indexed);
        snapshot.prefixes.forEach((prefix, entries) -> {
            if (prefix.includes(table)) result.or(entries);
        });
        return result;
    }

    private boolean indexPathTargets(List<LootModifierRule.Path> paths, int index,
                                     Map<ResourceLocation, BitSet> exact, Map<TableScope.Prefix, BitSet> prefixes) {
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
                case TableIds ids -> ids.ids().forEach(id -> exact.computeIfAbsent(id, ignored -> new BitSet()).set(index));
                case TablePrefix prefix -> prefixes.computeIfAbsent(new TableScope.Prefix(null, prefix.prefix()), ignored -> new BitSet()).set(index);
            }
        }
        return true;
    }

    private TableScope restrictedScope(List<LootItemCondition> conditions) {
        TableScope scope = TableScope.Unrestricted.INSTANCE;
        for (var condition : conditions) scope = scope.intersect(restrictedScope(condition));
        return scope;
    }

    private TableScope restrictedScope(LootItemCondition condition) {
        var semantic = resolvedCondition(condition);
        if (semantic != null) {
            return semantic.trigger() != null && semantic.trigger().maximum() == 0
                    ? new TableScope.ExactTables(Set.of()) : semantic.scope();
        }
        if (constantChance(condition) == Truth.FALSE) return new TableScope.ExactTables(Set.of());
        return switch (condition) {
            case AllOfCondition all -> restrictedScope(all.terms);
            case AnyOfCondition any -> {
                TableScope union = new TableScope.ExactTables(Set.of());
                for (var term : any.terms) union = union.union(restrictedScope(term));
                yield union;
            }
            default -> TableScope.Unrestricted.INSTANCE;
        };
    }

    /** 已证明的表集合。null 表示需要从范围索引继续判断。 */
    private @Nullable Set<ResourceLocation> restrictedTables(List<LootItemCondition> conditions) {
        return restrictedScope(conditions) instanceof TableScope.ExactTables(var ids) ? ids : null;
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

    ConditionSemantics conditionSemantics(LootItemCondition condition) {
        return conditionSemantics.computeIfAbsent(condition, key ->
                LootConditionHandlers.analyzeAll(List.of(key), ops, descriptions, null, this::resolvedCondition).getFirst().semantics());
    }

    /** 冻结本代次的条件值，供目录、概率及指纹使用同一份解析结果。 */
    public @Nullable LootConditionSemanticResult resolvedCondition(LootItemCondition condition) {
        return resolvedConditions.computeIfAbsent(condition, key -> Optional.ofNullable(
                LootConditionHandlers.resolveSemantic(key, ops, descriptions))).orElse(null);
    }

    /** 已发布的配置或条件状态发生变化时，资源分析重新捕获该代规则。 */
    public boolean configurationChanged() {
        Map<LootItemCondition, Optional<LootConditionSemanticResult>> snapshot;
        synchronized (resolvedConditions) {
            snapshot = new IdentityHashMap<>(resolvedConditions);
        }
        return snapshot.entrySet().stream().filter(entry -> entry.getValue().isPresent()).anyMatch(entry -> {
            var previous = entry.getValue().orElseThrow();
            var current = LootConditionHandlers.resolveSemantic(entry.getKey(), ops, descriptions);
            return current == null || !Objects.equals(previous.trigger(), current.trigger())
                    || !previous.scope().equals(current.scope()) || !Objects.equals(previous.stateToken(), current.stateToken())
                    || previous.cacheable() != current.cacheable();
        });
    }

    /** 生效修改器在当前表可能产生未枚举的运行时产物。 */
    public boolean hasOpenOutputs(ResourceLocation table) {
        return forTable(table).stream().anyMatch(rule -> rule.domain() != null
                ? matchingBranches(rule, table).stream().anyMatch(indexed -> indexed.branch().effect() instanceof RuleEffect.OpaqueEffect)
                : matchingPaths(rule, table).stream().anyMatch(path -> path.operation().openOutputs()));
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
            String sourceSummary = rule.domain() == null ? rule.analysis() : rule.domain().provenance().diagnostic();
            String summary = diagnostic.isEmpty() ? sourceSummary : sourceSummary + " / " + diagnostic;
            String visibleSummary = summary.substring(0, Math.min(summary.length(), ModifierNotice.MAX_DIAGNOSTIC_LENGTH));
            if (rule.domain() != null) {
                for (var indexed : matchingBranches(rule, table)) {
                    var branch = indexed.branch();
                    var conditions = describeBranch(table, rule, indexed, null);
                    boolean world = !(branch.trigger() instanceof TriggerSpec.ExactChance)
                            || conditions.stream().anyMatch(LootRuleSet::requiresWorld);
                    if (!(branch.effect() instanceof RuleEffect.OpaqueEffect) && !world
                            && branch.notes().conditions().isEmpty() && diagnostic.isEmpty()) continue;
                    var impact = impact(branch.effect());
                    var key = new NoticeKey(rule.id(), impact, world, conditions.stream().map(LootConditionInfo::identity).toList());
                    matches.computeIfAbsent(key, ignored -> new ModifierNotice(rule.id(), ruleSourceLabel(rule.id()),
                            impact, world, conditions, visibleSummary));
                }
                continue;
            }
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
            int weight = notice.id().toString().length() + componentWeight(notice.source()) + notice.diagnostic().length();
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

    private static Impact impact(RuleEffect effect) {
        return switch (effect) {
            case RuleEffect.NoOp ignored -> Impact.MAY_CHANGE;
            case RuleEffect.RemoveItem ignored -> Impact.REMOVE;
            case RuleEffect.ReplaceAll(var items) -> items.isEmpty() ? Impact.REMOVE : Impact.REPLACE;
            case RuleEffect.AppendItems ignored -> Impact.ADD;
            case InvokeTable call -> impact(call.mergeMode());
            case RuleEffect.WeightedSelect selection -> impact(selection.mergeMode());
            case RuleEffect.OpaqueEffect opaque -> switch (opaque.mutation()) {
                case APPEND_ONLY -> Impact.ADD;
                case REPLACE_OR_CLEAR -> Impact.REPLACE;
                case ARBITRARY -> Impact.MAY_CHANGE;
            };
        };
    }

    private static Impact impact(RuleEffect.MergeMode merge) {
        return merge == RuleEffect.MergeMode.APPEND ? Impact.ADD : Impact.REPLACE;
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

    /**
     * 规则签发来源的玩家可读名：已加载模组取其显示名，未加载时退回可读路径名，不暴露裸规则 ID。
     */
    public static Component ruleSourceLabel(ResourceLocation ruleId) {
        String namespace = ruleId.getNamespace();
        if ("minecraft".equals(namespace) || Services.PLATFORM.isModLoaded(namespace)) {
            return sourceLabel(namespace);
        }
        String humanized = LootReadableFormat.humanizePath(ruleId.getPath());
        return humanized.isBlank() || humanized.length() > MAX_LABEL_LENGTH
                ? Component.translatable(NOTICE_TEXT + "source_unknown") : Component.literal(humanized);
    }

    /** 命名空间对应的玩家可读模组名；模组未加载时退回外部规则统称。 */
    public static Component sourceLabel(String namespace) {
        if (!"minecraft".equals(namespace) && !Services.PLATFORM.isModLoaded(namespace)) {
            return Component.translatable(NOTICE_TEXT + "source_unknown");
        }
        Component name = LootReadableFormat.modDisplayName(namespace);
        return name.getString().length() > MAX_LABEL_LENGTH
                ? Component.translatable(NOTICE_TEXT + "source_unknown") : name;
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

    // 截断按组件的资源表示计量，集成服的当前客户端语言不参与目录构建。
    private int componentWeight(Component component) {
        return Component.Serializer.toJson(component, registries).length();
    }

    private int conditionWeight(ConditionPresentation condition, int depth) {
        if (depth >= MAX_NOTICE_DEPTH) return MAX_NOTICE_WEIGHT + 1;
        int weight = condition.conditionType().toString().length() + componentWeight(condition.description());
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
            if (rule.domain() != null) {
                for (var indexed : matchingBranches(rule, table)) {
                    addDomainItems(table, rule, indexed, exclusions, result);
                }
                continue;
            }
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
                    result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions, ops),
                            rule.id().getNamespace(), mode(path), declaredChance, conditions,
                            path.notes().countsForCompletion(), unresolved,
                            path.operation().opaque() ? null : LootPathQuantity.exact(stack.getCount())));
                }
                for (var item : path.identityItems()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                            mode(path), declaredChance, conditions, path.notes().countsForCompletion(), true, null));
                }
                var indexedItems = new LinkedHashSet<ResourceLocation>();
                for (var draw : path.indexedDraws()) indexedItems.addAll(draw.choices());
                for (var item : indexedItems) {
                    result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                            mode(path), 1, conditions, path.notes().countsForCompletion(), true, null));
                }
                for (var item : path.possibleItems()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                            mode(path), 1, conditions, path.notes().countsForCompletion(), true, null));
                }
                for (var choice : describeChoices(table, path, rulePosition(rule, path))) {
                    var eligibility = new ArrayList<>(conditions);
                    eligibility.addAll(choice.conditions());
                    for (var stack : choice.output().items()) {
                        if (stack.isEmpty()) continue;
                        result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions, ops),
                                rule.id().getNamespace(), mode(path), 1, eligibility, path.notes().countsForCompletion(), true,
                                LootPathQuantity.exact(stack.getCount())));
                    }
                    for (var item : choice.output().identityItems()) {
                        result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                                mode(path), 1, eligibility, path.notes().countsForCompletion(), true, null));
                    }
                }
                if (!supplements) continue;
                for (int index = 0; index < rule.candidates().size(); index++) {
                    var candidate = rule.candidates().get(index);
                    if (!candidate.tables().contains(table)
                            || candidate.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE)) continue;
                    var candidateConditions = new ArrayList<>(conditions);
                    candidateConditions.addAll(LootConditionHandlers.analyzeAll(candidate.conditions(), ops, descriptions,
                            "modifier:" + rule.id() + "/candidates/" + index));
                    for (var item : candidate.items()) {
                        result.add(new DeclaredLootInjection(LootResultSignature.plain(item), rule.id().getNamespace(),
                                mode(path), 1, candidateConditions, candidate.countsForCompletion(), true, null));
                    }
                }
            }
            addDeclaredItems(table, exclusions, rule, result);
        }
        return result.stream().distinct().toList();
    }

    private void addDomainItems(ResourceLocation table, LootModifierRule rule, IndexedBranch indexed,
                                LootSignaturePolicy exclusions, List<DeclaredLootInjection> result) {
        var branch = indexed.branch();
        var effect = branch.effect();
        String source = rule.id().getNamespace();
        String mode = impact(effect) == Impact.REPLACE ? "replace" : "append";
        boolean completion = branch.notes().countsForCompletion();
        boolean exact = branch.trigger() instanceof TriggerSpec.ExactChance;
        float chance = exact ? (float) branch.trigger().maximum() : 1;
        var conditions = describeBranch(table, rule, indexed, null);
        switch (effect) {
            case RuleEffect.AppendItems(var items) ->
                    addDomainStacks(items, exclusions, source, mode, chance, conditions, completion, !exact, result);
            case RuleEffect.ReplaceAll(var items) ->
                    addDomainStacks(items, exclusions, source, mode, chance, conditions, completion, !exact, result);
            case RuleEffect.WeightedSelect selection -> {
                var choices = selection.choices();
                for (int index = 0; index < choices.size(); index++) {
                    var choice = choices.get(index);
                    if (choice.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE)) continue;
                    var eligibility = new ArrayList<>(conditions);
                    eligibility.addAll(describeConditions(choice.conditions(), branchPosition(rule, indexed) + "/choices/" + index));
                    addDomainStacks(choice.items(), exclusions, source, mode, 1, eligibility, completion, true, result);
                }
            }
            case RuleEffect.OpaqueEffect opaque -> {
                for (var item : opaque.openCandidates()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.plain(item), source, mode, 1,
                            conditions, completion, true, null));
                }
            }
            case RuleEffect.NoOp ignored -> {}
            case RuleEffect.RemoveItem ignored -> {}
            case InvokeTable ignored -> {}
        }
    }

    private void addDomainStacks(List<ItemStack> items, LootSignaturePolicy exclusions, String source, String mode,
                                 float chance, List<LootConditionInfo> conditions, boolean completion, boolean unresolved,
                                 List<DeclaredLootInjection> result) {
        for (var stack : items) {
            if (stack.isEmpty()) continue;
            result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions, ops), source, mode,
                    chance, conditions, completion, unresolved, LootPathQuantity.exact(stack.getCount())));
        }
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
                    result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions, ops),
                            rule.id().getNamespace(), mode(path), 1, evidence, path.notes().countsForCompletion(), true,
                            LootPathQuantity.exact(stack.getCount())));
                }
            }
            for (var choice : describeChoices(table, path, rulePosition(rule, path))) {
                var evidence = new ArrayList<>(conditions);
                evidence.add(declarationNote(rule, declaration, choice.output().weight()));
                evidence.addAll(choice.conditions());
                for (var stack : choice.output().items()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.componentExact(stack, exclusions, ops),
                            rule.id().getNamespace(), mode(path), 1, evidence, path.notes().countsForCompletion(), true,
                            LootPathQuantity.exact(stack.getCount())));
                }
            }
        }
    }

    private record DescribedChoice(LootModifierRule.WeightedChoice output, List<LootConditionInfo> conditions) {}

    private List<DescribedChoice> describeChoices(ResourceLocation table, Path path, String position) {
        List<DescribedChoice> result = new ArrayList<>();
        for (int drawIndex = 0; drawIndex < path.weightedDraws().size(); drawIndex++) {
            var choices = path.weightedDraws().get(drawIndex).choices();
            for (int choiceIndex = 0; choiceIndex < choices.size(); choiceIndex++) {
                var choice = choices.get(choiceIndex);
                if (choice.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE)) continue;
                var conditions = LootConditionHandlers.analyzeAll(choice.conditions(), ops, descriptions,
                        position + "/draws/" + drawIndex + "/choices/" + choiceIndex);
                result.add(new DescribedChoice(choice, conditions));
            }
        }
        return result;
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

    /** 按需计算并缓存单张表的具名子表调用边。 */
    public List<InjectionEdge> edgesFor(ResourceLocation table) {
        if (!coveredTables.contains(table)) ensureScope(Set.of(table));
        RuleIndex snapshot = this.index;
        if (snapshot.childCalls.isEmpty()) return List.of();
        return snapshot.edges.computeIfAbsent(table, id -> computeEdges(snapshot, id));
    }

    private List<InjectionEdge> computeEdges(RuleIndex snapshot, ResourceLocation table) {
        BitSet tableCalls = candidates(snapshot, table);
        tableCalls.and(snapshot.childCalls);
        if (tableCalls.isEmpty()) return List.of();
        List<InjectionEdge> result = new ArrayList<>();
        for (int idx = tableCalls.nextSetBit(0); idx >= 0; idx = tableCalls.nextSetBit(idx + 1)) {
            LootModifierRule rule = snapshot.rules.get(idx);
            if (!applies(rule, table)) continue;
            if (rule.domain() != null) {
                for (var indexed : matchingBranches(rule, table)) {
                    if (!(indexed.branch().effect() instanceof InvokeTable effect)) continue;
                    var conditions = new ArrayList<>(describeBranch(table, rule, indexed, null));
                    if (indexed.branch().trigger() instanceof TriggerSpec.ExactChance(var chance) && chance < 1) {
                        conditions.addAll(LootConditionHandlers.analyzeAll(List.of(
                                LootItemRandomChanceCondition.randomChance((float) chance).build()), ops, descriptions));
                    }
                    var site = call(table, rule.id(), indexed.index(), effect);
                    String mode = effect.mergeMode() == RuleEffect.MergeMode.APPEND ? "append" : "replace";
                    result.add(new InjectionEdge(site, rule.id(), mode, conditions));
                }
                continue;
            }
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
        return result.isEmpty() ? List.of() : List.copyOf(result);
    }

    private static String branchPosition(LootModifierRule rule, IndexedBranch indexed) {
        return "modifier:" + rule.id() + "/branches/" + indexed.index();
    }

    private List<LootConditionInfo> describeBranch(ResourceLocation table, LootModifierRule rule,
                                                   IndexedBranch indexed, @Nullable LootHost host) {
        var branch = indexed.branch();
        var result = new ArrayList<>(describeConditions(rule.conditions(), "modifier:" + rule.id()));
        result.addAll(describeConditions(branch.conditions(), branchPosition(rule, indexed)));
        result.addAll(branch.notes().conditions());
        for (var test : branch.inputTests()) result.add(describeInputTest(rule.id(), test.item(), test.present()));
        for (var requirement : branch.requirements()) {
            if (requirement instanceof ContextRequirement.RequiresEquipment(var equipment)) {
                result.add(equipment.condition(rule.id()));
            } else if (requirement instanceof ContextRequirement.RequiresPlayer(var role)
                    && role != ContextRequirement.PlayerRole.ATTACKING_ENTITY) {
                var representative = host != null ? host : LootHost.representative(table, "", sources.table(table).getParamSet());
                if (representative.scenarioBindable(EntityTarget.THIS)) {
                    result.add(new LootConditionInfo(rule.id(), Component.translatable(
                            LootConditionHandlers.I18N_PREFIX + "mod_requires_player"), null)
                            .withIdentity(LootHost.PLAYER_CONTEXT)
                            .withSemantics(new ConditionSemantics.Controlled(ConditionSemantics.Controlled.Control.PLAYER_CONTEXT)));
                }
            }
        }
        return List.copyOf(result);
    }

    private List<LootConditionInfo> describeConditions(List<LootItemCondition> conditions, String position) {
        return LootConditionHandlers.analyzeAll(conditions.stream().filter(condition -> {
            var result = resolvedCondition(condition);
            return result == null || result.trigger() != null;
        }).toList(), ops, descriptions, position, this::resolvedCondition);
    }

    private static LootConditionInfo describeInputTest(ResourceLocation id, @Nullable Item item, boolean present) {
        String prefix = LootConditionHandlers.I18N_PREFIX + "previous_drops.";
        Component label = item == null ? Component.translatable(prefix + (present ? "nonempty" : "empty"))
                : Component.translatable(prefix + (present ? "contains" : "excludes"), item.getDescription());
        String key = item == null ? "list_length" : BuiltInRegistries.ITEM.getKey(item).toString();
        Map<String, String> metadata = item == null ? Map.of() : Map.of("previous_drop_item", key);
        return new LootConditionInfo(id, label, null, ConditionTree.Kind.LEAF, List.of(), List.of(),
                metadata, null, new ConditionIdentity("previous_drops:" + id + ":" + present + ":" + key, true),
                new ConditionSemantics.Unknown("previous_drops"));
    }

    private static String rulePosition(LootModifierRule rule, Path path) {
        for (int index = 0; index < rule.paths().size(); index++) {
            if (rule.paths().get(index) == path) return "modifier:" + rule.id() + "/paths/" + index;
        }
        for (int index = 0; index < rule.declarations().size(); index++) {
            if (rule.declarations().get(index).path() == path) return "modifier:" + rule.id() + "/declarations/" + index;
        }
        throw new IllegalArgumentException("Path is outside modifier " + rule.id());
    }

    private List<LootConditionInfo> describe(ResourceLocation table, LootModifierRule rule, LootModifierRule.Path path) {
        return describe(table, rule, path, null);
    }

    private List<LootConditionInfo> describe(ResourceLocation table, LootModifierRule rule, LootModifierRule.Path path,
                                             @Nullable LootHost boundHost) {
        var declared = new ArrayList<>(describeConditions(rule.conditions(), "modifier:" + rule.id()));
        declared.addAll(describeConditions(path.conditions(), rulePosition(rule, path)));
        if (path.tests().isEmpty() && path.parameters().isEmpty() && path.notes().conditions().isEmpty()) return declared;
        List<LootConditionInfo> result = new ArrayList<>(declared);
        result.addAll(path.notes().conditions());
        for (var test : path.tests()) result.add(describeInputTest(rule.id(), test.item(), test.present()));
        if (!path.parameters().isEmpty()) {
            var host = boundHost == null
                    ? LootHost.representative(table, "", sources.table(table).getParamSet()) : boundHost;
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
                            Component.translatable(conditionText + "inverted", player.description()), List.of(player))
                            .withIdentity(ConditionIdentity.controlFlow(rule.id() + "/inverted-player-context"));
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

    private static String mode(LootModifierRule.Path path) {
        return switch (path.operation()) {
            case REPLACE, REPLACE_NONEMPTY_RAW_TABLE, REPLACE_CANDIDATES, UNKNOWN_REPLACE -> "replace";
            default -> "append";
        };
    }

    private boolean applies(LootModifierRule rule, ResourceLocation id) {
        if (rule.conditions().stream().anyMatch(condition -> truth(condition, id) == Truth.FALSE)) return false;
        var domain = rule.domain();
        return domain == null ? rule.paths().stream().anyMatch(path -> applies(path, id))
                : domain.scope().includes(id) && !matchingBranches(rule, id).isEmpty();
    }

    private boolean applies(LootModifierRule.Path path, ResourceLocation id) {
        return path.chance() > 0 && inScope(path, id);
    }

    private boolean inScope(Path path, ResourceLocation id) {
        return path.tables().stream().allMatch(test -> test.passes(id))
                && path.conditions().stream().noneMatch(condition -> truth(condition, id) == Truth.FALSE);
    }

    private Truth truth(LootItemCondition condition, ResourceLocation id) {
        var semantic = resolvedCondition(condition);
        if (semantic != null) {
            var trigger = semantic.trigger();
            if (!semantic.scope().includes(id) || trigger != null && trigger.maximum() == 0) return Truth.FALSE;
            return trigger == null || trigger instanceof TriggerSpec.ExactChance(var chance) && chance == 1
                    ? Truth.TRUE : Truth.UNKNOWN;
        }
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

    private static final class RuleIndex {
        private final List<LootModifierRule> rules;
        private final BitSet global;
        private final BitSet childCalls;
        private final Map<ResourceLocation, BitSet> exact;
        private final Map<TableScope.Prefix, BitSet> prefixes;
        private final Map<ResourceLocation, List<LootModifierRule>> relevant = new ConcurrentHashMap<>();
        private final Map<ResourceLocation, List<InjectionEdge>> edges = new ConcurrentHashMap<>();

        private RuleIndex(List<LootModifierRule> rules, BitSet global, BitSet childCalls,
                          Map<ResourceLocation, BitSet> exact, Map<TableScope.Prefix, BitSet> prefixes) {
            this.rules = rules;
            this.global = global;
            this.childCalls = childCalls;
            this.exact = exact;
            this.prefixes = prefixes;
        }
    }
}
