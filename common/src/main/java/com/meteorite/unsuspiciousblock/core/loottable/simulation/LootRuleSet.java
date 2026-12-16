package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import java.util.Collections;
import java.util.IdentityHashMap;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics.Binding;
import java.util.HashSet;
import net.minecraft.core.component.DataComponentMap;
import java.util.HashMap;
import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.*;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice.Impact;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.injection.DeclaredLootInjection;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootResultSignature;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.InvokeTable;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.util.*;
import java.util.LinkedHashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.predicates.*;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import org.jetbrains.annotations.Nullable;

/**
 * 同一资源代次的有序平台规则，按追踪范围懒激活并保持只读快照供后台模拟读取。
 */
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
    private final Map<LootItemCondition, ConditionAdmission> admissions =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<LootItemCondition, Optional<LootConditionSemanticResult>> resolvedConditions =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<LootItemCondition, LootConditionInfo> analyzedConditions =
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

    /**
     * 仅在服务端主线程调用：确保目标表集合对应的修改器已按需捕获并建立索引。
     */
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
            TableScope scope = new TableScope.ExactTables(Set.of());
            for (var branch : domain.branches().branches()) {
                if (!active(branch)) continue;
                scope = scope.union(branch.scope().intersect(restrictedScope(branch.conditions())));
                if (branch.effect() instanceof InvokeTable) childCalls.set(idx);
            }
            if (rule.personal() != null) {
                scope = scope.union(rule.personal().scope());
            }
            indexScope(scope.intersect(domain.scope()).intersect(restrictedScope(rule.conditions())),
                    idx, global, exact, prefixes);
        }
        return new RuleIndex(frozen, global, childCalls, Map.copyOf(exact), Map.copyOf(prefixes));
    }

    /**
     * 按加载顺序返回仍可能改变当前根表的规则。后台模拟读取已覆盖表的只读快照。
     */
    public List<LootModifierRule> forTable(ResourceLocation table) {
        return tableRules(table).baseline();
    }

    /** 公共目录只消费有公共效果的规则。个人视图与真实观测还需要保留个人占位的原始顺序。 */
    public record TableRules(List<LootModifierRule> baseline, List<LootModifierRule> ordered,
                             List<LootModifierRule> personal, Map<ResourceLocation, OutputOrigins> origins) {
        public static final TableRules EMPTY = new TableRules(List.of(), List.of(), List.of(), Map.of());

        public TableRules {
            baseline = List.copyOf(baseline);
            ordered = List.copyOf(ordered);
            personal = List.copyOf(personal);
            origins = Map.copyOf(origins);
        }
    }

    /** 用同一份表域和外层条件筛选结果绑定公共链与个人链。 */
    public TableRules tableRules(ResourceLocation table) {
        if (!coveredTables.contains(table)) {
            ensureScope(Set.of(table));
        }
        RuleIndex snapshot = this.index;
        return snapshot.relevant.computeIfAbsent(table, id -> selectRules(snapshot, id));
    }

    private TableRules selectRules(RuleIndex snapshot, ResourceLocation table) {
        var baseline = new ArrayList<LootModifierRule>();
        var ordered = new ArrayList<LootModifierRule>();
        var personal = new ArrayList<LootModifierRule>();
        var origins = new HashMap<ResourceLocation, OutputOrigins>();
        var candidates = candidates(snapshot, table);
        for (int index = candidates.nextSetBit(0); index >= 0; index = candidates.nextSetBit(index + 1)) {
            var rule = snapshot.rules.get(index);
            if (outsideScope(rule, table)) {
                continue;
            }
            var branches = matchingBranches(rule, table);
            boolean hasPersonal = rule.personal() != null && rule.personal().scope().includes(table);
            if (hasPersonal) {
                personal.add(rule);
            }
            if (!branches.isEmpty()) {
                baseline.add(rule);
                origins.put(rule.id(), outputOrigins(rule, table, branches));
            }
            if (hasPersonal || !branches.isEmpty()) {
                ordered.add(rule);
            }
        }
        return new TableRules(baseline, ordered, personal, origins);
    }

    /**
     * 返回独立执行的外部规则和常驻规则的条件，按实际命中路径归属。
     */
    Map<String, List<LootConditionInfo>> scenarioConditions(ResourceLocation table, @Nullable LootHost host) {
        Map<String, List<LootConditionInfo>> sources = new LinkedHashMap<>();
        for (LootModifierRule rule : forTable(table)) {
            String source = disableableSource(rule.owner());
            var conditions = sources.computeIfAbsent(source == null ? ConditionOption.TABLE : source,
                    ignored -> new ArrayList<>());
            for (var indexed : matchingBranches(rule, table)) {
                conditions.addAll(describeBranch(table, rule, indexed, host));
                if (indexed.branch().effect() instanceof RuleEffect.WeightedSelect selection) {
                    var choices = selection.choices();
                    for (int index = 0; index < choices.size(); index++) {
                        var choice = choices.get(index);
                        if (choice.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE))
                            continue;
                        conditions.addAll(describeConditions(choice.conditions(), branchPosition(rule, indexed) + "/choices/" + index));
                    }
                }
            }
        }
        return sources;
    }

    /** 汇集当前规则闭包需要签发的原生工具能力。 */
    public Set<ConditionSemantics.ToolAbility> toolAbilities(ResourceLocation table, LootHost host) {
        var abilities = new LinkedHashSet<ConditionSemantics.ToolAbility>();
        scenarioConditions(table, host).values().forEach(conditions -> conditions.forEach(condition ->
                ConditionTree.walkLogic(condition, leaf -> {
                    if (leaf.semantics() instanceof ConditionSemantics.ToolAbility ability) abilities.add(ability);
                })));
        return Set.copyOf(abilities);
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

    /**
     * 取得签发来源的本地化显示名。
     */
    Component scenarioSourceName(String namespace) {
        return sourceLabels.computeIfAbsent(namespace, LootRuleSet::sourceLabel);
    }

    record IndexedBranch(int index, RuleBranch branch) {
    }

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

    /**
     * 返回已捕获的新上下文参数复制方式；其他平台操作保留未绑定。
     */
    @Nullable LootInvocationPlan.FreshContext freshContext(LootCallSite site, ResourceLocation query) {
        for (var rule : forTable(query)) {
            for (var indexed : matchingBranches(rule, query)) {
                if (indexed.branch().effect() instanceof InvokeTable effect
                        && call(site.source(), rule.id(), indexed.index(), effect).equals(site)) {
                    return effect.freshContext() != null ? effect.freshContext() : defaultFreshContext(site);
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
            case TableScope.ExactTables(var ids) ->
                    ids.forEach(id -> exact.computeIfAbsent(id, ignored -> new BitSet()).set(index));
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

    private TableScope restrictedScope(List<LootItemCondition> conditions) {
        TableScope scope = TableScope.Unrestricted.INSTANCE;
        for (var condition : conditions) scope = scope.intersect(restrictedScope(condition));
        return scope;
    }

    private TableScope restrictedScope(LootItemCondition condition) {
        var semantic = resolvedCondition(condition);
        if (semantic != null) {
            return semantic.trigger() != null && semantic.trigger().maximum() == 0
                    ? new TableScope.ExactTables(Set.of()) : semantic.queryScope();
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

    /** 组合和引用只展开子项，禁止以父条件整体调用绕过叶子准入。 */
    public ConditionAdmission admission(LootItemCondition condition) {
        return admissions.computeIfAbsent(condition, key -> {
            if (key instanceof CompositeLootItemCondition || key instanceof InvertedLootItemCondition
                    || key instanceof ConditionReference) {
                return ConditionAdmission.Blocked.COMPOSITE;
            }
            if (LootConditionHandlers.nativeModel(key)) return ConditionAdmission.Blocked.STATIC;
            var semantic = resolvedCondition(key);
            if (semantic != null) {
                if (semantic.reason().startsWith("binding_failed:")) {
                    return ConditionAdmission.Blocked.FAILED;
                }
                return switch (semantic.reason()) {
                    case "spi_conflict", "declaration_conflict" -> ConditionAdmission.Blocked.CONFLICT;
                    case "spi_binding_failed", "codec_failed", "invalid_declaration", "unsupported_version" -> ConditionAdmission.Blocked.FAILED;
                    default -> ConditionAdmission.Blocked.STATIC;
                };
            }
            return capture.admission(key, ops);
        });
    }

    ConditionSemantics conditionSemantics(LootItemCondition condition) {
        return analyzedCondition(condition).semantics();
    }

    private LootConditionInfo analyzedCondition(LootItemCondition condition) {
        return analyzedConditions.computeIfAbsent(condition, key ->
                LootConditionHandlers.analyzeAll(List.of(key), ops, descriptions, null,
                        sources.predicateReferences(), this::resolvedCondition).getFirst());
    }

    /** 使用本代引用和平台快照解释函数中重新解码的条件。 */
    public List<LootConditionInfo> analyzeConditions(List<LootItemCondition> conditions, String position) {
        return LootConditionHandlers.analyzeAll(conditions, ops, descriptions, position,
                sources.predicateReferences(), this::resolvedCondition);
    }

    /** 与本代条件语义配套的候选轨迹，供条件清单冻结。 */
    public List<Binding> conditionBindings(LootItemCondition condition) {
        return capture.conditionBindings(condition);
    }

    /** 已加载的声明来源与迁移所需的字段路径。 */
    public List<LootConditionDescriptions.Declaration> declarations() {
        return descriptions.declarations();
    }

    /** 按发布时的顺序读取已捕获规则，包含筛选后不可达的分支。 */
    public List<LootModifierRule> capturedRules() {
        return index.rules;
    }

    /** 只为存在未量化效果的调用积累实机概率。 */
    public boolean observesBlackBox(ResourceLocation table) {
        return tableRules(table).origins().values().stream().anyMatch(OutputOrigins::hasBlackBox);
    }

    /** 子调用只沿实际命中的调用边继承黑箱来源。 */
    public @Nullable String blackBoxOwner(ResourceLocation table, ResourceLocation modifier, ResourceLocation child) {
        var origins = tableRules(table).origins().get(modifier);
        return origins != null && (origins.opaque || origins.children.contains(child)) ? origins.owner : null;
    }

    /** 物理槽位的增量产物分类，组件相同的可读和不可读产物保留歧义。 */
    public static final class OutputOrigins {
        private final String owner;
        private final Map<Item, Map<DataComponentMap, Origin>> outputs = new HashMap<>();
        private final Set<ResourceLocation> children = new HashSet<>();
        private boolean opaque;
        private boolean unreadable;

        private OutputOrigins(String owner) {
            this.owner = owner;
        }

        private void add(List<ItemStack> items, boolean hidden) {
            unreadable |= hidden;
            for (var stack : items) {
                if (stack.isEmpty()) {
                    continue;
                }
                var byComponents = outputs.computeIfAbsent(stack.getItem(), ignored -> new HashMap<>());
                byComponents.merge(stack.getComponents(), hidden ? Origin.SIMILAR : Origin.NORMAL,
                        (first, second) -> first == second ? first : Origin.AMBIGUOUS);
            }
        }

        private boolean hasBlackBox() {
            return opaque || unreadable || !children.isEmpty();
        }

        /** 对最终增量使用真实栈组件查询，未声明的任意变更沿用槽位的开放性。 */
        public Origin classify(ItemStack stack) {
            var variants = outputs.get(stack.getItem());
            if (variants == null) {
                return opaque ? Origin.SIMILAR : Origin.NORMAL;
            }
            var origin = variants.get(stack.getComponents());
            if (origin == null) {
                if (variants.containsValue(Origin.AMBIGUOUS)
                        || variants.containsValue(Origin.SIMILAR) && variants.containsValue(Origin.NORMAL)) {
                    return Origin.AMBIGUOUS;
                }
                return variants.containsValue(Origin.SIMILAR) || opaque ? Origin.SIMILAR : Origin.NORMAL;
            }
            return opaque && origin == Origin.NORMAL ? Origin.AMBIGUOUS : origin;
        }

        public String owner() {
            return owner;
        }
    }

    /** 同物品可区分时按各自栈签名结算，歧义只保留全来源事件。 */
    public enum Origin { NORMAL, SIMILAR, AMBIGUOUS }

    private OutputOrigins outputOrigins(LootModifierRule rule, ResourceLocation table, List<IndexedBranch> branches) {
        var origins = new OutputOrigins(rule.owner());
        boolean outer = hasUnreadableConditions(rule.conditions());
        for (var indexed : branches) {
            var branch = indexed.branch();
            boolean hidden = outer || hasUnreadableConditions(branch.conditions());
            switch (branch.effect()) {
                case RuleEffect.OpaqueEffect ignored -> origins.opaque = true;
                case InvokeTable call -> {
                    if (hidden) {
                        origins.children.add(call.table());
                    }
                }
                case RuleEffect.AppendItems(var items) -> origins.add(items, hidden);
                case RuleEffect.ReplaceAll(var items) -> origins.add(items, hidden);
                case RuleEffect.WeightedSelect selection -> {
                    for (var choice : selection.choices()) {
                        if (eligible(choice, table)) {
                            origins.add(choice.items(), hidden || hasUnreadableConditions(choice.conditions()));
                        }
                    }
                }
                case RuleEffect.RemoveItem ignored -> {}
                case RuleEffect.NoOp ignored -> {}
            }
        }
        return origins;
    }

    @Nullable WeightedEligibility eligibility(ResourceLocation table, RuleEffect.WeightedSelect pool) {
        var pools = index.eligibility.computeIfAbsent(table, ignored -> Collections.synchronizedMap(new IdentityHashMap<>()));
        return pools.computeIfAbsent(pool, selection -> Optional.ofNullable(
                WeightedEligibility.compile(this, table, selection))).orElse(null);
    }

    boolean certain(LootItemCondition condition, ResourceLocation table) {
        return truth(condition, table) == Truth.TRUE;
    }

    boolean eligible(RuleEffect.Choice choice, ResourceLocation table) {
        return choice.conditions().stream().noneMatch(condition -> truth(condition, table) == Truth.FALSE);
    }

    boolean hasUnreadableConditions(List<LootItemCondition> conditions) {
        return conditions.stream().anyMatch(this::hasUnreadableCondition);
    }

    private boolean hasUnreadableCondition(LootItemCondition condition) {
        var semantic = resolvedCondition(condition);
        if (semantic != null && (semantic.trigger() instanceof TriggerSpec.ExactChance
                || semantic.trigger() == null && semantic.description() == null || semantic.toolAbility() != null)) {
            return false;
        }
        return analyzedCondition(condition).hasUnreadableCondition();
    }

    /**
     * 冻结本代次的条件值，供目录、概率及指纹使用同一份解析结果。
     */
    public @Nullable LootConditionSemanticResult resolvedCondition(LootItemCondition condition) {
        return resolvedConditions.computeIfAbsent(condition, key -> {
            if (LootConditionHandlers.nativeModel(key)) return Optional.empty();
            var platform = capture.resolveCondition(key, ops);
            return Optional.ofNullable(platform == null ? descriptions.resolve(key, ops) : platform);
        }).orElse(null);
    }

    /**
     * 由平台捕获器核对新管线槽位和外部状态令牌。
     */
    public LootRuleCapture refreshConfiguration(Set<ResourceLocation> activeTables) {
        return capture.refresh(activeTables);
    }

    /**
     * 生效修改器在当前表可能产生未枚举的运行时产物。
     */
    public boolean hasOpenOutputs(ResourceLocation table) {
        return forTable(table).stream().flatMap(rule -> matchingBranches(rule, table).stream())
                .anyMatch(indexed -> indexed.branch().effect() instanceof RuleEffect.OpaqueEffect);
    }

    /**
     * 从命中表的非常规或外部介入路径生成表级说明；完全精确且无世界依赖的常规规则不触发顶栏警示。
     */
    public ModifierNotice.Summary notices(ResourceLocation table) {
        Map<NoticeKey, ModifierNotice> matches = new LinkedHashMap<>();
        for (LootModifierRule rule : forTable(table)) {
            String diagnostic = rule.diagnostics().stream()
                    .filter(problem -> problem.scope().includes(table))
                    .map(LootModifierRule.Diagnostic::message)
                    .distinct()
                    .collect(Collectors.joining(" / "));
            String sourceSummary = rule.domain().provenance().diagnostic();
            String summary = diagnostic.isEmpty() ? sourceSummary : sourceSummary + " / " + diagnostic;
            String visibleSummary = summary.substring(0, Math.min(summary.length(), ModifierNotice.MAX_DIAGNOSTIC_LENGTH));
            for (var indexed : matchingBranches(rule, table)) {
                var branch = indexed.branch();
                var conditions = describeBranch(table, rule, indexed, null);
                boolean world = !(branch.trigger() instanceof TriggerSpec.ExactChance)
                        || conditions.stream().anyMatch(LootRuleSet::requiresWorld);
                if (!(branch.effect() instanceof RuleEffect.OpaqueEffect) && !(branch.effect() instanceof RuleEffect.RemoveItem) && !world
                        && branch.notes().conditions().isEmpty() && diagnostic.isEmpty()) continue;
                var impact = impact(branch.effect());
                var key = new NoticeKey(rule.id(), impact, world, conditions.stream().map(LootConditionInfo::identity).toList());
                matches.computeIfAbsent(key, ignored -> new ModifierNotice(rule.id(), rule.owner(), sourceLabel(rule.owner()),
                        impact, world, conditions, visibleSummary));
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

    private record NoticeKey(ResourceLocation id, Impact impact, boolean world, List<ConditionIdentity> conditions) {
    }

    /**
     * 命名空间对应的玩家可读模组名；模组未加载时退回外部规则统称。
     */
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

    /**
     * 生效平台规则中的直接物品路径。
     */
    public List<DeclaredLootInjection> items(ResourceLocation table, LootSignaturePolicy exclusions) {
        List<DeclaredLootInjection> result = new ArrayList<>();
        for (LootModifierRule rule : forTable(table)) {
            for (var indexed : matchingBranches(rule, table)) {
                addDomainItems(table, rule, indexed, exclusions, result);
            }
        }
        return result.stream().distinct().toList();
    }

    private void addDomainItems(ResourceLocation table, LootModifierRule rule, IndexedBranch indexed,
                                LootSignaturePolicy exclusions, List<DeclaredLootInjection> result) {
        var branch = indexed.branch();
        var effect = branch.effect();
        String source = rule.owner();
        String mode = impact(effect) == Impact.REPLACE ? "replace" : "append";
        boolean completion = branch.notes().countsForCompletion();
        boolean exact = branch.trigger() instanceof TriggerSpec.ExactChance;
        float chance = exact ? (float) branch.trigger().maximum() : 1;
        var conditions = describeBranch(table, rule, indexed, null);
        boolean unreadable = hasUnreadableConditions(rule.conditions()) || hasUnreadableConditions(branch.conditions());
        switch (effect) {
            case RuleEffect.AppendItems(var items) ->
                    addDomainStacks(items, exclusions, source, mode, chance, conditions, completion, !exact, unreadable, result);
            case RuleEffect.ReplaceAll(var items) ->
                    addDomainStacks(items, exclusions, source, mode, chance, conditions, completion, !exact, unreadable, result);
            case RuleEffect.WeightedSelect selection -> {
                var choices = selection.choices();
                for (int index = 0; index < choices.size(); index++) {
                    var choice = choices.get(index);
                    if (!eligible(choice, table)) {
                        continue;
                    }
                    var eligibility = new ArrayList<>(conditions);
                    eligibility.addAll(describeConditions(choice.conditions(), branchPosition(rule, indexed) + "/choices/" + index));
                    boolean unreadableChoice = unreadable || hasUnreadableConditions(choice.conditions());
                    addDomainStacks(choice.items(), exclusions, source, mode, 1, eligibility, completion, true,
                            unreadableChoice, result);
                }
            }
            case RuleEffect.OpaqueEffect opaque -> {
                for (var item : opaque.openCandidates()) {
                    result.add(new DeclaredLootInjection(LootResultSignature.similarInjection(item, source), source, mode, 1,
                            conditions, false, true, null));
                }
            }
            case RuleEffect.NoOp ignored -> {
            }
            case RuleEffect.RemoveItem ignored -> {
            }
            case InvokeTable ignored -> {
            }
        }
    }

    private void addDomainStacks(List<ItemStack> items, LootSignaturePolicy exclusions, String source, String mode,
                                 float chance, List<LootConditionInfo> conditions, boolean completion, boolean unresolved,
                                 boolean unreadable, List<DeclaredLootInjection> result) {
        for (var stack : items) {
            if (stack.isEmpty()) continue;
            var signature = unreadable
                    ? LootResultSignature.similarInjection(BuiltInRegistries.ITEM.getKey(stack.getItem()), source)
                    : exclusions.identify(stack, ops);
            result.add(new DeclaredLootInjection(signature, source, mode, chance, conditions,
                    completion && !unreadable, unresolved, LootPathQuantity.exact(stack.getCount())));
        }
    }

    /**
     * 按需计算并缓存单张表的具名子表调用边。
     */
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
            if (outsideScope(rule, table)) continue;
            for (var indexed : matchingBranches(rule, table)) {
                if (!(indexed.branch().effect() instanceof InvokeTable effect)) continue;
                var conditions = new ArrayList<>(describeBranch(table, rule, indexed, null));
                if (indexed.branch().trigger() instanceof TriggerSpec.ExactChance(var chance) && chance < 1) {
                    conditions.addAll(LootConditionHandlers.analyzeAll(List.of(
                            LootItemRandomChanceCondition.randomChance((float) chance).build()), ops, descriptions));
                }
                var site = call(table, rule.id(), indexed.index(), effect);
                String mode = effect.mergeMode() == RuleEffect.MergeMode.APPEND ? "append" : "replace";
                boolean unreadable = hasUnreadableConditions(rule.conditions()) || hasUnreadableConditions(indexed.branch().conditions());
                result.add(new InjectionEdge(site, rule.id(), rule.owner(), mode, conditions, unreadable ? rule.owner() : null));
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
            } else if (dependsOnContainerActor(requirement)) {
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

    // 通用容器的场景开关在玩家开启与无实体开启之间切换，鱼钩等固定实体不提供该开关。
    private static boolean dependsOnContainerActor(ContextRequirement requirement) {
        return switch (requirement) {
            case ContextRequirement.RequiresEntity(var role) -> role == ContextRequirement.EntityRole.THIS_ENTITY;
            case ContextRequirement.RequiresPlayer(var role) -> role != ContextRequirement.PlayerRole.ATTACKING_ENTITY;
            default -> false;
        };
    }

    private List<LootConditionInfo> describeConditions(List<LootItemCondition> conditions, String position) {
        var analyzed = analyzeConditions(conditions, position);
        List<LootConditionInfo> visible = new ArrayList<>();
        for (int index = 0; index < conditions.size(); index++) {
            var semantic = resolvedCondition(conditions.get(index));
            if (semantic == null || semantic.residual() != LootConditionSemanticResult.Residual.PURE_SCOPE) {
                visible.add(analyzed.get(index));
            }
        }
        return List.copyOf(visible);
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

    private boolean outsideScope(LootModifierRule rule, ResourceLocation id) {
        var scope = rule.domain().scope();
        return !scope.includes(id) || scope.intersect(restrictedScope(rule.conditions())).isEmpty()
                || rule.conditions().stream().anyMatch(condition -> truth(condition, id) == Truth.FALSE);
    }

    /** 仅供有完整入口且没有其他调用路径的表计算分母。条件、列表测试或环境假设均须对全部输入成立。 */
    public Set<ResourceLocation> permanentRemovals(ResourceLocation table) {
        var removed = new LinkedHashSet<ResourceLocation>();
        for (var rule : forTable(table)) {
            boolean certain = rule.conditions().stream().allMatch(condition -> truth(condition, table) == Truth.TRUE);
            var model = rule.domain().branches();
            boolean ordered = model instanceof BranchModel.Sequential
                    || model instanceof BranchModel.Exclusive(var branches, var noOp) && branches.size() == 1 && noOp == 0;
            for (var indexed : matchingBranches(rule, table)) {
                var branch = indexed.branch();
                switch (branch.effect()) {
                    case RuleEffect.RemoveItem(var item) -> {
                        if (certain && ordered && branch.trigger() instanceof TriggerSpec.ExactChance(double chance)
                                && chance == 1 && branch.inputTests().isEmpty() && branch.requirements().isEmpty()
                                && branch.notes().conditions().isEmpty()
                                && branch.conditions().stream().allMatch(condition -> truth(condition, table) == Truth.TRUE)) {
                            removed.add(BuiltInRegistries.ITEM.getKey(item));
                        }
                    }
                    case RuleEffect.AppendItems(var items) -> items.forEach(stack -> removed.remove(BuiltInRegistries.ITEM.getKey(stack.getItem())));
                    case RuleEffect.ReplaceAll(var items) -> items.forEach(stack -> removed.remove(BuiltInRegistries.ITEM.getKey(stack.getItem())));
                    case RuleEffect.WeightedSelect selection -> {
                        for (var choice : selection.choices()) {
                            for (var stack : choice.items()) removed.remove(BuiltInRegistries.ITEM.getKey(stack.getItem()));
                        }
                    }
                    case RuleEffect.InvokeTable ignored -> removed.clear();
                    case RuleEffect.OpaqueEffect ignored -> removed.clear();
                    case RuleEffect.NoOp ignored -> { }
                }
            }
        }
        return Set.copyOf(removed);
    }

    private Truth truth(LootItemCondition condition, ResourceLocation id) {
        var semantic = resolvedCondition(condition);
        if (semantic != null) {
            var trigger = semantic.trigger();
            if (!semantic.queryScope().includes(id) || trigger != null && trigger.maximum() == 0) {
                return Truth.FALSE;
            }
            if (!semantic.scope().equals(semantic.queryScope())) return Truth.UNKNOWN;
            return switch (semantic.residual()) {
                case PURE_SCOPE -> Truth.TRUE;
                case TOOL, UNKNOWN -> Truth.UNKNOWN;
                case CHANCE -> trigger instanceof TriggerSpec.ExactChance(double chance) && chance == 1
                        ? Truth.TRUE : Truth.UNKNOWN;
            };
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
        if (condition instanceof LootItemRandomChanceCondition(var value) && value instanceof ConstantValue(
                float threshold
        )) {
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

    private enum Truth {TRUE, FALSE, UNKNOWN}

    private static final class RuleIndex {
        private final List<LootModifierRule> rules;
        private final BitSet global;
        private final BitSet childCalls;
        private final Map<ResourceLocation, BitSet> exact;
        private final Map<TableScope.Prefix, BitSet> prefixes;
        private final Map<ResourceLocation, Map<RuleEffect.WeightedSelect, Optional<WeightedEligibility>>> eligibility =
                new ConcurrentHashMap<>();
        private final Map<ResourceLocation, TableRules> relevant = new ConcurrentHashMap<>();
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
