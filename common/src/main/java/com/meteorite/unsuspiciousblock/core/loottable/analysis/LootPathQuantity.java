package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 已声明路径按函数顺序能证明的每栈数量范围。 */
public record LootPathQuantity(int min, int max) {
    public static final ResourceLocation LIMIT_COUNT = ResourceLocation.withDefaultNamespace("limit_count");
    public static final String MINIMUM = "min";
    public static final String MAXIMUM = "max";
    private static final LootPathQuantity SINGLE = new LootPathQuantity(1, 1);
    private static final LootPathQuantity UNKNOWN = new LootPathQuantity(0, Integer.MAX_VALUE);

    /** 从单个基础产物推导数量。未知运算沿用后续函数显式给出的约束。 */
    public static @Nullable LootPathQuantity of(List<LootFunctionInfo> functions) {
        var quantity = apply(SINGLE, functions);
        return quantity.equals(UNKNOWN) ? null : quantity;
    }

    private static LootPathQuantity apply(LootPathQuantity quantity, List<LootFunctionInfo> functions) {
        for (var function : functions) {
            if (function.semantics().displayNoOp()) continue;
            var applied = apply(quantity, function);
            quantity = function.hasConditions() || function.metadata().containsKey("item_filter")
                    ? new LootPathQuantity(Math.min(quantity.min, applied.min), Math.max(quantity.max, applied.max))
                    : applied;
        }
        return quantity;
    }

    private static LootPathQuantity apply(LootPathQuantity before, LootFunctionInfo function) {
        if (function.effect() == FunctionEffectKind.WRAPPER) {
            return function.children().isEmpty() ? UNKNOWN : apply(before, function.children());
        }
        if (function.staticCount() instanceof LootFunctionInfo.StaticCount(var min, var max, var add)) {
            int first = Mth.floor(min);
            int last = Mth.floor(max);
            if (!add) return new LootPathQuantity(Math.max(0, first), Math.max(0, last));
            long lower = (long) before.min + first;
            long upper = (long) before.max + last;
            return upper > Integer.MAX_VALUE || lower < Integer.MIN_VALUE ? UNKNOWN
                    : new LootPathQuantity(Math.max(0, (int) lower), Math.max(0, (int) upper));
        }
        if (LIMIT_COUNT.equals(function.functionType())) {
            var lower = function.metadata().get(MINIMUM);
            var upper = function.metadata().get(MAXIMUM);
            if (lower == null || upper == null || lower.equals("dynamic") || upper.equals("dynamic")) return UNKNOWN;
            int minimum = lower.isEmpty() ? Integer.MIN_VALUE : Mth.floor(Double.parseDouble(lower));
            int maximum = upper.isEmpty() ? Integer.MAX_VALUE : Mth.floor(Double.parseDouble(upper));
            int first = clamp(before.min, minimum, maximum);
            int last = clamp(before.max, minimum, maximum);
            return new LootPathQuantity(Math.min(first, last), Math.max(first, last));
        }
        if ("minecraft".equals(function.functionType().getNamespace())) {
            switch (function.functionType().getPath()) {
                case "set_item", "furnace_smelt" -> { return before; }
                default -> {}
            }
        }
        return switch (function.effect()) {
            case COUNT, ITEM_TRANSFORM, UNKNOWN -> UNKNOWN;
            case COMPONENT, CONTAINER, WRAPPER -> before;
        };
    }

    /** 与原版数量限制使用同一运算，末端的非正数量表示无产出。 */
    public static int clamp(int count, int minimum, int maximum) {
        return Math.max(0, Mth.clamp(count, minimum, maximum));
    }
}
