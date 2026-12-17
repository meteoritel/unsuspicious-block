package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootInvocationPlan.FreshContext;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/** 规则对当前战利品列表执行的领域操作。 */
public sealed interface RuleEffect {
    /** 本效果直接产出的固定栈，单选产物由各自选项携带。 */
    default List<ItemStack> items() {
        return List.of();
    }

    /** 按声明顺序保留各票位及其内嵌条件。 */
    default List<Choice> choices() {
        return List.of();
    }

    /** 只有具名调用引入子表依赖。 */
    default @Nullable InvokeTable invocation() {
        return this instanceof InvokeTable call ? call : null;
    }

    /** 开放效果同时描述可能的变更与候选范围。 */
    default @Nullable OpaqueEffect opaque() {
        return this instanceof OpaqueEffect open ? open : null;
    }

    /** 列表删除只匹配指定物品。 */
    default @Nullable Item removedItem() {
        return this instanceof RemoveItem(var item) ? item : null;
    }

    /** 分离已知合并、定向编辑与不透明变更，避免把可能清空误记成必然替换。 */
    sealed interface ListChange permits MergeMode, OpaqueMutationKind, Edit {
        /** 用于稳定的规则指纹。 */
        String name();
    }

    /** 不引入新产物的列表编辑。 */
    enum Edit implements ListChange { KEEP, CLEAR, REMOVE_ITEM }

    /** 每种效果的列表变更由规则模型统一给出。 */
    default ListChange change() {
        return switch (this) {
            case NoOp ignored -> Edit.KEEP;
            case RemoveItem ignored -> Edit.REMOVE_ITEM;
            case AppendItems ignored -> MergeMode.APPEND;
            case ReplaceAll replacement -> replacement.items.isEmpty() ? Edit.CLEAR : MergeMode.REPLACE_ALWAYS;
            case WeightedSelect selection -> selection.mergeMode();
            case InvokeTable call -> call.mergeMode();
            case OpaqueEffect open -> open.mutation();
        };
    }

    /** 保留当前列表。 */
    record NoOp() implements RuleEffect {}

    /** 追加固定物品栈。 */
    record AppendItems(List<ItemStack> items) implements RuleEffect {
        public AppendItems { items = copy(items); }
        @Override public List<ItemStack> items() { return copy(items); }
    }

    /** 整体替换当前列表，空列表表示清空。 */
    record ReplaceAll(List<ItemStack> items) implements RuleEffect {
        public ReplaceAll { items = copy(items); }
        @Override public List<ItemStack> items() { return copy(items); }
    }

    /** 移除指定物品的所有栈。 */
    record RemoveItem(Item item) implements RuleEffect {
        public RemoveItem { Objects.requireNonNull(item); }
    }

    /** 按满足前提的候选权重单选，并将产物合并到当前列表。 */
    record WeightedSelect(List<Choice> choices, MergeMode mergeMode) implements RuleEffect {
        public WeightedSelect {
            choices = List.copyOf(choices);
            Objects.requireNonNull(mergeMode);
            if (mergeMode == MergeMode.REPLACE_IF_NONEMPTY) {
                throw new IllegalArgumentException("Nonempty replacement requires a table invocation");
            }
        }

        public WeightedSelect(List<Choice> choices) { this(choices, MergeMode.APPEND); }
    }

    /** 参与单选的固定权重和产物，空产物仍占选择质量。 */
    record Choice(double weight, List<ItemStack> items, List<LootItemCondition> conditions) {
        public Choice {
            if (!Double.isFinite(weight) || weight <= 0) throw new IllegalArgumentException("Invalid choice weight");
            items = copy(items);
            conditions = List.copyOf(conditions);
        }
        @Override public List<ItemStack> items() { return copy(items); }
    }

    /** 运行具名子表后合并产物，FreshContext 存在时切换上下文。 */
    record InvokeTable(ResourceLocation table, MergeMode mergeMode, LootCallSite.Kind kind,
                       @Nullable FreshContext freshContext) implements RuleEffect {
        public InvokeTable {
            Objects.requireNonNull(table);
            Objects.requireNonNull(mergeMode);
            Objects.requireNonNull(kind);
            if (kind == LootCallSite.Kind.NATIVE_RAW) {
                throw new IllegalArgumentException("Modifier table calls require a modifier call kind");
            }
        }
    }

    /** 仅知道列表变更类别及部分可能产物，候选用于目录和诊断。 */
    record OpaqueEffect(OpaqueMutationKind mutation, ItemScope outputScope,
                        List<ResourceLocation> openCandidates) implements RuleEffect {
        public OpaqueEffect {
            Objects.requireNonNull(mutation);
            Objects.requireNonNull(outputScope);
            openCandidates = openCandidates.stream().distinct().sorted().toList();
            for (var candidate : openCandidates) {
                if (!outputScope.includes(candidate)) {
                    throw new IllegalArgumentException("Candidate outside output scope: " + candidate);
                }
            }
        }

        /** 追加能保证传入的物品栈继续存在。 */
        public boolean preservesInput() {
            return mutation == OpaqueMutationKind.APPEND_ONLY;
        }
    }

    /** 子表回调与宿主原有列表的合并方式。 */
    enum MergeMode implements ListChange { APPEND, REPLACE_ALWAYS, REPLACE_IF_NONEMPTY }

    /** 对未知列表修改能证明的存活约束。 */
    enum OpaqueMutationKind implements ListChange { APPEND_ONLY, REPLACE_OR_CLEAR, ARBITRARY }

    private static List<ItemStack> copy(List<ItemStack> items) {
        return items.stream().map(ItemStack::copy).toList();
    }
}
