package com.meteorite.unsuspiciousblock.core.loottable.simulation;

import com.meteorite.unsuspiciousblock.core.loottable.analysis.ConditionIdentity;
import com.meteorite.unsuspiciousblock.core.loottable.source.LootExpansion;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.UnknownReason;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology;
import com.meteorite.unsuspiciousblock.core.loottable.catalog.CatalogTopology.Route;
import com.meteorite.unsuspiciousblock.core.loottable.graph.LootCallSite;
import net.minecraft.advancements.critereon.ItemPredicate;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

/** 已绑定场景的概率规则。抽取时只操作隔离的物品副本。 */
record LootProgram(Table root, List<Modifier> modifiers, boolean splitRoot) {
    enum Operation {
        APPEND, REPLACE, REPLACE_IF_NONEMPTY, REMOVE_ITEM, UNKNOWN_APPEND, UNKNOWN_REPLACE, UNKNOWN;

        boolean opaque() {
            return switch (this) {
                case UNKNOWN_APPEND, UNKNOWN_REPLACE, UNKNOWN -> true;
                default -> false;
            };
        }
    }
    LootProgram(Table root, List<Modifier> modifiers) {
        this(root, modifiers, true);
    }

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

    record Gate(double lower, double chance, UnknownReason reason, boolean conditionRange,
                @Nullable FactExpression fact, boolean estimated, boolean unreadableCondition, boolean marginal) {
        static final Gate NEVER = probability(0);
        static final Gate ALWAYS = probability(1);
        static final Gate OPAQUE = new Gate(1, UnknownReason.UNSUPPORTED_EXECUTION);

        Gate(double upper, UnknownReason reason) {
            this(reason == null ? upper : 0, upper, reason, false);
        }

        Gate(double lower, double chance, UnknownReason reason, boolean conditionRange) {
            this(lower, chance, reason, conditionRange, null, false, false, false);
        }

        static Gate fact(ConditionIdentity name, UnknownReason reason) {
            return new Gate(0, 1, reason, false, new FactValue(name, reason), false, false, false);
        }

        Gate resolve(Map<ConditionIdentity, Boolean> known) {
            return fact == null ? this : fact.resolve(known).withUnreadableCondition(unreadableCondition);
        }

        List<ConditionIdentity> facts() {
            if (fact == null) return List.of();
            var facts = new LinkedHashSet<ConditionIdentity>();
            fact.collect(facts);
            return List.copyOf(facts);
        }

        private Gate constrain(Gate fallback, FactExpression expression) {
            return new Gate(fallback.lower, fallback.chance, fallback.reason, fallback.conditionRange, expression,
                    fallback.estimated, fallback.unreadableCondition, fallback.marginal);
        }

        static Gate probability(double chance) {
            return new Gate(chance, chance, null, false);
        }

        static Gate randomCondition(double lower, double upper) {
            return lower == upper ? probability(lower) : new Gate(lower, upper, UnknownReason.BOUNDED_TRIGGER, true);
        }

        static Gate estimate(double chance, boolean marginal) {
            return new Gate(chance, chance, null, false, null, true, false, marginal);
        }

        private Gate derived(Gate other, Gate result) {
            if (marginal || other.marginal) {
                return new Gate(result.lower, result.chance, result.reason, result.conditionRange,
                        result.fact, true, result.unreadableCondition, true);
            }
            return result.withEstimate(estimated || other.estimated);
        }

        Gate withEstimate(boolean dependency) {
            return dependency && !estimated
                    ? new Gate(lower, chance, reason, conditionRange, fact, true, unreadableCondition, marginal) : this;
        }

        Gate withUnreadableCondition(boolean unreadable) {
            return unreadable && !unreadableCondition && !impossible()
                    ? new Gate(lower, chance, reason, conditionRange, fact, estimated, true, marginal) : this;
        }

        boolean impossible() {
            return equals(NEVER);
        }

        boolean known() { return reason == null; }
        private boolean independent() { return known() || conditionRange; }

        Gate and(Gate other) {
            if (impossible() || other.impossible()) return NEVER;
            if (opposites(other)) return NEVER;
            if (marginal && other.marginal) {
                return derived(other, randomCondition(Math.max(0, lower + other.lower - 1), Math.min(chance, other.chance)));
            }
            if (independent() && other.independent()) {
                return derived(other, randomCondition(lower * other.lower, chance * other.chance));
            }
            var unknown = new Gate(Math.min(chance, other.chance), UnknownReason.limitingCause(reason, other.reason))
                    .withEstimate(estimated || other.estimated);
            return fact == null && other.fact == null ? unknown : constrain(unknown, new FactBinary(this, other, true));
        }

        Gate or(Gate other) {
            if (equals(ALWAYS) || other.equals(ALWAYS)) return ALWAYS;
            if (opposites(other)) return ALWAYS;
            if (marginal && other.marginal) {
                return derived(other, randomCondition(Math.max(lower, other.lower), Math.min(1, chance + other.chance)));
            }
            if (independent() && other.independent()) {
                return derived(other, randomCondition(LootProbabilityMath.union(lower, other.lower),
                        LootProbabilityMath.union(chance, other.chance)));
            }
            var unknown = new Gate(1, UnknownReason.limitingCause(reason, other.reason))
                    .withEstimate(estimated || other.estimated);
            return fact == null && other.fact == null ? unknown : constrain(unknown, new FactBinary(this, other, false));
        }

        private boolean opposites(Gate other) {
            // 只有环境事实共享一次取值。参数相同的随机判定仍各自掷骰。
            return fact instanceof FactValue && other.fact instanceof FactNot(var negated) && fact.equals(negated.fact)
                    || other.fact instanceof FactValue && fact instanceof FactNot(var input) && other.fact.equals(input.fact);
        }

        Gate not() {
            if (independent()) return derived(this, randomCondition(1 - chance, 1 - lower));
            var unknown = new Gate(1 - chance, 1 - lower, reason, false).withEstimate(estimated);
            return fact == null ? unknown : constrain(unknown, new FactNot(this));
        }
    }

    sealed interface FactExpression {
        Gate resolve(Map<ConditionIdentity, Boolean> facts);

        void collect(Set<ConditionIdentity> facts);

        String key();
    }

    record FactValue(ConditionIdentity name, UnknownReason reason) implements FactExpression {
        public Gate resolve(Map<ConditionIdentity, Boolean> facts) {
            Boolean value = facts.get(name);
            return value == null ? Gate.fact(name, reason) : value ? Gate.ALWAYS : Gate.NEVER;
        }

        public void collect(Set<ConditionIdentity> facts) { facts.add(name); }

        public String key() { return name.key() + ":" + reason; }
    }

    record FactBinary(Gate before, Gate after, boolean all) implements FactExpression {
        public Gate resolve(Map<ConditionIdentity, Boolean> facts) {
            var first = before.resolve(facts);
            var second = after.resolve(facts);
            return all ? first.and(second) : first.or(second);
        }

        public void collect(Set<ConditionIdentity> facts) {
            facts.addAll(before.facts());
            facts.addAll(after.facts());
        }

        public String key() {
            return (all ? "all(" : "any(") + gateKey(before) + "," + gateKey(after) + ")";
        }
    }

    record FactNot(Gate input) implements FactExpression {
        public Gate resolve(Map<ConditionIdentity, Boolean> facts) { return input.resolve(facts).not(); }

        public void collect(Set<ConditionIdentity> facts) { facts.addAll(input.facts()); }

        public String key() { return "not(" + gateKey(input) + ")"; }
    }

    private static String gateKey(Gate gate) {
        return gate.fact() == null
                ? gate.lower() + ":" + gate.chance() + ":" + gate.reason() + ":" + gate.estimated() : gate.fact().key();
    }

    record Pool(Gate gate, Map<Integer, Double> rolls, List<Entry> entries, List<Function> functions, boolean opaque) {
        Pool(Gate gate, Map<Integer, Double> rolls, List<Entry> entries, List<Function> functions) {
            this(gate, rolls, entries, functions, false);
        }
    }

    record Entry(Gate gate, LootExpansion mode, List<Entry> children, List<Ticket> tickets) {
        boolean unreadableExpansion() {
            return gate.unreadableCondition() || mode == LootExpansion.OPAQUE
                    || mode != LootExpansion.GROUP && children.stream().anyMatch(Entry::unreadableExpansion);
        }
    }

    record Ticket(int weight, List<ItemStack> items, @Nullable Call child, List<Function> functions,
                  @Nullable UnknownReason opaqueOutput) {
        Ticket(int weight, List<ItemStack> items, @Nullable Call child, List<Function> functions) {
            this(weight, items, child, functions, null);
        }
    }

    record Call(@Nullable LootCallSite site, Table table, List<Modifier> modifiers) {
        Call(@Nullable LootCallSite site, Table table) {
            this(site, table, List.of());
        }

        boolean full() {
            return site != null && site.kind().runsModifiers();
        }

        @Nullable ResourceLocation id() {
            return site == null ? null : site.target();
        }

        boolean split() {
            return full() || site != null && site.kind() == LootCallSite.Kind.MODIFIER_SPLIT_RAW;
        }
    }

    record Function(Gate gate, List<Outcome> outcomes,
                    @Nullable StackOutcomes stackOutcomes, int maximumOutcomes,
                    @Nullable UnknownReason uncertainty, @Nullable Item uncertainReplacement,
                    @Nullable Tag input, StackEffect effect, @Nullable FunctionGroup group,
                    @Nullable StackReplacement replacement) {
        Function(Gate gate, List<Outcome> outcomes) {
            this(gate, outcomes, null, outcomes.size(), null, null, null, StackEffect.NONE, null, null);
        }

        static Function dynamic(Gate gate, int maximumOutcomes, StackOutcomes outcomes) {
            return new Function(gate, List.of(), outcomes, maximumOutcomes, null, null, null, StackEffect.NONE, null, null);
        }

        static Function uncertain(Gate gate, @Nullable Item replacement) {
            return new Function(gate, List.of(), null, 0, UnknownReason.UNSUPPORTED_EXECUTION, replacement, null, StackEffect.NONE, null, null);
        }

        static Function levelEnchantments(Gate gate, StackOutcomes outcomes, UnknownReason reason) {
            return new Function(gate, List.of(), outcomes, 2, reason, Items.ENCHANTED_BOOK, null, StackEffect.NONE, null, null);
        }

        static Function group(Gate gate, List<Function> steps, @Nullable ItemPredicate predicate, @Nullable Tag input) {
            return new Function(gate, List.of(), null, 0, null, null, input, StackEffect.NONE,
                    new FunctionGroup(steps, predicate), null);
        }

        static Function replaceStack(Gate gate, LootCallSite site, Table target, boolean singleOutput) {
            return new Function(gate, List.of(), null, 0, null, null, null, StackEffect.NONE, null,
                    new StackReplacement(site, target, singleOutput));
        }

        Function withInput(Tag value) {
            return new Function(gate, outcomes, stackOutcomes, maximumOutcomes, uncertainty, uncertainReplacement, value, effect, group, replacement);
        }

        Function withEffect(StackEffect value) {
            return new Function(gate, outcomes, stackOutcomes, maximumOutcomes, uncertainty, uncertainReplacement, input, value, group, replacement);
        }

        Function withUncertainty(UnknownReason reason) {
            return new Function(gate, outcomes, stackOutcomes, maximumOutcomes, reason, uncertainReplacement, input, effect, group, replacement);
        }

        List<Outcome> outcomes(ItemStack stack) {
            return stackOutcomes == null ? outcomes : stackOutcomes.resolve(stack);
        }
    }

    record StackReplacement(LootCallSite site, Table target, boolean singleOutput) {}

    record FunctionGroup(List<Function> steps, @Nullable ItemPredicate predicate) {}

    record StackEffect(Set<DataComponentType<?>> reads, Set<DataComponentType<?>> writes,
                       Set<DataComponentType<?>> overwrites, @Nullable Item transfer, boolean readsEntireStack) {
        static final StackEffect NONE = new StackEffect(Set.of(), Set.of(), Set.of());

        StackEffect(Set<DataComponentType<?>> reads, Set<DataComponentType<?>> writes,
                    Set<DataComponentType<?>> overwrites) {
            this(reads, writes, overwrites, null, false);
        }

        StackEffect withTransfer(Item item) {
            return new StackEffect(reads, writes, overwrites, item, readsEntireStack);
        }

        StackEffect readingEntireStack() {
            return new StackEffect(reads, writes, overwrites, transfer, true);
        }

        static StackEffect replace(DataComponentType<?> component) {
            return new StackEffect(Set.of(), Set.of(component), Set.of(component));
        }

        static StackEffect update(DataComponentType<?> component) {
            return new StackEffect(Set.of(component), Set.of(component), Set.of());
        }
    }

    @FunctionalInterface
    interface StackOutcomes {
        List<Outcome> resolve(ItemStack stack);
    }

    record Outcome(double chance, UnaryOperator<ItemStack> transform, CountEffect count, boolean approximate) {
        Outcome(double chance, UnaryOperator<ItemStack> transform) {
            this(chance, transform, new CountEffect(CountOperation.ADD, 0));
        }

        Outcome(double chance, UnaryOperator<ItemStack> transform, CountEffect count) {
            this(chance, transform, count, false);
        }

        Outcome asApproximate() {
            return new Outcome(chance, transform, count, true);
        }
    }

    enum CountOperation { ADD, SET, MULTIPLY, CLAMP }

    record CountEffect(CountOperation operation, int value, int minimum) {
        CountEffect(CountOperation operation, int value) {
            this(operation, value, 0);
        }

        boolean dependsOnInput() {
            return operation != CountOperation.SET;
        }

        int upperBound(int incoming) {
            long upper = switch (operation) {
                case ADD -> (long) incoming + value;
                case SET -> value;
                case MULTIPLY -> (long) incoming * value;
                case CLAMP -> Math.clamp(incoming, minimum, Math.max(minimum, value));
            };
            return Math.clamp(upper, 0, Integer.MAX_VALUE);
        }
    }

    record Modifier(ResourceLocation id, List<Effect> paths, boolean disjoint, Gate outer, double noOpMass,
                    boolean sequential, RuleProvenance provenance) {

        Modifier {
            disjoint = disjoint || paths.size() == 1;
        }

        Modifier withPaths(List<Effect> retained) {
            return new Modifier(id, retained, disjoint, outer, noOpMass, sequential, provenance);
        }

        Modifier step(Effect effect) {
            return new Modifier(id, List.of(effect), true, Gate.ALWAYS, 0, false, provenance);
        }

        String diagnostic() {
            return id + " [" + provenance.tier().name() + "]";
        }

        UnknownReason opaqueReason() {
            return provenance.tier() == RuleProvenance.Tier.OPAQUE_FALLBACK
                    ? UnknownReason.UNMODELED_MODIFIER : UnknownReason.UNSUPPORTED_EXECUTION;
        }

        boolean readsList() {
            return paths.size() > 1 || !paths.getFirst().tests().isEmpty();
        }
    }

    record Effect(Gate gate, Operation operation, List<ItemStack> items, List<Call> draws,
                  double itemChance, List<RuleBranch.InputTest> tests, @Nullable Item removedItem,
                  String injectionOwner, boolean unreadableCondition, List<Item> possibleItems,
                  List<WeightedDraw> weightedDraws, Set<UnknownReason> causes,
                  @Nullable RuleEffect.OpaqueEffect opaqueEffect) {
        Effect withDraws(List<Call> calls) {
            return new Effect(gate, operation, items, calls, itemChance, tests, removedItem, injectionOwner,
                    unreadableCondition, possibleItems, weightedDraws, causes, opaqueEffect);
        }

        @Nullable String inlineSource() {
            return CatalogTopology.injectionSource(injectionOwner);
        }

        Route<LootCallSite> route(Route<LootCallSite> parent) {
            return parent.enterInjection(injectionOwner, unreadableCondition);
        }
    }

    record WeightedDraw(List<WeightedChoice> choices) {}
    record WeightedChoice(Gate gate, double weight, List<ItemStack> items) {}
}
