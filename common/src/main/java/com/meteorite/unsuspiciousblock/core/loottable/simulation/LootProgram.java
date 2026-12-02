package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import com.meteorite.unsuspiciousblock.core.loottable.simulation.LootModifierRule.Operation;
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

    record Table(List<Pool> pools, List<Function> functions) {
        static final Table EMPTY = new Table(List.of(), List.of());
    }

    record Gate(double chance, UnknownReason reason) {
        static final Gate NEVER = new Gate(0, null);
        static final Gate ALWAYS = new Gate(1, null);
        static final Gate OPAQUE = new Gate(1, UnknownReason.UNSUPPORTED_EXECUTION);

        static Gate probability(double chance) {
            return new Gate(chance, null);
        }

        boolean known() { return reason == null; }

        Gate and(Gate other) {
            if (chance == 0 || other.chance == 0) return NEVER;
            double upper = known() && other.known() ? chance * other.chance : Math.min(chance, other.chance);
            return new Gate(upper, UnknownReason.limitingCause(reason, other.reason));
        }

        Gate or(Gate other) {
            if (equals(ALWAYS) || other.equals(ALWAYS)) return ALWAYS;
            if (!known() || !other.known()) return new Gate(1, UnknownReason.limitingCause(reason, other.reason));
            return probability(LootProbabilityMath.union(chance, other.chance));
        }

        Gate not() {
            return known() ? probability(1 - chance) : new Gate(1, reason);
        }
    }

    record Pool(Gate gate, Map<Integer, Double> rolls, List<Entry> entries, List<Function> functions, boolean opaque) {
        Pool(Gate gate, Map<Integer, Double> rolls, List<Entry> entries, List<Function> functions) {
            this(gate, rolls, entries, functions, false);
        }
    }

    record Entry(Gate gate, Expansion mode, List<Entry> children, List<Ticket> tickets) {}

    enum Expansion { LEAF, GROUP, SEQUENCE, ALTERNATIVES, OPAQUE }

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
                    @Nullable UnknownReason uncertainty, @Nullable Item uncertainReplacement) {
        Function(Gate gate, List<Outcome> outcomes) {
            this(gate, outcomes, null, outcomes.size(), null, null);
        }

        static Function dynamic(Gate gate, int maximumOutcomes, StackOutcomes outcomes) {
            return new Function(gate, List.of(), outcomes, maximumOutcomes, null, null);
        }

        static Function uncertain(Gate gate, @Nullable Item replacement) {
            return new Function(gate, List.of(), null, 0, UnknownReason.UNSUPPORTED_EXECUTION, replacement);
        }

        static Function levelEnchantments(Gate gate, StackOutcomes outcomes, UnknownReason reason) {
            return new Function(gate, List.of(), outcomes, 2, reason, Items.ENCHANTED_BOOK);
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

    record Modifier(ResourceLocation id, List<Effect> paths) {
        boolean readsList() {
            return paths.size() > 1 || !paths.getFirst().tests().isEmpty();
        }
    }

    record Effect(Gate gate, Operation operation, List<ItemStack> items, List<Call> draws,
                  double itemChance, List<LootModifierRule.InputTest> tests, @Nullable Item removedItem,
                  @Nullable String inlineSource, List<Item> possibleItems, List<Item> identityItems, List<IndexedDraw> indexedDraws) {}

    record IndexedDraw(int randomIndex, List<Item> choices) {}
}
