package com.meteorite.unsuspiciousblock.platform.plugin.mekanism;

import com.meteorite.unsuspiciousblock.core.recipe.UnfiredDecoratedPotSmeltingRecipe;
import com.mojang.serialization.MapCodec;
import mekanism.api.recipes.ItemStackToItemStackRecipe;
import mekanism.api.recipes.MekanismRecipeTypes;
import mekanism.api.recipes.ingredients.ItemStackIngredient;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeSerializer;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/** Mekanism 只自动导入固定产物，陶罐通过原生机器配方保留四面纹饰。 */
@SuppressWarnings("unused") // 由可选联动入口反射加载。
public final class MekanismPotSmeltingRecipe extends ItemStackToItemStackRecipe {
    private static final MapCodec<MekanismPotSmeltingRecipe> CODEC = ItemStackIngredient.CODEC.fieldOf("input")
            .xmap(MekanismPotSmeltingRecipe::new, MekanismPotSmeltingRecipe::getInput);
    private static final StreamCodec<RegistryFriendlyByteBuf, MekanismPotSmeltingRecipe> STREAM_CODEC =
            ItemStackIngredient.STREAM_CODEC.map(MekanismPotSmeltingRecipe::new, MekanismPotSmeltingRecipe::getInput);
    private static final RecipeSerializer<MekanismPotSmeltingRecipe> SERIALIZER = new RecipeSerializer<>() {
        @Override
        public @NotNull MapCodec<MekanismPotSmeltingRecipe> codec() {
            return CODEC;
        }

        @Override
        public @NotNull StreamCodec<RegistryFriendlyByteBuf, MekanismPotSmeltingRecipe> streamCodec() {
            return STREAM_CODEC;
        }
    };

    private final ItemStackIngredient input;

    private MekanismPotSmeltingRecipe(ItemStackIngredient input) {
        super(MekanismRecipeTypes.TYPE_SMELTING.value());
        this.input = input;
    }

    /** 供 NeoForge 的可选联动入口注册本配方的序列化器。 */
    public static RecipeSerializer<MekanismPotSmeltingRecipe> createSerializer() {
        return SERIALIZER;
    }

    @Override
    public boolean test(@NotNull ItemStack stack) {
        return input.test(stack);
    }

    @Override
    public @NotNull ItemStackIngredient getInput() {
        return input;
    }

    /** 机器传入实际消耗的坯件，返回按其纹饰计算的独立产物栈。 */
    @Override
    public @NotNull ItemStack getOutput(@NotNull ItemStack stack) {
        return UnfiredDecoratedPotSmeltingRecipe.fire(stack);
    }

    @Override
    public @NotNull ItemStack getResultItem(HolderLookup.@NotNull Provider registries) {
        return ItemStack.EMPTY;
    }

    /** 配方查看器以普通陶罐代表任意纹饰组合。 */
    @Override
    public @NotNull List<ItemStack> getOutputDefinition() {
        return List.of(UnfiredDecoratedPotSmeltingRecipe.fire(ItemStack.EMPTY));
    }

    @Override
    public @NotNull RecipeSerializer<?> getSerializer() {
        return SERIALIZER;
    }
}
