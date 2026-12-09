package com.meteorite.unsuspiciousblock.core.loottable.signature;

import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** 将生效产物匹配到当前目录或记录中的候选签名。 */
public final class LootResultMatcher {
    private LootResultMatcher() {
    }

    /** 选择最具体的候选；同优先级存在歧义时保留未归属状态。 */
    public static @Nullable LootResultSignature resolve(ItemStack stack, List<LootResultSignature> candidates,
                                                        Function<LootResultSignature, ItemStack> preview,
                                                        LootSignaturePolicy policy) {
        if (stack.isEmpty()) return null;
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        LootResultSignature best = null;
        int bestPriority = Integer.MIN_VALUE;
        boolean ambiguous = false;
        for (LootResultSignature candidate : candidates) {
            if (!matches(stack, itemId, candidate, preview, policy, Set.of())) continue;
            int priority = priority(candidate);
            if (priority > bestPriority) {
                best = candidate;
                bestPriority = priority;
                ambiguous = false;
            } else if (priority == bestPriority && !candidate.equals(best)) {
                ambiguous = true;
            }
        }
        return ambiguous ? null : best;
    }

    /** 检查物品栈是否满足候选签名。 */
    public static boolean matches(ItemStack stack, LootResultSignature signature,
                                  Function<LootResultSignature, ItemStack> preview, LootSignaturePolicy policy) {
        return couldMatch(stack, signature, Set.of(), preview, policy);
    }

    /** 仅使用已确定的身份组件排除候选。 */
    public static boolean couldMatch(ItemStack stack, LootResultSignature signature, Set<DataComponentType<?>> unknown,
                                     Function<LootResultSignature, ItemStack> preview, LootSignaturePolicy policy) {
        return !stack.isEmpty() && matches(stack, BuiltInRegistries.ITEM.getKey(stack.getItem()),
                signature, preview, policy, unknown);
    }

    private static boolean matches(ItemStack stack, ResourceLocation itemId, LootResultSignature signature,
                                   Function<LootResultSignature, ItemStack> preview, LootSignaturePolicy policy,
                                   Set<DataComponentType<?>> unknown) {
        if (!signature.itemId().equals(itemId)) return false;
        return switch (signature.type()) {
            case PLAIN -> policy.identityPatch(itemId, stack.getComponentsPatch()).forget(unknown::contains).isEmpty();
            case APPROX_ITEM_ONLY -> true;
            case SIMILAR_INJECTION -> false;
            case ENCHANTED_RANDOM, ENCHANTED_LEVEL, ENCHANTED_APPROX -> LootResultSignature.isActuallyEnchanted(stack)
                    || unknown.contains(DataComponents.ENCHANTMENTS) || unknown.contains(DataComponents.STORED_ENCHANTMENTS);
            case COMPONENT_EXACT -> matchesComponents(stack, signature, preview, policy, unknown);
        };
    }

    private static boolean matchesComponents(ItemStack stack, LootResultSignature signature,
                                             Function<LootResultSignature, ItemStack> preview, LootSignaturePolicy policy,
                                             Set<DataComponentType<?>> unknown) {
        ItemStack candidate = preview.apply(signature);
        if (candidate.isEmpty()) return false;
        var expected = candidate.getComponentsPatch();
        var identity = policy.identityPatch(signature.itemId(), expected);
        var actual = stack.getComponentsPatch();
        // 待领战利品按产生时的签名核对实物，目录候选按本代身份匹配。
        if (identity.equals(expected)) {
            actual = policy.identityPatch(signature.itemId(), actual);
        }
        return actual.forget(unknown::contains).equals(expected.forget(unknown::contains));
    }

    private static int priority(LootResultSignature signature) {
        return switch (signature.type()) {
            case COMPONENT_EXACT -> 50;
            case ENCHANTED_RANDOM, ENCHANTED_LEVEL, ENCHANTED_APPROX -> 30;
            case PLAIN -> 20;
            case APPROX_ITEM_ONLY -> 10;
            case SIMILAR_INJECTION -> 0;
        };
    }
}
