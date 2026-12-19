package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.google.gson.JsonElement;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionPresentation;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionHandlers;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionSemanticResult;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootReadableFormat;
import com.meteorite.unsuspiciousblock.core.loottable.cache.LootCacheDigest;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice.Impact;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.ModifierNotice;
import com.meteorite.unsuspiciousblock.core.loottable.diagnostics.LootModifierDiagnostics.Binding;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.graph.RuntimeLootLinks.InjectionEdge;
import com.meteorite.unsuspiciousblock.core.loottable.rules.LootConditionDescriptions;
import com.meteorite.unsuspiciousblock.core.loottable.signature.LootSignaturePolicy;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.RuleEffect.InvokeTable;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.StaticLootConditions.Truth;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootTableSourceSnapshot;
import com.meteorite.unsuspiciousblock.platform.Services;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext.EntityTarget;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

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
    private final StaticLootConditions authority;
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
        this.authority = capture.conditions(ops, descriptions);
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
                if (inactive(branch)) continue;
                scope = scope.union(branch.scope().intersect(authority.all(branch.conditions()).activeScope()));
                if (branch.effect().invocation() != null) childCalls.set(idx);
            }
            if (rule.personal() != null) {
                scope = scope.union(rule.personal().scope());
            }
            indexScope(scope.intersect(domain.scope()),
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
            var branches = effectiveBranches(rule, table);
            boolean hasPersonal = rule.personal() != null && rule.personal().scope().includes(table) && !outsideScope(rule, table);
            if (hasPersonal) {
                personal.add(rule);
            }
            if (!branches.isEmpty()) {
                baseline.add(rule);
                origins.put(rule.id(), outputOrigins(rule, branches));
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
            for (var indexed : effectiveBranches(rule, table)) {
                conditions.addAll(describeBranch(table, rule, indexed, host));
                for (var option : indexed.choices()) {
                    conditions.addAll(describeConditions(option.choice().conditions(),
                            indexed.position() + "/choices/" + option.index()));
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

    /** 按物理序位保留条件、触发确定性、来源及可达票位，外层随机门槛仍由整条规则共享。 */
    public record EffectiveBranch(LootModifierRule rule, int index, RuleBranch branch,
                                  List<LootItemCondition> conditions, boolean certain,
                                  List<EligibleChoice> choices) {
        /** 目录与诊断共用原始分支位置。 */
        public String position() {
            return "modifier:" + rule.id() + "/branches/" + index;
        }

        /** 子调用地址保留原始槽位，即便前序分支已被裁剪。 */
        LootCallSite call(ResourceLocation source, InvokeTable invocation) {
            String pointer = rule.id().toString().replace("/", "~1");
            return new LootCallSite(source, invocation.table(), "/modifiers/" + pointer + "/" + index, invocation.kind());
        }
    }

    /** 可达票位保留原始序号供条件定位。 */
    public record EligibleChoice(int index, RuleEffect.Choice choice) {}

    /** 仅公共规则按表缓存，玩家调用临时替换的规则随本次求值释放。 */
    public List<EffectiveBranch> effectiveBranches(LootModifierRule rule, ResourceLocation table) {
        var byTable = index.effective.get(rule);
        if (byTable == null) {
            return resolveBranches(rule, table);
        }
        return byTable.computeIfAbsent(table, id -> resolveBranches(rule, id));
    }

    // 只用确定的场景事实剪枝。条件试探、未绑定角色和先前掉落仍由编译器判定。
    List<EffectiveBranch> reachableBranches(LootModifierRule rule, ResourceLocation table, @Nullable LootHost host,
                                            SimulationProfile profile, @Nullable LootEnvironment environment) {
        var branches = effectiveBranches(rule, table);
        return branches.stream().filter(indexed -> {
            var branch = indexed.branch();
            for (var requirement : branch.requirements()) {
                if (host != null && host.test(requirement).impossible()) return false;
                if (requirement instanceof ContextRequirement.RequiresEquipment(var equipment)
                        && Boolean.FALSE.equals(profile.conditionOutcome(equipment.condition(rule.id()).identity()))) {
                    return false;
                }
            }
            for (var prerequisite : branch.prerequisites()) {
                if (prerequisite.source() != null && environment == null) continue;
                Boolean outcome = prerequisite.source() == null ? null : environment.outcome(prerequisite.source());
                if (outcome == null) outcome = profile.conditionOutcome(prerequisite.identity());
                if (Boolean.FALSE.equals(outcome)) return false;
            }
            return environment == null || !environment.excludes(indexed.conditions(), sources.predicateReferences());
        }).toList();
    }

    LootRuleCapture.RuleDependencies dependencies(LootModifierRule rule) {
        return capture.dependencies(rule);
    }

    boolean requiresToken(LootItemCondition condition) {
        return authority.requiresToken(condition);
    }

    /** 只有试抽进入平台完整调度时才需要核验原生有序链。 */
    public @Nullable LootCacheDigest nativeChain(Predicate<ResourceLocation> allowed) {
        return capture.nativeChain(allowed);
    }

    private List<EffectiveBranch> resolveBranches(LootModifierRule rule, ResourceLocation table) {
        if (outsideScope(rule, table)) {
            return List.of();
        }
        var model = rule.domain().branches();
        var branches = model.branches();
        boolean ordered = model instanceof BranchModel.Sequential
                || model instanceof BranchModel.Exclusive exclusive && branches.size() == 1 && exclusive.noOpMass() == 0;
        var matches = new ArrayList<EffectiveBranch>();
        for (int index = 0; index < branches.size(); index++) {
            var branch = branches.get(index);
            if (inactive(branch) || !branch.scope().includes(table)
                    || branch.conditions().stream().anyMatch(condition -> truth(condition, table) == Truth.FALSE)) {
                continue;
            }
            var conditions = new ArrayList<>(rule.conditions());
            conditions.addAll(branch.conditions());
            boolean certain = ordered && branch.trigger() instanceof TriggerSpec.ExactChance(double chance) && chance == 1
                    && branch.inputTests().isEmpty() && branch.requirements().isEmpty() && branch.prerequisites().isEmpty()
                    && conditions.stream().allMatch(condition -> certain(condition, table));
            var choices = branch.effect().choices();
            var eligible = new ArrayList<EligibleChoice>();
            for (int position = 0; position < choices.size(); position++) {
                var choice = choices.get(position);
                if (eligible(choice, table)) {
                    eligible.add(new EligibleChoice(position, choice));
                }
            }
            matches.add(new EffectiveBranch(rule, index, branch, List.copyOf(conditions), certain, List.copyOf(eligible)));
        }
        return List.copyOf(matches);
    }

    private static boolean inactive(RuleBranch branch) {
        return branch.trigger().maximum() == 0 || branch.effect().change() == RuleEffect.Edit.KEEP;
    }

    /**
     * 返回已捕获的新上下文参数复制方式；其他平台操作保留未绑定。
     */
    @Nullable LootInvocationPlan.FreshContext freshContext(LootCallSite site, ResourceLocation query) {
        for (var rule : forTable(query)) {
            for (var indexed : effectiveBranches(rule, query)) {
                var effect = indexed.branch().effect().invocation();
                if (effect != null && indexed.call(site.source(), effect).equals(site)) {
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

    /** 仅允许静态归约签发的叶子试探契约。 */
    public ConditionAdmission admission(LootItemCondition condition) {
        return authority.admission(condition);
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
        var leaf = authority.reduce(condition).leaf();
        return leaf == null ? List.of() : leaf.bindings();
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

        public boolean opaque() {
            return opaque;
        }

        public String owner() {
            return owner;
        }
    }

    /** 同物品可区分时按各自栈签名结算，歧义只保留全来源事件。 */
    public enum Origin { NORMAL, SIMILAR, AMBIGUOUS }

    private OutputOrigins outputOrigins(LootModifierRule rule, List<EffectiveBranch> branches) {
        var origins = new OutputOrigins(rule.owner());
        for (var indexed : branches) {
            var effect = indexed.branch().effect();
            boolean hidden = hasUnreadableConditions(indexed.conditions());
            if (effect.opaque() != null) {
                origins.opaque = true;
            }
            var call = effect.invocation();
            if (hidden && call != null) {
                origins.children.add(call.table());
            }
            var items = effect.items();
            if (!items.isEmpty()) {
                origins.add(items, hidden);
            }
            for (var option : indexed.choices()) {
                var choice = option.choice();
                origins.add(choice.items(), hidden || hasUnreadableConditions(choice.conditions()));
            }
        }
        return origins;
    }

    @Nullable WeightedEligibility eligibility(ResourceLocation table, RuleEffect.WeightedSelect pool, List<EligibleChoice> choices) {
        var pools = index.eligibility.computeIfAbsent(table, ignored -> Collections.synchronizedMap(new IdentityHashMap<>()));
        return pools.computeIfAbsent(pool, selection -> Optional.ofNullable(
                WeightedEligibility.compile(this, table, choices))).orElse(null);
    }

    boolean certain(LootItemCondition condition, ResourceLocation table) {
        return truth(condition, table) == Truth.TRUE;
    }

    private boolean eligible(RuleEffect.Choice choice, ResourceLocation table) {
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
        return authority.semantic(condition);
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
        return forTable(table).stream().flatMap(rule -> effectiveBranches(rule, table).stream())
                .anyMatch(indexed -> indexed.branch().effect().opaque() != null);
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
            for (var indexed : effectiveBranches(rule, table)) {
                var branch = indexed.branch();
                var conditions = describeBranch(table, rule, indexed, null);
                boolean world = !(branch.trigger() instanceof TriggerSpec.ExactChance)
                        || conditions.stream().anyMatch(LootRuleSet::requiresWorld);
                if (branch.effect().opaque() == null && branch.effect().removedItem() == null && !world
                        && branch.prerequisites().isEmpty() && branch.notes().conditions().isEmpty() && diagnostic.isEmpty()) continue;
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
        return switch (effect.change()) {
            case RuleEffect.Edit edit -> edit == RuleEffect.Edit.KEEP ? Impact.MAY_CHANGE : Impact.REMOVE;
            case RuleEffect.MergeMode merge -> merge == RuleEffect.MergeMode.APPEND ? Impact.ADD : Impact.REPLACE;
            case RuleEffect.OpaqueMutationKind mutation -> switch (mutation) {
                case APPEND_ONLY -> Impact.ADD;
                case REPLACE_OR_CLEAR -> Impact.REPLACE;
                case ARBITRARY -> Impact.MAY_CHANGE;
            };
        };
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
    public List<ModifierProjection.Candidate> items(ResourceLocation table, LootSignaturePolicy signatures) {
        ensureScope(Set.of(table));
        return projection(table).items(this, signatures, ops);
    }

    /** 拓扑扩张和目录投影共享同一份有序调用边。 */
    public List<InjectionEdge> edgesFor(ResourceLocation table) {
        ensureScope(Set.of(table));
        var snapshot = index;
        if (snapshot.childCalls.isEmpty()) {
            return List.of();
        }
        var calls = candidates(snapshot, table);
        calls.and(snapshot.childCalls);
        return calls.isEmpty() ? List.of() : projection(table).edges();
    }

    private ModifierProjection projection(ResourceLocation table) {
        return index.projections.computeIfAbsent(table, id -> new ModifierProjection(this, id));
    }

    List<LootConditionInfo> describeBranch(ResourceLocation table, LootModifierRule rule,
                                            EffectiveBranch indexed, @Nullable LootHost host) {
        var branch = indexed.branch();
        var result = new ArrayList<>(describeConditions(rule.conditions(), "modifier:" + rule.id()));
        result.addAll(describeConditions(branch.conditions(), indexed.position()));
        result.addAll(branch.prerequisites());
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

    List<LootConditionInfo> describeConditions(List<LootItemCondition> conditions, String position) {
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
        return !scope.includes(id)
                || rule.conditions().stream().anyMatch(condition -> truth(condition, id) == Truth.FALSE);
    }

    /** 仅供有完整入口且没有其他调用路径的表计算分母。条件、列表测试或环境假设均须对全部输入成立。 */
    public Set<ResourceLocation> permanentRemovals(ResourceLocation table) {
        var removed = new LinkedHashSet<ResourceLocation>();
        for (var rule : forTable(table)) {
            for (var indexed : effectiveBranches(rule, table)) {
                var effect = indexed.branch().effect();
                var removedItem = effect.removedItem();
                if (indexed.certain() && removedItem != null) {
                    removed.add(BuiltInRegistries.ITEM.getKey(removedItem));
                }
                if (effect.invocation() != null || effect.opaque() != null) {
                    removed.clear();
                }
                for (var stack : effect.items()) {
                    removed.remove(BuiltInRegistries.ITEM.getKey(stack.getItem()));
                }
                for (var option : indexed.choices()) {
                    for (var stack : option.choice().items()) {
                        removed.remove(BuiltInRegistries.ITEM.getKey(stack.getItem()));
                    }
                }
            }
        }
        return Set.copyOf(removed);
    }

    private Truth truth(LootItemCondition condition, ResourceLocation table) {
        return authority.reduce(condition).truth().apply(table);
    }

    private static final class RuleIndex {
        private final List<LootModifierRule> rules;
        private final Map<LootModifierRule, Map<ResourceLocation, List<EffectiveBranch>>> effective = new IdentityHashMap<>();
        private final BitSet global;
        private final BitSet childCalls;
        private final Map<ResourceLocation, BitSet> exact;
        private final Map<TableScope.Prefix, BitSet> prefixes;
        private final Map<ResourceLocation, Map<RuleEffect.WeightedSelect, Optional<WeightedEligibility>>> eligibility =
                new ConcurrentHashMap<>();
        private final Map<ResourceLocation, TableRules> relevant = new ConcurrentHashMap<>();
        private final Map<ResourceLocation, ModifierProjection> projections = new ConcurrentHashMap<>();

        private RuleIndex(List<LootModifierRule> rules, BitSet global, BitSet childCalls,
                          Map<ResourceLocation, BitSet> exact, Map<TableScope.Prefix, BitSet> prefixes) {
            this.rules = rules;
            for (var rule : rules) {
                effective.put(rule, new ConcurrentHashMap<>());
            }
            this.global = global;
            this.childCalls = childCalls;
            this.exact = exact;
            this.prefixes = prefixes;
        }
    }
}
