package com.meteorite.unsuspiciousblock.core.recipe;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.PotDecorations;
import org.jetbrains.annotations.NotNull;

/** 将未烧制纹饰陶罐动态转换为保留四面纹饰的原版陶罐。 */
public final class UnfiredDecoratedPotSmeltingRecipe extends SmeltingRecipe {
    public UnfiredDecoratedPotSmeltingRecipe(String group, CookingBookCategory category,
                                             Ingredient ingredient, ItemStack result,
                                             float experience, int cookingTime) {
        super(group, category, ingredient, result, experience, cookingTime);
    }

    @Override
    public @NotNull ItemStack assemble(@NotNull SingleRecipeInput input, HolderLookup.@NotNull Provider registries) {
        return fire(input.item());
    }

    /** 熔炉与机器按原顺序保留四面纹饰，空白坯件烧成普通陶罐。 */
    public static ItemStack fire(ItemStack unfired) {
        var decorations = unfired.getOrDefault(DataComponents.POT_DECORATIONS, PotDecorations.EMPTY);
        return DecoratedPotBlockEntity.createDecoratedPotItem(decorations);
    }

    @Override
    public boolean isSpecial() {
        return true;
    }

    /** 产物依赖实际输入，固定产物导入器应跳过此配方。 */
    @Override
    public @NotNull ItemStack getResultItem(HolderLookup.@NotNull Provider registries) {
        return ItemStack.EMPTY;
    }

    @Override
    public @NotNull RecipeSerializer<?> getSerializer() {
        return ModRecipeSerializers.UNFIRED_DECORATED_POT_SMELTING.get();
    }
}
