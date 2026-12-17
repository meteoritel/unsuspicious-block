package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.LootConditionInfo;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/** 一个修改器分支的表域、输入前提、触发与列表效果。 */
public record RuleBranch(TableScope scope, List<InputTest> inputTests, List<ContextRequirement> requirements,
                         List<LootItemCondition> conditions, List<LootConditionInfo> prerequisites,
                         TriggerSpec trigger, RuleEffect effect, BranchNotes notes) {
    public RuleBranch {
        Objects.requireNonNull(scope);
        inputTests = List.copyOf(inputTests);
        requirements = List.copyOf(requirements);
        conditions = List.copyOf(conditions);
        prerequisites = List.copyOf(prerequisites);
        Objects.requireNonNull(trigger);
        Objects.requireNonNull(effect);
        Objects.requireNonNull(notes);
    }

    /** 公开 SPI 的普通分支入口。展示注解与显式场景前提各自独立。 */
    public RuleBranch(TableScope scope, List<InputTest> inputTests, List<ContextRequirement> requirements,
                      List<LootItemCondition> conditions, TriggerSpec trigger, RuleEffect effect, BranchNotes notes) {
        this(scope, inputTests, requirements, conditions, List.of(), trigger, effect, notes);
    }

    /** 观察修改器收到的列表，物品缺省时检查是否存在任意栈。 */
    public record InputTest(@Nullable Item item, boolean present) {}

    /** 独立于执行效果的展示说明与完成度资格。 */
    public record BranchNotes(boolean countsForCompletion, List<LootConditionInfo> conditions) {
        public static final BranchNotes DEFAULT = new BranchNotes(true, List.of());

        public BranchNotes { conditions = List.copyOf(conditions); }
    }
}
