package com.meteorite.unsuspiciousblock.platform.loot;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.TableScope;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.TriggerSpec;
import com.meteorite.unsuspiciousblock.platform.mixin.loot.LootModifierConditionsAccess;
import net.minecraft.world.level.storage.loot.predicates.AllOfCondition;
import net.minecraft.world.level.storage.loot.predicates.AnyOfCondition;
import net.minecraft.world.level.storage.loot.predicates.InvertedLootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.neoforged.neoforge.common.loot.IGlobalLootModifier;
import net.neoforged.neoforge.common.loot.LootModifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

record NeoForgeLootOuterConditions(List<LootItemCondition> conditions, TableScope scope, TableScope potentialScope,
                                   List<NeoForgeLootConditionSemantics.Resolved> dependencies) {
    static final TableScope EMPTY = new TableScope.ExactTables(Set.of());
    private static final TableScope ALL = TableScope.Unrestricted.INSTANCE;
    private static final Scope UNRESTRICTED = new Scope(ALL, ALL);

    /** 基类 final apply 对外层数组执行合取，平台可以直接用它约束规则生效范围。 */
    static NeoForgeLootOuterConditions capture(IGlobalLootModifier modifier,
            Function<LootItemCondition, NeoForgeLootConditionSemantics.Resolved> resolve) {
        var conditions = modifier instanceof LootModifier
                ? List.of(((LootModifierConditionsAccess) modifier).unsuspiciousblock$conditions()) : List.<LootItemCondition>of();
        var dependencies = new ArrayList<NeoForgeLootConditionSemantics.Resolved>();
        var scope = intersect(conditions, resolve, dependencies);
        return new NeoForgeLootOuterConditions(conditions, scope.active(), scope.potential(), List.copyOf(dependencies));
    }

    private static Scope intersect(List<LootItemCondition> terms,
            Function<LootItemCondition, NeoForgeLootConditionSemantics.Resolved> resolve,
            List<NeoForgeLootConditionSemantics.Resolved> dependencies) {
        TableScope active = ALL;
        TableScope potential = ALL;
        for (var term : terms) {
            var child = scope(term, resolve, dependencies);
            active = active.intersect(child.active());
            potential = potential.intersect(child.potential());
        }
        return new Scope(active, potential);
    }

    private static Scope scope(LootItemCondition condition,
            Function<LootItemCondition, NeoForgeLootConditionSemantics.Resolved> resolve,
            List<NeoForgeLootConditionSemantics.Resolved> dependencies) {
        return switch (condition) {
            case AllOfCondition all -> intersect(all.terms, resolve, dependencies);
            case AnyOfCondition any -> {
                TableScope active = EMPTY;
                TableScope potential = EMPTY;
                for (var term : any.terms) {
                    var child = scope(term, resolve, dependencies);
                    active = active.union(child.active());
                    potential = potential.union(child.potential());
                }
                yield new Scope(active, potential);
            }
            case InvertedLootItemCondition inverted -> {
                // 否定谓词仍可能依赖配置。正向表域无法表达补集。
                scope(inverted.term(), resolve, dependencies);
                yield UNRESTRICTED;
            }
            case LootItemRandomChanceCondition(var value) when value instanceof ConstantValue(float chance) && chance <= 0 ->
                    new Scope(EMPTY, EMPTY);
            default -> {
                var binding = resolve.apply(condition);
                dependencies.add(binding);
                var semantics = binding.result();
                if (semantics == null) yield UNRESTRICTED;
                TriggerSpec trigger = semantics.trigger();
                var tableScope = semantics.queryScope();
                boolean disabled = trigger != null && trigger.maximum() == 0;
                var possible = binding.currentState() == null ? tableScope : ALL;
                if (disabled && binding.currentState() == null && semantics.cacheable()) possible = EMPTY;
                yield new Scope(disabled ? EMPTY : tableScope, possible);
            }
        };
    }

    private record Scope(TableScope active, TableScope potential) {}
}
