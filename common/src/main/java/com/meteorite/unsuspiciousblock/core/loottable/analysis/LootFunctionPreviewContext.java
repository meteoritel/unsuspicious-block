package com.meteorite.unsuspiciousblock.core.loottable.analysis;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 本代目录的只读预览上下文；配方、物品修饰器与战利品条件引用均取服务器当前加载结果。 */
public final class LootFunctionPreviewContext {
    private final ServerLevel level;
    private final Map<Item, List<SmeltingPreview>> smelting = new IdentityHashMap<>();

    public LootFunctionPreviewContext(ServerLevel level) {
        this.level = level;
    }

    // 缺失的引用保持为空，不自行执行或构造替代修饰器。
    @Nullable
    public LootItemFunction modifier(ResourceLocation id) {
        return level.getServer().reloadableRegistries().get().lookup(Registries.ITEM_MODIFIER)
                .flatMap(registry -> registry.get(ResourceKey.create(Registries.ITEM_MODIFIER, id)))
                .map(Holder::value).orElse(null);
    }

    /** 按注册名读取当前服务器加载的战利品条件（predicate），供 {@code minecraft:reference} 条件静态展开。 */
    @Nullable
    public LootItemCondition predicate(ResourceLocation id) {
        return level.getServer().reloadableRegistries().get().lookup(Registries.PREDICATE)
                .flatMap(registry -> registry.get(ResourceKey.create(Registries.PREDICATE, id)))
                .map(Holder::value).orElse(null);
    }

    /** 记住实际预览的首个匹配产物，数量沿用输入栈。 */
    public ItemStack smelt(ItemStack stack) {
        var previews = smelting.computeIfAbsent(stack.getItem(), ignored -> new ArrayList<>());
        for (var preview : previews) {
            if (ItemStack.matches(stack, preview.input())) return preview.display();
        }
        var preview = new SmeltingPreview(stack.copy(), smeltingResult(stack));
        previews.add(preview);
        return preview.display();
    }

    /** 仅验证目录预览实际读取过的配方查询。 */
    public boolean smeltingChanged() {
        for (var previews : smelting.values()) {
            for (var preview : previews) {
                if (!ItemStack.matches(preview.output(), smeltingResult(preview.input()))) return true;
            }
        }
        return false;
    }

    private ItemStack smeltingResult(ItemStack stack) {
        return level.getRecipeManager().getRecipeFor(RecipeType.SMELTING, new SingleRecipeInput(stack), level)
                .map(recipe -> recipe.value().getResultItem(level.registryAccess()))
                .filter(result -> !result.isEmpty())
                .map(result -> result.copyWithCount(stack.getCount())).orElse(ItemStack.EMPTY);
    }

    private record SmeltingPreview(ItemStack input, ItemStack output) {
        ItemStack display() {
            return (output.isEmpty() ? input : output).copy();
        }
    }
}
