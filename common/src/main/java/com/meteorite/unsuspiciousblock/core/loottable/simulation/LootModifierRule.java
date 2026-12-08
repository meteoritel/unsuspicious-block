package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 平台已验证的修改器语义，未知实现也占据实际执行顺序中的位置。 */
public record LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, List<Path> paths,
                               String analysis, List<Candidate> candidates, Partition partition,
                               List<Diagnostic> diagnostics, List<DeclaredPath> declarations,
                               @Nullable Domain domain) {
    public LootModifierRule {
        conditions = List.copyOf(conditions);
        paths = List.copyOf(paths);
        candidates = List.copyOf(candidates);
        diagnostics = List.copyOf(diagnostics);
        declarations = List.copyOf(declarations);
    }

    /** 捕获可直接供概率、图和缓存消费的领域语义及其外部依赖。 */
    public record Domain(RuleProvenance provenance, TableScope scope, BranchModel branches,
                         @Nullable String codecDigest, List<DynamicStateToken> stateTokens, boolean cacheable) {
        public Domain {
            Objects.requireNonNull(provenance);
            Objects.requireNonNull(scope);
            Objects.requireNonNull(branches);
            if (codecDigest != null && codecDigest.isBlank()) throw new IllegalArgumentException("Empty Codec digest");
            stateTokens = stateTokens.stream().distinct().sorted(Comparator.comparing(DynamicStateToken::namespace)
                    .thenComparing(DynamicStateToken::key).thenComparing(DynamicStateToken::digest)).toList();
        }

        /** 构造完全由捕获语义决定且没有外部动态依赖的规则。 */
        public Domain(RuleProvenance provenance, TableScope scope, BranchModel branches) {
            this(provenance, scope, branches, null, List.of(), true);
        }
    }

    /** 新规则从领域契约进入，外层条件在整个分支模型执行前共同求值。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, Domain domain) {
        this(id, conditions, domain, List.of());
    }

    /** 规则诊断与已选择的领域语义一同发布。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, Domain domain,
                            List<Diagnostic> diagnostics) {
        this(id, conditions, List.of(), "", List.of(), Partition.UNPROVED, diagnostics, List.of(),
                Objects.requireNonNull(domain));
    }

    /** 供平台字节码解释器及其声明合并保留现有调用契约。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, List<Path> paths,
                            String analysis, List<Candidate> candidates, Partition partition,
                            List<Diagnostic> diagnostics, List<DeclaredPath> declarations) {
        this(id, conditions, paths, analysis, candidates, partition, diagnostics, declarations, null);
    }

    /** 构造具有控制流证据和分析诊断的规则。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, List<Path> paths,
                            String analysis, List<Candidate> candidates, Partition partition, List<Diagnostic> diagnostics) {
        this(id, conditions, paths, analysis, candidates, partition, diagnostics, List.of());
    }

    /** 量化声明的来源及匹配区域，目标规则由外层规则 ID 标识。 */
    public record DeclaredPath(String pack, ResourceLocation file, String branch, Path path) {}

    /** 构造具备控制流证据且无需诊断的规则。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, List<Path> paths,
                            String analysis, List<Candidate> candidates, Partition partition) {
        this(id, conditions, paths, analysis, candidates, partition, List.of());
    }

    /** 记录修改器分析遇到缺口的位置及适用表范围。 */
    public record Diagnostic(String stage, String reason, String location, List<TableTest> tables) {
        public Diagnostic {
            tables = List.copyOf(tables);
        }

        /** 供日志和现有目录摘要展示。 */
        public String message() {
            return stage + ": " + reason + (location.isEmpty() ? "" : " @" + location);
        }
    }

    /** 构造没有控制流证明的规则。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, List<Path> paths,
                            String analysis, List<Candidate> candidates) {
        this(id, conditions, paths, analysis, candidates, Partition.UNPROVED);
    }

    /** 终点中的无动作质量与未覆盖输入保留各自的守卫。 */
    public record Terminal(List<InputTest> tests, List<ParameterTest> parameters, List<TableTest> tables,
                           List<LootItemCondition> conditions, List<RandomSpan> random, boolean unchanged,
                           boolean incomplete) {
        public Terminal {
            tests = List.copyOf(tests);
            parameters = List.copyOf(parameters);
            tables = List.copyOf(tables);
            conditions = List.copyOf(conditions);
            random = List.copyOf(random);
        }
    }

    /** 同一修改器内一次随机读取的半开秩区间。 */
    public record RandomSpan(int draw, long size, long start, long end) {
        boolean disjoint(RandomSpan other) {
            return draw == other.draw && size == other.size && (end <= other.start || other.end <= start);
        }
    }

    /** 冻结控制流覆盖及其与目录路径的对应关系。 */
    public record Partition(List<Terminal> terminals, List<Arm> arms, boolean covered) {
        /** 规则没有发布控制流覆盖证据。 */
        public static final Partition UNPROVED = new Partition(List.of(), List.of(), false);

        public Partition {
            terminals = List.copyOf(terminals);
            arms = List.copyOf(arms);
        }

        /** 检查发布路径在同一次抽取中的秩是否互斥。 */
        public boolean disjoint(Path first, Path second) {
            var a = arms.stream().filter(arm -> arm.path() == first).findFirst();
            var b = arms.stream().filter(arm -> arm.path() == second).findFirst();
            return a.isPresent() && b.isPresent() && a.get().random().stream()
                    .anyMatch(span -> b.get().random().stream().anyMatch(span::disjoint));
        }
    }

    /** 投影后的操作及已证互斥所需的随机约束。 */
    public record Arm(Path path, List<RandomSpan> random) {
        public Arm {
            random = List.copyOf(random);
        }
    }

    /** 构造仅含执行证据的修改器。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, List<Path> paths, String analysis) {
        this(id, conditions, paths, analysis, List.of());
    }

    /** 为修改器补充范围内的可能产物，执行分支仍由 paths 决定。 */
    public record Candidate(Set<ResourceLocation> tables, List<ResourceLocation> items,
                            List<LootItemCondition> conditions, boolean countsForCompletion) {
        public Candidate {
            tables = Set.copyOf(tables);
            items = List.copyOf(items);
            conditions = List.copyOf(conditions);
        }
    }

    /** 一条执行路径。未知触发可覆盖其他路径的上界，列表条件统一读取修改器收到的列表。 */
    public record Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation,
                       double chance, List<ItemStack> items, @Nullable Item removedItem,
                       List<ParameterTest> parameters, List<TableTest> tables, Trigger trigger, PathNotes notes,
                       List<Draw> draws, List<ResourceLocation> possibleItems, List<ResourceLocation> identityItems,
                       List<IndexedDraw> indexedDraws, List<WeightedDraw> weightedDraws) {
        public Path {
            tests = List.copyOf(tests);
            conditions = List.copyOf(conditions);
            items = items.stream().map(ItemStack::copy).toList();
            parameters = List.copyOf(parameters);
            tables = List.copyOf(tables);
            draws = List.copyOf(draws);
            possibleItems = List.copyOf(possibleItems);
            identityItems = List.copyOf(identityItems);
            indexedDraws = List.copyOf(indexedDraws);
            weightedDraws = List.copyOf(weightedDraws);
        }

        /** 标识产物名单仍可补充的执行路径。 */
        public boolean outputsOpen() {
            return operation.openOutputs() || !possibleItems.isEmpty();
        }

        /** 构造携带均匀索引、具名调用和固定产物的路径。 */
        public Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation, double chance,
                    List<ItemStack> items, @Nullable Item removedItem, List<ParameterTest> parameters, List<TableTest> tables,
                    Trigger trigger, PathNotes notes, List<Draw> draws, List<ResourceLocation> possibleItems,
                    List<ResourceLocation> identityItems, List<IndexedDraw> indexedDraws) {
            this(tests, conditions, operation, chance, items, removedItem, parameters, tables, trigger, notes,
                    draws, possibleItems, identityItems, indexedDraws, List.of());
        }

        /** 保留已知身份和未量化候选。 */
        public Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation, double chance,
                    List<ItemStack> items, @Nullable Item removedItem, List<ParameterTest> parameters, List<TableTest> tables,
                    Trigger trigger, PathNotes notes, List<Draw> draws, List<ResourceLocation> possibleItems,
                    List<ResourceLocation> identityItems) {
            this(tests, conditions, operation, chance, items, removedItem, parameters, tables, trigger, notes, draws,
                    possibleItems, identityItems, List.of());
        }

        /** 构造含候选物品、无身份级产物的路径。 */
        public Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation, double chance,
                    List<ItemStack> items, @Nullable Item removedItem, List<ParameterTest> parameters, List<TableTest> tables,
                    Trigger trigger, PathNotes notes, List<Draw> draws, List<ResourceLocation> possibleItems) {
            this(tests, conditions, operation, chance, items, removedItem, parameters, tables, trigger, notes, draws,
                    possibleItems, List.of());
        }

        /** 构造不含未量化物品身份的路径。 */
        public Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation, double chance,
                    List<ItemStack> items, @Nullable Item removedItem, List<ParameterTest> parameters, List<TableTest> tables,
                    Trigger trigger, PathNotes notes, List<Draw> draws) {
            this(tests, conditions, operation, chance, items, removedItem, parameters, tables, trigger, notes, draws, List.of());
        }

        /** 构造至多调用一个子表的路径。 */
        public Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation, double chance,
                    List<ItemStack> items, @Nullable ResourceLocation child, @Nullable Item removedItem,
                    List<ParameterTest> parameters, List<TableTest> tables, Trigger trigger, PathNotes notes) {
            this(tests, conditions, operation, chance, items, removedItem, parameters, tables, trigger, notes,
                    child == null ? List.of() : List.of(new Draw(child, switch (operation) {
                        case APPEND_SPLIT_TABLE -> LootCallSite.Kind.MODIFIER_SPLIT_RAW;
                        case APPEND_FRESH_RAW_TABLE -> LootCallSite.Kind.MODIFIER_FRESH_RAW;
                        default -> LootCallSite.Kind.MODIFIER_RAW;
                    }, operation == Operation.APPEND_FRESH_RAW_TABLE
                            ? LootInvocationPlan.FreshContext.COPY_FISHING_INPUTS : null)));
        }

        /** 构造比较 `RandomSource.nextFloat` 的独立随机路径。 */
        public static Path randomFloat(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation,
                                       float threshold, List<ItemStack> items, @Nullable ResourceLocation child,
                                       List<ParameterTest> parameters, List<TableTest> tables) {
            return new Path(tests, conditions, operation, LootProbabilityMath.floatChance(threshold), items, child,
                    null, parameters, tables, Trigger.INDEPENDENT, PathNotes.DEFAULT);
        }
    }

    /** 一次有序封闭单选，空产物分支也有权重。 */
    public record WeightedDraw(List<WeightedChoice> choices, long rankCount) {
        public WeightedDraw {
            choices = List.copyOf(choices);
        }
    }

    /** 单选分支的权重、产物和抽取前的资格条件。 */
    public record WeightedChoice(double weight, List<ItemStack> items, List<ResourceLocation> identityItems,
                                 List<LootItemCondition> conditions) {
        public WeightedChoice {
            items = items.stream().map(ItemStack::copy).toList();
            identityItems = List.copyOf(identityItems);
            conditions = List.copyOf(conditions);
        }
    }

    /** 一次均匀索引抽取。相同随机序号共享索引，重复项保留权重。 */
    public record IndexedDraw(int randomIndex, List<ResourceLocation> choices) {
        public IndexedDraw {
            choices = List.copyOf(choices);
        }
    }

    /** 一次具名子表抽取，顺序以路径列表为准。 */
    public record Draw(ResourceLocation table, LootCallSite.Kind kind, @Nullable LootInvocationPlan.FreshContext freshContext) {
        public Draw(ResourceLocation table, LootCallSite.Kind kind) {
            this(table, kind, null);
        }
    }

    /** 路径的展示补充与完成度资格。 */
    public record PathNotes(boolean countsForCompletion, List<LootConditionInfo> conditions) {
        public static final PathNotes DEFAULT = new PathNotes(true, List.of());

        public PathNotes {
            conditions = List.copyOf(conditions);
        }
    }

    /** 对当前查询的表执行范围判定。 */
    public record TableTest(TableTarget target, boolean matches) {
        /** 判断表是否通过此路径的范围要求。 */
        public boolean passes(ResourceLocation table) {
            return target.includes(table) == matches;
        }
    }

    /** 查询表的精确名单或路径前缀。 */
    public sealed interface TableTarget permits TableIds, TablePrefix {
        /** 当前表是否落在目标范围。 */
        boolean includes(ResourceLocation table);
    }

    /** 精确的查询表 ID 名单。 */
    public record TableIds(Set<ResourceLocation> ids) implements TableTarget {
        public TableIds {
            ids = Set.copyOf(ids);
        }

        @Override
        public boolean includes(ResourceLocation table) {
            return ids.contains(table);
        }
    }

    /** 跨命名空间的查询表路径前缀。 */
    public record TablePrefix(String prefix) implements TableTarget {
        @Override
        public boolean includes(ResourceLocation table) {
            return table.getPath().startsWith(prefix);
        }
    }

    /** 平台修改器对上下文参数的存在性或运行类型要求。 */
    public record ParameterTest(LootContextParam<?> parameter, @Nullable Class<?> type, boolean matches) {
        /** 构造存在性测试。 */
        public ParameterTest(LootContextParam<?> parameter, boolean matches) {
            this(parameter, null, matches);
        }
    }

    /** 构造使用浮点随机门槛的修改器。适用表可以由条件进一步限定。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, Operation operation,
                            float chance, List<ItemStack> items, @Nullable ResourceLocation child) {
        this(id, conditions, List.of(Path.randomFloat(List.of(), List.of(), operation, chance, items, child, List.of(), List.of())), "built_in");
    }

    /** 使用修改器实际收到的列表。item 为空时观察列表长度，否则观察指定物品是否出现。 */
    public record InputTest(@Nullable Item item, boolean present) {
        /** 判断单个列表元素是否可满足存在性测试。 */
        public boolean observes(ItemStack stack) {
            return item == null || stack.is(item);
        }

    }

    /** 路径的独立随机质量、随机触发上界或未量化的世界依赖。 */
    public enum Trigger { INDEPENDENT, UPPER_BOUND, WORLD_FACT }

    /** 修改器对产物的操作及子表的输出方式。 */
    public enum Operation {
        APPEND, APPEND_INDEPENDENT_ITEMS, REPLACE, APPEND_RAW_TABLE, APPEND_FRESH_RAW_TABLE, APPEND_SPLIT_TABLE,
        REPLACE_NONEMPTY_RAW_TABLE, REMOVE_ITEM, APPEND_CANDIDATES, REPLACE_CANDIDATES, UNKNOWN_APPEND, UNKNOWN_REPLACE, UNKNOWN;

        /** 此操作需要保守求值。 */
        public boolean opaque() {
            return switch (this) {
                case UNKNOWN_APPEND, UNKNOWN_REPLACE, UNKNOWN, APPEND_CANDIDATES, REPLACE_CANDIDATES -> true;
                default -> false;
            };
        }

        /** 该操作仍可能产生路径中未枚举的物品。 */
        public boolean openOutputs() {
            return this == UNKNOWN || this == UNKNOWN_APPEND || this == UNKNOWN_REPLACE;
        }
    }
}
