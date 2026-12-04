package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

/** 已绑定场景的概率规则。抽取时只操作隔离的物品副本。 */
record LootProgram(Table root, List<Modifier> modifiers) {
    @SuppressWarnings("deprecation")
    static ItemStack copyForFunction(ItemStack stack) {
        if (!stack.isEmpty()) return stack.copy();
        if (stack == ItemStack.EMPTY) return new ItemStack(Items.AIR, 0);
        // 计数归零后，下一条 set_count 仍可恢复同一物品及其组件。
        return new ItemStack(Objects.requireNonNull(stack.item).builtInRegistryHolder(), 0, stack.components.asPatch());
    }

    record Table(List<Pool> pools, List<Function> functions, @Nullable LootProgramCompiler.TableCall address) {
        Table(List<Pool> pools, List<Function> functions) {
            this(pools, functions, null);
        }

        static final Table EMPTY = new Table(List.of(), List.of());
    }

    record Gate(double lower, double chance, UnknownReason reason, boolean conditionRange) {
        static final Gate NEVER = probability(0);
        static final Gate ALWAYS = probability(1);
        static final Gate OPAQUE = new Gate(1, UnknownReason.UNSUPPORTED_EXECUTION);

        Gate(double upper, UnknownReason reason) {
            this(reason == null ? upper : 0, upper, reason, false);
        }

        static Gate probability(double chance) {
            return new Gate(chance, chance, null, false);
        }

        static Gate randomCondition(double lower, double upper) {
            return lower == upper ? probability(lower) : new Gate(lower, upper, UnknownReason.BOUNDED_TRIGGER, true);
        }

        boolean known() { return reason == null; }
        private boolean independent() { return known() || conditionRange; }

        Gate and(Gate other) {
            if (chance == 0 || other.chance == 0) return NEVER;
            if (known() && other.known()) return probability(chance * other.chance);
            if (independent() && other.independent()) return randomCondition(lower * other.lower, chance * other.chance);
            return new Gate(Math.min(chance, other.chance), UnknownReason.limitingCause(reason, other.reason));
        }

        Gate or(Gate other) {
            if (equals(ALWAYS) || other.equals(ALWAYS)) return ALWAYS;
            if (known() && other.known()) return probability(LootProbabilityMath.union(chance, other.chance));
            if (independent() && other.independent()) {
                return randomCondition(LootProbabilityMath.union(lower, other.lower),
                        LootProbabilityMath.union(chance, other.chance));
            }
            return new Gate(1, UnknownReason.limitingCause(reason, other.reason));
        }

        Gate not() {
            if (known()) return probability(1 - chance);
            if (conditionRange) return randomCondition(1 - chance, 1 - lower);
            return new Gate(1, reason);
        }
    }

    record Pool(Gate gate, Map<Integer, Double> rolls, List<Entry> entries, List<Function> functions, boolean opaque) {
        Pool(Gate gate, Map<Integer, Double> rolls, List<Entry> entries, List<Function> functions) {
            this(gate, rolls, entries, functions, false);
        }
    }

    record Entry(Gate gate, LootExpansion mode, List<Entry> children, List<Ticket> tickets) {}

    record Ticket(int weight, List<ItemStack> items, Call child, List<Function> functions) {}

    record Call(@Nullable LootCallSite site, Table table) {
        @Nullable ResourceLocation id() {
            return site == null ? null : site.target();
        }

        boolean split() {
            return site != null && site.kind() == LootCallSite.Kind.MODIFIER_SPLIT_RAW;
        }
    }

    record Function(Gate gate, List<Outcome> outcomes,
                    @Nullable StackOutcomes stackOutcomes, int maximumOutcomes,
                    @Nullable UnknownReason uncertainty, @Nullable Item uncertainReplacement,
                    @Nullable Tag input) {
        Function(Gate gate, List<Outcome> outcomes) {
            this(gate, outcomes, null, outcomes.size(), null, null, null);
        }

        static Function dynamic(Gate gate, int maximumOutcomes, StackOutcomes outcomes) {
            return new Function(gate, List.of(), outcomes, maximumOutcomes, null, null, null);
        }

        static Function uncertain(Gate gate, @Nullable Item replacement) {
            return new Function(gate, List.of(), null, 0, UnknownReason.UNSUPPORTED_EXECUTION, replacement, null);
        }

        static Function levelEnchantments(Gate gate, StackOutcomes outcomes, UnknownReason reason) {
            return new Function(gate, List.of(), outcomes, 2, reason, Items.ENCHANTED_BOOK, null);
        }

        Function withInput(Tag value) {
            return new Function(gate, outcomes, stackOutcomes, maximumOutcomes, uncertainty, uncertainReplacement, value);
        }

        List<Outcome> outcomes(ItemStack stack) {
            return stackOutcomes == null ? outcomes : stackOutcomes.resolve(stack);
        }
    }

    @FunctionalInterface
    interface StackOutcomes {
        List<Outcome> resolve(ItemStack stack);
    }

    record Outcome(double chance, UnaryOperator<ItemStack> transform, CountEffect count) {
        Outcome(double chance, UnaryOperator<ItemStack> transform) {
            this(chance, transform, new CountEffect(true, 0));
        }
    }

    record CountEffect(boolean add, int value) {
        int upperBound(int incoming) {
            return Math.clamp((add ? (long) incoming : 0) + (add ? Math.max(value, 0) : value),
                    0, Integer.MAX_VALUE);
        }
    }

    record Modifier(ResourceLocation id, List<Effect> paths, boolean disjoint, Gate outer, double unchangedMass) {
        boolean readsList() {
            return paths.size() > 1 || !paths.getFirst().tests().isEmpty();
        }
    }

    record Effect(Gate gate, Operation operation, List<ItemStack> items, List<Call> draws,
                  double itemChance, List<LootModifierRule.InputTest> tests, @Nullable Item removedItem,
                  @Nullable String inlineSource, List<Item> possibleItems, List<Item> identityItems, List<IndexedDraw> indexedDraws,
                  List<WeightedDraw> weightedDraws) {}

    record IndexedDraw(int randomIndex, List<Item> choices) {}
    record WeightedDraw(List<WeightedChoice> choices, double weight, boolean fixed, long rankCount) {}
    record WeightedChoice(double weight, List<ItemStack> items, List<Item> identityItems) {}
}
