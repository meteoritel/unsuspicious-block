package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.parameters.LootContextParam;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

/** 平台已验证的修改器语义，未知实现也占据实际执行顺序中的位置。 */
public record LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, Scope scope, List<Path> paths) {
    public LootModifierRule {
        conditions = List.copyOf(conditions);
        paths = List.copyOf(paths);
    }

    /** 一条完整且互斥的执行路径。列表条件在该修改器收到的列表上判定。 */
    public record Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation,
                       double chance, List<ItemStack> items, @Nullable ResourceLocation child,
                       @Nullable Item removedItem, List<ParameterTest> parameters, List<TableTest> tables) {
        public Path {
            tests = List.copyOf(tests);
            conditions = List.copyOf(conditions);
            items = items.stream().map(ItemStack::copy).toList();
            parameters = List.copyOf(parameters);
            tables = List.copyOf(tables);
        }

        public Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation,
                    double chance, List<ItemStack> items, @Nullable ResourceLocation child, @Nullable Item removedItem) {
            this(tests, conditions, operation, chance, items, child, removedItem, List.of());
        }

        public Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation,
                    double chance, List<ItemStack> items, @Nullable ResourceLocation child, @Nullable Item removedItem,
                    List<ParameterTest> parameters) {
            this(tests, conditions, operation, chance, items, child, removedItem, parameters, List.of());
        }

        /** 构造与 `RandomSource.nextFloat` 比较的路径。 */
        public Path(List<InputTest> tests, List<LootItemCondition> conditions, Operation operation,
                    float threshold, List<ItemStack> items, @Nullable ResourceLocation child, @Nullable Item removedItem,
                    List<ParameterTest> parameters, List<TableTest> tables) {
            this(tests, conditions, operation, LootProbabilityMath.floatChance(threshold), items, child, removedItem, parameters, tables);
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

    /** 构造只由抽取上下文决定的单路径修改器。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, Operation operation,
                            double chance, List<ItemStack> items, @Nullable ResourceLocation child, Scope scope) {
        this(id, conditions, scope, List.of(new Path(List.of(), List.of(), operation, chance, items, child, null)));
    }

    /** 构造使用浮点随机门槛的修改器。适用表可以由条件进一步限定。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, Operation operation,
                            float chance, List<ItemStack> items, @Nullable ResourceLocation child) {
        this(id, conditions, operation, chance, items, child, Scope.ALL);
    }

    /** 使用修改器实际收到的列表。item 为空时观察列表长度，否则观察指定物品是否出现。 */
    public record InputTest(@Nullable Item item, boolean present) {
        /** 判断单个列表元素是否可满足存在性测试。 */
        public boolean observes(ItemStack stack) {
            return item == null || stack.is(item);
        }

        /** 在修改前的列表上判定分支。 */
        public boolean passes(List<ItemStack> items) {
            return items.stream().anyMatch(this::observes) == present;
        }
    }

    /** 绑定可证明的表范围及浮点随机门槛。 */
    public LootModifierRule(ResourceLocation id, List<LootItemCondition> conditions, Operation operation,
                            float chance, List<ItemStack> items, @Nullable ResourceLocation child, Scope scope) {
        this(id, conditions, operation, LootProbabilityMath.floatChance(chance), items, child, scope);
    }

    /** 实现本身可证明的表范围。精确表集合与路径前缀取并集。 */
    public record Scope(boolean all, Set<ResourceLocation> tables, String prefix, boolean requiresPlayer,
                        Set<LootContextParam<?>> required, Set<LootContextParam<?>> absent) {
        public static final Scope ALL = new Scope(true, Set.of(), "");

        public Scope(boolean all, Set<ResourceLocation> tables, String prefix) {
            this(all, tables, prefix, false);
        }

        public Scope(boolean all, Set<ResourceLocation> tables, String prefix, boolean requiresPlayer) {
            this(all, tables, prefix, requiresPlayer, Set.of(), Set.of());
        }

        public Scope {
            tables = Set.copyOf(tables);
            required = Set.copyOf(required);
            absent = Set.copyOf(absent);
        }

        public boolean includes(ResourceLocation id) {
            return all || tables.contains(id) || !prefix.isEmpty() && id.getPath().startsWith(prefix);
        }
    }

    /** 修改器对产物的操作及子表的输出方式。 */
    public enum Operation {
        APPEND, APPEND_INDEPENDENT_ITEMS, REPLACE, APPEND_RAW_TABLE, APPEND_FRESH_RAW_TABLE, APPEND_SPLIT_TABLE,
        REPLACE_NONEMPTY_RAW_TABLE, REMOVE_ITEM,
        CONDITIONAL_APPEND, CONDITIONAL_REPLACE, UNKNOWN_APPEND, OPAQUE_APPEND, UNKNOWN;

        /** 是否可能产生尚无规则表达的列表效果。 */
        public boolean opaque() {
            return this == UNKNOWN || this == OPAQUE_APPEND;
        }
    }
}
