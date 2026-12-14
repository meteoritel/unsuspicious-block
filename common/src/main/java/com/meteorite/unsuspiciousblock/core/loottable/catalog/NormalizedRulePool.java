package com.meteorite.unsuspiciousblock.core.loottable.catalog;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionDisplayRow;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionSemantics;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionTree;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionEffectKind;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.FunctionFidelity;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootFunctionInfo;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.LootTableCatalog.TableDefinition;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;

/** 一代目录的有序规则节点与共享切片，索引按构建时的首次出现顺序分配。 */
public final class NormalizedRulePool {
    private final Arena<LootConditionInfo> conditions;
    private final Arena<LootFunctionInfo> functions;
    private final List<IndexSlice<LootConditionInfo>> conditionChildren;
    private final List<FunctionLinks> functionLinks;

    private NormalizedRulePool(Builder builder) {
        this.conditions = builder.conditions;
        this.functions = builder.functions;
        this.conditionChildren = List.copyOf(builder.conditionChildren);
        this.functionLinks = List.copyOf(builder.functionLinks);
    }

    /** 供详情编码按索引读取唯一条件节点。 */
    public LootConditionInfo condition(int index) {
        return conditions.nodes.get(index);
    }

    /** 供详情编码按索引读取唯一函数节点。 */
    public LootFunctionInfo function(int index) {
        return functions.nodes.get(index);
    }

    /** 保留条件逻辑树的操作数顺序。 */
    public IndexSlice<LootConditionInfo> conditionChildren(int index) {
        return conditionChildren.get(index);
    }

    /** 保留函数自身的条件和有序执行子树。 */
    public FunctionLinks functionLinks(int index) {
        return functionLinks.get(index);
    }

    /** 函数条件与子函数使用各自池中的索引。 */
    public record FunctionLinks(IndexSlice<LootConditionInfo> conditions, IndexSlice<LootFunctionInfo> children) {}

    /** 单表详情可达的代次索引，按池顺序枚举以便重编号。 */
    public record TableView(List<Integer> conditions, List<Integer> functions) {
        public TableView {
            conditions = List.copyOf(conditions);
            functions = List.copyOf(functions);
        }
    }

    /** 收集静态表详情引用的规则子图，子节点先于父节点分配索引。 */
    @SuppressWarnings("unused")
    public TableView tableView(TableDefinition table) {
        BitSet conditionIds = new BitSet();
        BitSet functionIds = new BitSet();
        for (var item : table.items()) {
            for (var path : item.acquisitionPaths()) {
                addIds(conditionIds, path.entryConditions(), conditions);
                addIds(conditionIds, path.inheritedConditions(), conditions);
                addIds(functionIds, path.functions(), functions);
            }
        }
        table.childTableProbabilities().forEach(child -> addIds(conditionIds, child.conditions(), conditions));
        table.modifierNotices().notices().forEach(notice -> addIds(conditionIds, notice.conditions(), conditions));
        for (int id = functionIds.length() - 1; id >= 0; id = functionIds.previousSetBit(id - 1)) {
            var links = functionLinks(id);
            addIds(conditionIds, links.conditions(), conditions);
            addIds(functionIds, links.children(), functions);
        }
        for (int id = conditionIds.length() - 1; id >= 0; id = conditionIds.previousSetBit(id - 1)) {
            addIds(conditionIds, conditionChildren(id), conditions);
        }
        return new TableView(conditionIds.stream().boxed().toList(), functionIds.stream().boxed().toList());
    }

    private static <T> void addIds(BitSet ids, List<T> rules, Arena<T> arena) {
        if (rules.isEmpty()) return;
        var slice = (IndexSlice<?>) rules;
        if (slice.arena != arena) throw new IllegalArgumentException("Rules belong to a different catalog generation");
        for (int id : slice.ids) ids.set(id);
    }

    /** 同时提供索引和规则只读列表，让场景分析与现行编码器直接读取池中的节点。 */
    public static final class IndexSlice<T> extends AbstractList<T> implements RandomAccess {
        private final Arena<T> arena;
        private final int[] ids;

        private IndexSlice(Arena<T> arena, int[] ids) {
            this.arena = arena;
            this.ids = ids;
        }

        /** 取得序列中指定位置的代次规则索引。 */
        public int indexAt(int position) {
            return ids[position];
        }

        /** 解析序列中的规则，供既有列表消费者读取。 */
        @Override
        public T get(int index) {
            return arena.nodes.get(indexAt(index));
        }

        /** 有序规则引用数，包含具有执行语义的重复项。 */
        @Override
        public int size() {
            return ids.length;
        }
    }

    private static final class Arena<T> {
        private List<T> nodes = new ArrayList<>();
    }

    // 客户端解码与运行时发现仍可传入普通列表。
    static <T> List<T> freeze(List<T> rules) {
        return rules instanceof IndexSlice<?> ? rules : List.copyOf(rules);
    }

    /** 仅构建期保留值键与切片查找表，冻结后由只读目录持有规则节点。 */
    public static final class Builder {
        private final Arena<LootConditionInfo> conditions = new Arena<>();
        private final Arena<LootFunctionInfo> functions = new Arena<>();
        private final Map<ConditionKey, Integer> conditionIds = new HashMap<>();
        private final Map<FunctionKey, Integer> functionIds = new HashMap<>();
        private final Map<LootConditionInfo, Integer> analyzedConditions = new IdentityHashMap<>();
        private final Map<LootFunctionInfo, Integer> analyzedFunctions = new IdentityHashMap<>();
        private final Map<Sequence, IndexSlice<LootConditionInfo>> conditionSlices = new HashMap<>();
        private final Map<Sequence, IndexSlice<LootFunctionInfo>> functionSlices = new HashMap<>();
        private final Map<ConditionMerge, IndexSlice<LootConditionInfo>> conditionMerges = new HashMap<>();
        private final List<IndexSlice<LootConditionInfo>> conditionChildren = new ArrayList<>();
        private final List<FunctionLinks> functionLinks = new ArrayList<>();

        /** 取得同代有序条件切片，复用已登记的分析节点。 */
        public IndexSlice<LootConditionInfo> conditions(List<LootConditionInfo> rules) {
            if (rules instanceof IndexSlice<?> slice && slice.arena == conditions) {
                return (IndexSlice<LootConditionInfo>) rules;
            }
            return slice(conditions, conditionSlices, rules.stream().mapToInt(this::conditionId).toArray());
        }

        /** 连接父级与当前事件的条件，保持原有的从外到内顺序。 */
        public IndexSlice<LootConditionInfo> appendConditions(List<LootConditionInfo> prefix, List<LootConditionInfo> local) {
            return concat(conditions(prefix), conditions(local), conditionSlices);
        }

        /** 注入入口以条件身份合并，复用同一注入边与父路径组合的切片。 */
        public IndexSlice<LootConditionInfo> mergeConditions(List<LootConditionInfo> edge, List<LootConditionInfo> inherited) {
            var first = conditions(edge);
            var second = conditions(inherited);
            var key = new ConditionMerge(new Sequence(first.ids), new Sequence(second.ids));
            return conditionMerges.computeIfAbsent(key, ignored -> conditions(CatalogProjection.mergeConditions(first, second)));
        }

        /** 取得同代有序函数切片，保留执行顺序与重复次数。 */
        public IndexSlice<LootFunctionInfo> functions(List<LootFunctionInfo> rules) {
            if (rules instanceof IndexSlice<?> slice && slice.arena == functions) {
                return (IndexSlice<LootFunctionInfo>) rules;
            }
            return slice(functions, functionSlices, rules.stream().mapToInt(this::functionId).toArray());
        }

        // 分析入口缓存登记后的描述；逐物品的特化只保留驻留结果。
        LootFunctionInfo function(LootFunctionInfo info) {
            return functions.nodes.get(functionId(info));
        }

        /** 内层事件先执行本地函数，再复用外层调用的函数索引。 */
        public IndexSlice<LootFunctionInfo> prependFunctions(List<LootFunctionInfo> local, List<LootFunctionInfo> outer) {
            return concat(functions(local), functions(outer), functionSlices);
        }

        /** 通知与静态路径共用条件节点，通知顺序仍由规则捕获决定。 */
        public ModifierNotice.Summary notices(ModifierNotice.Summary summary) {
            return new ModifierNotice.Summary(summary.notices().stream().map(notice ->
                    new ModifierNotice(notice.id(), notice.owner(), notice.source(), notice.impact(), notice.worldDependent(),
                            conditions(notice.conditions()), notice.diagnostic())).toList(), summary.omitted());
        }

        /** 封存代次，公开的路径切片保持原身份且只解析已冻结的节点。 */
        public NormalizedRulePool build() {
            conditions.nodes = List.copyOf(conditions.nodes);
            functions.nodes = List.copyOf(functions.nodes);
            return new NormalizedRulePool(this);
        }

        private int conditionId(LootConditionInfo info) {
            Integer id = analyzedConditions.get(info);
            if (id != null) return id;
            var children = conditions(info.logicChildren());
            var key = new ConditionKey(info.conditionType(), info.identity(), info.kind(), new Sequence(children.ids),
                    info.description(), info.probability(), info.displayRows(), info.metadata(), info.semantics(),
                    info.source() != null);
            int index = conditionIds.computeIfAbsent(key, ignored -> {
                int next = conditions.nodes.size();
                var node = new LootConditionInfo(info.conditionType(), info.description(), info.probability(),
                        info.kind(), children, info.displayRows(), info.metadata(), info.source(), info.identity(), info.semantics());
                conditions.nodes.add(node);
                conditionChildren.add(children);
                analyzedConditions.put(node, next);
                return next;
            });
            analyzedConditions.put(info, index);
            return index;
        }

        private int functionId(LootFunctionInfo info) {
            Integer id = analyzedFunctions.get(info);
            if (id != null) return id;
            var links = new FunctionLinks(conditions(info.conditions()), functions(info.children()));
            var key = new FunctionKey(info.functionType(), info.fidelity(), info.effect(),
                    new Sequence(links.conditions().ids), new Sequence(links.children().ids),
                    info.metadata(), info.staticCount(), info.description());
            return functionIds.computeIfAbsent(key, ignored -> {
                int next = functions.nodes.size();
                var node = new LootFunctionInfo(info.functionType(), info.description(), info.fidelity(), info.effect(),
                        links.conditions(), links.children(), info.metadata(), info.staticCount());
                functions.nodes.add(node);
                functionLinks.add(links);
                analyzedFunctions.put(node, next);
                return next;
            });
        }

        private static <T> IndexSlice<T> concat(IndexSlice<T> first, IndexSlice<T> second,
                                                Map<Sequence, IndexSlice<T>> slices) {
            if (first.isEmpty()) return second;
            if (second.isEmpty()) return first;
            int[] ids = Arrays.copyOf(first.ids, first.size() + second.size());
            System.arraycopy(second.ids, 0, ids, first.size(), second.size());
            return slice(first.arena, slices, ids);
        }

        private static <T> IndexSlice<T> slice(Arena<T> arena, Map<Sequence, IndexSlice<T>> slices, int[] ids) {
            return slices.computeIfAbsent(new Sequence(ids), ignored -> new IndexSlice<>(arena, ids));
        }

    }

    // 共享切片本身用于列表读取；驻留键按索引值比较，不遍历分析节点。
    private record Sequence(int[] ids) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Sequence(var indices) && Arrays.equals(ids, indices);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(ids);
        }
    }

    private record ConditionMerge(Sequence edge, Sequence inherited) {}

    private record ConditionKey(ResourceLocation type, ConditionIdentity identity, ConditionTree.Kind kind,
                                Sequence children, Component description, @Nullable Float probability,
                                List<ConditionDisplayRow> rows, Map<String, String> metadata, ConditionSemantics semantics,
                                boolean hasSource) {}

    private record FunctionKey(ResourceLocation type, FunctionFidelity fidelity, FunctionEffectKind effect,
                               Sequence conditions, Sequence children, Map<String, String> metadata,
                               @Nullable LootFunctionInfo.StaticCount count,
                               Component description) {}
}
