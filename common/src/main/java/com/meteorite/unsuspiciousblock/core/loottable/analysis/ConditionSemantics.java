package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.meteorite.unsuspiciousblock.core.loottable.simulation.ScenarioParams;
import com.meteorite.unsuspiciousblock.platform.Services;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 冻结后仍可解释的叶子事实，供场景支持集判断和概率绑定共用。 */
public sealed interface ConditionSemantics {
    /** 未覆盖的规则及原因。 */
    record Unknown(String reason) implements ConditionSemantics {
    }

    /** 环境真值由签发条件身份和输入中的勾选集合决定。 */
    record Controlled(Control mode) implements ConditionSemantics {
        public enum Control { ENVIRONMENT, LOCATION, HYPOTHETICAL, PLAYER_CONTEXT, WORLD }

        public Controlled(boolean explicit) {
            this(explicit ? Control.LOCATION : Control.ENVIRONMENT);
        }

        /** 需要正反两种覆盖的条件。 */
        public boolean explicit() {
            return mode != Control.ENVIRONMENT;
        }

        /** 读取场景覆盖，未指定的世界事实保持未知。 */
        public @Nullable Boolean outcome(boolean positive, boolean negative) {
            if (positive) return true;
            if (negative) return false;
            return switch (mode) {
                case ENVIRONMENT -> Boolean.FALSE;
                case PLAYER_CONTEXT -> Boolean.TRUE;
                case LOCATION, HYPOTHETICAL, WORLD -> null;
            };
        }
    }

    /** 与原版 nextFloat 的严格小于比较使用同一个门槛。 */
    record Chance(float probability) implements ConditionSemantics {
    }

    /** 两端均可绑定的原版 uniform 浮点门槛。 */
    record UniformChance(float min, float max) implements ConditionSemantics {
        private static final float LAST_RANDOM_FLOAT = Math.nextDown(1F);

        /** 原版浮点运算下可抽到的最大门槛。 */
        public float lastThreshold() {
            return min >= max ? min : LAST_RANDOM_FLOAT * (max - min) + min;
        }
    }

    /** 通过率依赖宿主是否提供爆炸半径。 */
    record SurvivesExplosion() implements ConditionSemantics {
    }

    /** 攻击者缺席时使用基础门槛，其他情况依赖攻击者装备。 */
    record AttackerChance(float unenchantedChance) implements ConditionSemantics {
    }

    /** 按工具普通附魔等级取档，超出最后一档时沿用最后一档。 */
    record EnchantedChance(ResourceLocation enchantment, List<Float> probabilities) implements ConditionSemantics {
        public EnchantedChance {
            probabilities = List.copyOf(probabilities);
        }

        /** 给定附魔等级的随机门槛；空概率档缺少可用事实。 */
        public @Nullable Float threshold(int level) {
            return probabilities.isEmpty() ? null : probabilities.get(Math.min(level, probabilities.size() - 1));
        }
    }

    /** 一个附魔子谓词要求集合中至少一个实际存在的附魔满足等级范围。 */
    record EnchantmentRequirement(Set<ResourceLocation> ids, boolean anyEnchantment, int min, int max) {
        public EnchantmentRequirement {
            ids = Set.copyOf(ids);
        }

        public boolean matches(Map<ResourceLocation, Integer> levels) {
            return levels.entrySet().stream().anyMatch(entry -> (anyEnchantment || entry.getValue() > 0 && ids.contains(entry.getKey()))
                    && entry.getValue() >= min && entry.getValue() <= max);
        }
    }

    /** 普通附魔和存储附魔分别读取各自的组件。场景输入只修改普通附魔。 */
    enum EnchantmentComponent {
        APPLIED(DataComponents.ENCHANTMENTS),
        STORED(DataComponents.STORED_ENCHANTMENTS);

        private final DataComponentType<ItemEnchantments> type;

        EnchantmentComponent(DataComponentType<ItemEnchantments> type) {
            this.type = type;
        }

        /** 读取组件及以注册 ID 表示的等级，缺少组件时返回 null。 */
        public @Nullable Map<ResourceLocation, Integer> levels(ItemStack stack) {
            var component = stack.get(type);
            if (component == null) return null;
            Map<ResourceLocation, Integer> levels = new LinkedHashMap<>();
            component.entrySet().forEach(entry -> entry.getKey().unwrapKey().ifPresent(key ->
                    levels.put(key.location(), entry.getIntValue())));
            return Map.copyOf(levels);
        }
    }

    /** 即使要求列表为空，对应组件也必须存在。 */
    record EnchantmentPredicate(EnchantmentComponent component, List<EnchantmentRequirement> requirements) {
        public EnchantmentPredicate {
            requirements = List.copyOf(requirements);
        }

        boolean matches(@Nullable Map<ResourceLocation, Integer> levels) {
            return levels != null && requirements.stream().allMatch(requirement -> requirement.matches(levels));
        }
    }

    /** 平台工具能力使用同一个注册名绑定实际工具栈。 */
    record ToolAbility(String name) implements ConditionSemantics {
        /** 读取工具栈当前组件下的能力。 */
        public boolean matches(ItemStack stack) {
            return Services.PLATFORM.canPerformLootAbility(stack, name);
        }
    }

    /** 工具谓词保存已知约束，以及仍需原版物品谓词才能解释的原因。 */
    record ToolPredicate(Set<ResourceLocation> items, boolean anyItem, int minCount, int maxCount,
                         List<EnchantmentPredicate> components, Set<String> unboundConstraints)
            implements ConditionSemantics {
        public ToolPredicate {
            items = Set.copyOf(items);
            components = List.copyOf(components);
            unboundConstraints = Set.copyOf(unboundConstraints);
        }

        public ToolPredicate(Set<ResourceLocation> items, boolean anyItem, int minCount, int maxCount,
                             List<EnchantmentRequirement> enchantments, boolean requiresEnchantmentsComponent,
                             boolean partial) {
            this(items, anyItem, minCount, maxCount, requiresEnchantmentsComponent || !enchantments.isEmpty()
                    ? List.of(new EnchantmentPredicate(EnchantmentComponent.APPLIED, enchantments)) : List.of(),
                    partial ? Set.of("item_predicate") : Set.of());
        }

        /** 返回所有组件涉及的附魔条件。 */
        public List<EnchantmentRequirement> enchantments() {
            return components.stream().flatMap(component -> component.requirements().stream()).toList();
        }

        /** 返回受普通附魔控制影响的约束。 */
        public List<EnchantmentRequirement> appliedEnchantments() {
            return components.stream().filter(predicate -> predicate.component() == EnchantmentComponent.APPLIED)
                    .flatMap(predicate -> predicate.requirements().stream()).toList();
        }

        /** 检查该谓词是否要求普通附魔组件存在。 */
        public boolean requiresEnchantmentsComponent() {
            return components.stream().anyMatch(predicate -> predicate.component() == EnchantmentComponent.APPLIED);
        }

        /** 检查该谓词是否存在场景尚未绑定的约束。 */
        public boolean partial() {
            return !unboundConstraints.isEmpty();
        }

        /** 服务端读取已绑定工具。已知条件可先确定失败，再判断剩余约束。 */
        public ConditionTree.Truth matches(ItemStack stack) {
            if (!matchesItem(BuiltInRegistries.ITEM.getKey(stack.getItem()), stack.getCount())
                    || components.stream().anyMatch(predicate -> !predicate.matches(predicate.component().levels(stack)))) {
                return ConditionTree.Truth.FALSE;
            }
            return unboundConstraints.isEmpty() ? ConditionTree.Truth.TRUE : ConditionTree.Truth.UNKNOWN;
        }

        ConditionTree.Truth matches(ScenarioParams params) {
            ItemStack base = new ItemStack(BuiltInRegistries.ITEM.get(params.toolId()));
            if (!matchesItem(params.toolId(), base.getCount()) || components.stream().anyMatch(predicate ->
                    !predicate.matches(params.toolEnchantmentComponent(predicate.component(), base)))) {
                return ConditionTree.Truth.FALSE;
            }
            return unboundConstraints.isEmpty() ? ConditionTree.Truth.TRUE : ConditionTree.Truth.UNKNOWN;
        }

        private boolean matchesItem(ResourceLocation id, int count) {
            // ItemStack#is(HolderSet) 按当前物品身份判断，包括空栈映射到的 air。
            return (anyItem || items.contains(id)) && count >= minCount && count <= maxCount;
        }
    }

    /** 当前输入与宿主事实下，指定极性是否存在触发机会。 */
    static ConditionTree.Truth evaluate(ConditionSemantics semantics, ScenarioParams params, boolean negated,
                                        boolean hasTool, boolean mayHaveExplosionRadius, boolean mayHaveAttacker,
                                        @Nullable HolderLookup.Provider registries) {
        return switch (semantics) {
            case Chance(float probability) -> chance(probability, negated);
            case UniformChance uniform -> chance(negated ? uniform.min() : uniform.lastThreshold(), negated);
            case SurvivesExplosion ignored -> mayHaveExplosionRadius
                    ? ConditionTree.Truth.UNKNOWN : ConditionTree.Truth.of(!negated);
            case AttackerChance(float base) -> mayHaveAttacker
                    ? ConditionTree.Truth.UNKNOWN : chance(base, negated);
            case EnchantedChance fact -> {
                int level = hasTool ? params.effectiveToolEnchantments().getOrDefault(fact.enchantment(), 0) : 0;
                Float threshold = fact.threshold(level);
                yield threshold == null ? ConditionTree.Truth.UNKNOWN : chance(threshold, negated);
            }
            case ToolAbility ability -> {
                if (!hasTool) yield ConditionTree.Truth.of(negated);
                if (registries == null && !params.toolEnchantments().isEmpty()) yield ConditionTree.Truth.UNKNOWN;
                yield ConditionTree.Truth.of(ability.matches(params.createToolStack(registries)) != negated);
            }
            case ToolPredicate predicate -> {
                if (!hasTool) yield ConditionTree.Truth.of(negated);
                ConditionTree.Truth matches = predicate.matches(params);
                yield matches == ConditionTree.Truth.UNKNOWN ? matches
                        : ConditionTree.Truth.of((matches == ConditionTree.Truth.TRUE) != negated);
            }
            case Controlled ignored -> ConditionTree.Truth.UNKNOWN;
            case Unknown ignored -> ConditionTree.Truth.UNKNOWN;
        };
    }

    /** 评估没有表宿主信息的独立工具场景。 */
    static ConditionTree.Truth evaluate(ConditionSemantics semantics, ScenarioParams params, boolean negated) {
        return evaluate(semantics, params, negated, true, true, true, null);
    }

    private static ConditionTree.Truth chance(float probability, boolean negated) {
        if (!Float.isFinite(probability)) return ConditionTree.Truth.UNKNOWN;
        return ConditionTree.Truth.of(negated ? probability < 1 : probability > 0);
    }
}
