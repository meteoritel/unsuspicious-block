package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import com.google.gson.JsonElement;
import com.mojang.serialization.DynamicOps;
import net.minecraft.advancements.critereon.ItemPredicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.loot.functions.FilteredFunction;
import net.minecraft.world.level.storage.loot.functions.FunctionReference;
import net.minecraft.world.level.storage.loot.functions.LimitCount;
import net.minecraft.world.level.storage.loot.functions.LootItemConditionalFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.SequenceFunction;
import net.minecraft.world.level.storage.loot.functions.SetItemCountFunction;
import net.minecraft.world.level.storage.loot.functions.SetItemFunction;
import net.minecraft.world.level.storage.loot.functions.SmeltItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemRandomChanceCondition;
import net.minecraft.world.level.storage.loot.providers.number.BinomialDistributionGenerator;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.NumberProvider;
import net.minecraft.world.level.storage.loot.providers.number.NumberProviders;
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 目录可证明的路径最终数量。 */
public record LootPathQuantity(int min, int max) {
    private static final LootPathQuantity SINGLE = exact(1);
    private static final LootPathQuantity UNKNOWN = new LootPathQuantity(0, Integer.MAX_VALUE);

    /** 从声明的产物栈取得固定数量。 */
    public static LootPathQuantity exact(int count) {
        return new LootPathQuantity(count, count);
    }

    /** 沿原生顺序解释数量及会影响后续数量的物品变换。 */
    public static @Nullable LootPathQuantity evaluate(Item item, List<@Nullable LootItemFunction> functions,
                                                       DynamicOps<JsonElement> ops,
                                                       @Nullable LootFunctionPreviewContext context) {
        var evaluator = new Evaluation(ops, context);
        var state = new State(item, SINGLE);
        for (var function : functions) state = evaluator.apply(state, function);
        return state.quantity().equals(UNKNOWN) ? null : state.quantity();
    }

    private record State(@Nullable Item item, LootPathQuantity quantity) {
        private State union(State other) {
            return new State(item == other.item ? item : null,
                    new LootPathQuantity(Math.min(quantity.min, other.quantity.min),
                            Math.max(quantity.max, other.quantity.max)));
        }
    }

    private static final class Evaluation {
        private final DynamicOps<JsonElement> ops;
        private final @Nullable LootFunctionPreviewContext context;
        private final Set<ResourceLocation> active = new HashSet<>();

        private Evaluation(DynamicOps<JsonElement> ops, @Nullable LootFunctionPreviewContext context) {
            this.ops = ops;
            this.context = context;
        }

        private State apply(State before, @Nullable LootItemFunction function) {
            boolean conditional = false;
            if (function instanceof LootItemConditionalFunction gated) {
                for (var predicate : gated.predicates) {
                    if (predicate instanceof LootItemRandomChanceCondition(ConstantValue(var chance))) {
                        if (chance <= 0) return before;
                        if (chance >= 1) continue;
                    }
                    conditional = true;
                }
            }
            var result = execute(before, function);
            return conditional ? before.union(result) : result;
        }

        private State execute(State before, @Nullable LootItemFunction function) {
            return switch (function) {
                case SequenceFunction sequence -> {
                    var after = before;
                    for (var step : sequence.functions) after = apply(after, step);
                    yield after;
                }
                case FunctionReference reference -> reference(before, reference.name.location());
                case FilteredFunction filtered -> filter(before, filtered);
                case SetItemCountFunction count -> new State(before.item(), before.item() == Items.AIR
                        ? exact(0) : setCount(before.quantity(), count));
                case LimitCount limit -> new State(before.item(), before.item() == Items.AIR
                        ? exact(0) : limit(before.quantity(), limit));
                case SetItemFunction setter -> setItem(before, setter);
                case SmeltItemFunction ignored -> smelt(before);
                case null -> new State(null, UNKNOWN);
                default -> {
                    var info = LootFunctionDescriptions.describe(LootFunctionHandlers.keyOf(function), function, null);
                    yield switch (info.effect()) {
                        case COMPONENT, CONTAINER -> before;
                        case COUNT -> new State(before.item(), UNKNOWN);
                        case ITEM_TRANSFORM, UNKNOWN, WRAPPER -> new State(null, UNKNOWN);
                    };
                }
            };
        }

        private State filter(State before, FilteredFunction filtered) {
            ItemPredicate filter = filtered.filter;
            var item = before.item();
            var quantity = before.quantity();
            var items = filter.items();
            if (item != null && items.isPresent()) {
                var holder = BuiltInRegistries.ITEM.wrapAsHolder(item);
                var air = BuiltInRegistries.ITEM.wrapAsHolder(Items.AIR);
                if (!items.get().contains(holder) && (quantity.min > 0 || !items.get().contains(air))) return before;
                if (quantity.min == 0 && !items.get().contains(air)) item = null;
            }
            var after = apply(before, filtered.modifier);
            boolean always = (item != null || items.isEmpty())
                    && (filter.count().isAny() || quantity.min == quantity.max && filter.count().matches(quantity.min))
                    && filter.components().asPatch().isEmpty() && filter.subPredicates().isEmpty();
            return always ? after : before.union(after);
        }

        private LootPathQuantity limit(LootPathQuantity before, LimitCount function) {
            var fields = LimitCount.CODEC.codec().encodeStart(ops, function).result().orElse(null);
            if (fields == null) return UNKNOWN;
            var range = fields.getAsJsonObject().get("limit");
            if (range.isJsonPrimitive()) {
                int value = Math.max(0, range.getAsInt());
                return exact(value);
            }
            var bounds = range.getAsJsonObject();
            return clamp(before, bounds(provider(bounds.get("min")), Integer.MIN_VALUE),
                    bounds(provider(bounds.get("max")), Integer.MAX_VALUE));
        }

        private @Nullable NumberProvider provider(@Nullable JsonElement value) {
            return value == null ? null : NumberProviders.CODEC.parse(ops, value).getOrThrow();
        }

        private State setItem(State before, SetItemFunction setter) {
            if (before.quantity().max == 0) return new State(Items.AIR, exact(0));
            var item = SetItemFunction.CODEC.codec().encodeStart(ops, setter).result()
                    .map(fields -> fields.getAsJsonObject().get("item").getAsString())
                    .map(ResourceLocation::parse).map(BuiltInRegistries.ITEM::get).orElse(null);
            if (item == Items.AIR) return new State(Items.AIR, exact(0));
            return new State(before.quantity().min == 0 ? null : item, before.quantity());
        }

        private State reference(State before, ResourceLocation id) {
            if (context == null) return new State(null, UNKNOWN);
            if (!active.add(id)) return before;
            try {
                var referenced = context.modifier(id);
                return referenced == null ? before : apply(before, referenced);
            } finally {
                active.remove(id);
            }
        }

        private State smelt(State before) {
            if (before.quantity().max == 0) return before;
            if (before.item() == null || context == null) return new State(null, UNKNOWN);
            return context.smeltingMatches().results(before.item()).stream()
                    .map(result -> new State(result.isEmpty() ? before.item() : before.quantity().min == 0 ? null : result.getItem(),
                            multiply(before.quantity(), LootSmelting.yieldPerInput(result))))
                    .reduce(State::union).orElseThrow();
        }
    }

    private static LootPathQuantity setCount(LootPathQuantity before, SetItemCountFunction function) {
        var values = bounds(function.value, 0);
        if (!function.add) return new LootPathQuantity(Math.max(0, values.min), Math.max(0, values.max));
        return nonnegative((long) before.min + values.min, (long) before.max + values.max);
    }

    private static LootPathQuantity multiply(LootPathQuantity incoming, int multiplier) {
        return nonnegative((long) incoming.min * multiplier, (long) incoming.max * multiplier);
    }

    private static LootPathQuantity nonnegative(long lower, long upper) {
        if (lower < Integer.MIN_VALUE || upper > Integer.MAX_VALUE) return UNKNOWN;
        return new LootPathQuantity(Math.max(0, (int) lower), Math.max(0, (int) upper));
    }

    private static LootPathQuantity clamp(LootPathQuantity before, LootPathQuantity lower, LootPathQuantity upper) {
        int first = Mth.clamp(before.min, lower.min, upper.min);
        int last = Mth.clamp(before.max, lower.max, upper.max);
        // 当上下界倒置时，原版 clamp 在下界处有跳变。
        int minimum = lower.min > upper.min && before.max >= lower.min ? Math.min(first, upper.min) : first;
        int maximum = before.min < lower.max ? Math.max(last, lower.max) : last;
        return new LootPathQuantity(Math.max(0, minimum), Math.max(0, maximum));
    }

    private static LootPathQuantity bounds(@Nullable NumberProvider provider, int whenAbsent) {
        return switch (provider) {
            case null -> new LootPathQuantity(whenAbsent, whenAbsent);
            case ConstantValue(var value) -> new LootPathQuantity(Mth.floor(value), Mth.floor(value));
            case UniformGenerator(var min, var max) -> {
                var lower = bounds(min, whenAbsent);
                var upper = bounds(max, whenAbsent);
                yield new LootPathQuantity(lower.min, Math.max(lower.max, upper.max));
            }
            case BinomialDistributionGenerator(ConstantValue(var trials), ConstantValue(var chance)) -> {
                int maximum = chance > 0 ? Math.max(0, Mth.floor(trials)) : 0;
                yield new LootPathQuantity(chance >= 1 ? maximum : 0, maximum);
            }
            default -> new LootPathQuantity(Integer.MIN_VALUE, Integer.MAX_VALUE);
        };
    }
}
